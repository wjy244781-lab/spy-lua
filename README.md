# Spy Lua

用 Lua 5.4 编写手机自动化流程。Android 端可独立编辑、保存和运行，电脑端 Spy Studio 通过已授权的 ADB 连接调试。当前版本为 **1.0.0-rc4**，支持 Android 11 及以上，无需 Root。

[下载安装预览版](dist/SpyLua-preview.apk) · [电脑端压缩包](dist/SpyStudio.zip) · [与触动精灵的功能对照](docs/comparison.md) · [验收与限制](docs/verification.md)

## RC4 从示例开始

| 功能 | 试用入口 |
| --- | --- |
| [网络请求](docs/network.md) | 运行「14 网络请求」，可使用 HTTPS、发送 JSON、处理二进制和下载文件。在「工具 → 脚本联网授权」管理记住的站点 |
| [SQLite 数据库](docs/database.md) | 连续运行「15 SQLite 数据库」，查看新增编号和查询结果。在「工具 → 脚本数据库」查看表和空间 |
| [高级识图](docs/vision.md)与[点阵字库](docs/glyphs.md) | 运行 16、17 后切到测试页面。支持四方向查找、逐点偏色、多倍率模板、局部阈值、放大识字和自定义点阵 |
| [独立应用打包](docs/standalone.md) | Studio 的「··· → 导出独立应用项目」提供应用设置和构建命令。也可直接安装[独立计时器示例 APK](dist/standalone/dev.spy.demo.preview.apk) |
| 多指录制与调试 | 录制保留每指起始时间和轨迹。手机与电脑断点暂停时可以查看局部变量和调用栈 |

## 脚本工具

| 我要做什么 | 入口 |
| --- | --- |
| 把手机上的操作变成 Lua | 「工具 → 目标应用」选定应用后，点[手势录制](docs/interaction.md)，点悬浮条开始，完成后在脚本库编辑 |
| 调试一段脚本 | 打开 13 断点调试.lua，点「检查」或「断点」，填 4 再开始。可在运行页单步，右上角时钟查看历史。电脑端点击行号或按 F9 |
| 多条件查控件、一次查多个图色 | 试用 11 同帧找色、12 组合控件。参阅[固定帧与模板](docs/vision.md)和[组合控件](docs/interaction.md) |
| 给脚本增加选项 | 试用 10 高级参数，参考[表单与对话框](docs/forms.md) |
| 添加多个定时脚本 | 「工具 → 定时任务」新增[每日或按星期执行的任务](docs/scheduling.md)，可检查冲突、下次执行时间和上次跳过原因 |
| 迁移脚本和模板 | 「工具 → 脚本库备份与恢复」[导出 ZIP 或选择备份恢复](docs/backup.md)，勾选用到的 Lua 模块和图片。备份只含已选择的源码和模板 |

## 从这里开始

1. 安装 [SpyLua-preview.apk](dist/SpyLua-preview.apk)。这是独立包名的本地试用版，采用测试签名。
2. 打开 **01 欢迎.lua**，点「运行」。这个例子只打印进度，不需要无障碍权限。在「运行」页试试暂停、继续和停止。
3. 要操作手机，在「工具 → 无障碍服务」阅读说明并手动开启服务。建议设置「目标应用」并保留悬浮控制。需要通知栏中的停止按钮时再开通知权限。
4. 运行 **02 页面检查.lua**，三秒内切到允许检查的应用。返回运行页查看包名、分辨率和中心像素。**03 设置页演示.lua** 会打开系统设置，**04 屏幕识字.lua** 会把当前画面中的文字写入日志。注意避开私人页面。
5. 电脑端在 Windows 上双击 [studio/start.cmd](studio/start.cmd)，或执行 `node studio/server.mjs`。需要 Node.js 22 及以上、Android SDK Platform-Tools。USB 调试授权后，在手机「工具 → 电脑配对」生成八位码，再到电脑选设备输入。只在可信电脑使用，完成后主动断开。

<img src="docs/images/rc4-library.png" width="202" alt="脚本库"> <img src="docs/images/rc4-net.png" width="202" alt="本机测试服务授权"> <img src="docs/images/rc4-db.png" width="202" alt="脚本数据库"> <img src="docs/images/rc4-standalone.png" width="202" alt="独立计时应用">

## 无线、文件与设备工具

手机「工具」顶部提供四个入口。手机「API 速查」和电脑「函数库」都可以查找函数、参数和示例。RC2 新增 06–09，RC3 新增 10–13。升级时保留已有同名脚本。

| 入口 | 能做什么 | 从哪个脚本开始 |
| --- | --- | --- |
| [蓝牙](docs/wireless.md) | 查看状态、已配对设备、经典蓝牙与 BLE 扫描、配对、已配对设备的 RFCOMM 串口收发 | 06 无线状态、08 附近设备 |
| [Wi-Fi](docs/wireless.md) | 检测链路、扫描接入点、请求系统保存开放或 WPA2 个人网络 | 06 无线状态、08 附近设备 |
| [文件](docs/files.md) | 管理私有工作区和授权目录、读写文本与二进制、复制移动、压缩解压、保存截图 | 07 文件与 JSON、09 截图归档 |
| [更多](docs/system.md) | 设备信息、电池、网络、传感器、音量、手电筒、振动、剪贴板、通知、应用和设置 | 在 API 速查搜索 `device.` 或 `system.` |

