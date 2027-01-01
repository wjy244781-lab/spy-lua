import { mkdirSync, lstatSync, readdirSync, readFileSync, realpathSync, writeFileSync } from 'node:fs'
import { dirname, join, resolve } from 'node:path'
import { fileURLToPath } from 'node:url'
import { validateAppConfig, validateCode, validateName } from '../studio/public/rules.js'
import { normalizeProject } from '../studio/public/workspace.js'

const repo = resolve(dirname(fileURLToPath(import.meta.url)), '..')
const utf8 = new TextDecoder('utf-8', { fatal: true })
const KiB = 1024

function input(path, limit) {
  const stat = lstatSync(path)
  if (!stat.isFile() || !stat.size || stat.size > limit) {
    throw new Error('文件为空、超过限制或不是常规文件 ' + path)
  }
  return readFileSync(path)
}

function folder(path) {
  const stat = lstatSync(path, { throwIfNoEntry: false })
  if (!stat) return []
  if (!stat.isDirectory()) throw new Error('仅支持普通目录 ' + path)
  return readdirSync(path).sort()
}

function readConfig(project) {
  const config = JSON.parse(utf8.decode(input(join(project, 'app.json'), 16 * KiB)))
  return validateAppConfig(config)
}

function readStudio(path) {
  if (!path.endsWith('.spy.json')) throw new Error('请选择 .spy.json 项目或含 app.json 的目录')
  const bundle = JSON.parse(utf8.decode(input(path, 34 * 1024 * KiB)))
  if (bundle?.format !== 'spy/1') throw new Error('请使用 Spy Studio 导出的项目')
  return bundle
}

