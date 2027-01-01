import { $, bind, button, el, guard, showError, toast } from './ui.js'
import { luaString } from './catalog.js'

const hints = {
  gesture: '点击、长按或拖动画面生成手势代码，不会直接操作手机。',
  color: '使用无损定格帧。点击像素插入 compareColor 比色代码。',
  crop: '在定格画面上框选模板，保存 PNG 并插入找图代码。',
  nodes: '点击控件查看其属性，再选择要插入的定位方式。'
}
const clamp = (number, min, max) => Math.round(Math.max(min, Math.min(max, number)))

export function gesture(from, to, elapsed, width) {
  const ms = clamp(elapsed, 100, 10_000)
  if (Math.hypot(to.x - from.x, to.y - from.y) > Math.max(4, width * .009)) {
    return `swipe(${from.x}, ${from.y}, ${to.x}, ${to.y}, ${ms})`
  }
  return ms >= 500 ? `longPress(${from.x}, ${from.y}, ${ms})` : `tap(${from.x}, ${from.y})`
}

export function locate(nodes, { x, y }) {
  const area = item => (item.right - item.left) * (item.bottom - item.top)
  return nodes.filter(item => item.left <= x && item.top <= y && item.right > x && item.bottom > y)
    .sort((a, b) => area(a) - area(b))
}

