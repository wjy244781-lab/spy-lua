import test from 'node:test'
import assert from 'node:assert/strict'
import { mkdirSync, mkdtempSync, rmSync, writeFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { dirname, join, resolve } from 'node:path'
import { projectFiles } from './package-project.mjs'

const app = { applicationId: 'dev.test.exported', name: '独立计时', versionCode: 2,
  versionName: '1.1', description: '倒计时', network: true }
const dot = 'iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII='
const bundle = { format: 'spy/1', app, name: '时钟.lua', code: 'log("开始")', images: [{ name: 'dot.png', data: dot }] }

function fixture(t) {
  const parent = resolve(tmpdir())
  const folder = mkdtempSync(join(parent, 'spy-package-'))
  t.after(() => {
    assert.equal(dirname(resolve(folder)), parent)
    rmSync(folder, { recursive: true })
  })
  return folder
}

test('Studio single-file package uses only its embedded config, source and templates', t => {
  const folder = fixture(t)
  const file = join(folder, '时钟.spy.json')
  writeFileSync(file, JSON.stringify(bundle))
  writeFileSync(join(folder, 'app.json'), 'invalid')
  writeFileSync(join(folder, 'privacy.txt'), 'unrelated')
  mkdirSync(join(folder, 'modules'))
  writeFileSync(join(folder, 'modules', 'other.lua'), 'unrelated')
  const { config, files } = projectFiles(file)
  assert.deepEqual(config, app)
  assert.equal(files.get('assets/project/scripts/main.lua'), bundle.code)
  assert.deepEqual(files.get('assets/project/templates/dot.png'), Buffer.from(dot, 'base64'))
  assert.equal(files.has('assets/project/scripts/other.lua'), false)
  assert.doesNotMatch(files.get('assets/privacy.txt'), /unrelated/)
  assert.doesNotMatch(files.get('AndroidManifest.xml'), /remove/)
})

test('Packaging rejects malformed exports, missing app fields, reserved identities and path traversal', t => {
  const file = join(fixture(t), 'Bad.spy.json')
  for (const changes of [{ format: 'spy/2' }, { app: undefined }, { code: ' ' },
    { app: { ...app, applicationId: 'dev.spy.lua.preview' } }, { app: { ...app, network: 'false' } },
    { images: [{ name: '../file.png', data: dot }] }]) {
    writeFileSync(file, JSON.stringify({ ...bundle, ...changes }))
    assert.throws(() => projectFiles(file))
  }
})

test('Directory mode packages modules, forbids shadowing and honors an offline manifest', t => {
  const folder = fixture(t)
  writeFileSync(join(folder, 'app.json'), JSON.stringify({ ...app, network: false }))
  writeFileSync(join(folder, 'main.spy.json'), JSON.stringify(bundle))
  mkdirSync(join(folder, 'modules'))
  writeFileSync(join(folder, 'modules', 'timer.lua'), 'return 3')
  const { files } = projectFiles(folder)
  assert.equal(files.get('assets/project/scripts/timer.lua'), 'return 3')
  assert.match(files.get('AndroidManifest.xml'), /android\.permission\.INTERNET" tools:node="remove"/)
  mkdirSync(join(folder, 'templates'))
  writeFileSync(join(folder, 'templates', 'DOT.png'), Buffer.from(dot, 'base64'))
  assert.throws(() => projectFiles(folder), /重复/)
  writeFileSync(join(folder, 'main.lua'), 'return')
  assert.throws(() => projectFiles(folder), /入口/)
})
