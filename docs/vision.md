# 屏幕识别与模板采集

在滚动列表、倒计时或动画中，连续截图可能来自不同画面。用 `keepScreen(true)` 固定一帧，再对同一张图取色、查找和统计。读取结束后调用 `keepScreen(false)`。固定帧只影响当前脚本的读图操作，手机仍可正常交互。

## 取色与复用截图

| 函数 | 返回值与说明 |
| --- | --- |
| `keepScreen(true)` | 立即获取并保留新截图，成功返回 `true`。重复调用会先释放旧帧，再获取新帧。 |
| `keepScreen(false)` | 释放固定帧并恢复逐次截图，返回 `true`。脚本正常结束、出错或停止时也会释放。 |
| `getColorRGB(x, y)` | 返回三个整数 `r, g, b`，各自范围为 0 至 255。 |
| `getColors(points)` | 一次读取同一画面上的多个点，按传入顺序返回 RGB 整数数组。最多 1024 个点。每个点可写成 `{x, y}` 或 `{x=..., y=...}`。 |
| `isColor(x, y, rgb[, similarity])` | 在给定坐标比色，默认相似度 90。符合返回 `true`，否则返回 `false`。基础函数 `compareColor` 默认要求完全一致。 |
| `multiColor(points[, similarity])` | 在同一帧核对 1 到 1024 个 `{x, y, rgb}` 绝对坐标和颜色。默认相似度 90，全部符合才返回 `true`。需要在未知位置找组合时请用 `findMultiColor`。 |

在固定期间，`getColor`、`getPixel`、`getColorRGB`、`getColors`、`compareColor`、找色、找图、计数、`saveScreen`、`file.screenshot` 和只读的 `ocr` 都会使用这张图。控件查询始终读取活动窗口，`clickOcr` 会重新截图后再判断是否点击。Studio 的预览独立获取画面。

固定帧不能用于判断页面是否已经刷新。即使按钮、文字或动画改变，只要窗口保持不变，读到的也可能仍是旧画面。需要验证一次操作是否成功时，先解除固定，或再次调用 `keepScreen(true)`。取用固定帧时会核对屏幕尺寸、旋转方向和可见窗口标识。检测到窗口切换、锁屏、授权失效等情况时，读取可能失败。固定帧失效后须显式重新固定或解除固定，避免把新旧帧混在同一批结果中。

### 示例 1 · 读取三个点并核对 RGB

```lua
local w, h = getScreenSize()
local x, y = math.floor(w / 2), math.floor(h / 2)
keepScreen(true)
local ok, message = pcall(function()
    local colors = getColors({{0, 0}, {x, y}, {x=w-1, y=h-1}})
    local r, g, b = getColorRGB(x, y)
    assert(colors[2] == r * 65536 + g * 256 + b)
    log(string.format("中心颜色 #%06X", colors[2]))
end)
keepScreen(false)
if not ok then log("取色失败", message) end
```

## 批量查找与计数

下表的参数写法给出了完整调用形式。可选参数的省略规则见表后说明。

| 类型 | 批量查找 | 区域计数 |
| --- | --- | --- |
| 单色 | `findAllColor(rgb, similarity, l, t, r, b, limit)` | `countColor(rgb, similarity, l, t, r, b)` |
| 多点组合 | `findAllMultiColor(rgb, offsets, similarity, l, t, r, b, limit)` | `countMultiColor(rgb, offsets, similarity, l, t, r, b)` |
| 图片模板 | `findAllImage(name, similarity, l, t, r, b, limit)` | `countImage(name, similarity, l, t, r, b)` |

- 仅 `rgb`、多点组合的 `offsets` 和图片的 `name` 必填。所有参数按位置传递。`similarity` 默认 0.9，后面还有区域或条数时需明确传入。0.9 和 90 含义相同，每个 RGB 通道允许相差 25。1 和 100 都要求完全相同。
- 区域 `l, t, r, b` 分别代表左、上、右、下。可以整组省略，默认全屏。区域包含左上边界，排除右下边界。`findAllColor(0xFF0000, 95, 20)` 表示全屏最多返回 20 个点。
- `findAll*` 返回两个值 `points, hasMore`。每个点包含 `x`、`y` 字段。顺序为从上到下，同一行从左到右。没有匹配项时返回空数组和 `false`。`limit` 默认 100，可设为 1 至 1000。仅当确实存在更多匹配时，`hasMore` 才为 `true`。
- `count*` 返回完整匹配数，找不到时为 0。计数过程中不保存点列表，也无需传入条数。单色统计的是符合条件的像素数，一块连续色块可能包含大量像素。
- `offsets` 为 1 至 64 个 `{dx, dy, rgb}` 组成的数组。所有偏移点和主点必须同时位于区域内。结果坐标为主点坐标。
- 模板按位移逐个比较，允许多个匹配区域重叠。返回坐标为每个匹配的中心。模板中 alpha 低于 128 的像素不参与匹配。更多规则见[基础自动化 API](automation.md)。

