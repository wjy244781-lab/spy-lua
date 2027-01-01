import { $, api, ask, bind, button, el, guard, log, modal, showError, toast } from './ui.js'
import { errorLine, initEditor } from './editor.js'
import { initPreview } from './preview.js'
import { initProjects } from './projects.js'
import { validateCode } from './rules.js'

let session = null, projects = null, pollTimer, busy = false, syncing = false
let notice = null
const stateNames = { idle: '空闲', running: '运行中', paused: '已暂停', stopping: '停止中' }
const editor = initEditor(() => projects?.changed(), update)
const preview = initPreview({
  phone, insert: editor.insert,
  crop: data => projects.crop(data),
  hasProject: () => projects?.hasProject()
})

function snapshot() {
  if (!projects?.hasProject()) return null
  const { id, name, code } = projects.snapshot()
  return { id, name, code }
}

function matches(doc, expected) {
  return !!doc && !!expected && doc.id === expected.id && doc.name === expected.name && doc.code === expected.code
}

function atBreak(status) {
  return status?.state === 'paused' && Number.isSafeInteger(status.breakLine) && status.breakLine > 0
}

function location(doc, jump = false) {
  const status = session?.status
  const marker = $('location')
  let item = matches(doc, notice) ? notice : null
  if (atBreak(status)) {
    const here = status.name === session.source?.name && matches(doc, session.source)
    const text = '暂停在第 ' + status.breakLine + ' 行'
    item = { kind: 'paused', line: here ? status.breakLine : 0,
      text: here ? text : status.name + ' · ' + text + '（请核对运行版本）' }
  }
  marker.hidden = !item
  $('editorTip').hidden = !!item
  marker.disabled = !item?.line
  marker.className = item?.kind || ''
  marker.textContent = item?.text || ''
  marker.title = item ? item.text + (item.line ? ' · 点击跳转' : '') : ''
  editor.locate(item?.line, item?.kind, jump)
}

function update() {
  const doc = snapshot()
  const hasFile = !!doc
  editor.identify(doc?.id || null)
  const { state, name, target, accessible } = session?.status || {}
  const canRun = hasFile && state === 'idle' && !busy
  const stopped = atBreak(session?.status)
  const count = editor.breaks().length
  $('syntax').disabled = !hasFile || !session || busy
  $('debug').disabled = !canRun || !count
  $('debug').title = count ? '检查语法并在手机上按断点运行' : '请先点击行号添加断点'
  $('step').disabled = busy || !stopped
  $('variables').hidden = !stopped || !session.status.variables
  $('toggleBreak').title = state && state !== 'idle' ? '修改断点在下次调试时生效' : '当前行添加或移除断点 (F9)'
  location(doc)
  $('pair').querySelector('span').textContent = session?.label || '连接设备'
  $('pairDot').classList.toggle('on', !!session)
  $('execution').textContent = stopped ? '断点 · ' + session.status.breakLine : session ? stateNames[state] || '未知' : '未连接'
  $('execution').classList.toggle('on', state === 'running')
  $('execution').classList.toggle('paused', stopped)
  $('activeName').textContent = session && state !== 'idle' ? name : ''
  $('stop').disabled = !['running', 'paused'].includes(state)
  $('run').disabled = !canRun
  $('runSelection').disabled = !canRun || !editor.selected().trim()
  $('pause').disabled = busy || !['running', 'paused'].includes(state)
  $('pause').querySelector('span').textContent = state === 'paused' ? '继续' : '暂停'
  $('pauseIcon').setAttribute('href', state === 'paused' ? '#i-play' : '#i-pause')
  $('push').disabled = !session || !hasFile || syncing
  $('pull').disabled = !session || !projects || syncing
  $('target').textContent = session ? (accessible ? '目标 · ' + (target || '未限定') : '请在手机上启用无障碍服务') : ''
}

bind('variables', () => {
  const status = session?.status
  if (!atBreak(status) || !status.variables) return
  modal('局部变量与调用栈 · 第 ' + status.breakLine + ' 行',
    [el('pre', status.variables, 'variables')], [button('关闭', () => $('dialog').close())])
})

async function phone(request, current = session) {
  if (!current || current !== session) throw new Error('请先连接设备')
  const result = await api('phone', { id: current.id, request })
  if (current !== session) throw new Error('设备连接已变更')
  return result
}

