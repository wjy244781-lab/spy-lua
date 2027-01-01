# Lua 网络请求

打开手机中的 **14 网络请求.lua**，输入 HTTPS 地址。首次请求时，将应用保持在前台，核对弹窗中显示的脚本、协议、主机和端口。电脑端执行的请求同样从手机发出。

- **允许本次**仅适用于当前运行的这个脚本版本和站点。
- **记住版本**适合定时任务。先用相同的目标应用、脚本名、源码及模块加载顺序在前台运行一次。授权会覆盖该站点的所有路径、查询参数和请求方法。每次加载新的 Lua 模块后，授权会按已加载的模块重新计算。修改主脚本或模块后需重新确认。
- **拒绝**会阻止请求，同一次运行中该版本再次请求同一站点时会直接失败。后台缺少授权时会报错，可用 `pcall` 处理。
- 在「工具 → 脚本联网授权」可以按脚本、版本摘要和站点撤销，也可以全部清空。最多记住 100 项。本机只保存授权摘要和显示信息。授权后，脚本能发送其可读取的数据，运行前请检查源码和模块。
- 独立项目需要在[打包配置](standalone.md)开启 `network`。关闭后 APK 移除 INTERNET 权限，仍可用 `http.encode`。

## 接口

| 调用 | 行为 |
| --- | --- |
| `http.get(url[, options])` | 请求文本或 Base64 数据 |
| `http.post(url, text[, options])` | 提交 UTF-8 文本，JSON 需显式编码并指定 Content-Type |
| `http.request(url[, options])` | 可用 `method` 指定 GET、HEAD、POST、PUT、PATCH 或 DELETE。默认 GET。`body` 为文本，`bodyBase64` 为二进制内容的 Base64 表示，两者选一。GET 和 HEAD 禁止带请求体 |
| `http.download(url, path[, options])` | GET 成功后保存到[文件工作区](files.md)，支持已授权的可写 `shared:/` 路径。默认拒绝同名文件，确认需要覆盖时传 `overwrite=true` |
| `http.encode(text)` | 将一个查询参数或路径片段按 UTF-8 百分号编码。空格变为 `%20` |

网络调用返回表，`status` 是 HTTP 状态码，`ok` 表示 200～299，`headers` 的键为小写，`size` 是读取到的正文原始字节数。下载成功时返回 `path`，其他情况返回 `body`。遇到 3xx 会直接返回响应，脚本可检查 `headers.location`，再按需要请求另一个地址。4xx 和 5xx 返回状态与错误正文。授权、证书、连接、超时、输入和存储异常会产生 Lua 错误。

公共选项有 `headers` 和 `timeout`。超时默认 10000 毫秒，可设为 250～60000。请求头接受 32 个以内的 ASCII 名称与值，合计最多 16 KiB。Host、Content-Length 和连接控制等字段由客户端管理。除下载外，可以传 `base64=true` 取回二进制响应。

```lua
local query = http.encode("今日 记录")
local ok, res = pcall(http.get, "https://example.com/?q=" .. query, {
    timeout=8000, headers={Accept="text/html"}
})
if not ok then
    log("请求失败", res)
elseif res.ok then
    log("内容类型", res.headers["content-type"], "长度", res.size)
else
    log("HTTP", res.status)
end
```

将下面的示例地址替换成接收测试 JSON 的服务。

```lua
local payload = json.encode({event="demo", count=1})
local result = http.post("https://example.com/api/events", payload, {
    headers={["Content-Type"]="application/json; charset=utf-8"}
})
if result.ok and result.size > 0 then
    local parsed, body = pcall(json.decode, result.body)
    if parsed then log("已收到 JSON", type(body)) end
end
```

## 范围与错误处理

- 远程站点使用系统验证的 HTTPS。本机明文调试仅限 `http://127.0.0.1:端口/`。地址上限 4096 个 ASCII 字符，不支持嵌入用户名、密码和片段。
- 普通响应和错误正文最多 256 KiB，成功下载最多 8 MiB。文本按 UTF-8 读取。Lua 桥接的单个输入字符串最多 256 KiB，Base64 字符串也受此限制。
- 停止脚本会结束本次等待。已经发往服务端的写入仍可能生效。对写入操作做重试时，应先核实服务端结果，或用服务提供的幂等请求标识。暂停期间网络超时时钟继续运行。
- 授权仅作用于 Lua 请求。识字模型在设备上处理画面，SDK 诊断与统计参阅 [Google ML Kit 数据披露](https://developers.google.com/ml-kit/android-data-disclosure)及[应用说明](../app/src/main/assets/privacy.txt)。
