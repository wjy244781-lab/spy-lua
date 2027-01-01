# 设备与系统 API

在手机「工具 → 更多」检查权限和设备能力。读取基本设备状态、计算时间和处理 JSON 都无需开启无障碍服务。涉及系统页面或剪贴板的调用请让 Spy Lua 保持前台。接口出错时会报告原因并停止当前脚本。用 `pcall` 可以自行处理缺少硬件、权限不足或超时。

## 示例：电量充足且网络可用时记录任务

```lua
local power = device.battery()
local net = device.network()
if not power.charging and power.percent < 20 then
    log("电量不足或未知，跳过任务")
    return
end
if not net.validated or net.metered then
    log("请检查当前网络")
    return
end

local row = {time=clock.now(), battery=power.percent, network=net.type}
file.append("tasks.jsonl", json.encode(row) .. "\n")
if not system.notify("检查完成", "已追加到 tasks.jsonl") then
    log("记录成功，未发送通知")
end
```

## 设备与传感器

| 调用 | 返回与行为 |
| --- | --- |
| `device.info()` | `brand`、`manufacturer`、`model`、`android`、`sdk`、`abi`、`language`、`density`、`interactive` 和 `locked`。最后两项为是否处于交互状态、是否显示锁屏。 |
| `device.battery()` | 电量 `percent`、正在充电 `charging`、已接入电源 `plugged`、省电模式 `powerSave`、电压 `voltageMv`、可选温度 `temperatureC`。电量或电压未知时返回 -1。 |
| `device.network()` | 默认网络的 `type`、是否存在 `connected`、系统是否验证可上网 `validated`、是否按用量计费 `metered`。类型有 `wifi`、`cellular`、`ethernet`、`vpn`、`bluetooth`、`other`、`none`。仅检查状态，不发送网络请求。 |
| `device.storage()` | 私有区所在分区的 `totalBytes` 和 `availableBytes`。 |
| `device.sensors()` | 最多 256 项，每项含 `name`、类型编号 `type`、类型字符串 `id`、脚本是否支持此类型 `readable`。 |
| `device.sensor(type[, ms])` | 读该类型默认传感器的一次采样。返回 `type`、`values` 数组、`accuracy`。默认等待 2000 毫秒，允许 100–10000 毫秒。支持加速度、陀螺仪、磁场、重力、光线、距离、气压、环境温度、相对湿度和旋转矢量，视机型而定。 |
| `device.vibrate(ms)` | 振动 1–5000 毫秒，无振动器返回 false。系统可能限制振动。 |
| `device.torch(enabled)` | 使用布尔值开关本脚本的手电筒，需要相机权限。没有可用闪光灯或并未开启就请求关闭时返回 false，脚本结束时尝试自动关闭。 |
| `device.mediaVolume()` | 返回当前媒体音量档位 `level`、范围 `min`、`max` 和是否固定 `fixed`。 |
| `device.setMediaVolume(level)` | 设置范围内的整数档位并返回新的音量信息。结束脚本后保持该档位。 |

```lua
local ok, data = pcall(device.sensor, 1, 2000)
if ok then
    log("加速度", table.unpack(data.values))
else
    log("未读到加速度", data)
end
```

## 应用、权限与提示

- `system.permissions()` 返回布尔字段 `camera`、`location`、`notifications`、`bluetoothScan`、`bluetoothConnect`、`sharedFolder`、`sharedWritable`、`accessibility`。精确位置授权与系统定位开关分别检查，扫描前还要调用 [wifi.status 或 bluetooth.status](wireless.md)。
- `system.panel(name)` 打开系统面板或设置页，支持 `wifi`、`internet`、`bluetooth`、`location`、`volume`、`battery`、`display`、`storage`、`nfc`。设备找不到对应页面会返回 false。页面打开成功后需要用户自行操作。
- `app.list()` 列出有桌面入口且对本应用可见的应用，最多 1000 项，含 `packageName` 和 `label`。`app.info(packageName)` 返回 `visible` 和包名，可见时还包含版本 `versionName`、`versionCode`、名称及 `launchable`。不可见时无法判断是否安装。`app.settings([packageName])` 打开详情页，省略包名时选 Spy Lua。设置了目标应用后，上述三项都受其限制。
- `system.toast(text)` 每两秒最多显示一次短提示，长度上限 160。`system.notify(title, text)` 更新一条脚本消息，每秒最多一次，标题上限 80，正文上限 512。权限未开、通知渠道关闭或过快重复发送时返回 false。`system.clearNotification()` 移除脚本消息，保留运行控制通知。
- `clipboard.write(text)` 在前台写入文本。`clipboard.read()` 每次弹窗确认，返回 `text, allowed`。取消返回空字符串和 false。仅读取第一项纯文本，长度上限 65536。避免在剪贴板中放置口令、验证码等敏感内容。

## 时间和 JSON

- `clock.now()` 获取 Unix 毫秒时间戳。`clock.elapsed()` 获取自开机以来的毫秒数，适合计算耗时。`clock.format([pattern[, timestamp]])` 按手机时区显示时间，默认使用当前时刻和 `yyyy-MM-dd HH:mm:ss`。格式采用 Java DateTimeFormatter 规则，最长 100 字符，不接受 `p`。
- `json.encode(value)` 和 `json.decode(text)` 在 Lua 和 JSON 之间转换。布尔值、有限数字、字符串、连续正整数下标的数组和字符串键的对象均可使用。空表默认编码为数组，用 `json.object()` 显式创建空对象，使用 `json.null` 表示 JSON 空值。
- JSON 文本最多 256 KiB，解码最多嵌套 16 层，每个数组或对象最多 1024 项，不接受重复键、循环引用、混合键或稀疏数组。数值超出有符号 64 位整数范围时可能丢失精度，长编号建议存成字符串。

```lua
local value = json.decode('{"rows":[1,null,3],"options":{}}')
assert(value.rows[2] == json.null)
value.updated = clock.format("yyyy-MM-dd", clock.now())
file.write("result.json", json.encode(value), true)
```

可在「工具 → 文件」中打开结果。更多示例见[文件手册](files.md)。
