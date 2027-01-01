# 蓝牙与 Wi-Fi 脚本

先在手机的「工具 → 蓝牙」或「工具 → Wi-Fi」查看权限，按需开启。运行无线脚本不需要 Root。下面的接口通过 Android 公开 API 工作，用户可以随时在系统中撤销授权。

## 先检查能否使用

```lua
local bt = bluetooth.status()
log("蓝牙", bt.state, "BLE", bt.bleSupported)
local net = wifi.status()
log("Wi-Fi 开关", net.enabled, "已连接", net.connected)
if not net.canScan then
    log("扫描需要 Wi-Fi 已打开，且已授予精确位置并打开系统定位")
end
```

| 场景 | 条件 |
| --- | --- |
| 蓝牙状态 | 无硬件或未授权也可调用。未取得权限时，受限字段会使用空值或 false，请先看 `state`。 |
| Android 12 及以上的蓝牙 | 在「工具 → 蓝牙」允许「附近设备」。使用蓝牙扫描时不会推算位置，按系统规则部分 BLE 信标可能会被滤除。 |
| Android 11 的蓝牙扫描 | 授予精确位置，且系统定位开关已打开。 |
| Wi-Fi 扫描与详细网络标识 | 授予精确位置并打开系统定位。Wi-Fi 接入点可能透露所在位置，仅在需要时授权，并保持 Spy Lua 在前台。 |
| 系统页面或确认弹窗 | 从 Spy Lua 前台发起，按照手机提示操作。启用蓝牙、配对、保存网络、打开串口均不能由脚本静默代替用户确认。 |

关闭无线功能请调用 `bluetooth.settings()` 或 `wifi.settings()` 并操作系统开关。两个函数返回设置页面是否成功打开。权限不足、参数不合法、硬件不可用或通信失败会产生 Lua 错误，可以使用 `pcall` 处理。本文的可选参数用方括号标记，时间单位为毫秒。

## 蓝牙状态、扫描与配对

| 接口 | 行为 |
| --- | --- |
| `bluetooth.status()` | 返回 `supported`、`bleSupported`、`enabled`、`state`、`name`、`canConnect`、`canScan`、`discovering`、`connected`、`serialConnected`。 |
| `bluetooth.requestEnable()` | 已开启时直接成功，否则请用户在系统弹窗中确认。返回 `ok, reason`，可能为 `enabled`、`cancelled`、`failed`。 |
| `bluetooth.paired()` | 列出系统当前已配对的设备，蓝牙需已开启。已配对的设备可能处于离线状态。 |
| `bluetooth.scan([ms])` | 经典设备发现，默认 12000，允许 500 至 30000。系统已在发现设备时请等上一轮结束。 |
| `bluetooth.bleScan([ms])` | 低功耗蓝牙发现，默认 5000，允许 500 至 30000。只读取广播中可用的标识和信号等概况。 |
| `bluetooth.pair(address[, ms])` | 已配对时返回 `true, "alreadyPaired"`。其他设备需先确认地址，再按系统提示操作。默认等候 30000，允许 1000 至 120000。返回 `ok, reason`，还可能为 `paired`、`cancelled`、`failed`、`timeout`。超时或停止脚本后，系统可能仍在配对，可在蓝牙设置里检查。 |

`state` 的值为 `unsupported`、`permissionRequired`、`off`、`turningOn`、`on` 或 `turningOff`。蓝牙的 `canConnect` 和 `canScan` 表示权限条件，实际使用还需 `enabled`。连接指示 `connected` 只覆盖系统耳机、A2DP 和本脚本串口，无法代表所有应用的 BLE 连接。手机名称不可读时 `name` 为空字符串。

蓝牙列表每一项含 `name`、`address`、`type`（`classic`、`ble`、`dual`、`unknown`）、`paired` 和 `rssi`。扫描以地址去重，同一地址保留信号最强的观测值，按强度降序返回，最多保留 256 个不同地址。没读到信号或直接查询已配对设备时 `rssi` 用 -127 表示。BLE 地址可能变化，不宜长期当作身份标识。

```lua
local bt = bluetooth.status()
if not bt.supported or not bt.canConnect then
    log("请检查蓝牙支持和附近设备权限")
    return
end
if not bt.enabled then
    local ok, why = bluetooth.requestEnable()
    if not ok then log(why) return end
end
for _, item in ipairs(bluetooth.paired()) do
    log(item.name, item.type)
end
if bt.bleSupported and bt.canScan then
    for _, item in ipairs(bluetooth.bleScan(3500)) do
        log(item.name, item.rssi, item.paired)
    end
end
```

## 蓝牙串口

仅适用于**已配对且支持安全 RFCOMM 的经典蓝牙设备**。请核对设备说明书、服务 UUID 和通信协议。连接前会显示地址与服务 UUID，只有手机用户确认后才能建立本次连接。一个脚本同时只能持有一个串口，脚本结束或中止时自动关闭。串口不是 BLE GATT，也不负责连接耳机音频。

