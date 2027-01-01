-- 扫描当前应用画面，结果只留在运行日志。
log("请在三秒内切到要识别的页面")
sleep(3000)
local lines = ocr()
for _, item in ipairs(lines) do
    log(item.text, item.x, item.y)
end
log("识别行数", #lines)
