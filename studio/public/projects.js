import { $, ask, bind, button, el, guard, log, modal, showError, toast } from './ui.js'
import { availableName, normalizeProject, openWorkspace } from './workspace.js'
import { catalog, examples, matchTemplate } from './catalog.js'
import { validateAppConfig, validateImage } from './rules.js'

function download(name, value, type) {
  const link = el('a')
  link.href = URL.createObjectURL(new Blob([value], { type }))
  link.download = name
  link.click()
  setTimeout(() => URL.revokeObjectURL(link.href), 10_000)
}

function withSuffix(name, suffix) {
  return name.endsWith(suffix) ? name : name + suffix
}

export async function initProjects({ editor, preview, update }) {
  const db = await openWorkspace()
  let project = null, files = [], dirty = false, timer, writing = Promise.resolve()
  const snapshot = () => {
    if (!project) throw new Error('请先新建脚本')
    return { ...project, code: $('code').value }
  }

  function changed() {
    dirty = true
    $('saved').textContent = '编辑中'
    clearTimeout(timer)
    timer = setTimeout(() => save().catch(showError), 480)
  }

  async function save(changes = {}) {
    clearTimeout(timer)
    const current = project
    const task = writing.then(async () => {
      if (!current || current !== project) return
      if (!dirty && !Object.keys(changes).length) return
      $('saved').textContent = '保存中'
      const saved = await db.save({ ...snapshot(), ...changes })
      if (project !== current) return
      Object.assign(current, saved)
      dirty = $('code').value !== saved.code
      $('saved').textContent = dirty ? '编辑中' : '本地已保存'
    })
    writing = task.catch(() => { $('saved').textContent = dirty ? '未保存' : '本地已保存' })
    return task
  }

  function requireSwitchable() {
    if (preview.isRecording()) throw new Error('请先结束或放弃手势录制')
  }

  async function refresh() {
    files = await db.list()
    $('filename').textContent = project?.name || '未打开脚本'
    $('filename').title = project?.name || ''
    document.title = project ? project.name + ' · Spy Studio' : 'Spy Studio'
    $('files').replaceChildren(...files.map(file => {
      const item = button('', () => open(file.id), 'file')
      item.append(el('span', file.name))
      item.title = file.name
      item.setAttribute('aria-current', String(file.id === project?.id))
      return item
    }))
    $('images').replaceChildren(...(project?.images || []).map(({ name, data }) => {
      const row = el('div', '', 'template')
      const thumb = el('img')
      thumb.alt = ''
      thumb.src = 'data:image/png;base64,' + data
      const add = button('', () => editor.insert(matchTemplate(name)))
      add.append(thumb, el('span', name))
      add.title = '插入找图代码 · ' + name
      const remove = button('×', () => ask('删除模板', `从本地项目移除 ${name}？手机上的文件将保留。`, '删除', async () => {
        await save({ images: project.images.filter(template => template.name !== name) })
        await refresh()
      }, undefined, true), 'icon')
      remove.title = '移除模板'
      row.append(add, remove)
      return row
    }))
    if (!project?.images.length) $('images').append(el('p', '导入 PNG 或在预览区框图', 'hint'))
    $('more').disabled = $('addImage').disabled = !project
    update()
  }

  async function open(id) {
    requireSwitchable()
    if (id && project?.id === id) return
    await save()
    const next = id ? await db.get(id) : null
    if (dirty) throw new Error('内容已更改，请稍后重新打开')
    project = next
    editor.load(project?.code)
    $('saved').textContent = project ? '本地已保存' : ''
    if (project) localStorage.setItem('last', project.id)
    await refresh()
  }

  async function add(input, unique = true) {
    requireSwitchable()
    await save()
    const data = normalizeProject(input)
    if (unique) data.name = availableName(data.name, files)
    const created = await db.save(data)
    await open(created.id)
  }

  function crop(data, filename = 'target.png', insert = true) {
    if (!project) throw new Error('请先新建脚本')
    validateImage(data)
    ask('添加模板图', '模板保存在当前项目。运行找图脚本前，请先将项目存到手机。', '添加', async text => {
      const name = withSuffix(text, '.png')
      await save({ images: [...project.images, { name, data }] })
      await refresh()
      if (insert) {
        $('dialog').close()
        editor.insert(matchTemplate(name))
      }
    }, availableName(filename, project.images))
  }

  function newProject(copy = false) {
    const data = copy ? snapshot() : { name: 'script.lua', code: '', images: [] }
    ask(copy ? '另存为副本' : '新建脚本', '输入 Lua 文件名，保存在当前浏览器。', '创建',
      name => add({ ...data, name: withSuffix(name, '.lua') }, false), availableName(data.name, files))
  }

  bind('create', () => newProject())
  bind('standalone', () => {
    const current = snapshot()
    if (!current.code.trim()) throw new Error('请先编写主脚本')
    const app = current.app || {}
    function field(title, value, max, placeholder = '') {
      const label = el('label', title)
      const input = el('input')
      input.value = value
      input.maxLength = max
      input.placeholder = placeholder
      label.append(input)
      return { label, input }
    }
    const name = field('应用名称', app.name ?? current.name.slice(0, -4), 40)
    const id = field('Android 包名', app.applicationId ?? '', 120, 'com.example.timer')
    const version = field('版本名称', app.versionName ?? '1.0.0', 48)
    const number = field('版本号', app.versionCode ?? 1, 10)
    number.input.type = 'number'
    number.input.min = '1'
    const row = el('div', '', 'package-row')
    row.append(version.label, number.label)
    const summary = field('首页说明', app.description ?? '', 600, '说明脚本会执行的操作和所需权限')
    const network = el('input')
    network.type = 'checkbox'
    network.checked = app.network ?? false
    const permission = el('label', '启用网络请求，访问站点前需在手机授权', 'package-network')
    permission.prepend(network)
    const close = button('关闭', () => $('dialog').close())
    const submit = button('保存并导出', async () => {
      const config = validateAppConfig({
        applicationId: id.input.value.trim(), name: name.input.value.trim(),
        versionName: version.input.value.trim(), versionCode: number.input.valueAsNumber,
        description: summary.input.value, network: network.checked
      })
      submit.disabled = true
      try {
        const data = JSON.stringify({ format: 'spy/1', ...normalizeProject(current), app: config })
        await save({ app: config })
        if (!submit.isConnected || !$('dialog').open) return
        const filename = config.applicationId + '.spy.json'
        download(filename, data, 'application/json')
        const command = '.\\tools\\package.ps1 -Project .\\' + filename
        modal('构建独立 APK', [
          el('p', '将 ' + filename + ' 放入 Spy Lua 源码根目录，在该目录用 PowerShell 执行'),
          el('pre', command, 'package-build'),
          el('p', '预览 APK 保存在 dist\\standalone。发布构建可追加 -Release。')
        ], [close, button('复制命令', async () => {
          await navigator.clipboard.writeText(command)
          toast('已复制命令')
        }, 'primary')])
      } finally { submit.disabled = false }
    }, 'primary')
    const details = el('p', current.name + ' · ' + current.images.length + ' 张模板。额外 Lua 模块需放入目录项目的 modules 文件夹。')
    modal('导出独立应用项目', [details, name.label, id.label, row, summary.label, permission],
      [close, submit], { focus: id.input })
  })
  bind('duplicate', () => newProject(true))
  bind('import', () => $('fileInput').click())
  bind('addImage', () => $('pngInput').click())
  $('fileInput').onchange = guard(async event => {
    const file = event.target.files[0]
    event.target.value = ''
    if (!file) return
    const bundle = file.name.endsWith('.spy.json')
    if (file.size > (bundle ? 35_000_000 : 262_144)) throw new Error('文件过大，单个脚本需在 256 KiB 内')
    const text = new TextDecoder('utf-8', { fatal: true }).decode(await file.arrayBuffer())
    if (!bundle) return add({ name: file.name, code: text })
    let data
    try { data = JSON.parse(text) } catch { throw new Error('项目文件无法解析') }
    if (data?.format !== 'spy/1') throw new Error('不支持此项目格式')
    await add(data)
  })
  $('pngInput').onchange = guard(async event => {
    const file = event.target.files[0]
    event.target.value = ''
    if (!file) return
    if (file.size > 1_500_000) throw new Error('模板文件不能超过 1.5 MB')
    const data = await new Promise((resolve, reject) => {
      const reader = new FileReader()
      reader.onload = () => resolve(reader.result.split(',')[1])
      reader.onerror = () => reject(reader.error)
      reader.readAsDataURL(file)
    })
    validateImage(data)
    const image = await createImageBitmap(file)
    image.close()
    crop(data, file.name, false)
  })

  $('menu').addEventListener('beforetoggle', event => {
    if (event.newState === 'open') {
      const box = $('more').getBoundingClientRect()
      $('menu').style.top = (box.bottom + 5) + 'px'
      $('menu').style.right = (innerWidth - box.right) + 'px'
    }
  })
  $('menu').onclick = () => $('menu').hidePopover()
  bind('rename', () => ask('重命名', '仅修改本地脚本的文件名。', '确定', async name => {
    await save({ name: withSuffix(name, '.lua') })
    await refresh()
  }, project.name))
  bind('export', () => download(project.name, $('code').value, 'text/plain;charset=utf-8'))
  bind('exportProject', () => download(project.name.slice(0, -4) + '.spy.json',
    JSON.stringify({ format: 'spy/1', ...normalizeProject(snapshot()) }), 'application/json'))
  bind('remove', () => ask('删除脚本', `永久删除本地的 ${project.name} 和关联模板？此操作无法撤销。`, '删除', async () => {
    requireSwitchable()
    await save()
    await db.save(project, true)
    await open(files.find(file => file.id !== project.id)?.id)
  }, undefined, true))

  for (const example of examples) {
    $('examples').append(button(example.title, () => add(example), 'example'))
  }
  function tab(api) {
    $('workspace').hidden = api
    $('reference').hidden = !api
    $('workspaceTab').setAttribute('aria-pressed', String(!api))
    $('apiTab').setAttribute('aria-pressed', String(api))
    if (api) $('query').focus()
  }
  bind('workspaceTab', () => tab(false))
  bind('apiTab', () => tab(true))
  const groups = { '': '所有函数', base: '基础自动化', bluetooth: '蓝牙与串口', wifi: 'Wi-Fi',
    file: '文件与归档', device: '设备与传感器', system: '系统工具', app: '应用管理',
    clipboard: '剪贴板', json: 'JSON 数据', clock: '日期与时间', widget: '控件组合查询',
    http: '网络请求', db: '数据库', vision: '屏幕与图色', dialog: '对话框和参数' }
  const groupOf = item => {
    if (item.name.includes('.')) return item.name.split('.')[0]
    if (item.name === 'showConfig') return 'dialog'
    if (/Color|Pixel|Image|Screen|Ocr|Glyph|^ocr|^imageStats/.test(item.name)) return 'vision'
    return 'base'
  }
  for (const [key, title] of Object.entries(groups)) {
    const count = catalog.filter(item => !key || groupOf(item) === key).length
    $('apiGroup').add(new Option(title + ' · ' + count, key))
  }
  function search() {
    const query = $('query').value.trim().toLowerCase()
    const group = $('apiGroup').value
    const matches = catalog.filter(item => (!group || groupOf(item) === group) &&
      (item.name + item.description + groups[groupOf(item)]).toLowerCase().includes(query))
    $('functions').replaceChildren(...matches.map(item => {
      const node = button('', () => editor.insert(item.sample), 'function')
      node.title = item.sample
      node.append(el('b', item.name), el('small', item.description))
      return node
    }))
    if (!matches.length) $('functions').append(el('p', '没有匹配的函数', 'hint'))
  }
  $('query').oninput = search
  $('apiGroup').onchange = () => { $('query').value = ''; search() }
  search()
  files = await db.list()
  await open(files.find(file => file.id === localStorage.getItem('last'))?.id || files[0]?.id)
  log('工作区就绪。请连接设备，或从左侧选取示例。')
  return { save, changed, snapshot, crop, add, dirty: () => dirty, hasProject: () => !!project }
}