| 接口 | 行为 |
| --- | --- |
| `bluetooth.serialOpen(address[, uuid[, ms]])` | 成功返回 true，用户拒绝返回 false。默认标准 SPP 服务 UUID `00001101-0000-1000-8000-00805f9b34fb`，超时默认 12000。 |
| `bluetooth.serialWrite(textOrBytes[, ms])` | 发出 UTF-8 文本或字节数组，返回写入的字节数。非空文本至多 8192 字节。Lua 桥接单个数组至多 1024 个元素，每个为 0 到 255 的整数。不会自动补换行。 |
| `bluetooth.serialRead([maxBytes[, ms]])` | 等待首批数据，返回 `text, bytes`。读取上限默认 1024，允许 1 至 8192。文本按 UTF-8 解码，若单个字符被拆在多次读取间，需在 Lua 中按原始字节拼接后解码。 |
| `bluetooth.serialClose()` | 主动关闭，成功返回 true；没有打开的连接时返回 false。 |

读写超时默认 5000，所有串口超时均为 500 至 30000。I/O 失败或超时会关闭当前连接，需重新确认连接。请根据设备协议确定消息边界。下面示例只读取数据，适合主动上报数据的传感器。

```lua
local cfg = showConfig({{name="已配对设备的地址", type="input"}})
if not cfg then return end
if not bluetooth.serialOpen(cfg["已配对设备的地址"]) then return end
local ok, text, bytes = pcall(bluetooth.serialRead, 256, 3000)
bluetooth.serialClose()
if ok then
    log("收到字节数", #bytes)
else
    log("读取未完成", text)
end
```

## Wi-Fi 状态、扫描与添加

| 接口 | 行为 |
| --- | --- |
| `wifi.status()` | 返回 `supported`、`enabled`、`connected`、`ssid`、`bssid`、`rssi`、`frequency`、`linkSpeed`、`canScan`、`permissionGranted`、`locationEnabled`。 |
| `wifi.scan([ms])` | 默认 10000，允许 500 至 30000。返回 `rows, fresh`，列表项含 `ssid`、`bssid`、`rssi`、`frequency` 及 `capabilities`。按 BSSID 去重并按信号降序返回，最多 256 项。 |
| `wifi.add(ssid[, password])` | 在系统设置中请求保存一个开放网络或 WPA2 个人网络。网络名称为 1 至 32 个 UTF-8 字节，密码为空表示开放网络，WPA2 口令为 8 至 63 个可打印 ASCII 字符。 |
| `wifi.connect(ssid[, password])` | 与 `wifi.add` 行为相同，用户确认保存后由系统决定何时连接。 |
| `wifi.settings()` | 打开系统 Wi-Fi 设置，可用于切换网络、添加企业网络或手动输入密码。 |

添加网络返回 `ok, reason`，原因包括 `added`、`alreadySaved`、`cancelled` 和 `failed`。返回成功表示配置已经保存或已存在。确认实际连接时请查看系统设置或读取 `wifi.status().ssid`。不要把真实密码硬编码到脚本、保存进项目或输出到日志。需要输入口令时，优先让用户在系统 Wi-Fi 设置中操作。

蓝牙开启或添加网络返回 `cancelled` 表示系统未确认操作成功。用户取消和部分系统错误都会触发这个结果。请重新检查开关或连接状态，避免自动重复请求。

`connected` 反映 Wi-Fi 链路，不代表互联网可用。信号单位 dBm，频率 MHz，连接速率 Mbps。权限不足、系统隐藏信息或没有连接时，标识可能为空字符串，信号为 -127，频率和连接速率为 -1。`fresh` 为 true 表示收到了本轮扫描结果更新，系统限频、扫描失败或等待超时时可能返回缓存和 false。请勿高频循环扫描。

```lua
local status = wifi.status()
if not status.canScan then
    log("请先检查 Wi-Fi 开关、精确位置权限和系统定位")
    return
end
local rows, fresh = wifi.scan(8000)
log(fresh and "本轮更新" or "缓存", #rows)
for i, row in ipairs(rows) do
    log(i, row.frequency, row.rssi)
end
```

Android 平台约束可参阅 [蓝牙权限](https://developer.android.com/develop/connectivity/bluetooth/bt-permissions)、[蓝牙连接](https://developer.android.com/develop/connectivity/bluetooth/connect-bluetooth-devices)、[BLE 发现](https://developer.android.com/develop/connectivity/bluetooth/ble/find-ble-devices)、[Wi-Fi 扫描规则](https://developer.android.com/develop/connectivity/wifi/wifi-scan)和[保存无线网络](https://developer.android.com/develop/connectivity/wifi/wifi-save-network-passpoint-config)。
