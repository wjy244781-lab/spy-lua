# 手机自动化 API

这些函数由 Spy Lua 在脚本启动时注入，无需导入模块。支持 Android 11 及以上系统的主屏幕。在「工具与设置」里开启无障碍服务并解锁设备，先用只读示例确认页面和坐标。只在本人拥有或获授权的设备与应用上运行可信脚本。

## 调用约定

RC3 新增[手势录制、自定义轨迹、控件组合条件与断点调试](interaction.md)以及[保持画面、批量图色和区域模板](vision.md)。

- 下文用 `[ ]` 表示可选参数。在 Lua 代码里直接传值，不写方括号。时间单位是毫秒。像素、偏移和时长传数字，小数会四舍五入到整数，正负恰逢半数时向正无穷取整。
- 点击、滑动、输入和导航等动作返回布尔值。`true` 表示系统接受了相应请求或手势已完成。页面切换、网络请求和动画可能还在继续，建议用 `waitText`、`waitId` 或 `waitDesc` 确认结果。
- 参数越界、无障碍服务断开、锁屏、截图失败、模板损坏等会抛出 Lua 错误。未处理的错误会中止当前脚本，运行日志会显示原因。可用 `pcall` 处理预期内的错误，避免在失败后继续点击。
- 在设置中填写「目标应用」包名后，脚本只能启动该应用。前台不匹配时，查控件、按控件点击和输入会返回 `false`，等待函数会继续检查到超时。坐标手势、导航、截图和 OCR 等操作可能直接报错。打开另一应用后，需先切回目标应用。`currentPackage()` 仍可用于判断当前前台。
- 同一脚本内的动作按顺序执行。暂停和停止会在执行检查点生效，已经交给 Android 的手势可能继续到结束。避免使用过长的手势，并始终保留可用的停止入口。

## 屏幕与坐标

| 函数 | 返回与行为 |
| --- | --- |
| `getScreenSize()` | 返回两个整数 `width, height`。默认使用主屏幕当前物理尺寸，设过基准分辨率后返回基准尺寸。 |
| `setScreenSize(width, height)` | 两个尺寸均为 1 至 65535，成功返回 `true`。仅对本次运行生效，需要恢复物理坐标时传入预先保存的原始宽高。 |

原点在屏幕左上，向右为 X 正方向，向下为 Y 正方向。若宽高为 `w, h`，单个像素范围为 `0 ≤ x < w`、`0 ≤ y < h`。区域用 `left, top, right, bottom` 四个数字指定，**包含左上边界，排除右下边界**。全屏区域可写成 `0, 0, w, h`。区域必须有正面积，不能越界。

设置基准分辨率后，横纵坐标、找色偏移和模板尺寸分别按实际宽高的比例缩放，返回值会换算回脚本坐标。不同的屏幕比例、系统栏、横竖屏切换、字体缩放和应用布局都可能改变控件位置。优先按 ID 或文字定位，坐标脚本在设备旋转后应重新检查页面。

### 示例 1 · 读取屏幕和中心颜色

```lua
local w, h = getScreenSize()
log("前台应用", currentPackage(), "分辨率", w, h)
local ok, rgb = pcall(getColor, math.floor(w / 2), math.floor(h / 2))
if ok then
    log(string.format("中心颜色 #%06X", rgb))
else
    log("无法取色", rgb)
end
```

## 手势与应用导航

| 函数 | 作用 |
| --- | --- |
| `tap(x, y)` | 点击一个像素，按下约 60 毫秒。 |
| `longPress(x, y[, ms])` | 按住指定位置，默认 800 毫秒。 |
| `swipe(x1, y1, x2, y2[, ms])` | 从起点沿直线滑到终点，默认 350 毫秒。 |
| `multitouch(tracks[, ms])` | 同时执行多条直线手势。每条为 `{x1, y1, x2, y2}`，使用相同的时长，默认 350 毫秒。至少一条，上限由系统决定。 |
| `back()` | 请求系统返回。 |
| `home()` | 请求进入桌面。 |
| `recents()` | 请求打开最近任务列表。 |
| `runApp(pkg)` | 按完整包名启动应用。有启动入口且请求已发出时返回 `true`，无入口、未安装或系统拒绝时可返回 `false`。包名无效或与设置的目标不一致时抛出错误。 |
| `currentPackage()` | 返回当前活动窗口的应用包名。系统暂时未提供窗口时返回空字符串。 |