export function projectFiles(project) {
  const files = new Map()
  const seen = new Set()
  let total = 0
  function include(path, data) {
    const normalized = path.normalize('NFC').toLowerCase()
    if (seen.has(normalized)) throw new Error('文件名重复 ' + path)
    seen.add(normalized)
    total += Buffer.byteLength(data)
    if (total > 32 * 1024 * KiB) throw new Error('项目总量超过 32 MiB')
    files.set(path, data)
  }
  function script(name, code) {
    validateName(name)
    if (!code.trim() || !code.isWellFormed()) throw new Error('脚本为空或编码无效 ' + name)
    if (/^[#\x1b]/.test(code) || code.includes('\x1a')) throw new Error('需要纯 Lua 源码 ' + name)
    include('assets/project/scripts/' + name, validateCode(code))
  }
  function image(name, data, launcher = false) {
    validateName(name, '.png')
    if (data.length < 45 || data.length > 2 * 1024 * KiB ||
        data.subarray(0, 16).toString('hex') !== '89504e470d0a1a0a0000000d49484452') {
      throw new Error('需要不超过 2 MiB 的 PNG 文件 ' + name)
    }
    const width = data.readUInt32BE(16), height = data.readUInt32BE(20)
    if (!width || !height || width > 8192 || height > 8192 || width * height > 4000000 ||
        (launcher && width !== height)) throw new Error('图片尺寸无效 ' + name)
    include(launcher ? 'res/drawable/ic_spy.png' : 'assets/project/templates/' + name, data)
  }

  function studioEntry(bundle) {
    const { code, images } = normalizeProject(bundle)
    script('main.lua', code)
    for (const item of images) image(item.name, Buffer.from(item.data, 'base64'))
  }

  let config
  let privacy = ''
  if (lstatSync(project).isFile()) {
    // Single-file exports are self-contained, even when opened from a shared downloads folder.
    const bundle = readStudio(project)
    if (!bundle.app) throw new Error('缺少应用配置，请在 Studio 导出独立应用或使用 app.json 目录模式')
    config = validateAppConfig(bundle.app)
    studioEntry(bundle)
  } else {
    const names = folder(project)
    config = readConfig(project)
    if (names.includes('main.lua') === names.includes('main.spy.json')) {
      throw new Error('项目目录必须且只能有一个 main.lua 或 main.spy.json 入口')
    }
    if (names.includes('main.lua')) script('main.lua', utf8.decode(input(join(project, 'main.lua'), 256 * KiB)))
    else studioEntry(readStudio(join(project, 'main.spy.json')))
    const modules = folder(join(project, 'modules'))
    const templates = folder(join(project, 'templates'))
    if (modules.length > 100 || templates.length > 100) throw new Error('模块和模板目录各支持最多 100 个文件')
    for (const name of modules) {
      script(name, utf8.decode(input(join(project, 'modules', name), 256 * KiB)))
    }
    for (const name of templates) image(name, input(join(project, 'templates', name), 2 * 1024 * KiB))
    if (names.includes('icon.png')) image('icon.png', input(join(project, 'icon.png'), 2 * 1024 * KiB), true)
    if (names.includes('privacy.txt')) privacy = utf8.decode(input(join(project, 'privacy.txt'), 64 * KiB)).trim()
  }

  const runtime = join(repo, 'app', 'src', 'main', 'assets')
  for (const name of ['runtime.lua', 'NOTICE.txt']) include('assets/' + name, readFileSync(join(runtime, name)))
  include('assets/privacy.txt', [
    config.name + ' · 个人数据与权限',
    privacy || config.description,
    '脚本由你手动运行，或按已保存的定时任务执行。授权无障碍服务后，脚本可以读取页面控件、截图识别、输入文本和操作手机。可以在系统设置中撤销授权。',
    config.network
      ? '授权脚本站点后，脚本可以向该站点发送数据。可在工具页撤销联网授权。文字识别在设备上完成。Google ML Kit 可能通过 HTTPS 发送设备、应用、性能等信息，用于诊断和使用情况统计。该 SDK 的通信独立于脚本站点授权。'
      : '本安装包已移除互联网访问权限。',
    '蓝牙、位置、手电筒和运行通知按需申请相应系统权限。脚本可在授权范围内使用设备及文件。工作区文件、参数预设、数据库和执行记录保存在本机。',
    '在工具页管理文件、数据库、预设和权限，或在系统设置清除应用数据。共享目录中的文件需要单独清理。'
  ].join('\n\n'))
  include('assets/project/description.txt', config.description)
  include('res/values/identity.xml', [
    '<resources>',
    '  <string name="app_name">' + config.name + '</string>',
    '  <string name="service_name">' + config.name + ' · 自动化</string>',
    '  <string name="service_description">运行此应用的脚本时可读取页面控件、截图识别、模拟点击和滑动、输入文字。可随时关闭服务。</string>',
    '</resources>'
  ].join('\n'))
  include('AndroidManifest.xml', [
    '<manifest xmlns:android="http://schemas.android.com/apk/res/android" xmlns:tools="http://schemas.android.com/tools">',
    config.network ? '' : '  <uses-permission android:name="android.permission.INTERNET" tools:node="remove" />',
    '</manifest>'
  ].join('\n'))
  include('config.json', JSON.stringify(config))
  return { config, files }
}

function stage(project, key) {
  if (!/^[0-9a-f]{32}$/.test(key)) throw new Error('项目快照标识无效')
  const { config, files } = projectFiles(project)
  const parent = join(repo, 'build', 'packaging')
  mkdirSync(parent, { recursive: true })
  if (realpathSync(parent) !== parent) throw new Error('打包目录不能使用目录链接')
  const root = join(parent, key)
  mkdirSync(root)
  for (const [path, data] of files) {
    const output = join(root, path)
    mkdirSync(dirname(output), { recursive: true })
    writeFileSync(output, data, { flag: 'wx' })
  }
  console.log(config.applicationId)
}

if (process.argv[1] && realpathSync(process.argv[1]) === fileURLToPath(import.meta.url)) {
  try {
    stage(resolve(process.argv[2]), process.argv[3])
  } catch (error) {
    console.error(error.message)
    process.exitCode = 1
  }
}
