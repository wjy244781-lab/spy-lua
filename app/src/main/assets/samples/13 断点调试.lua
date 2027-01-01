-- 点编辑器底部的“断点”，输入 4 后开始调试
local total = 0
for i = 1, 3 do
    total = total + i
    log("第", i, "轮，累计", total)
end
assert(total == 6)
log("已完成")