function reportProblem(source, problem, offset = 0) {
  const origin = errorLine(problem, source.name)
  // Lua may identify EOF as the first line past the end of an incomplete script.
  const line = origin ? Math.min(origin + offset, source.code.split('\n').length) : 0
  const text = (line ? '第 ' + line + ' 行 · ' : '') + problem.split('\n')[0]
  notice = { ...source, kind: 'problem', line, text }
  if (!line) return
  const token = Symbol()
  notice.token = token
  $('logs').lastElementChild?.append(button('定位第 ' + line + ' 行', () => {
    if (notice?.token !== token || !matches(snapshot(), notice)) return toast('请核对脚本版本，当前内容与报错位置可能不同')
    location(snapshot(), true)
  }, 'jump-error'))
}

function applyStatus(next) {
  const prev = session.status?.logs || []
  const logs = next.logs || []
  let overlap = Math.min(prev.length, logs.length)
  while (overlap && !prev.slice(-overlap).every((line, i) => line === logs[i])) overlap--
  for (const line of logs.slice(overlap)) {
    log(line, /失败|异常|错误|error/i.test(line) ? 'error' : 'phone')
    if (session.source && next.name === session.source.name && /错误 · /.test(line)) {
      reportProblem(session.source, line, session.source.offset)
    }
  }
  if (next.state === 'idle') session.source = null
  const freshBreak = atBreak(next) && next.breakSequence !== session.status?.breakSequence
  session.status = next
  update()
  if (freshBreak) location(snapshot(), true)
}

async function poll(current) {
  if (!current || current !== session) return
  const ticket = ++current.sequence
  try {
    const result = await phone({ op: 'status' }, current)
    if (ticket !== current.sequence) return
    current.failures = 0
    applyStatus(result)
  } catch (error) {
    if (current !== session || ticket !== current.sequence) return
    if (++current.failures >= 3) {
      showError(error)
      disconnect()
      return
    }
  }
  if (current === session && ticket === current.sequence) {
    clearTimeout(pollTimer)
    pollTimer = setTimeout(() => poll(current), document.hidden ? 5000 : 900)
  }
}

function disconnect() {
  const previous = session
  if (!previous) return
  session = null
  clearTimeout(pollTimer)
  preview.connect(false)
  update()
  void api('disconnect', { id: previous.id }, true).catch(() => {})
  log('设备已断开。手机上已启动的脚本将继续执行。')
}

async function pair() {
  if (session) {
    const current = session
    const details = el('p', `${current.label}\n${current.serial}\n断开只会关闭调试连接，已启动的脚本将继续运行。`)
    const close = button('断开连接', () => {
      if (session === current) disconnect()
      $('dialog').close()
    }, 'outlined danger')
    modal('设备信息', [details], [button('取消', () => $('dialog').close()), close])
    return
  }

  const devices = el('select')
  devices.setAttribute('aria-label', '设备')
  const code = el('input')
  code.type = 'password'
  code.autocomplete = 'off'
  code.inputMode = 'numeric'
  code.maxLength = 8
  code.placeholder = '手机显示的 8 位数字'
  code.setAttribute('aria-label', '配对码')
  const row = el('div', '', 'row')
  let list = []
  async function scan() {
    $('error').textContent = ''
    devices.replaceChildren(new Option('正在搜索设备…', ''))
    refresh.disabled = connect.disabled = true
    try {
      const result = await api('devices')
      list = result.devices
      devices.replaceChildren()
      for (const item of list) {
        const state = { unauthorized: '请在手机上授权', offline: '离线' }[item.state] || item.state
        const option = new Option(`${item.label} · ${item.serial}${item.state === 'device' ? '' : ' · ' + state}`, item.serial)
        option.disabled = item.state !== 'device'
        devices.add(option)
      }
      if (!devices.length) devices.add(new Option('未发现设备，请检查 USB 调试', ''))
      connect.disabled = !list.some(d => d.state === 'device')
    } finally {
      refresh.disabled = false
    }
  }
  const refresh = button('刷新', scan, 'outlined')
  const connect = button('连接', async () => {
    const item = list.find(d => d.serial === devices.value && d.state === 'device')
    if (!item) throw new Error('请先选择在线设备')
    if (!/^\d{8}$/.test(code.value)) throw new Error('请输入 8 位数字配对码')
    connect.disabled = refresh.disabled = devices.disabled = true
    try {
      const result = await api('connect', { serial: item.serial, token: code.value })
      if (!$('dialog').open || !connect.isConnected) {
        await api('disconnect', { id: result.id })
        return
      }
      session = { ...item, id: result.id, failures: 0, sequence: 0 }
      $('dialog').close()
      log('已连接 ' + session.label)
      preview.connect(true)
      applyStatus(result.status)
      void poll(session)
    } finally {
      code.value = ''
      connect.disabled = refresh.disabled = devices.disabled = false
    }
  }, 'primary')
  row.append(devices, refresh)
  modal('连接 Android 设备', [
    el('p', '在手机上授权 USB 调试。打开 Spy Lua → 工具与设置 → 电脑配对，生成配对码。'),
    row, el('label', '配对码'), code,
    el('p', '配对后可读取手机脚本与日志、运行代码，并在你开启预览后读取画面。请仅在可信电脑上使用。', 'hint')
  ], [button('取消', () => $('dialog').close()), connect], { focus: code, enter: connect })
  await scan()
}