手势时长限制为 1 至 10000 毫秒。无法派发、被系统取消、屏幕尺寸在派发前变化或未收到完成回调时返回 `false`。受目标应用限制时，手势起终点构成的矩形必须完全位于该应用的可见窗口内，不能与遮挡窗口相交。悬浮控制挡住操作区域时，可先拖开悬浮窗。

### 示例 2 · 在已打开的测试画布上执行双指放大

确认画布可以缩放，再把包名替换为实际测试应用。起点位于屏幕中央附近，两指同时向外移动。

```lua
if currentPackage() ~= "com.example.canvas" then return end
local w, h = getScreenSize()
local y = math.floor(h / 2)
local ok = multitouch({
    {w * 0.4, y, w * 0.2, y},
    {w * 0.6, y, w * 0.8, y}
}, 450)
log("双指手势完成", ok)
```

## 控件识别与输入

控件查找只读取活动窗口中应用公开的可见无障碍节点。密码输入框和系统标为敏感的节点会跳过。文字和内容描述按完整字符串匹配，区分大小写，查询长度为 1 至 4096 个字符且不能全为空白。ID 可写完整资源名 `com.example.demo:id/search` 或仅写 `search`，短名称会补上当前窗口包名。

| 查询属性 | 是否存在 | 等待出现 | 点击首个匹配项 |
| --- | --- | --- | --- |
| 控件文字 | `existsText(text)` | `waitText(text[, ms])` | `clickText(text)` |
| 资源 ID | `existsId(id)` | `waitId(id[, ms])` | `clickId(id)` |
| 内容描述 | `existsDesc(desc)` | `waitDesc(desc[, ms])` | `clickDesc(desc)` |

- `exists*` 返回是否存在符合条件的节点。只查询一次，不等待。
- `wait*` 默认等待 5000 毫秒，可设为 0 至 3600000 毫秒。0 表示只检查一次。找到返回 `true`，超时返回 `false`。系统读取节点本身可能耗时。
- `click*` 先尝试节点或可点击祖先的系统点击动作，必要时尝试点击节点中心。未找到、控件禁用或动作失败时返回 `false`。窗口发生变化时可能报错。
- `inputText(text)` 用新内容**替换**当前已获得输入焦点的可编辑控件内容，最多 16384 个字符。传空字符串可清空。成功返回 `true`，没有合适的焦点、密码框、控件不支持设置文字时返回 `false`。

### 示例 3 · 在测试应用中等待搜索框并输入文字

将包名和资源 ID 换成 Studio 控件检查器中实际看到的值。示例不会提交搜索。

```lua
local pkg = "com.example.demo"
local field = pkg .. ":id/search"
if not runApp(pkg) then
    log("无法启动测试应用")
    return
end
if not waitId(field, 8000) or currentPackage() ~= pkg then
    log("未进入搜索页面")
    return
end
if clickId(field) then
    sleep(250)
    log("输入成功", inputText("示例文字"))
end
```

## 颜色与模板识别

默认每次调用会获取一张新截图。通过 `keepScreen(true)` 可对同一帧连续分析，使用后调用 `keepScreen(false)`。手机与 Studio 共用系统截图频率限制，连续调用可能需要等待。系统拒绝截屏时，可能返回黑色保护区域或抛出错误。启用目标应用限制后，Android 14 及以上使用目标窗口截图，Android 11 至 13 在全屏截图中遮盖窗口外及系统报告的遮挡区域。对含敏感信息的页面，应关闭预览并避免截屏。

