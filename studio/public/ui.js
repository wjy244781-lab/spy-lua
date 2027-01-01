export const $ = id => document.getElementById(id)
export function el(tag, value, className) {
  const node = document.createElement(tag)
  if (value != null) node.textContent = value
  if (className) node.className = className
  return node
}

let timer
export function toast(message) {
  $('toast').textContent = message
  $('toast').hidden = false
  clearTimeout(timer)
  timer = setTimeout(() => { $('toast').hidden = true }, 3300)
}

export function log(text, level = 'local') {
  const list = $('logs')
  const atEnd = list.scrollTop + list.clientHeight >= list.scrollHeight - 22
  const line = el('div', '', 'log-' + level)
  line.append(el('time', new Date().toLocaleTimeString('zh-CN', { hour12: false })), document.createTextNode(text))
  list.append(line)
  while (list.childElementCount > 400) list.firstChild.remove()
  if (atEnd) list.scrollTop = list.scrollHeight
}
export function showError(error) {
  const text = String(error?.message ?? error)
  if ($('dialog').open) $('error').textContent = text
  else toast(text)
  log(text, 'error')
}
export function guard(callback) {
  return (...args) => {
    try {
      Promise.resolve(callback(...args)).catch(showError)
    } catch (error) {
      showError(error)
    }
  }
}
export function bind(id, onClick) {
  $(id).onclick = guard(onClick)
}
export function button(label, onClick, className = '') {
  const item = el('button', label, className)
  item.onclick = guard(onClick)
  return item
}
export function modal(title, content, actions, { focus, enter } = {}) {
  const dialog = $('dialog')
  if (dialog.open) dialog.close()
  $('title').textContent = title
  $('content').replaceChildren(...content)
  $('actions').replaceChildren(...actions)
  $('error').textContent = ''
  $('close').onclick = () => dialog.close()
  dialog.onkeydown = event => {
    if (event.key === 'Enter' && event.target === focus && enter && !event.isComposing) {
      event.preventDefault()
      enter.click()
    }
  }
  dialog.showModal()
  if (focus) focus.focus()
}

export function ask(title, description, label, onConfirm, initial, dangerous = false) {
  const items = [el('p', description)]
  const input = el('input')
  if (initial !== undefined) {
    input.value = initial
    input.maxLength = 80
    input.setAttribute('aria-label', '文件名')
    items.push(input)
  }
  const submit = button(label, async () => {
    submit.disabled = true
    try {
      await onConfirm(input.value.trim())
      if (submit.isConnected) $('dialog').close()
    } finally {
      submit.disabled = false
    }
  }, dangerous ? 'outlined danger' : 'primary')
  const cancel = button('取消', () => $('dialog').close())
  modal(title, items, [cancel, submit], { focus: initial === undefined ? undefined : input, enter: submit })
  if (initial !== undefined) input.setSelectionRange(0, Math.max(0, initial.lastIndexOf('.')))
}

export async function api(path, data = {}, keepalive = false) {
  const key = document.querySelector('meta[name="spy-key"]').content
  const response = await fetch('/api/' + path, {
    method: 'POST', headers: { 'Content-Type': 'application/json', 'X-Spy-Key': key },
    body: JSON.stringify(data), keepalive, signal: AbortSignal.timeout(32_000)
  }).catch(() => { throw new Error('本地服务未响应，请检查 Spy Studio 服务') })
  const result = await response.json()
  if (!response.ok) throw new Error(result.error || '设备请求失败')
  return result
}
