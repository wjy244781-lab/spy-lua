local timer = require("timer")

timer.countdown(3)
local record = { seconds = 3, finished = clock.format() }
file.append("timer.jsonl", json.encode(record) .. "\n")
log("计时完成，已写入 timer.jsonl")
