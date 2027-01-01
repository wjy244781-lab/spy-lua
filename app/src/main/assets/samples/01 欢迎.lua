-- 第一个脚本不操作手机，可直接运行。
-- 试试修改次数，或从运行页暂停、继续和停止。
local count = 5
log("你好，Spy Lua", _VERSION)
for i = 1, count do
    log(string.format("第 %d 次运行，共 %d 次", i, count))
    sleep(1000)
end
log("执行成功")
