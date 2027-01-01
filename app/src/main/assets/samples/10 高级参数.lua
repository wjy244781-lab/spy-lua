-- 选择巡检项目，可勾选保存配置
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
