import { catalog, nativeNames } from './catalog.js'
import { $, button, el, toast } from './ui.js'

const keywords = new Set('and break do else elseif end false for function goto if in local nil not or repeat return then true until while'.split(' '))

// The phone reports Lua source names in a traceback. Never navigate to a required
// module's line number in the current file, even if the two names share a suffix.
export function errorLine(message, filename) {
  if (!filename || typeof message !== 'string') return 0
  const escaped = filename.replace(/[.*+?^${}()|[\]\\]/g, '\\$&')
  const match = new RegExp('(?:^|\\n|错误 · )\\s*(?:@?' + escaped + '|\\[string "@?' + escaped + '"\\]):(\\d+):').exec(message)
  const line = Number(match?.[1])
  return Number.isSafeInteger(line) && line > 0 ? line : 0
}

// Changes from a textarea input are one contiguous range. Preserve marks on
// unchanged lines, and move the suffix by the number of inserted/deleted rows.
export function rebaseBreaks(previous, next, marks) {
  if (!marks.length || previous === next) return marks
  const before = previous.split('\n'), after = next.split('\n')
  if (before.length === after.length) return marks
  let start = 0, tail = 0
  const shared = Math.min(before.length, after.length)
  while (start < shared && before[start] === after[start]) start++
  while (tail < shared - start && before.at(-1 - tail) === after.at(-1 - tail)) tail++
  const delta = after.length - before.length
  return marks.flatMap(n => {
    if (n > before.length - tail) return [n + delta]
    return n <= after.length - tail ? [n] : []
  })
}

