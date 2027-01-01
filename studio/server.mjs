import { randomBytes } from 'node:crypto'
import { execFile } from 'node:child_process'
import { readFile } from 'node:fs/promises'
import { createServer } from 'node:http'
import { join } from 'node:path'
import { pathToFileURL } from 'node:url'
import { Bridge } from './lib/bridge.mjs'

const HOST = '127.0.0.1'
const ASSETS = new Set([
  'index.html', 'spy.svg', 'theme.css', 'app.js', 'editor.js', 'workspace.js',
  'preview.js', 'rules.js', 'catalog.js', 'ui.js', 'projects.js', 'api/advanced.json'
])
const MIMES = { js: 'text/javascript', html: 'text/html', css: 'text/css', svg: 'image/svg+xml', json: 'application/json' }
const LIMIT = 2_200_000
async function body(req) {
  let total = 0
  const parts = []
  for await (const part of req) {
    total += part.length
    if (total > LIMIT) throw new Error('请求体超过大小限制')
    parts.push(part)
  }
  const data = JSON.parse(Buffer.concat(parts).toString('utf8'))
  if (!data || typeof data !== 'object' || Array.isArray(data)) throw new Error('无效请求')
  return data
}

export async function start({ port = 17420, bridge = new Bridge() } = {}) {
  const secret = randomBytes(32).toString('hex')
  const server = createServer({ requestTimeout: 20_000, headersTimeout: 10_000 }, async (req, res) => {
    res.setHeader('Content-Security-Policy', "default-src 'none'; script-src 'self'; connect-src 'self'; style-src 'self'; img-src 'self' blob: data:; frame-ancestors 'none'; form-action 'none'; base-uri 'none'")
    res.setHeader('Cache-Control', 'no-store')
    res.setHeader('Referrer-Policy', 'no-referrer')
    res.setHeader('X-Frame-Options', 'DENY')
    res.setHeader('X-Content-Type-Options', 'nosniff')
    res.setHeader('Cross-Origin-Resource-Policy', 'same-origin')
    function json(status, data) {
      res.writeHead(status, { 'Content-Type': 'application/json; charset=utf-8' })
      res.end(JSON.stringify(data))
    }
    const host = `${HOST}:${server.address()?.port}`
    if (req.headers.host !== host) return json(403, { error: '仅支持本机访问' })
    const file = req.url === '/' ? 'index.html' : req.url.slice(1)
    if (req.method === 'GET' && ASSETS.has(file)) {
      try {
        const raw = await readFile(new URL('./public/' + file, import.meta.url), 'utf8')
        res.writeHead(200, { 'Content-Type': MIMES[file.split('.').pop()] + '; charset=utf-8' })
        res.end(file === 'index.html' ? raw.replace('__STUDIO_SECRET__', secret) : raw)
      } catch {
        json(404, { error: '缺少客户端文件' })
      }
      return
    }
    if (req.method !== 'POST' || !req.url.startsWith('/api/')) return json(404, { error: '未找到' })
    if (req.headers.origin !== `http://${host}` || req.headers['x-spy-key'] !== secret ||
        req.headers['content-type'] !== 'application/json' ||
        (req.headers['sec-fetch-site'] && req.headers['sec-fetch-site'] !== 'same-origin')) {
      return json(403, { error: '请求已拒绝，服务重启后请刷新网页' })
    }
    if (Number(req.headers['content-length']) > LIMIT) return json(413, { error: '请求体超过大小限制' })
    try {
      const data = await body(req)
      switch (req.url) {
        case '/api/devices': return json(200, { devices: await bridge.devices() })
        case '/api/connect': return json(200, await bridge.connect(data))
        case '/api/phone': return json(200, await bridge.request(data.id, data.request))
        case '/api/disconnect':
          await bridge.disconnect(data.id)
          return json(200, { ok: true })
        default: return json(404, { error: '无效接口' })
      }
    } catch (error) {
      json(400, { error: error instanceof SyntaxError ? '无法解析请求' : error.message })
    }
  })
  await new Promise((resolve, reject) => {
    server.once('error', reject)
    server.listen(port, HOST, resolve)
  })
  return {
    url: `http://${HOST}:${server.address().port}`,
    close: async () => {
      await new Promise(resolve => server.close(resolve))
      await bridge.close()
    }
  }
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  const port = Number(process.env.SPY_PORT || 17420)
  try {
    if (!Number.isInteger(port) || port < 1 || port > 65535) throw new Error('SPY_PORT 必须在 1 到 65535 之间')
    const studio = await start({ port })
    console.log('Spy Studio 已启动，请在本机浏览器打开 ' + studio.url + '   按 Ctrl+C 退出')
    if (process.platform === 'win32' && process.argv.includes('--open')) {
      const powershell = join(process.env.SystemRoot || 'C:\\Windows', 'System32', 'WindowsPowerShell', 'v1.0', 'powershell.exe')
      // The URL is constructed solely from a constant loopback address and the selected numeric port.
      execFile(powershell, ['-NoProfile', '-NonInteractive', '-Command',
        "Start-Process -ErrorAction Stop -FilePath '" + studio.url + "'"], { windowsHide: true, timeout: 15_000 },
        error => { if (error) console.warn('未能自动打开浏览器，请手动访问 ' + studio.url) })
    }
    for (const signal of ['SIGINT', 'SIGTERM']) process.once(signal, () => void studio.close())
  } catch (error) {
    console.error(error.code === 'EADDRINUSE' ? `端口 ${port} 已占用，请设置 SPY_PORT 或打开已有服务` : error.message)
    process.exitCode = 1
  }
}
