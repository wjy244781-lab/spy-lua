# 自定义点阵识别

固定字体的计分板、数码管和小图标可以用一组已知像素形状识别。先运行 **17 点阵识别.lua**，在 3 秒内切换到系统设置等非私人页面。脚本会在屏幕左上角选择一块对比度高的 32 × 32 区域，取出点阵，再查找同一帧里的所有相同图形。示例只输出匹配数、标签和坐标。

读取其他应用画面需要手动开启无障碍服务，目标应用限制仍然生效。点阵可能包含页面上的私人内容，保存或分享前请检查范围。

## 在脚本内定义字库

每项包含一个显示标签和一个等宽字符串数组。每个字符代表一个实际屏幕像素，`1` 是前景，`0` 是背景，`?` 忽略该点。下面的 3 × 5 示例适用于相同像素尺寸的数字。匹配系统字体时建议从目标画面采集。

```lua
local digits = {
    {text="0", rows={"111", "101", "101", "101", "111"}},
    {text="1", rows={"010", "110", "010", "010", "111"}},
    {text="2", rows={"111", "001", "111", "100", "111"}}
}
local text, hits, more = readGlyphs(digits, {
    region={20, 80, 320, 120}, threshold=127, maxErrors=0, limit=40
})
log(text, #hits, more)
for _, hit in ipairs(hits) do
    log(hit.text, hit.x, hit.y, hit.score)
end
```

## 从本机选区建立字库

```lua
-- 替换为目标字形的实际选区，四边尽量贴近字形
keepScreen(true)
local box = {100, 200, 124, 232}
local threshold = imageStats({region=box}).threshold
local rows, mixed = captureGlyph({region=box, threshold=threshold})
if mixed then
    local dict = {{text="图标", rows=rows}}
    local text, hits = readGlyphs(dict, {
        region={80, 180, 340, 400}, threshold=threshold, maxErrors=0
    })
    log("命中数量", #hits)
end
keepScreen(false)
```

- `captureGlyph(options)` 返回字符串数组和是否同时存在前景、背景。第二个值为 `false` 时，请调整区域、颜色或阈值后再采集。可把采集结果放入自己的 Lua 模块供以后复用。
- `readGlyphs(dictionary, options)` 返回识别文本、匹配数组、是否还有未返回的命中。空结果为 `""`、空数组、`false`。每项包括标签 `text`、中心 `x/y`、边界 `left/top/right/bottom`、不匹配点数 `errors` 和分数 `score`。分数等于 1 减去错误点占有效点的比例。
- 重叠框保留分数更高的一项，同分优先使用有效点更多的字形，再按字库和扫描顺序取舍。按顶边接近程度分行，同行从左往右排列，行间使用换行符。复杂排版建议逐行指定选区。
- 两个接口可以单独调用。多次读取同一画面请先用 `keepScreen(true)`，完成后用 `keepScreen(false)` 释放。详见[固定帧与图色](vision.md)。

## 选项与边界

| 选项 | 用法 |
| --- | --- |
| `region` | 必填，`{左, 上, 右, 下}`，不含右下边界。坐标遵循 `setScreenSize`，点阵本身保持实际像素尺寸 |
| `threshold` | 默认 127，取值 0～255，亮度小于或等于阈值的点作为前景 |
| `color` 与 `tolerance` | 指定 `color=0xRRGGBB` 后按 RGB 颜色匹配，每个通道的允许差值为 0～255，默认 0。此模式与 `threshold` 互斥 |
| `invert` | 默认 `false`。设为 `true` 交换前景和背景，适合深底亮字 |
| `maxErrors` | 仅识别。允许 0～64 个错误点，默认 0。必须小于每个字形的前景点数和背景点数，防止整块纯色误报 |
| `limit` | 仅识别。最多返回 1～256 项，默认 100 |

字库接受 1～64 项，标签长 1～32 个字符。每个字形宽高均不超过 64 个实际像素，必须同时包含前景和背景。识别区域最多 150 万像素，候选上限 8192，约 5000 万次点阵行比较或 5 秒工作线程 CPU 时间后中止，支持手动停止。超限请缩小区域或拆分字库。设备分辨率、字体或缩放改变后需要重新采集，通用文字可选用 `ocrEx`。
