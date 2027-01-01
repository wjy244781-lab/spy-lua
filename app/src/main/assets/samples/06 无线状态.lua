-- 只读状态，不配对、不切换系统设置
local bt = bluetooth.status()
local wifiInfo = wifi.status()
local net = device.network()
log("蓝牙状态", bt.state, "支持 BLE", bt.bleSupported)
log("Wi-Fi 已开启", wifiInfo.enabled, "已连接", wifiInfo.connected)
log("当前网络", net.type, "系统验证可用", net.validated)
if bt.canConnect and bt.enabled then
    log("已配对设备数", #bluetooth.paired())
end
if not wifiInfo.canScan then
    log("扫描前请在工具页检查 Wi-Fi 权限与位置开关")
end
