const el = id => document.getElementById(id)
const click = id => el(id).click()
const action = () => el('actions').lastElementChild.click()
const until = async (fn, label) => {
  for (let i = 0; i < 80; i++) {
    if (fn()) return
    await new Promise(resolve => setTimeout(resolve, 40))
  }
  throw new Error(label + ' · ' + el('logs').innerText + ' · ' + el('error').innerText)
}

let result = 'PASS'
try {
  await import('/app.js')
  await until(() => el('filename').textContent === 'main.lua' && el('paint').querySelector('.native'), '初始化')
  click('apiTab')
  for (const group of ['wifi', 'bluetooth', 'device', 'file', 'json', 'widget', 'db', 'http']) {
    el('apiGroup').value = group
    el('apiGroup').dispatchEvent(new Event('change'))
    const items = [...el('functions').querySelectorAll('b')]
    if (!items.length || items.some(item => !item.textContent.startsWith(group + '.'))) {
      throw new Error('分组筛选失败 ' + group)
    }
  }
  click('workspaceTab')
  click('standalone')
  await until(() => el('dialog').open && el('content').querySelectorAll('input').length === 6, '独立项目设置')
  action()
  await until(() => el('error').textContent.includes('applicationId'), '拒绝未填写包名')
  const fields = el('content').querySelectorAll('input')
  fields[1].value = 'dev.example.demo'
  fields[4].value = '测试导出的应用'
  fields[5].checked = true
  const download = HTMLAnchorElement.prototype.click
  let output = null
  HTMLAnchorElement.prototype.click = function () { output = this.download }
  try {
    action()
    await until(() => el('content').textContent.includes('package.ps1'), '独立项目导出')
    if (output !== 'dev.example.demo.spy.json') throw new Error('独立应用文件名不正确')
  } finally {
    HTMLAnchorElement.prototype.click = download
  }
  click('close')
  click('standalone')
  const restored = el('content').querySelectorAll('input')
  if (restored[1].value !== 'dev.example.demo' || !restored[5].checked) throw new Error('没有保留项目打包配置')
  click('close')
  click('create')
  el('content').querySelector('input').value = '测试'
  action()
  await until(() => !el('dialog').open && el('filename').textContent === '测试.lua', '新建')
  el('code').value = 'log("smoke")'
  el('code').dispatchEvent(new Event('input'))
  await until(() => el('saved').textContent === '本地已保存', '自动保存')
  el('files').querySelector('[aria-current=false]').click()
  await until(() => el('filename').textContent === 'main.lua', '切换')
  el('files').querySelector('[aria-current=false]').click()
  await until(() => el('code').value === 'log("smoke")', '本地读取')
  click('pair')
  await until(() => !el('actions').lastElementChild.disabled, '设备列表')
  el('content').querySelector('input').value = '00000001'
  action()
  await until(() => !el('dialog').open && !el('run').disabled, '配对')
  click('freeze')
  await until(() => !el('frame').hidden, '截图')
  const edit = code => {
    el('code').value = code
    el('code').dispatchEvent(new Event('input'))
  }
  edit('log("smoke")\nlocal =')
  const gutter = el('gutter')
  gutter.dispatchEvent(new MouseEvent('click', { clientY: gutter.getBoundingClientRect().top + 22 }))
  await until(() => !el('debug').disabled && el('breakCount').textContent === '1', '点击行号添加断点')
  click('syntax')
  await until(() => !el('syntax').disabled && el('location').className === 'problem' &&
    el('location').textContent.includes('第 2 行') && el('execution').textContent === '空闲', '语法错误定位')
  click('debug')
  await until(() => el('dialog').open, '调试前确认')
  click('close')
  if (el('execution').textContent !== '空闲') throw new Error('取消调试后意外执行')
  edit('log("smoke")\nlog("next")')
  click('syntax')
  await until(() => !el('syntax').disabled && el('location').className === 'ok', '检查通过')
  click('debug')
  action()
  await until(() => !el('step').disabled && el('execution').textContent === '断点 · 1', '断点暂停')
  click('variables')
  await until(() => el('dialog').open && el('content').textContent.includes('counter = 17'), '变量与调用栈')
  click('close')
  click('step')
  await until(() => !el('step').disabled && el('execution').textContent === '断点 · 2' &&
    el('focusLine').className === 'paused' && el('code').selectionStart === 13, '单步执行')
  click('pause')
  await until(() => !el('pause').disabled && el('step').disabled && el('execution').textContent === '运行中', '离开断点')
  click('stop')
  await until(() => !el('run').disabled, '停止调试')
  click('clearBreaks')
  if (!el('debug').disabled || el('breakCount').textContent !== '0') throw new Error('清空断点失败')
  edit('error("fixture")')
  click('run')
  await until(() => !el('run').disabled && el('location').textContent.includes('第 1 行') &&
    el('focusLine').className === 'problem', '运行错误定位')
  edit('log("smoke")')
  click('run')
  await until(() => !el('pause').disabled && el('logs').innerText.includes('smoke'), '运行')
  click('pause')
  await until(() => !el('pause').disabled && el('execution').textContent === '已暂停', '暂停')
  click('pause')
  await until(() => !el('pause').disabled && el('execution').textContent === '运行中', '继续')
  click('stop')
  await until(() => !el('run').disabled, '停止')
  click('push')
  await until(() => el('dialog').open, '上传确认')
  action()
  await until(() => !el('dialog').open, '上传')
  click('pull')
  await until(() => el('dialog').open, '读取确认')
  action()
  await until(() => !el('dialog').open && el('filename').textContent === 'demo.lua', '读取脚本')
  click('pair')
  action()
  await until(() => el('run').disabled && !el('dialog').open, '断开')
  Array.from(el('files').children).find(item => item.innerText === 'main.lua').click()
  await until(() => el('filename').textContent === 'main.lua', '切换主脚本')
} catch (error) {
  result = error.stack || String(error)
}
await fetch('/done', { method: 'POST', body: result })
