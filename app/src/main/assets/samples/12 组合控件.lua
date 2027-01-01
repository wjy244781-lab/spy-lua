-- 只读检查，三秒内切到测试页面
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
