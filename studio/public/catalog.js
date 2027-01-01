import advanced from './api/advanced.json' with { type: 'json' }

export const examples = [
  {
    title: '查看屏幕尺寸',
    name: 'main.lua',
    code: `-- 在手机上运行，结果会显示在下方日志
local w, h = getScreenSize()
log("屏幕尺寸", w, h)

local orientation = "竖屏"
if w > h then
    orientation = "横屏"
end
log("显示方向", orientation)

-- 也可以选中下面几行，单独运行
for i = 1, 3 do
    log("正在调试", i)
    sleep(500)
end

log("运行完成")
`
  },
  { title: '同帧批量找色', name: '同帧找色.lua', code: `-- 运行后切换到目标页面，避免私人信息
sleep(3000)
local w, h = getScreenSize()
local cx, cy = w // 2, h // 2
keepScreen(true)
local rgb = getColor(cx, cy)
local r, g, b = getColorRGB(cx, cy)
local values = getColors({{cx,cy},{cx+1,cy}})
assert(values[1] == rgb and multiColor({{cx,cy,rgb}}, 100))
local matches, more = findAllColor(rgb, 100, 10)
local total = countColor(rgb, 100)
keepScreen(false)
log("中心 RGB", r, g, b)
log("匹配像素", total, "返回坐标", #matches, "还有更多", more)
` },
  { title: '组合条件查控件', name: '组合控件.lua', code: `-- 只读检查，三秒内切到测试页面
sleep(3000)
local rows = widget.findAll({clickable=true, enabled=true}, 20)
log("可点击控件", #rows)
local label = "设置"
local item = widget.wait({textContains=label, enabled=true}, 1500)
if item then
    log("找到文字", label, "中心位置", item.x, item.y)
else
    log("页面中没有包含该文字的可见控件")
end
` },
  { title: '交互参数与巡检', name: '设备巡检.lua', code: `-- 选择巡检项目，可勾选保存配置
local cfg = showConfig({
    {name="次数", type="number", min=1, max=10, integer=true, default=2},
    {name="间隔", type="select", options={"1 秒","3 秒"}, default="1 秒"},
    {name="项目", type="multi", options={"电池","网络","存储"}, default={"电池","网络"}}
}, {title="设备巡检", remember=true, preset="status"})
if not cfg or #cfg["项目"] == 0 then return end
if not dialog.confirm("将执行 " .. cfg["次数"] .. " 次，是否继续？") then return end
for i = 1, cfg["次数"] do
    for _, item in ipairs(cfg["项目"]) do
        if item == "电池" then log("电量", device.battery().percent)
        elseif item == "网络" then log("网络", device.network().type)
        else log("可用字节", device.storage().availableBytes) end
    end
    if i < cfg["次数"] then sleep(cfg["间隔"] == "1 秒" and 1000 or 3000) end
end
log("巡检完成")
` },
  {
    title: '等待并定位控件',
    name: '定位控件.lua',
    code: `-- 先在手机上打开目标页面，根据实际文字修改下方内容
local label = "设置"
if waitText(label, 5000) then
    log("找到了", label)
    -- 确认目标后可取消下一行的注释
    -- clickText(label)
else
    log("等待超时，请检查文字或应用范围")
end
`
  },
  {
    title: '取色和找色',
    name: '屏幕取色.lua',
    code: `-- 取中心像素，在屏幕内搜索相似颜色
local w, h = getScreenSize()
local rgb = getColor(math.floor(w / 2), math.floor(h / 2))
log(string.format("中心颜色 #%06X", rgb))
local x, y = findColor(rgb, 95)
if x ~= -1 then
    log("找到颜色", x, y)
end
`
  },
  {
    title: '判断模板是否出现',
    name: '匹配模板.lua',
    code: `-- 用右侧「框图」截取目标，命名为 target.png
-- 先点「存到手机」，再在目标页面运行
local x, y = findImage("target.png", 0.9)
if x ~= -1 then
    log("找到目标，中心位置", x, y)
else
    log("未找到，请检查模板尺寸和页面")
end
`
  },
  {
    title: '蓝牙与 Wi-Fi 状态',
    name: '无线状态.lua',
    code: `-- 不改变连接状态，不打印网络名或设备地址
local bt, wifiInfo = bluetooth.status(), wifi.status()
log("蓝牙状态", bt.state)
log("支持 BLE", bt.bleSupported)
log("Wi-Fi 已连接", wifiInfo.connected)
log("允许 Wi-Fi 扫描", wifiInfo.canScan)
if bt.enabled and bt.canConnect then
    log("已配对设备数", #bluetooth.paired())
end
`
  },
  {
    title: '写入工作区文件',
    name: '保存设备记录.lua',
    code: `-- 写入手机工具页「文件」中的私有工作区
local name = "设备记录.jsonl"
local entry = {
    time = clock.format(),
    battery = device.battery().percent,
    network = device.network().type
}
file.append(name, json.encode(entry) .. "\\n")
log("已保存", file.stat(name).size, "字节")
for _, item in ipairs(file.list()) do
    log(item.name, item.isDir and "目录" or "文件")
end
`
  },
  {
    title: 'HTTPS 请求',
    name: '网络请求.lua',
    code: `-- 保持手机应用在前台，首次访问需在手机确认站点
local ok, result = pcall(http.get, "https://example.com/", {timeout=10000})
if ok then
    log("HTTP", result.status, result.size, "字节")
else
    log(result)
end
`
  },
  {
    title: 'SQLite 保存记录',
    name: '数据库.lua',
    code: `db.transaction("demo", {
    {sql="CREATE TABLE IF NOT EXISTS records (id INTEGER PRIMARY KEY, created TEXT)"},
    {sql="INSERT INTO records (created) VALUES (?)", args={clock.format()}}
})
local rows = db.query("demo", "SELECT id, created FROM records ORDER BY id DESC LIMIT 5")
for _, row in ipairs(rows) do log(row.id, row.created) end
`
  },
  {
    title: '增强识字',
    name: '增强识字.lua',
    code: `-- 三秒内切到要识别的页面
sleep(3000)
local w, h = getScreenSize()
local area = {0, 0, math.min(500,w), math.min(360,h)}
local lines = ocrEx({region=area, mode="adaptive", zoom=2})
log("识别行数", #lines)
`
  },
  {
    title: '传感器单次采样',
    name: '传感器.lua',
    code: `-- 先将手机 Spy Lua 切至前台
for _, sensor in ipairs(device.sensors()) do
    if sensor.readable then
        log(sensor.name, sensor.type)
    end
end
local ok, data = pcall(device.sensor, 1, 2000)
if ok then
    log("加速度", table.unpack(data.values))
else
    log("无法采样", data)
end
`
  }
]