例如，将设备状态保存到工作区，无需开启无障碍服务。运行后在「工具 → 文件」打开 `status.json`。

```lua
local status = {
    time = clock.format(),
    battery = device.battery().percent,
    network = device.network().type,
    bluetooth = bluetooth.status().state,
    wifi = wifi.status().connected
}
file.write("status.json", json.encode(status), true)
log("已记录", status.time)
```

## 自己写一个脚本

新建 `检查.lua`，在手机上运行。取消参数面板会直接退出。保持手机解锁，在倒计时内切到目标应用。

```lua
local cfg = showConfig({
    { type = "input", name = "查找文字", default = "设置" },
    { type = "switch", name = "找到后点击", default = false }
})
if not cfg then return end
local label = cfg["查找文字"]
log("请在三秒内打开目标页面")
sleep(3000)
if not waitText(label, 5000) then
    log("超时，未找到", label)
    return
end
log("已找到", label)
if cfg["找到后点击"] then
    log("点击结果", clickText(label))
end
```

优先用控件 ID、文字或描述定位。自绘页面可以用找色、模板和 OCR。不要在页面尚未就绪时连续点击。手势已经交给系统后，停止按钮可以阻止后续操作，当前手势仍可能执行到结束。

- [自动化 API 和 5 个实例](docs/automation.md) 覆盖手势、应用、控件、坐标、找色、找图、识字及失败行为。
- [脚本执行与参数面板](docs/runtime.md) 介绍日志、模块、资源限制及定时计划。
- [电脑端使用手册](studio/README.md) 介绍项目导入导出、取色、框图、录制和快捷键。
- [构建、签名和发布](docs/release.md) 包含测试流程、发布门槛和官方参考。
- [验证记录与已知限制](docs/verification.md) 区分已实际验证和还需真机验证的范围。

![Spy Studio](studio/preview.png)

## 代码目录

| 目录 | 职责 |
| --- | --- |
| `app/src/main/java/dev/spy/ui/` | 手机脚本库、编辑器、日志、设置、参数表单和文档选择器 |
| `app/src/main/java/dev/spy/runtime/` | 解释器生命周期、暂停与取消、二进制消息编解码 |
| `app/src/main/java/dev/spy/` | 应用状态、运行历史、悬浮控制、调度模型及闹钟接收 |
| `app/src/main/cpp/` | Lua 原生库、内存配额、指令钩子和 JNI |
| `app/src/main/assets/` | 运行时 Lua 接口、内置脚本、第三方许可 |
| `app/src/main/java/dev/spy/automation/` | 无障碍操作、目标校验、截图、像素匹配和 OCR |
| `app/src/main/java/dev/spy/system/` | 网络请求、站点授权、数据库、蓝牙、Wi-Fi、设备、系统确认和存储 |
| `examples/standalone/` | 独立应用的配置、主脚本与计时模块 |
| `studio/public/api/advanced.json` | 手机和电脑共用的高级函数注册与速查清单 |
| `app/src/main/java/dev/spy/storage/` | 私有文件库、文件名和内容校验、原子写入 |
| `app/src/main/java/dev/spy/studio/` | 仅限 ADB 的配对调试服务 |
| `app/src/test/`、`app/src/androidTest/` | JVM 测试及 Android 设备测试 |
| `studio/` | 本地 Web IDE、Node 桥接服务、设备联调和浏览器测试 |
| `third_party/lua/` | 官方 Lua 5.4.8 源码，实际编译列表见 Android.mk |
| `tools/`、`docs/`、`dist/` | 构建工具、文档和本次生成的交付文件 |

`Spy.kt` 协调运行状态和文件库。每次运行独占一个 Lua 状态，设备操作在后台线程串行执行。识别引擎使用 Kotlin 像素匹配和随 APK 打包的中文 ML Kit 模型。Studio 使用浏览器和 Node 内置模块，无需安装 npm 依赖。

## 数据与授权

手机端声明互联网权限。Lua 请求按脚本版本、目标应用和站点确认，可在工具页撤销。授权后脚本可以发送其能读取的数据。识字在设备上运行，Google ML Kit 可能收集诊断和使用统计，详见[应用内隐私与权限说明](app/src/main/assets/privacy.txt)。

脚本、模板和数据库保存在应用私有空间。同一安装中的脚本可按库名访问数据库。脚本 ZIP 仅包含选择的源码和模板。控制台日志存放在进程内，运行历史默认保存最近 50 条摘要，可关闭并清空。配对期间电脑可查看画面、断点变量、读写脚本、导入模板和执行代码。浏览器将项目保存在 IndexedDB。卸载前请导出需要保留的内容。

预览版、调试版和正式版的包名各自独立，数据不会自动迁移。只运行经过核对的脚本。目标应用限制用于界面操作、截图和应用查询，不能隔离不同脚本的文件或设备权限。已配对电脑下发的脚本也可使用已授予的权限。共享目录建议选择专用子目录，默认只读，需要写入才勾选允许修改。手动撤销授权前先停止正在使用该目录的脚本。