async function checkSyntax(doc, current) {
  const { problem } = await phone({ op: 'syntax', name: doc.name, code: doc.code }, current)
  if (typeof problem !== 'string') throw new Error('手机端未返回语法检查结果，请检查版本')
  if (problem) {
    log('语法错误 · ' + problem, 'error')
    reportProblem(doc, problem)
  } else {
    log(doc.name + ' 语法检查通过')
    notice = { ...doc, kind: 'ok', text: '语法通过', line: 0 }
  }
  update()
  if (!matches(snapshot(), doc)) throw new Error('代码或当前文件已更改，请重新检查')
  if (problem) location(doc, true)
  return !problem
}

function confirmDebug() {
  const current = session, doc = snapshot(), breaks = editor.breaks()
  if (!current || !doc || busy || !breaks.length) return
  const lines = breaks.join('、')
  ask('在手机上开始断点调试？',
    `将检查 ${doc.name} 的语法。通过后会在 ${current.label} 上实际执行代码。\n\n断点设在第 ${lines} 行。空行、注释和未进入的分支可能不会暂停。请先核对代码与目标页面。`,
    '确认运行', async () => {
      if (current !== session || !matches(snapshot(), doc) || editor.breaks().join('、') !== lines ||
          current.status.state !== 'idle' || busy) throw new Error('文件或运行状态已变化，请重新发起调试')
      $('dialog').close()
      await control('debug')
    })
}

async function control(op, selection = false) {
  const current = session
  if (!current || (busy && op !== 'stop')) return
  const launching = op === 'run' || op === 'debug'
  const doc = snapshot()
  if (op === 'step' && !atBreak(current.status)) return
  let request = { op }
  if (launching) {
    const source = validateCode(selection ? editor.selected() : doc.code)
    if (!source.trim()) throw new Error('请先输入或选中要执行的代码')
    request = { op, name: doc.name, code: source }
    if (op === 'debug') request.breaks = editor.breaks()
  }
  const offset = selection ? doc.code.slice(0, $('code').selectionStart).split('\n').length - 1 : 0
  busy = true
  if (launching || op === 'syntax') notice = null
  update()
  try {
    if (op === 'syntax') {
      await checkSyntax(doc, current)
      return
    }
    if (launching) {
      await projects.save()
      if (op === 'debug' && !(await checkSyntax(doc, current))) return
      if (!matches(snapshot(), doc) || current.status.state !== 'idle') throw new Error('文件或运行状态已变化，请重新运行')
      if (op === 'debug' && request.breaks.join() !== editor.breaks().join()) throw new Error('断点已更改，请重新确认')
      current.source = { ...doc, offset }
    }
    clearTimeout(pollTimer)
    current.sequence++
    await phone(request, current)
    if (launching) {
      notice = null
      log(`已提交 ${request.name}${selection ? '（选区）' : op === 'debug' ? '（断点调试）' : ''}`)
    }
  } finally {
    if (op !== 'syntax' && current === session) await poll(current)
    busy = false
    update()
  }
}

async function push() {
  const current = session
  await projects.save()
  const { name, code, images } = projects.snapshot()
  const remote = await phone({ op: 'list' }, current)
  const conflicts = [name, ...images.map(image => image.name)].filter(value => [...remote.names, ...remote.images].includes(value))
  const warning = conflicts.length ? '\n将覆盖手机上的同名文件：' + conflicts.join('、') : ''
  ask('存到手机', `把 ${name} 和 ${images.length} 张模板保存到 ${current.label}。此操作不会启动脚本。${warning}`, '保存', async () => {
    syncing = true
    update()
    try {
      for (const image of images) {
        await phone({ op: 'image', ...image }, current)
        log('已上传模板 ' + image.name)
      }
      await phone({ op: 'save', name, code }, current)
      log('已保存至手机 ' + name)
      toast('手机端已保存')
    } finally {
      syncing = false
      update()
    }
  })
}