// Stop at the same delimiter level for Lua long comments and strings.
export function* tokens(source) {
  const pattern = /--|["']|\[(=*)\[|[a-zA-Z_][a-zA-Z_0-9]*(?:\.[a-zA-Z_][a-zA-Z_0-9]*)?|0[xX][\da-fA-F]+|\d+(?:\.\d+)?(?:[eE][-+]?\d+)?/g
  let match
  while ((match = pattern.exec(source))) {
    const token = match[0]
    const start = match.index
    let style
    if (token === '--' || token[0] === '[') {
      style = token === '--' ? 'comment' : 'string'
      const opening = token === '--' ? /^\[(=*)\[/.exec(source.slice(pattern.lastIndex)) : match
      if (opening) {
        const close = ']' + opening[1] + ']'
        const end = source.indexOf(close, pattern.lastIndex + (token === '--' ? opening[0].length : 0))
        pattern.lastIndex = end < 0 ? source.length : end + close.length
      } else {
        const end = source.indexOf('\n', pattern.lastIndex)
        pattern.lastIndex = end < 0 ? source.length : end
      }
    } else if (token === '"' || token === "'") {
      style = 'string'
      while (pattern.lastIndex < source.length && source[pattern.lastIndex] !== '\n') {
        const char = source[pattern.lastIndex++]
        if (char === '\\' && pattern.lastIndex < source.length) pattern.lastIndex++
        if (char === token) break
      }
    } else if (/\d/.test(token[0])) style = 'number'
    else if (keywords.has(token)) style = 'keyword'
    else if (nativeNames.has(token)) style = 'native'
    else if (source[pattern.lastIndex] === '(') style = 'call'
    if (style) yield [start, pattern.lastIndex, style]
  }
}

export function initEditor(onChange, onSelection) {
  const area = $('code'), paint = $('paint'), gutter = $('gutter'), menu = $('suggestions')
  let count = 0, line = 0, options = [], active = 0, prefix = ''
  let previous = '', documentId = null, marks = [], hint = null
  const dotLayer = $('gutterMarks'), focus = $('focusLine')
  const rowHeight = 25, inset = 15
  const lineTop = n => inset + (n - 1) * rowHeight
  const hide = () => { menu.hidden = true }
  const selected = () => area.value.slice(area.selectionStart, area.selectionEnd)
  const position = () => area.selectionDirection === 'backward' ? area.selectionStart : area.selectionEnd

  function drawMarks() {
    const dots = marks.map(n => {
      const dot = el('i', '', 'break-mark')
      dot.style.top = lineTop(n) + 'px'
      dot.dataset.line = n
      return dot
    })
    dotLayer.replaceChildren(...dots)
    $('breakCount').textContent = marks.length
    $('clearBreaks').disabled = !marks.length
    $('toggleBreak').disabled = area.disabled
    $('toggleBreak').setAttribute('aria-pressed', String(marks.includes(line)))
  }

  function identify(id) {
    if (documentId === id) return
    documentId = id
    marks = []
    try {
      const stored = id && JSON.parse(sessionStorage.getItem('spy-breaks-' + id))
      if (Array.isArray(stored)) {
        marks = [...new Set(stored.filter(n => Number.isInteger(n) && n > 0 && n <= count))]
          .sort((a, b) => a - b).slice(0, 64)
      }
    } catch { /* Session storage can be disabled. The current file remains debuggable. */ }
    drawMarks()
  }

  function setBreaks(next) {
    marks = next
    if (documentId) {
      try {
        const key = 'spy-breaks-' + documentId
        if (marks.length) sessionStorage.setItem(key, JSON.stringify(marks))
        else sessionStorage.removeItem(key)
      } catch { /* Browser storage may be full. Keep marks in memory. */ }
    }
    drawMarks()
  }

  function toggle(n = line) {
    if (area.disabled || n < 1 || n > count) return
    if (marks.includes(n)) setBreaks(marks.filter(item => item !== n))
    else if (marks.length >= 64) return toast('每个文件最多设置 64 个断点')
    else setBreaks([...marks, n].sort((a, b) => a - b))
    onSelection()
  }

  function locate(n, kind, jump = false) {
    if (!n || area.disabled || n < 1 || n > count) {
      hint = null
      focus.hidden = true
      return
    }
    const changed = hint?.n !== n || hint?.kind !== kind
    hint = { n, kind }
    focus.hidden = false
    focus.className = kind
    const top = lineTop(n)
    if (jump || (changed && (top < area.scrollTop || top + rowHeight > area.scrollTop + area.clientHeight))) {
      area.scrollTop = Math.max(0, top - area.clientHeight / 3)
      area.scrollLeft = 0
      hide()
    }
    if (jump) {
      const index = area.value.split('\n').slice(0, n - 1).join('\n').length + (n > 1 ? 1 : 0)
      area.focus({ preventScroll: true })
      area.setSelectionRange(index, index)
    }
    focus.style.top = (top - area.scrollTop) + 'px'
  }

  function scroll() {
    // Match the textarea's actual inner viewport, including non-overlay scrollbars.
    paint.style.width = area.clientWidth + 'px'
    paint.style.height = gutter.style.height = area.clientHeight + 'px'
    paint.scrollTop = gutter.scrollTop = area.scrollTop
    paint.scrollLeft = area.scrollLeft
    dotLayer.style.transform = 'translateY(' + -area.scrollTop + 'px)'
    if (hint) focus.style.top = (lineTop(hint.n) - area.scrollTop) + 'px'
  }

  function cursor() {
    const start = position()
    const before = area.value.slice(0, start)
    const n = before.split('\n').length
    const lines = area.value.split('\n').length
    if (n !== line || lines !== count) {
      count = lines
      line = n
      const numbers = Array.from({ length: count }, (_, i) => i + 1)
      gutter.replaceChildren(numbers.slice(0, line - 1).join('\n') + (line > 1 ? '\n' : ''),
        el('b', String(line)), '\n' + numbers.slice(line).join('\n'))
      gutter.scrollTop = area.scrollTop
      $('toggleBreak').setAttribute('aria-pressed', String(marks.includes(line)))
    }
    const size = area.selectionEnd - area.selectionStart
    $('cursor').textContent = `第 ${n} 行，列 ${start - before.lastIndexOf('\n')}${size ? '，选中 ' + size : ''}`
    onSelection()
  }

  function render() {
    const source = area.value
    const fragment = document.createDocumentFragment()
    let offset = 0
    if (source.length <= 70_000) {
      for (const [start, end, style] of tokens(source)) {
        fragment.append(source.slice(offset, start), el('b', source.slice(start, end), style))
        offset = end
      }
    }
    fragment.append(source.slice(offset) + '\n')
    paint.replaceChildren(fragment)
    cursor()
    scroll()
  }

  function insert(text) {
    if (area.disabled) throw new Error('请先创建或打开一个脚本')
    hide()
    area.focus({ preventScroll: true })
    if (!document.execCommand('insertText', false, text)) {
      area.setRangeText(text, area.selectionStart, area.selectionEnd, 'end')
      area.dispatchEvent(new Event('input'))
    }
    hide()
  }

  function choose(index) {
    const item = options[index]
    area.setSelectionRange(area.selectionStart - prefix.length, area.selectionEnd)
    insert(item.sample)
    const end = area.selectionEnd
    if (!item.sample.endsWith('()')) area.setSelectionRange(end - item.sample.length + item.name.length + 1, end - 1)
  }

  function highlight() {
    for (const [index, node] of Array.from(menu.children).entries()) {
      node.setAttribute('aria-selected', String(active === index))
      if (active === index) {
        if (node.offsetTop < menu.scrollTop) menu.scrollTop = node.offsetTop
        if (node.offsetTop + node.offsetHeight > menu.scrollTop + menu.clientHeight) {
          menu.scrollTop = node.offsetTop + node.offsetHeight - menu.clientHeight
        }
      }
    }
  }

  function suggest(forced) {
    hide()
    if (selected()) return
    const before = area.value.slice(0, position())
    prefix = before.match(/(?:[a-zA-Z_]\w*\.)?\w*$/)?.[0] || ''
    if (!forced && prefix.length < 2) return
    options = catalog.filter(item => item.name.toLowerCase().startsWith(prefix.toLowerCase()))
    if (!options.length) return
    active = 0
    menu.replaceChildren(...options.map((item, index) => {
      const node = button(item.name, () => choose(index))
      node.append(el('small', item.description))
      node.onmousedown = event => event.preventDefault()
      return node
    }))
    menu.hidden = false
    const x = (position() - before.lastIndexOf('\n') - prefix.length) * 8.5 - area.scrollLeft + 4
    const y = line * 25 - area.scrollTop + 16
    const top = y + menu.offsetHeight <= area.clientHeight ? y : y - menu.offsetHeight - 25
    menu.style.top = Math.max(0, top) + 'px'
    menu.style.left = Math.max(0, Math.min(area.clientWidth - menu.offsetWidth, x)) + 'px'
    highlight()
  }

  area.addEventListener('input', event => {
    const moved = rebaseBreaks(previous, area.value, marks)
    previous = area.value
    if (moved !== marks) setBreaks(moved)
    render()
    onChange()
    if (!event.isComposing && event.inputType === 'insertText') suggest(false)
    else hide()
  })
  gutter.addEventListener('click', event => {
    const offset = event.clientY - gutter.getBoundingClientRect().top + area.scrollTop - inset
    toggle(Math.floor(offset / rowHeight) + 1)
  })
  area.addEventListener('scroll', () => { scroll(); hide() })
  area.addEventListener('click', hide)
  area.addEventListener('blur', hide)
  area.addEventListener('compositionstart', hide)
  document.addEventListener('selectionchange', () => { if (document.activeElement === area) cursor() })
  new ResizeObserver(scroll).observe(area)
  area.addEventListener('keydown', event => {
    if (event.isComposing) return
    const key = event.key
    if (event.ctrlKey && event.code === 'Space') {
      event.preventDefault()
      suggest(true)
      return
    }
    if (event.ctrlKey || event.altKey || event.metaKey) { hide(); return }
    if (!menu.hidden) {
      if (key === 'ArrowUp' || key === 'ArrowDown') {
        event.preventDefault()
        active = (active + options.length + (key === 'ArrowUp' ? -1 : 1)) % options.length
        highlight()
        return
      }
      if (key === 'Enter' || key === 'Tab') { event.preventDefault(); choose(active); return }
      hide()
    }
    if (key === 'Tab' && !event.shiftKey) {
      event.preventDefault()
      const text = selected()
      insert(text.includes('\n') ? text.replace(/^/gm, '    ') : '    ')
    }
    if (key === 'Enter') {
      const before = area.value.slice(0, area.selectionStart).split('\n').at(-1)
      const indent = before.match(/^[ \t]*/)[0] + (/\b(then|do|repeat|else)\s*$|\bfunction\b.*\)\s*$/.test(before) ? '    ' : '')
      if (indent) {
        event.preventDefault()
        insert('\n' + indent)
      }
    }
  })
  return {
    insert,
    selected,
    identify,
    toggle,
    locate,
    breaks: () => marks.slice(),
    clearBreaks() { setBreaks([]); onSelection() },
    load(text) {
      area.disabled = text == null
      area.value = text ?? ''
      previous = area.value
      locate(0)
      area.scrollTop = area.scrollLeft = 0
      area.setSelectionRange(area.value.length, area.value.length)
      hide()
      render()
    }
  }
}
