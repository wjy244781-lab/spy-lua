# 脚本独立打包

用 Windows PowerShell 在 Spy Lua 源码根目录执行打包命令。构建机使用 Node.js 22+、Android SDK、NDK 和 JDK，详见[构建环境](release.md)。安装后的应用自带 Lua 运行时和项目文件，可在 Android 11 及以上独立运行。启动后进入项目首页，用户点击「运行」或设置定时任务后才执行脚本。

## 先体验计时示例

```powershell
.\tools\package.ps1 -Project .\examples\standalone -CheckOnly
.\tools\package.ps1 -Project .\examples\standalone
```

安装 [dev.spy.demo.preview.apk](../dist/standalone/dev.spy.demo.preview.apk)，打开「本机计时」并点「运行」。[主脚本](../examples/standalone/main.lua)会调用[计时模块](../examples/standalone/modules/timer.lua)，每秒输出一次剩余时间，最后在「工具 → 文件」的私有工作区追加 `timer.jsonl`。手动运行这个示例只需要打开应用。该示例的 APK 已移除互联网权限。

## 从 Spy Studio 导出

1. 打开要分发的脚本，在编辑器的「···」菜单选择「导出独立应用项目」。填写包名、标题、版本及首页说明，按需启用网络请求。
2. 「保存并导出」会下载含应用配置的 `.spy.json`。将文件放到源码根目录，复制向导给出的命令。例如文件名为 `com.example.timer.spy.json` 时，执行以下命令。

```powershell
.\tools\package.ps1 -Project .\com.example.timer.spy.json
```

也可直接传入带引号的绝对路径。单文件模式只打包导出文件中的主脚本和图片。若脚本使用 `require` 加载额外模块，或需要定制图标、隐私说明，请使用目录模式。普通「导出项目」生成的 `.spy.json` 可作为目录中的 `main.spy.json` 使用。

## 目录项目

复制[示例项目](../examples/standalone/)后修改 [app.json](../examples/standalone/app.json)。下面的结构包含所有支持的输入。

```text
my-app/
  app.json
  main.lua            或 main.spy.json，二选一
  modules/
    timer.lua         可用 require("timer") 加载
  templates/
    button.png        可用 findImage("button.png") 查找
  icon.png            可选，正方形 PNG
  privacy.txt         可选，提供具体项目的数据用途、责任方和联系方式
```

```json
{
  "applicationId": "com.example.timer",
  "name": "专注计时",
  "description": "倒计时完成后，把本次记录写入应用私有工作区。",
  "versionCode": 1,
  "versionName": "1.0.0",
  "network": false
}
```

- `applicationId` 使用自己的反向域名，至少两段，最长 120 个字符。每段以小写英文字母开头，后续可用小写英文字母、数字和下划线。保留 `android`、`dev.spy.lua` 及其子包名，以及末尾的 `.debug`、`.preview`。
- `name` 为 1–40 个字符，`description` 为 1–600 字。应用首页和系统无障碍服务会显示项目名。
- 升级时沿用正式包名和签名，递增整数 `versionCode`。`versionName` 以数字开头，最长 48 个字符。用户工作区、数据库和参数配置按应用包名隔离。更新后读取新版脚本和模板，原有计划仍指向 `main.lua`。
- `network` 缺省为 `false`。设为 `true` 后脚本按来源站点申请授权。此时文字识别 SDK 也可能单独发送设备、应用、性能等诊断数据，详情见 [Google ML Kit 数据说明](https://developers.google.com/ml-kit/android-data-disclosure)。`privacy.txt` 的内容会加入工具页的权限与隐私说明。
- 源文件使用 UTF-8，每份 Lua 至多 256 KiB。目录中的模块和模板各最多 100 个，均为平铺文件。PNG 每张最多 2 MiB、400 万像素，边长最多 8192。Studio 项目内的模板沿用编辑器的限制。资源总量上限为 32 MiB。
- 目录打包始终以 `app.json` 为准。主脚本在包内统一称为 `main.lua`，内置模块和模板为只读。脚本可另存其他名称的模板。APK 中保留 Lua 源码，分发前检查项目文件中的令牌、密码及个人数据。

## 交付与验收

```powershell
.\tools\package.ps1 -Project .\my-app -Release
.\tools\package.ps1 -Project .\my-app -RequireSigning
```

| 参数 | 行为 |
| --- | --- |
| `-CheckOnly` | 检查配置、路径、文件名冲突、大小、编码和 PNG 解码，并在本机有 Lua 5.4 编译器或 Visual C++ Build Tools 时执行语法检查 |
| 默认 | 输出测试签名的 `<包名>.preview.apk`，安装包名带 `.preview` |
| `-Release` | 输出 `<包名>.release-signed.apk` 和 `.aab`。未配置密钥时生成 `release-unsigned` 文件，需另行签名才能分发 |
| `-RequireSigning` | 执行正式构建并要求完整的[签名环境变量](release.md)，缺少任何一项都会停止 |
| `-Online` | 从正常的 Gradle 仓库获取依赖，适合首次构建或补充缓存 |

产物和对应的 `.sha256` 清单位于 `dist/standalone/`。工具会核对包名、版本、网络权限、APK 对齐和项目资产摘要，检查预览及已签名构建的签名。可执行 `node --test tools/package-project.test.mjs` 回归检查不同导入形式。

本机安装了 Visual C++ Build Tools 时，打包器会从随项目附带的 Lua 5.4 源码构建临时 `luac.exe`，逐个执行 `luac -p`。也可将现成的 Lua 5.4 编译器放入 PATH。缺少两者时会提示跳过语法检查。语法检查仅解析源码，打包完成后还需要运行应用验证实际模块依赖、权限流程、定时任务与目标设备。正式分发前请按[发布说明](release.md)核对签名及渠道所需资料。