扫描以实际截图像素为准。`setScreenSize` 会把输入区域、偏移量和模板尺寸换算到实际屏幕，把返回位置换算回脚本坐标。若脚本基准分辨率低于实际分辨率，相邻的物理像素可能映射到同一个脚本坐标，计数仍按物理像素计算。

### 示例 2 · 在左上角取样并统计相近颜色

```lua
local w, h = getScreenSize()
local right, bottom = math.min(w, 250), math.min(h, 180)
keepScreen(true)
local rgb = getColor(0, 0)
local points, more = findAllColor(rgb, 95, 0, 0, right, bottom, 8)
local total = countColor(rgb, 95, 0, 0, right, bottom)
local colors = getColors(points)
keepScreen(false)
log("像素总数", total, "示例点数", #points, "还有更多", more)
for i, point in ipairs(points) do
    log(point.x, point.y, string.format("#%06X", colors[i]))
end
```

### 示例 3 · 搜索多点特征

以下示例查找绿色主点及其右侧白点和上方深色点。更换为自己页面上的相对位置和颜色后再运行。

```lua
local offsets = {{5, 0, 0xFFFFFF}, {0, -3, 0x14202A}}
keepScreen(true)
local hits, more = findAllMultiColor(0x57E7C5, offsets, 92, 50)
local total = countMultiColor(0x57E7C5, offsets, 92)
keepScreen(false)
log("组合数量", total, "列表已截断", more)
for _, hit in ipairs(hits) do log(hit.x, hit.y) end
```

## 保存区域为模板

`saveScreen(name[, l, t, r, b][, overwrite])` 将区域以 PNG 保存到手机端「工具与设置 → 模板图片」，成功返回 `true`。文件名必须以 `.png` 结尾，不能含路径。省略区域时保存全屏，省略覆盖开关时禁止覆盖同名模板。若确实要替换现有文件，最后传入布尔值 `true`。需要导出完整截图到文件工作区时参见 [file.screenshot](files.md)。

模板以脚本坐标系的宽高保存，便于 `findImage` 按相同基准分辨率加载。发生尺寸换算时可能出现插值色差，精确比对优先使用原始分辨率。单边最多 8192 像素，总面积最多 400 万像素，PNG 最多 2 MiB。建议裁取小而独特的区域，避开动画、悬浮按钮和隐私信息。

### 示例 4 · 创建模板并在同一帧中寻找多个实例

在无敏感信息的测试页面中运行。此脚本会写入一张名为 `center.png` 的模板。同名文件已存在时会失败，保留原图。

```lua
local w, h = getScreenSize()
if w < 64 or h < 48 then return end
local x, y = math.floor(w / 2), math.floor(h / 2)
keepScreen(true)
local ok, message = pcall(function()
    saveScreen("center.png", x - 32, y - 24, x + 32, y + 24)
    local hits, more = findAllImage("center.png", 0.98, 10)
    log("匹配数量", #hits, "还有更多", more)
    for _, hit in ipairs(hits) do log("中心", hit.x, hit.y) end
end)
keepScreen(false)
if not ok then log("模板操作失败", message) end
```

## 高级图像处理

以下接口使用同一套选项，均支持固定帧。省略 `region` 表示全屏。填入区域时使用 `{左, 上, 右, 下}`，右下边界不包含在内。处理仅作用于本次调用的数据，固定帧始终保留原图。可以先试用手机示例 **16 高级识图.lua**。

| 调用 | 用途 |
| --- | --- |
| `imageStats({region=box})` | 获取原图的 RGB 均值 `r, g, b`、灰度均值 `mean`、标准差 `stddev`、范围 `min, max` 和自动二值化阈值 `threshold`。没有灰度变化时阈值取 127。 |
| `saveFilteredScreen(name, options)` | 调整亮度表现并将结果另存为 PNG 模板。默认禁止覆盖，明确指定 `overwrite=true` 才会替换原图。大小限制与 `saveScreen` 相同。 |
| `ocrEx(options)` | 调整裁剪区域的尺寸和对比度再进行文字识别，返回与 `ocr` 一样的行数组。每行包含 `text` 和映射回脚本坐标的中心及边界。 |
| `findImageEx(name, options)` | 按指定倍率和方向逐个查找模板，返回中心 `x, y` 与命中的倍率。未找到返回 `-1, -1, 0`。 |
| `findMultiColorEx(rgb, offsets, options)` | 按方向和每个点各自的通道偏差找色。返回主点 `x, y`。未找到返回 `-1, -1`。 |

### 滤镜和 OCR

`saveFilteredScreen`、`ocrEx` 和 `findImageEx` 通过 `mode` 选择处理方式，均可额外设置 `invert=true` 反色。