颜色用整数 `0xRRGGBB` 表示，范围 `0x000000` 至 `0xFFFFFF`。`similarity` 可用 0 到 1 的小数或大于 1 到 100 的百分值。1 和 100 都表示完全相同。0.9 和 90 都表示红、绿、蓝三个通道各自最多相差 25。容差按 `floor((1 - 归一化相似度) * 255)` 计算。

| 函数 | 返回与行为 |
| --- | --- |
| `getColor(x, y)`、`getPixel(x, y)` | 返回该像素的 RGB 整数，两者等价。 |
| `compareColor(x, y, rgb[, similarity])` | 对单个像素比色，默认完全相同。符合返回 `true`，否则为 `false`。 |
| `findColor(rgb[, similarity[, left, top, right, bottom]])` | 查找首个符合条件的像素，返回 `x, y`。 |
| `findMultiColor(rgb, offsets[, similarity[, left, top, right, bottom]])` | 查找同时符合主色和所有偏移点的主点，返回主点 `x, y`。偏移数组含 1 至 64 个 `{dx, dy, rgb}`，偏移可为负数，所有点必须在查找区域内。 |
| `findImage(name[, similarity[, left, top, right, bottom]])` | 在手机模板库中按文件名读取 PNG 或 JPEG，返回首个完全匹配区域的**中心点** `x, y`。 |

三个 `find*` 默认相似度 0.9，默认全屏。指定区域时需传入相似度和四个边界。按从上到下、从左到右的顺序搜索，未找到均返回 `-1, -1`，调用 `tap` 前必须判断结果。

模板在原始尺寸及缩放后均不得超过 400 万像素。透明度低于 128 的像素不参与比较，其余像素都须符合 RGB 容差。模板完全透明、无法解码或匹配候选过多时会抛出错误。建议使用无损 PNG，选择有辨识度的小区域，避免包含时间、动画或滚动文字。匹配不自动尝试旋转或多种倍率。

### 示例 4 · 先按相对偏移找色，再检查模板

先在手机「模板图片」中导入 `target.png` 或从 Studio 保存到手机。示例只记录坐标。

```lua
local w, h = getScreenSize()
local x, y = findMultiColor(0x57E7C5, {
    {5, 2, 0xFFFFFF},
    {-4, 0, 0x57E7C5}
}, 90, 0, 0, w, h)
if x >= 0 then log("找到颜色组合", x, y) end

local cx, cy = findImage("target.png", 0.92)
if cx >= 0 then log("模板中心", cx, cy) end
```

## 中文 OCR

| 函数 | 返回与行为 |
| --- | --- |
| `ocr([left, top, right, bottom])` | 按行识别文字，返回 Lua 数组。每项含 `text`、中心坐标 `x, y`、边界 `left, top, right, bottom`。无文字时返回空数组，最多 500 行，每行最多 1024 个字符。 |
| `clickOcr(text[, left, top, right, bottom])` | 匹配第一条整行或单个 OCR 词元，去掉两端空白后要求文字完全相同。点击中心并返回手势结果，无匹配或缺少活动窗口时返回 `false`。 |

两者默认识别全屏。区域需至少 32 × 32 个物理像素。大图按比例缩小到约 300 万像素以内再识别，返回坐标已换算回脚本坐标。识别任务最长等待 15 秒，超时、模型执行失败或上次任务尚未释放时抛出错误。识别有误差，调用 `clickOcr` 前建议先用 `ocr` 核对结果并尽量缩小区域。

### 示例 5 · 读取屏幕上半部文字

```lua
local w, h = getScreenSize()
local rows = ocr(0, 0, w, math.floor(h / 2))
for _, row in ipairs(rows) do
    log(row.text, row.x, row.y)
end
```

运行日志可由已配对的电脑读取。涉及个人信息的内容不要写入日志。
