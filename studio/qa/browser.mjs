// Optional desktop smoke test. Serves a browser-only fixture on a random loopback port.
// Uses a fresh Chrome profile and a simulated phone. Never starts ADB.
import { spawn } from 'node:child_process'
import { mkdtemp, readFile, rm } from 'node:fs/promises'
import { createServer } from 'node:http'
import { tmpdir } from 'node:os'
import { join, basename } from 'node:path'
import { start } from '../server.mjs'

const state = { ok: true, state: 'idle', logs: [], name: '', accessible: true, target: 'demo',
  breakLine: 0, breakSequence: 0 }
let stored = ''
const bridge = {
  async devices() { return [{ serial: 'test', state: 'device', label: '模拟设备' }] },
  async connect({ token }) {
    if (token !== '00000001') throw new Error('配对失败')
    return { id: 'test-session', status: state }
  },
  async request(id, request) {
    if (id !== 'test-session') throw new Error('会话错误')
    switch (request.op) {
      case 'status': return state
      case 'syntax':
        return { ok: true, problem: request.code.endsWith('local =') ? request.name + ':2: unexpected symbol' : '' }
      case 'debug':
        if (request.code.endsWith('local =') || request.breaks.join() !== '1') throw new Error('断点或语法预检错误')
        state.name = request.name
        state.breakLine = request.breaks[0]
        state.variables = '#0  main  demo.lua:1\n    counter = 17'
        state.breakSequence++
        state.state = 'paused'
        break
      case 'step':
        if (state.state !== 'paused' || !state.breakLine) throw new Error('不是断点暂停状态')
        state.breakLine++
        state.breakSequence++
        break
      case 'run':
        state.name = request.name
        if (request.code === 'error("fixture")') {
          state.logs.push('[00:00:00] 错误 · ' + request.name + ':1: fixture')
          state.state = 'idle'
        } else {
          state.logs.push(request.code)
          state.state = 'running'
        }
        break
      case 'stop': state.state = 'idle'; state.breakLine = 0; break
      case 'pause': state.state = 'paused'; break
      case 'resume': state.state = 'running'; state.breakLine = 0; break
      case 'save': stored = request.code; break
      case 'list': return { ok: true, names: stored ? ['demo.lua'] : [], images: [] }
      case 'read': return { ok: true, code: stored }
      case 'screen': return { ok: true, data: 'iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII=' }
      default: throw new Error('未知操作')
    }
    return { ok: true }
  },
  async disconnect() {},
  async close() {}
}

const studio = await start({ port: 0, bridge })
const profile = await mkdtemp(join(tmpdir(), 'spy-smoke-'))
let result = '', hold
const proxy = createServer(async (req, res) => {
  if (req.headers.host !== '127.0.0.1:' + proxy.address().port) { res.writeHead(403).end(); return }
  if (req.url === '/hold') {
    if (result) res.end()
    else hold = res
    return
  }
  if (req.url === '/done') {
    for await (const chunk of req) result += chunk.toString()
    res.end()
    hold?.end()
    return
  }
  if (req.url === '/check.js') {
    res.setHeader('content-type', 'text/javascript')
    res.end(process.argv.includes('--preview')
      ? "await import('/app.js'); await fetch('/done', {method:'POST', body:document.getElementById('code').disabled?'FAIL':'PASS'})"
      : await readFile(new URL('check.js', import.meta.url)))
    return
  }
  const options = {}
  if (req.method === 'POST') {
    let body = ''
    for await (const chunk of req) body += chunk
    Object.assign(options, {
      method: req.method,
      headers: { 'content-type': 'application/json', origin: studio.url, 'x-spy-key': req.headers['x-spy-key'] || '' },
      body
    })
  }
  const page = await fetch(studio.url + req.url, options)
  res.writeHead(page.status, {
    'content-type': page.headers.get('content-type'),
    'content-security-policy': page.headers.get('content-security-policy')
  })
  const raw = await page.text()
  res.end(req.url === '/' ? raw.replace('src="/app.js"', 'src="/check.js"').replace('</body>', '<img src="/hold" hidden></body>') : raw)
})
await new Promise(resolve => proxy.listen(0, '127.0.0.1', resolve))
try {
  const chrome = process.env.SPY_CHROME || 'C:/Program Files/Google/Chrome/Application/chrome.exe'
  const shot = process.env.SPY_SNAPSHOT || join(profile, 'studio.png')
  const child = spawn(chrome, [
    '--headless', '--disable-gpu', '--no-first-run', '--no-default-browser-check', '--disable-extensions',
    '--disable-background-networking', '--user-data-dir=' + profile, '--screenshot=' + shot, '--window-size=1400,855',
    'http://127.0.0.1:' + proxy.address().port
  ], { windowsHide: true, timeout: 32_000 })
  child.stderr.resume()
  child.stdout.resume()
  const code = await new Promise((resolve, reject) => {
    child.once('error', reject)
    child.once('close', resolve)
  })
  if (code || result !== 'PASS') throw new Error(`浏览器测试失败 (Chrome ${code}) ${result}`)
  console.log(process.argv.includes('--preview') ? 'PASS · 默认工作区' : 'PASS · 项目读写、编辑器、配对、截图、运行控制与手机同步')
} finally {
  proxy.closeAllConnections()
  proxy.close()
  await studio.close()
  if (basename(profile).startsWith('spy-smoke-')) await rm(profile, { force: true, recursive: true, maxRetries: 3 })
}
