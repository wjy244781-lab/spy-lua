// Opt-in only. No data or screenshots are written to disk.
import { randomBytes } from 'node:crypto'
import { setTimeout as delay } from 'node:timers/promises'
import { Bridge } from '../lib/bridge.mjs'

function check(value, message) {
  if (!value) throw new Error(message)
}

async function smoke() {
  const { SPY_SERIAL: serial, SPY_TOKEN: token } = process.env
  delete process.env.SPY_TOKEN
  check(serial && /^\d{8}$/.test(token || ''), '请设置 SPY_SERIAL 和 8 位 SPY_TOKEN')
  const bridge = new Bridge()
  let id, started = false
  const marker = 'spy-smoke-' + randomBytes(6).toString('hex')
  const name = marker + '.lua'
  const send = (op, data = {}) => bridge.request(id, { op, ...data })
  async function waitFor(label, test) {
    const deadline = Date.now() + 6500
    do {
      const status = await send('status')
      if (test(status)) return status
      await delay(120)
    } while (Date.now() < deadline)
    throw new Error('等待超时：' + label)
  }
  try {
    const session = await bridge.connect({ serial, token })
    id = session.id
    check(session.status.accessible, '未开启无障碍服务')
    check(session.status.state === 'idle', '已有脚本在运行，未执行任何控制操作')
    console.log('PASS · 已配对，设备空闲，无障碍服务已连接')
    const { nodes } = await send('nodes')
    check(Array.isArray(nodes), '控件响应格式有误')
    if (nodes.length) check(['left', 'top', 'right', 'bottom'].every(key => Number.isInteger(nodes[0][key])), '控件坐标不完整')
    console.log('PASS · 控件列表，共 ' + nodes.length + ' 项')
    for (const lossless of [true, false]) {
      if (!lossless) await delay(900)
      const { data, width, height } = await send('screen', { lossless })
      const bytes = Buffer.from(data, 'base64')
      const header = lossless ? '89504e470d0a1a0a' : 'ffd8ff'
      check(width > 0 && height > 0 && bytes.length > 32 && bytes.subarray(0, header.length / 2).toString('hex') === header,
        '截图格式或尺寸有误')
      console.log(`PASS · ${lossless ? 'PNG' : 'JPEG'} ${width} × ${height}`)
    }
    started = true
    await send('run', { name, code: `print("${marker}: " .. (6 * 7))\nsleep(15000)` })
    await waitFor('Lua 输出', state => state.name === name && state.state === 'running' &&
      state.logs.some(line => line.includes(marker + ': 42')))
    console.log('PASS · Lua 计算、print、日志')
    for (const [op, expected] of [['pause', 'paused'], ['resume', 'running'], ['stop', 'idle']]) {
      const current = await send('status')
      check(current.name === name && ['paused', 'running'].includes(current.state), '当前脚本已切换，停止测试')
      await send(op)
      await waitFor(op, state => state.state === expected)
      console.log('PASS · ' + op)
    }
    const issue = await send('syntax', { name, code: 'local n = 1\nlocal = 2' })
    check(/:2:/.test(issue.problem), '语法错误未定位到第 2 行')
    const code = `local n = 40\nn = n + 2\nprint("${marker}-debug", n)`
    check((await send('syntax', { name, code })).problem === '', '有效 Lua 源码未通过语法检查')
    await send('debug', { name, code, breaks: [2] })
    const hit = await waitFor('断点', state => state.name === name && state.state === 'paused' && state.breakLine === 2)
    check(hit.variables?.includes('n = 40') && hit.variables.includes('#0'), '缺少局部变量或调用栈')
    await send('step')
    await waitFor('单步', state => state.name === name && state.state === 'paused' &&
      state.breakLine === 3 && state.breakSequence > hit.breakSequence)
    await send('resume')
    await waitFor('调试结束', state => state.state === 'idle' &&
      state.logs.some(entry => entry.includes(marker + '-debug\t42')))
    console.log('PASS · 语法检查、断点、单步和恢复')
    started = false
  } finally {
    try {
      if (started && id) {
        const current = await send('status')
        if (current.name === name && ['paused', 'running'].includes(current.state)) await send('stop')
      }
    } finally {
      await bridge.close()
    }
  }
}
if (process.argv.includes('--live') && !process.env.NODE_TEST_CONTEXT) {
  try {
    await smoke()
  } catch (error) {
    console.error('设备联调未通过 · ' + error.message)
    process.exitCode = 1
  }
} else if (!process.env.NODE_TEST_CONTEXT) {
  console.log('真实设备测试需主动指定 --live，详见 studio/README.md')
}
