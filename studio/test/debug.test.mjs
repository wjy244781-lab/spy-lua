import { test } from 'node:test'
import assert from 'node:assert/strict'
import { errorLine, rebaseBreaks } from '../public/editor.js'
import { validatePhoneRequest as validate } from '../public/rules.js'

test('Debug transport keeps syntax checks separate, validates lines and strips extra fields', () => {
  const script = { name: '测试.lua', code: 'local x = 2\nlog(x)\nlog(x + 1)' }
  const input = { ...script, token: 'user', breaks: [3, 1], run: true }
  assert.deepEqual(validate({ op: 'syntax', ...input }), { op: 'syntax', ...script })
  assert.deepEqual(validate({ op: 'debug', ...input }), { op: 'debug', ...script, breaks: [1, 3] })
  assert.deepEqual(validate({ op: 'step', ...input }), { op: 'step' })
  assert.deepEqual(input.breaks, [3, 1])
  for (const breaks of [null, [], [0], [-1], [1.5], ['1'], [1, 1], [4], [Infinity], [true]]) {
    assert.throws(() => validate({ op: 'debug', ...script, breaks }))
  }
  const lines = Array.from({ length: 65 }, (_, i) => i + 1)
  const long = { op: 'debug', name: script.name, code: 'log(1)\n'.repeat(65) }
  assert.throws(() => validate({ ...long, breaks: lines }))
  assert.equal(validate({ ...long, breaks: lines.slice(0, 64) }).breaks.length, 64)
  assert.throws(() => validate({ op: 'debug', ...script, code: ' ', breaks: [1] }))
  assert.throws(() => validate({ op: 'syntax', ...script, name: '../bad.lua' }))
})

test('Syntax and runtime locations resolve only to the exact current source', () => {
  assert.equal(errorLine('测试.lua:2: unfinished string', '测试.lua'), 2)
  assert.equal(errorLine('[00:00:00] 错误 · a [1].lua:3: failed', 'a [1].lua'), 3)
  assert.equal(errorLine('script.lua:7: failed', 'ipt.lua'), 0)
  assert.equal(errorLine('invalid:10: code\nstack traceback:\n\tmain.lua:5: in main chunk', 'main.lua'), 5)
  assert.equal(errorLine('foo.lua:8: message\n\tmainXlua:3: run', 'main.lua'), 0)
  assert.equal(errorLine('[string "@main.lua"]:12: message', 'main.lua'), 12)
  assert.equal(errorLine('main.lua:0: unknown', 'main.lua'), 0)
})

test('Marks follow insertions, replacements and deletions without moving unrelated rows', () => {
  const source = 'a\nb\nc\nd'
  assert.deepEqual(rebaseBreaks(source, 'a\nx\nb\nc\nd', [1, 2, 4]), [1, 3, 5])
  assert.deepEqual(rebaseBreaks(source, 'b\nc\nd', [1, 2, 4]), [1, 3])
  assert.deepEqual(rebaseBreaks(source, 'a\nd', [1, 2, 3, 4]), [1, 2])
  assert.deepEqual(rebaseBreaks(source, 'a\nx\nd', [1, 2, 3, 4]), [1, 2, 3])
  assert.deepEqual(rebaseBreaks(source, 'a\nB\nc\nd', [2, 4]), [2, 4])
  assert.deepEqual(rebaseBreaks(source, 'a', [4]), [])
  assert.deepEqual(rebaseBreaks(source, source + '\n', [4]), [4])
})
