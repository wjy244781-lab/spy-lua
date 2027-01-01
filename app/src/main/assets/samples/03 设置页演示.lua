-- 演示启动设置并等待页面，适用于中文 Android。
-- 不修改系统设置。不同系统的控件名称可能不同。
if not runApp("com.android.settings") then
    log("设置应用不可用")
    return
end
sleep(800)
if waitText("显示", 3000) then
    log("打开显示页面", clickText("显示"))
else
    log("未找到“显示”，请用电脑端的控件检查器确认本机文字")
end
