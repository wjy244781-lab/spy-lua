import test from 'node:test'
import assert from 'node:assert/strict'
import { catalog, examples } from '../public/catalog.js'
import { tokens } from '../public/editor.js'

test('Every extended Lua operation has a unique, callable, highlighted completion', () => {
  const names = new Set()
  for (const op of catalog.filter(item => item.name.includes('.'))) {
    assert.match(op.name, /^[a-z]+\.[a-z][A-Za-z0-9]*$/)
    assert(!names.has(op.name))
    names.add(op.name)
    assert(op.sample.startsWith(op.name + '(') && op.sample.endsWith(')'))
    assert.deepEqual(Array.from(tokens(op.sample))[0], [0, op.name.length, 'native'])
  }
  for (const name of ['bluetooth.bleScan','bluetooth.serialOpen','wifi.add','file.screenshot','file.list',
    'device.storage','system.permissions','clipboard.read','clock.format','json.decode','app.list',
    'http.request','http.get','http.post','http.download','http.encode','db.query','db.transaction']) {
    assert(names.has(name), name)
  }
})

test('Workspace examples have unique file names and Lua newline escapes', () => {
  assert.equal(new Set(examples.map(item => item.name)).size, examples.length)
  assert(examples.some(item => item.code.includes('wifi.status()')))
  assert(examples.some(item => item.code.includes('json.encode(entry) .. "\\n"')))
})