async function pull() {
  const current = session
  const { names, images } = await phone({ op: 'list' }, current)
  if (!names.length) throw new Error('手机端还没有已保存的脚本')
  const list = el('select')
  list.setAttribute('aria-label', '手机脚本')
  for (const name of names) list.add(new Option(name, name))
  const read = button('导入本地', async () => {
    read.disabled = true
    try {
      const name = list.value
      const { code } = await phone({ op: 'read', name }, current)
      await projects.add({ name, code })
      if (read.isConnected) $('dialog').close()
      log('已读取 ' + name)
    } finally {
      read.disabled = false
    }
  }, 'primary')
  modal('从手机导入脚本', [
    el('p', '导入为独立的本地脚本，遇到重名时自动添加编号。'), list,
    el('p', '手机端模板独立保存，不随代码下载。现有模板：' + (images.join('、') || '无'), 'hint')
  ], [button('取消', () => $('dialog').close()), read])
}

bind('pair', pair)
bind('previewPair', () => session ? $('freeze').click() : pair())
bind('run', () => control('run'))
bind('runSelection', () => control('run', true))
bind('syntax', () => control('syntax'))
bind('debug', confirmDebug)
bind('step', () => control('step'))
bind('toggleBreak', () => editor.toggle())
bind('clearBreaks', () => editor.clearBreaks())
bind('location', () => location(snapshot(), true))
bind('pause', () => control(session.status.state === 'paused' ? 'resume' : 'pause'))
bind('stop', () => control('stop'))
bind('push', push)
bind('pull', pull)
bind('copyLog', async () => {
  await navigator.clipboard.writeText($('logs').innerText)
  toast('日志已复制')
})
bind('clearLog', () => $('logs').replaceChildren())
bind('help', () => modal('Spy Studio 使用指南', [
  el('p', '1. 用左侧工作区管理脚本，或切到函数库搜索示例。脚本保存在当前浏览器，请通过 ··· 菜单定期导出项目。'),
  el('p', '2. 配对手机后，「运行」仅执行当前代码。需要离线运行或使用新模板时，请先点「存到手机」。'),
  el('p', '3. 在目标页面点击「定格」。手势、取色、框图与控件检查会生成 Lua 代码。界面变化后重新定格。'),
  el('p', '4.「检查语法」只编译当前脚本。点击行号设置断点，选择「断点调试」并确认后会在手机运行。暂停时用「单步」执行至下一可执行行，或用「继续」运行至下个断点。调试只追踪主脚本。编辑后的代码和断点下次运行时生效。'),
  el('p', 'F9　切换当前行断点\nF10　单步执行\n点击编辑器底栏的行号可回到断点或错误位置'),
  el('p', 'Ctrl + S　立即保存\nCtrl + 空格　补全函数\nCtrl + Enter　运行脚本\nCtrl + Shift + Enter　运行选区\nCtrl + .　停止运行\nShift + Tab　离开编辑器'),
  el('p', '截图与日志可能含隐私，请勿分享敏感内容。请在运行前检查导入脚本，不再使用时在手机上关闭调试。', 'hint')
], [button('知道了', () => $('dialog').close(), 'primary')]))

document.addEventListener('keydown', guard(async event => {
  if (event.isComposing) return
  if (event.key === '.' && (event.ctrlKey || event.metaKey)) {
    event.preventDefault()
    $('stop').click()
    return
  }
  if (!$('dialog').open && !event.altKey && !event.ctrlKey && !event.metaKey && ['F9', 'F10'].includes(event.key)) {
    event.preventDefault()
    if (!event.repeat) $(event.key === 'F9' ? 'toggleBreak' : 'step').click()
    return
  }
  if ($('dialog').open || !(event.ctrlKey || event.metaKey)) return
  if (event.key.toLowerCase() === 's') {
    event.preventDefault()
    await projects?.save()
    if (projects?.hasProject()) toast('已保存到浏览器')
  }
  if (event.key === 'Enter') {
    event.preventDefault()
    if (!event.repeat) $(event.shiftKey ? 'runSelection' : 'run').click()
  }
}))
window.addEventListener('beforeunload', event => {
  if (projects?.dirty() || preview.isRecording()) {
    event.preventDefault()
    event.returnValue = true
  }
})
window.addEventListener('pagehide', disconnect)
document.addEventListener('visibilitychange', () => {
  if (document.hidden && projects?.dirty()) void projects.save().catch(showError)
})

try {
  projects = await initProjects({ editor, preview, update })
  update()
} catch (error) {
  showError(error)
}
