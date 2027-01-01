-- 保持 Spy Lua 在前台运行此示例
local cfg = showConfig({
    {type="input", name="次数", default="3"},
    {type="switch", name="打印进度", default=true}
})
if not cfg then
    log("已取消")
    return
end
local count = tonumber(cfg["次数"])
assert(count and count % 1 == 0 and count >= 1 and count <= 30, "请输入 1 到 30 的整数")
for i = 1, count do
    if cfg["打印进度"] then log("进度", i, "/", count) end
    sleep(500)
end
log("任务已完成")
