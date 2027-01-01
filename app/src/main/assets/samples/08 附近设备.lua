-- 请保持 Spy Lua 在前台。运行前在工具中授予相应权限。
local cfg = showConfig({
    {type="switch", name="扫描 BLE", default=true},
    {type="switch", name="扫描 Wi-Fi", default=false}
})
if not cfg then return end
if cfg["扫描 BLE"] then
    local ok, results = pcall(bluetooth.bleScan, 5000)
    if ok then log("发现 BLE 设备数", #results) else log("蓝牙", results) end
end
if cfg["扫描 Wi-Fi"] then
    local ok, results, fresh = pcall(wifi.scan, 10000)
    if ok then
        log("发现 Wi-Fi 数", #results, fresh and "本次扫描" or "系统缓存")
    else
        log("Wi-Fi", results)
    end
end
