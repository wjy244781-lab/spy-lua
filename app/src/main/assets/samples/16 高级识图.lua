-- 切换到允许截取的测试页面。本例只分析画面，不写文件，不输出文字内容。
sleep(3000)
local w, h = getScreenSize()
local region = {0, 0, math.min(520, w), math.min(360, h)}
keepScreen(true)
local ok, message = pcall(function()
    local info = imageStats({region=region})
    log("灰度均值", info.mean, "对比度", info.stddev, "自动阈值", info.threshold)
    local color = getColor(region[3]-1, region[4]-1)
    local x, y = findMultiColorEx(color, {}, {
        region=region, direction="br", deviation=0x060604
    })
    log("右下起第一个近似点", x, y)
    local lines = ocrEx({region=region, mode="adaptive", radius=12, bias=6, zoom=2})
    log("识别行数", #lines)
end)
keepScreen(false)
if not ok then error(message) end