export function initPreview({ phone, insert, crop, hasProject }) {
  const box = $('previewBox'), frame = $('frame'), canvas = $('screen'), overlay = $('overlay')
  const ctx = canvas.getContext('2d', { willReadFrequently: true })
  const draw = overlay.getContext('2d')
  const loupe = $('loupe')
  const zoom = loupe.getContext('2d')
  const buttons = Array.from($('modes').children)
  let connected = false, live = false, pending = false, lossless = false
  let pointer, timer, generation = 0, mode = 'gesture', nodes = [], record = null

  function resize() {
    if (frame.hidden) return
    const ratio = Math.min((box.clientWidth - 16) / canvas.width, (box.clientHeight - 18) / canvas.height)
    frame.style.width = (canvas.width * ratio) + 'px'
    frame.style.height = (canvas.height * ratio) + 'px'
  }
  new ResizeObserver(resize).observe(box)

  function controls() {
    $('loadFrame').hidden = connected
    $('loadFrame').disabled = !!record
    $('freeze').hidden = $('live').hidden = !connected
    $('freeze').disabled = !connected || pending
    $('live').disabled = !connected || (!live && pending)
    $('live').textContent = live ? '暂停预览' : '实时'
    $('live').setAttribute('aria-pressed', String(live))
    $('record').disabled = frame.hidden && !record
    $('record').textContent = record ? `结束并插入 · ${record.lines.length}` : '录制预览手势'
    $('cancelRecord').hidden = !record
    $('tip').textContent = record ? '仅记录预览区的手势和时间间隔，不会转发到手机。' : hints[mode]
    for (const node of buttons) {
      node.disabled = (!connected && (frame.hidden || node.dataset.mode === 'nodes')) || !!record || pending
      node.setAttribute('aria-pressed', String(mode === node.dataset.mode))
    }
    $('modeInfo').textContent = pending && !live ? '读取中…' : frame.hidden ? '未取帧' :
      !connected ? '本地 PNG' : lossless ? '无损定格' : live ? '实时 · 近似色' : '暂停 · 近似色'
  }

  function clearOverlay() {
    draw.clearRect(0, 0, overlay.width, overlay.height)
    draw.strokeStyle = '#43ffcc'
    draw.lineWidth = Math.max(2, canvas.width / frame.clientWidth * 1.6)
    draw.fillStyle = '#43ffcc30'
  }

  function modeChanged(name) {
    mode = name
    loupe.hidden = true
    $('node').hidden = true
    $('node').replaceChildren()
    nodes = []
    clearOverlay()
    controls()
  }

  function stopLive() {
    generation++
    pending = live = false
    clearTimeout(timer)
    controls()
  }

  function renderFrame(image, png) {
    if (canvas.width !== image.width || canvas.height !== image.height) {
      canvas.width = overlay.width = image.width
      canvas.height = overlay.height = image.height
    }
    lossless = png
    ctx.clearRect(0, 0, canvas.width, canvas.height)
    ctx.drawImage(image, 0, 0)
    $('resolution').textContent = `${canvas.width} × ${canvas.height}`
    frame.hidden = false
    $('empty').hidden = true
    resize()
    clearOverlay()
  }

  async function capture() {
    if (!connected || pending) return
    pending = true
    const ticket = ++generation
    controls()
    try {
      if (live && (document.hidden || pointer)) return
      const png = !live
      const { data } = await phone({ op: 'screen', lossless: png })
      if (ticket !== generation) return
      const image = new Image()
      image.src = (png ? 'data:image/png;base64,' : 'data:image/jpeg;base64,') + data
      await image.decode()
      if (ticket !== generation || pointer) return
      renderFrame(image, png)
      if (mode === 'nodes') {
        $('node').hidden = true
        nodes = []
        const result = await phone({ op: 'nodes' })
        if (ticket !== generation) return
        nodes = result.nodes
        if (!nodes.length) toast('当前页面未提供控件，请检查应用范围或改用框图')
        draw.strokeStyle = '#57e7c58c'
        draw.lineWidth = Math.max(1, canvas.width / frame.clientWidth)
        for (const item of nodes) {
          if (item.clickable || item.id || item.text || item.desc) {
            draw.strokeRect(item.left, item.top, item.right - item.left, item.bottom - item.top)
          }
        }
      }
    } catch (error) {
      if (ticket === generation) {
        live = false
        showError(error)
      }
    } finally {
      if (ticket === generation) {
        pending = false
        controls()
        if (live) timer = setTimeout(capture, 800)
      }
    }
  }

  function point(event) {
    const rect = canvas.getBoundingClientRect()
    const x = clamp((event.clientX - rect.left) * canvas.width / rect.width, 0, canvas.width - 1)
    const y = clamp((event.clientY - rect.top) * canvas.height / rect.height, 0, canvas.height - 1)
    const rgba = ctx.getImageData(x, y, 1, 1).data
    const color = Array.from(rgba.slice(0, 3), v => v.toString(16).padStart(2, '0')).join('').toUpperCase()
    $('point').textContent = `X ${x}   Y ${y}`
    $('color').textContent = '#' + color
    $('pixel').style.backgroundColor = '#' + color
    if (mode === 'crop' || mode === 'color') {
      loupe.hidden = false
      loupe.classList.toggle('opposite', x < canvas.width / 2)
      zoom.imageSmoothingEnabled = false
      zoom.clearRect(0, 0, 135, 135)
      zoom.drawImage(canvas, x - 7, y - 7, 15, 15, 0, 0, 135, 135)
      zoom.lineWidth = 2
      zoom.strokeStyle = '#000'
      zoom.strokeRect(61, 61, 13, 13)
      zoom.strokeStyle = '#fff'
      zoom.strokeRect(63, 63, 9, 9)
    }
    return { x, y, color }
  }

  function showNode(items, index = 0) {
    const node = $('node')
    node.hidden = false
    node.replaceChildren()
    clearOverlay()
    if (!items.length) {
      node.textContent = '这里没有可用控件，可切换到手势或框图。'
      return
    }
    const item = items[index]
    draw.strokeRect(item.left, item.top, item.right - item.left, item.bottom - item.top)
    draw.fillRect(item.left, item.top, item.right - item.left, item.bottom - item.top)
    node.append(el('div', `${item.className} · ${item.clickable ? '可点击' : '未标记为可点击'}`))
    if (items.length > 1) {
      node.append(button(`切换层级 ${index + 1}/${items.length}`, () => showNode(items, (index + 1) % items.length)))
    }
    for (const [label, key, name] of [['ID', 'id', 'Id'], ['文字', 'text', 'Text'], ['描述', 'desc', 'Desc']]) {
      if (!item[key]) continue
      const arg = luaString(item[key])
      node.append(el('div', `${label} · ${item[key]}`))
      node.append(button('点击', () => insert(`click${name}(${arg})\n`)),
        button('等待', () => insert(`wait${name}(${arg}, 5000)\n`)))
    }
    node.append(button('点击中心', () => insert(`tap(${Math.floor((item.left + item.right) / 2)}, ${Math.floor((item.top + item.bottom) / 2)})\n`)))
  }

  function finish() {
    if (!record) return
    if (record.lines.length) insert(record.lines.join('\n') + '\n')
    record = null
    controls()
  }

  canvas.onpointerdown = event => {
    if (event.button !== 0 || pointer || (pending && !live)) return
    canvas.setPointerCapture(event.pointerId)
    pointer = { ...point(event), id: event.pointerId, at: performance.now() }
    clearOverlay()
  }
  canvas.onpointermove = event => {
    const end = point(event)
    if (!pointer || pointer.id !== event.pointerId) return
    clearOverlay()
    if (mode === 'crop') {
      draw.strokeRect(pointer.x, pointer.y, end.x - pointer.x, end.y - pointer.y)
      draw.fillRect(pointer.x, pointer.y, end.x - pointer.x, end.y - pointer.y)
    } else if (mode === 'gesture') {
      draw.beginPath()
      draw.moveTo(pointer.x, pointer.y)
      draw.lineTo(end.x, end.y)
      draw.stroke()
    }
  }
  canvas.onpointerleave = () => { loupe.hidden = true }
  canvas.onpointercancel = () => { pointer = null; loupe.hidden = true; clearOverlay() }
  canvas.onpointerup = guard(event => {
    if (!pointer || pointer.id !== event.pointerId) return
    const from = pointer, end = point(event), now = performance.now()
    pointer = null
    if (mode === 'nodes') return showNode(locate(nodes, end))
    if (mode === 'gesture') {
      const code = gesture(from, end, now - from.at, canvas.width)
      if (!record) return insert(code + '\n')
      if (record.lines.length) record.lines.push(`sleep(${clamp(from.at - record.end, 0, 60_000)})`)
      record.lines.push(code)
      record.end = now
      controls()
      return
    }
    if (!lossless) throw new Error('请先点击「定格」获取无损截图')
    if (mode === 'color') return insert(`compareColor(${end.x}, ${end.y}, 0x${end.color}, 0.9)\n`)
    const target = el('canvas')
    target.width = Math.abs(from.x - end.x) + 1
    target.height = Math.abs(from.y - end.y) + 1
    if (target.width < 3 || target.height < 3) throw new Error('请拖动框选较大的模板区域')
    if (target.width * target.height > 4_000_000) throw new Error('模板超过 400 万像素，请缩小选区')
    const x = Math.min(from.x, end.x), y = Math.min(from.y, end.y)
    target.getContext('2d').drawImage(canvas, x, y, target.width, target.height, 0, 0, target.width, target.height)
    crop(target.toDataURL('image/png').split(',')[1])
  })

  bind('loadFrame', () => $('frameInput').click())
  $('frameInput').onchange = guard(async event => {
    const file = event.target.files[0]
    event.target.value = ''
    if (!file || connected) return
    if (file.size > 20_000_000 || file.size < 24) throw new Error('请选择 20 MB 以内的 PNG 截图')
    const bytes = new DataView(await file.slice(0, 24).arrayBuffer())
    if (bytes.getUint32(0) !== 0x89504e47 || bytes.getUint32(12) !== 0x49484452) {
      throw new Error('请选择 PNG 截图')
    }
    const width = bytes.getUint32(16), height = bytes.getUint32(20)
    if (!width || !height || width > 12000 || height > 12000 || width * height > 12_000_000) {
      throw new Error('截图尺寸无效或超过 1200 万像素')
    }
    const image = await createImageBitmap(file)
    try {
      if (connected) return
      modeChanged('gesture')
      renderFrame(image, true)
      controls()
    } finally {
      image.close()
    }
  })
  bind('live', () => {
    if (live) return stopLive()
    modeChanged('gesture')
    live = true
    return capture()
  })
  bind('freeze', () => { stopLive(); return capture() })
  bind('record', () => {
    if (record) return finish()
    if (!hasProject()) throw new Error('请先创建脚本')
    modeChanged('gesture')
    record = { lines: [], end: 0 }
    controls()
  })
  bind('cancelRecord', () => { record = null; controls() })
  for (const node of buttons) {
    node.onclick = () => {
      stopLive()
      modeChanged(node.dataset.mode)
      if (connected && (mode !== 'gesture' || frame.hidden)) void capture()
    }
  }

  controls()
  return {
    isRecording: () => !!record,
    connect(value) {
      connected = value
      stopLive()
      pointer = null
      modeChanged('gesture')
      $('empty').hidden = false
      frame.hidden = true
      ctx.clearRect(0, 0, canvas.width, canvas.height)
      $('resolution').textContent = ''
      $('point').textContent = 'X —   Y —'
      $('pixel').style.backgroundColor = ''
      $('color').textContent = '#——————'
      $('empty').querySelector('strong').textContent = value ? '已配对，预览已关闭' : '等待设备连接'
      $('empty').querySelector('p').innerText = value ? '请先打开目标页面，再开始预览' : '在手机「工具与设置」中开启电脑配对\n也可载入 PNG 截图离线编写脚本'
      $('previewPair').textContent = value ? '截取当前画面' : '配对设备'
      controls()
    }
  }
}
