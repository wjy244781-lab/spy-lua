-- 3 秒内打开系统设置等非私人页面。自动采集一个小图形，复用同一帧验证坐标。
sleep(3000)
local w, h = getScreenSize()
local right, bottom = math.min(w, 480), math.min(h, 320)
keepScreen(true)
local best, threshold, contrast = nil, 127, 0
for y = 0, bottom - 32, 32 do
    for x = 0, right - 32, 32 do
        local region = {x, y, x + 32, y + 32}
        local stat = imageStats({region=region})
        if stat.stddev > contrast then
            best, threshold, contrast = region, stat.threshold, stat.stddev
        end
    end
    if contrast > 60 then break end
end
if not best or contrast < 5 then
    keepScreen(false)
    log("左上角区域缺少明显图形，请切换到有文字或图标的页面")
    return
end
local rows, mixed = captureGlyph({region=best, threshold=threshold})
assert(mixed, "采集区域需要前景和背景")
local dict = {{text="样本", rows=rows}}
local text, hits, more = readGlyphs(dict, {
    region={0, 0, right, bottom}, threshold=threshold, maxErrors=0, limit=100
})
keepScreen(false)
log("点阵匹配数", #hits, "还有更多", more)
for _, hit in ipairs(hits) do
    log(hit.text, "中心", hit.x, hit.y, "误差", hit.errors)
end
