-- 运行后切换到目标页面，避免私人信息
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
