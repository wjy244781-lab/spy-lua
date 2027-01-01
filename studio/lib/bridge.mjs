import { randomBytes } from 'node:crypto'
import { execFile } from 'node:child_process'
import { existsSync } from 'node:fs'
import { createConnection } from 'node:net'
import { join } from 'node:path'
import { promisify } from 'node:util'
import { validatePhoneRequest } from '../public/rules.js'

const run = promisify(execFile)
const REMOTE = 'localabstract:spy_lua_studio_v1'
const EXPIRE_MS = 3 * 60_000
const MAX_REPLY = 32 * 1024 * 1024
const validSerial = /^[a-zA-Z0-9_\[][a-zA-Z0-9._:[\]-]{0,254}$/

function adbPath() {
  const { SPY_ADB, ANDROID_HOME, ANDROID_SDK_ROOT, LOCALAPPDATA } = process.env
  if (SPY_ADB) return SPY_ADB
  const windows = process.platform === 'win32'
  const exe = windows ? 'adb.exe' : 'adb'
  const paths = [ANDROID_HOME, ANDROID_SDK_ROOT, LOCALAPPDATA && join(LOCALAPPDATA, 'Android', 'Sdk')]
  if (windows) paths.push('E:\\application\\AndriodSDK')
  return paths.filter(Boolean).map(root => join(root, 'platform-tools', exe)).find(existsSync) || exe
}

async function adb(...args) {
  try {
    const { stdout } = await run(adbPath(), args, {
      timeout: 12_000, maxBuffer: 512 * 1024, windowsHide: true, shell: false
    })
    return stdout
  } catch (error) {
    if (error.code === 'ENOENT') throw new Error('未找到 adb，请设置 SPY_ADB 指向 Android SDK 的 adb 可执行文件后重启服务')
    throw new Error('ADB 操作失败，请确认 USB 调试已授权、设备仍在线')
  }
}

export function parseDevices(output) {
  const devices = []
  for (const line of output.split(/\r?\n/)) {
    const [serial, state, ...attrs] = line.trim().split(/\s+/)
    if (!validSerial.test(serial) || !['device', 'offline', 'unauthorized', 'recovery', 'sideload'].includes(state)) continue
    const label = attrs.find(attr => attr.startsWith('model:'))?.slice(6).replaceAll('_', ' ') || serial
    devices.push({ serial, state, label })
  }
  return devices
}

export function exchange(port, payload, timeout = 15_000) {
  return new Promise((resolve, reject) => {
    const socket = createConnection({ host: '127.0.0.1', port })
    let length = 0
    const chunks = []
    const deadline = setTimeout(() => fail('设备响应超时，请检查连接和手机端状态'), timeout)
    function fail(message) {
      socket.destroy()
      reject(new Error(message))
    }
    socket.once('connect', () => socket.write(JSON.stringify(payload) + '\n'))
    socket.once('error', () => fail('无法访问设备，请重新连接'))
    socket.once('close', () => {
      clearTimeout(deadline)
      if (!finished) fail('连接已关闭，请在手机上开启电脑调试并核对配对码')
    })
    let finished = false
    socket.on('data', chunk => {
      if (finished) return
      const end = chunk.indexOf(10)
      const part = end < 0 ? chunk : chunk.subarray(0, end)
      length += part.length
      if (length > MAX_REPLY) return fail('设备返回内容过大')
      chunks.push(part)
      if (end < 0) return
      finished = true
      socket.destroy()
      try {
        const reply = JSON.parse(Buffer.concat(chunks).toString('utf8'))
        if (reply?.ok !== true) {
          reject(new Error(typeof reply?.error === 'string' ? reply.error : '设备拒绝了请求'))
          return
        }
        resolve(reply)
      } catch {
        fail('设备响应格式错误，请更新手机端')
      }
    })
  })
}

export class Bridge {
  #sessions = new Map()
  #adb
  #send
  #cleaner
  #busy = 0
  #closed = false
  constructor({ execute = adb, send = exchange } = {}) {
    this.#adb = execute
    this.#send = send
    this.#cleaner = setInterval(() => {
      for (const [id, session] of this.#sessions) {
        if (Date.now() - session.lastSeen > EXPIRE_MS) void this.disconnect(id)
      }
    }, 15_000).unref()
  }

  async devices() {
    return parseDevices(await this.#adb('devices', '-l'))
  }

  async #remove({ serial, port }) {
    try {
      // ADB can recycle a port after a cable disconnect. Remove our mapping only.
      const rows = (await this.#adb('forward', '--list')).split(/\r?\n/)
      if (rows.some(row => row.trim().split(/\s+/).join(' ') === `${serial} tcp:${port} ${REMOTE}`)) {
        await this.#adb('-s', serial, 'forward', '--remove', `tcp:${port}`)
      }
    } catch {
      // Device may already have disconnected. Never expose ADB stderr or retry a different device.
    }
  }

  async connect({ serial, token }) {
    if (typeof serial !== 'string' || !validSerial.test(serial)) throw new Error('请选择在线设备')
    if (typeof token !== 'string' || !/^\d{8}$/.test(token)) throw new Error('请输入手机显示的 8 位配对码')
    if (this.#closed || this.#sessions.size + this.#busy >= 8) throw new Error('连接过多，请先断开闲置设备')
    this.#busy++
    let mapping
    try {
      if (!(await this.devices()).some(d => d.serial === serial && d.state === 'device')) {
        throw new Error('设备不在线，请刷新列表后重新选择')
      }
      const port = Number((await this.#adb('-s', serial, 'forward', 'tcp:0', REMOTE)).trim())
      if (!Number.isSafeInteger(port) || port < 1 || port > 65535) throw new Error('ADB 未分配有效端口')
      mapping = { serial, port }
      const status = await this.#send(port, { token, op: 'status' })
      if (this.#closed) throw new Error('服务已关闭')
      const id = randomBytes(24).toString('hex')
      this.#sessions.set(id, { ...mapping, token, lastSeen: Date.now() })
      return { id, status }
    } catch (error) {
      if (mapping) await this.#remove(mapping)
      throw error
    } finally {
      this.#busy--
    }
  }

  async request(id, input) {
    const session = this.#sessions.get(id)
    if (!session || Date.now() - session.lastSeen > EXPIRE_MS) throw new Error('会话已失效，请重新连接')
    const command = validatePhoneRequest(input)
    session.lastSeen = Date.now()
    return this.#send(session.port, { token: session.token, ...command })
  }

  async disconnect(id) {
    const session = this.#sessions.get(id)
    if (!session) return
    this.#sessions.delete(id)
    await this.#remove(session)
  }

  async close() {
    this.#closed = true
    clearInterval(this.#cleaner)
    await Promise.all(Array.from(this.#sessions.keys(), id => this.disconnect(id)))
  }
}
