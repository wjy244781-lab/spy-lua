-- 仅查看页面信息。运行后在三秒内切到要检查的应用。
log("请切换目标页面")
sleep(3000)
local width, height = getScreenSize()
log("当前应用", currentPackage())
log("屏幕宽高", width, height)
local x, y = width // 2, height // 2
log(string.format("中心点颜色 #%06X", getColor(x, y)))
if existsText("设置") then
    log("页面上有“设置”控件")
end