| mode | 用法 |
| --- | --- |
| `"rgb"` | 保持原色，默认值。 |
| `"gray"` | 红、绿、蓝按 0.299、0.587、0.114 加权计算灰度。 |
| `"binary"` | 灰度大于 `threshold` 的像素变白，其余变黑。`threshold` 为 0 至 255 的整数，默认 127。 |
| `"otsu"` | 根据灰度直方图自动选择全局分割阈值，适合前景和背景有明显亮度差的页面。 |
| `"adaptive"` | 在每个像素周围按局部平均灰度减去 `bias` 得到阈值，适合渐变背景。`radius` 为处理后图像的窗口半径，取 1 至 64，默认 8。`bias` 取 -64 至 64 的整数，默认 6。 |

OCR 区域至少为 32 × 32 物理像素。`zoom` 可选 1 至 3，默认 1。先放大再应用滤镜，输入接近 300 万像素时会自动限制放大倍数。识别小字时应尽量只截取文字所在区域，保存模板前确认不含私人内容。

```lua
local box = {20, 60, 300, 160}
keepScreen(true)
local info = imageStats({region=box})
log("平均灰度", info.mean, "标准差", info.stddev)
local lines = ocrEx({region=box, mode="adaptive", zoom=2, radius=12, bias=4})
keepScreen(false)
for _, line in ipairs(lines) do log("行中心", line.x, line.y) end
```

### 多倍率找图

`scales` 接收按优先级排列的 1 至 12 个倍率，各倍率范围为 0.25 至 4，默认 `{1}`。模板先经过倍率和基准分辨率换算，再按像素尺寸查找。搜索会跳过尺寸重复或放不进区域的候选，遇到第一处匹配即返回。原图和缩放后的模板分别应用同一组滤镜。使用局部或自动阈值时，模板周围的背景可能影响分割结果。希望阈值完全一致时，可传 `mode="binary"` 和固定的 `threshold`。

```lua
-- 先将图标所在区域保存一次，保留同名模板时请跳过此行
saveFilteredScreen("icon-gray.png", {region={40, 100, 90, 154}, mode="gray"})
local x, y, scale = findImageEx("icon-gray.png", {
    region={0, 0, 320, 300}, mode="gray", scales={1, 0.9, 1.1},
    similarity=90, direction="tr"
})
if scale > 0 then log("命中图标", x, y, scale) end
```

### 指定查找方向与通道偏差

`findImageEx` 和 `findMultiColorEx` 默认从左上角逐行查找。`direction` 可填 `"tl"` 左上、`"tr"` 右上、`"bl"` 左下或 `"br"` 右下。每行从指定的一侧开始，查完后向对侧的行推进。两者的 `similarity` 默认均为 90。

`findMultiColorEx` 可传空数组 `{}` 仅找主点，也可传最多 64 个 `{dx, dy, rgb[, deviation]}`。主点偏差在选项中传入。偏差以 `0xRRGGBB` 表示三个通道各自允许的最大绝对差。指定后仅覆盖该点的相似度限制，其他点仍按各自设置或默认相似度匹配。

```lua
local x, y = findMultiColorEx(0x17A093, {
    {5, 0, 0xFFFFFF, 0x020504},
    {0, -3, 0x111111}
}, {direction="br", similarity=95, deviation=0x080301})
if x >= 0 then log("找到组合", x, y) end
```

### 识别固定点阵

需要识别多个字形或整行文本时，使用 [captureGlyph 与 readGlyphs](glyphs.md) 采集、匹配和排序。下面的偏移点匹配适用于只关注几个特征点的场景。

对于尺寸、前景色和底色固定的数字，可把一个字形的每一格转为偏移点，连同底色一起验证。下例识别 3 × 5 的数字「2」，每格采样一次。把 `step` 设为实际格距，将前景和背景换成目标像素的 RGB 值。同一图案最多可用 65 个采样点，包含主点。字体大小变化或有抗锯齿效果的正文建议使用 `ocrEx`。

```lua
local rows = {"111", "001", "111", "100", "111"}
local step, ink, paper = 2, 0x101010, 0xFFFFFF
local base, offsets = nil, {}
for y, row in ipairs(rows) do
    for x = 1, #row do
        local color = row:sub(x, x) == "1" and ink or paper
        if x == 1 and y == 1 then
            base = color
        else
            offsets[#offsets+1] = {(x-1)*step, (y-1)*step, color}
        end
    end
end
local x, y = findMultiColorEx(base, offsets, {
    region={0, 0, 260, 140}, similarity=96
})
if x >= 0 then log("找到点阵 2，首格采样坐标", x, y) end
```

## 性能与失败处理

`imageStats`、`findImageEx`、`findMultiColorEx` 每次最多处理 600 万个物理像素。缩放前后的模板分别限制为 400 万像素。所有倍率共用一次搜索的时间预算。缩小查找区域通常比增加倍率更有效。

系统限制截屏频率，连续采集新帧可能需要等待。一次查找或计数的扫描阶段约有 8 秒线程 CPU 时间上限。多点校验和模板逐像素比较也有工作量限制。超限会抛出错误，不会返回错误的部分计数。应缩小搜索区域、提高相似度，或选取更有区分度的特征。只需一个结果时使用 `findColor`、`findMultiColor` 或 `findImage`，无需扫描全部结果。
