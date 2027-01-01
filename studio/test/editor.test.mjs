import { test } from 'node:test'
import assert from 'node:assert/strict'
import { validateName, validateCode, validateImage, validatePhoneRequest } from '../public/rules.js'
import { availableName, normalizeProject } from '../public/workspace.js'
import { luaString, matchTemplate, examples, catalog } from '../public/catalog.js'
import { tokens } from '../public/editor.js'
import { gesture, locate } from '../public/preview.js'

test('File names and UTF-8 limits', () => {
  for (const name of ['x\\outside.lua', 'foo/bar.lua', 'x.LUA', 'CON.lua', '../a.lua', '.lua', 'x'.repeat(77) + '.lua', 'a\nb.lua']) {
    assert.throws(() => validateName(name))
  }
  assert.equal(validateName('你好-脚本.lua'), '你好-脚本.lua')
  assert.equal(validateCode('X'.repeat(262144)).length, 262144)
  assert.throws(() => validateCode('测'.repeat(87382)))
  assert.throws(() => validateImage('iVBORw0KGgo' + 'A'.repeat(2_000_000)))
  const header = Buffer.from('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII=', 'base64')
  header.writeUInt32BE(2001, 16)
  header.writeUInt32BE(2000, 20)
  assert.throws(() => validateImage(header.toString('base64')), /400 万像素/)
  assert.deepEqual(validatePhoneRequest({ op: 'screen', lossless: true }), { op: 'screen', lossless: true })
})

test('Normalize import without trusting foreign project metadata or duplicate templates', () => {
  const data = 'iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+X2ZkAAAAASUVORK5CYII='
  const images = [{ name: 'a.png', data }]
  assert.deepEqual(normalizeProject({ id: 'foreign', name: 'a.lua', code: 'a\r\nb', images }), { name: 'a.lua', code: 'a\nb', images })
  assert.throws(() => normalizeProject({ name: 'a.lua', code: '', images: [...images, ...images] }))
  assert.equal(availableName('a.lua', [{ name: 'A.lua' }, { name: 'a-2.lua' }]), 'a-3.lua')
  for (const example of examples) assert.ok(normalizeProject(example).code)
  for (const { name, sample } of catalog) assert.ok(sample.startsWith(name + '('))
})

test('Lua tokenizer handles strings, comments and differing long bracket levels', () => {
  const source = 'local s = [==[if ]] tap]==]\n--[=[ log("a") ]=]\nlog("a\\"b", 0x123) -- end'
  assert.deepEqual(Array.from(tokens(source), ([a, b, style]) => [source.slice(a, b), style]), [
    ['local', 'keyword'], ['[==[if ]] tap]==]', 'string'], ['--[=[ log("a") ]=]', 'comment'],
    ['log', 'native'], ['"a\\"b"', 'string'], ['0x123', 'number'], ['-- end', 'comment']
  ])
})

test('Node text is quoted as one Lua string even for controls, quotes and backslashes', () => {
  assert.equal(luaString('确定"\n\\123'), '"确定\\"\\010\\\\123"')
  assert.match(matchTemplate('a.png'), /findImage\("a\.png", 0\.9\)/)
})

test('Gesture output and smallest matching accessibility node', () => {
  const point = { x: 32, y: 50 }
  assert.equal(gesture(point, point, 80, 1080), 'tap(32, 50)')
  assert.equal(gesture(point, point, 910, 1080), 'longPress(32, 50, 910)')
  assert.equal(gesture(point, { x: 60, y: 0 }, 256, 1080), 'swipe(32, 50, 60, 0, 256)')
  const parent = { left: 0, top: 0, right: 100, bottom: 400 }
  const child = { ...parent, top: 40, bottom: 60 }
  assert.deepEqual(locate([parent, child, { ...child, right: 32 }], point), [child, parent])
})