const entries = [
  ['log', '输出日志', 'log("开始运行")'],
  ['print', '输出日志，等同于 log', 'print("开始运行")'],
  ['require', '加载手机脚本库中的模块', 'require("util")'],
  ['sleep', '等待指定毫秒数', 'sleep(1000)'],
  ['showConfig', '输入、开关、数字、下拉和多选，支持预设', 'showConfig({{type="number", name="次数", min=1, max=30, integer=true, default=3}})'],
  ['tap', '点击屏幕', 'tap(250, 500)'],
  ['longPress', '长按指定毫秒数', 'longPress(250, 500, 800)'],
  ['swipe', '从起点滑到终点', 'swipe(250, 800, 250, 300, 350)'],
  ['multitouch', '多指手势', 'multitouch({{200, 300, 100, 300}, {400, 300, 500, 300}}, 350)'],
  ['back', '返回上一页', 'back()'],
  ['home', '返回桌面', 'home()'],
  ['recents', '最近任务', 'recents()'],
  ['runApp', '按包名打开应用', 'runApp("com.example.demo")'],
  ['currentPackage', '获取前台包名', 'currentPackage()'],
  ['inputText', '填写当前输入框', 'inputText("你好")'],
  ...[['Text', '文字', '确定'], ['Id', '控件 ID', 'com.example.demo:id/ok'], ['Desc', '内容描述', '确定']]
    .flatMap(([suffix, label, value]) => [
      ['exists' + suffix, '检查' + label, `exists${suffix}("${value}")`],
      ['click' + suffix, '按' + label + '点击', `click${suffix}("${value}")`],
      ['wait' + suffix, '等待' + label, `wait${suffix}("${value}", 5000)`]
    ]),
  ['getScreenSize', '返回屏幕宽和高', 'getScreenSize()'],
  ['setScreenSize', '指定脚本基准分辨率', 'setScreenSize(1080, 2400)'],
  ['getColor', '读取像素 RGB', 'getColor(200, 500)'],
  ['getPixel', '读取像素，等同于 getColor', 'getPixel(200, 500)'],
  ['compareColor', '比较颜色相似度', 'compareColor(200, 500, 0x57E7C5, 0.9)'],
  ['findColor', '区域找色，返回 x, y', 'findColor(0x57E7C5, 90, 0, 0, 500, 700)'],
  ['findMultiColor', '偏移多点找色', 'findMultiColor(0x57E7C5, {{5, 2, 0xFFFFFF}}, 90)'],
  ['findImage', '查找模板中心坐标', 'findImage("target.png", 0.9)'],
  ['ocr', '区域文字识别', 'ocr(0, 0, 500, 700)'],
  ['clickOcr', '按识别出的文字点击', 'clickOcr("确定")'],
  ...advanced
]

export const catalog = entries.map(([name, description, sample]) => ({ name, description, sample }))
export const nativeNames = new Set(catalog.map(item => item.name))

export function luaString(value) {
  return '"' + value.replace(/["\\\x00-\x1f\x7f]/g, char =>
    char === '"' || char === '\\' ? '\\' + char : '\\' + String(char.charCodeAt(0)).padStart(3, '0')) + '"'
}

export function matchTemplate(name) {
  return `local x, y = findImage(${luaString(name)}, 0.9)\nif x ~= -1 then\n    log("找到目标", x, y)\nend\n`
}
