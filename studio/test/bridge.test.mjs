import { test } from 'node:test'
import assert from 'node:assert/strict'
import { createServer } from 'node:net'
import { request as httpRequest } from 'node:http'
import { Bridge, parseDevices, exchange } from '../lib/bridge.mjs'
import { start } from '../server.mjs'

const line = 'usb-ABC123 device usb:1-3 model:Pixel_8 transport_id:4'
const pairing = { serial: 'usb-ABC123', token: '00012345' }
const status = { ok: true, state: 'idle', name: '', logs: [], accessible: true, target: '' }

function fakeBridge({ failPair = false } = {}) {
  const calls = [], requests = []
  const execute = async (...args) => {
    calls.push(args)
    switch (args[0]) {
      case 'devices': return 'List of devices attached\n' + line
      case 'forward': return 'usb-ABC123 tcp:19785 localabstract:spy_lua_studio_v1\n'
      case '-s': return '19785\n'
    }
  }
  const send = async (port, payload) => {
    requests.push({ port, payload })
    if (failPair) throw new Error('配对失败')
    return status
  }
  return { calls, requests, bridge: new Bridge({ execute, send }) }
}

test('ADB list parsing tolerates Windows newlines, emulator, offline and unauthorized devices', () => {
  const output = [line, 'emulator-5554 offline', '192.168.1.2:5555 unauthorized', '--inject device', 'bad;shell device']
  assert.deepEqual(parseDevices(output.join('\r\n')), [
    { serial: 'usb-ABC123', label: 'Pixel 8', state: 'device' },
    { serial: 'emulator-5554', label: 'emulator-5554', state: 'offline' },
    { serial: '192.168.1.2:5555', label: '192.168.1.2:5555', state: 'unauthorized' }
  ])
})

test('No ADB invocation with invalid input, only listed devices and exact 8-digit strings', async t => {
  const { bridge, calls } = fakeBridge()
  t.after(() => bridge.close())
  for (const serial of ['ABC & dir', 'adb -s xx', '--help', 'x\na', null, 123]) {
    await assert.rejects(bridge.connect({ ...pairing, serial }))
  }
  for (const token of [12345678, null, '1234567', '1234567x', '123456789']) {
    await assert.rejects(bridge.connect({ ...pairing, token }))
  }
  assert.equal(calls.length, 0)
  await assert.rejects(bridge.connect({ ...pairing, serial: 'unknown' }))
  assert.deepEqual(calls, [['devices', '-l']])
})

test('Forward, pair, select commands, protect token, revoke session and remove the correct port', async t => {
  const { bridge, calls, requests } = fakeBridge()
  t.after(() => bridge.close())
  await assert.rejects(bridge.request('none', { op: 'status' }))
  const { id } = await bridge.connect(pairing)
  assert.deepEqual(calls[1], ['-s', pairing.serial, 'forward', 'tcp:0', 'localabstract:spy_lua_studio_v1'])
  assert.deepEqual(requests[0], { port: 19785, payload: { token: pairing.token, op: 'status' } })
  await bridge.request(id, { op: 'run', name: '脚本.lua', code: 'log(1)', token: '12345678', shell: 'bad' })
  assert.deepEqual(requests[1].payload, { op: 'run', name: '脚本.lua', code: 'log(1)', token: pairing.token })
  for (const request of [{ op: 'shell' }, { op: 'read', name: '../out.lua' }, { op: 'image', name: 'x.png', data: 'bad' }]) {
    await assert.rejects(bridge.request(id, request))
  }
  assert.equal(requests.length, 2)
  await bridge.disconnect(id)
  await assert.rejects(bridge.request(id, { op: 'status' }))
  assert.deepEqual(calls.at(-1), ['-s', pairing.serial, 'forward', '--remove', 'tcp:19785'])
})

test('Failed pair never leaves a live forward', async t => {
  const { bridge, calls } = fakeBridge({ failPair: true })
  t.after(() => bridge.close())
  await assert.rejects(bridge.connect(pairing), /配对失败/)
  assert.deepEqual(calls.at(-1), ['-s', pairing.serial, 'forward', '--remove', 'tcp:19785'])
})

test('JSON TCP bridge handles fragmented Unicode, device errors, malformed/truncated responses and timeout', async t => {
  const seen = []
  const server = createServer(socket => {
    socket.on('error', () => {})
    socket.once('data', chunk => {
      seen.push(chunk.toString())
      switch (seen.length) {
        case 1: {
          const result = Buffer.from('{"ok":true,"code":"测试"}\n')
          const split = result.indexOf('测') + 1
          socket.write(result.subarray(0, split))
          setTimeout(() => socket.end(result.subarray(split)), 10)
          break
        }
        case 2: socket.end('{"ok":false,"error":"手机已锁定"}\n'); break
        case 3: socket.end('invalid json\n'); break
        case 4: socket.end('{}'); break
      }
    })
  })
  await new Promise(resolve => server.listen(0, '127.0.0.1', resolve))
  t.after(() => server.close())
  const { port } = server.address()
  assert.deepEqual(await exchange(port, { op: 'read' }), { ok: true, code: '测试' })
  assert.equal(seen[0], '{"op":"read"}\n')
  await assert.rejects(exchange(port, {}), /手机已锁定/)
  await assert.rejects(exchange(port, {}), /格式错误/)
  await assert.rejects(exchange(port, {}), /连接已关闭/)
  await assert.rejects(exchange(port, {}, 70), /超时/)
})

test('HTTP restricts host, origin, method, content type, request token and asset paths', async t => {
  const { bridge, calls } = fakeBridge()
  const studio = await start({ port: 0, bridge })
  t.after(() => studio.close())
  const { url } = studio
  const index = await fetch(url)
  const page = await index.text()
  const key = page.match(/name="spy-key" content="(\w{64})"/)?.[1]
  assert.ok(key)
  assert.match(index.headers.get('content-security-policy'), /frame-ancestors 'none'/)
  for (const path of ['/../server.mjs', '/%2e%2e/lib/bridge.mjs', '/api/devices', '/robots.txt']) {
    assert.equal((await fetch(url + path)).status, 404)
  }
  const headers = { 'Content-Type': 'application/json', 'X-Spy-Key': key, Origin: url }
  const post = (path, data, overrides = {}) => fetch(url + '/api/' + path, {
    method: 'POST', headers: { ...headers, ...overrides }, body: JSON.stringify(data)
  })
  for (const overrides of [
    { Origin: 'http://example.local' }, { 'X-Spy-Key': 'incorrect' },
    { 'Content-Type': 'text/plain' }, { 'Sec-Fetch-Site': 'cross-site' }
  ]) assert.equal((await post('devices', {}, overrides)).status, 403)
  await new Promise((resolve, reject) => {
    const request = httpRequest(url, { headers: { Host: 'example.local' } }, response => {
      response.resume()
      assert.equal(response.statusCode, 403)
      resolve()
    })
    request.on('error', reject)
    request.end()
  })
  assert.equal(calls.length, 0)
  const pair = await (await post('connect', pairing)).json()
  assert.deepEqual(pair.status, status)
  assert.ok(!JSON.stringify(pair).includes(pairing.token))
  assert.deepEqual(await (await post('phone', { id: pair.id, request: { op: 'status' } })).json(), status)
  assert.equal((await post('disconnect', { id: pair.id })).status, 200)
  assert.equal((await post('phone', { id: pair.id, request: { op: 'status' } })).status, 400)
})
