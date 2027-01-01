-- 需要无障碍服务。在倒计时内切到要保存的页面，避开私人内容
log("三秒后截图")
sleep(3000)
if not file.exists("截图") then file.mkdir("截图") end
local path = "截图/" .. clock.format("yyyyMMdd-HHmmss") .. ".png"
file.screenshot(path)
log("截图已保存", path)
log("在工具 → 文件中查看或导出")
