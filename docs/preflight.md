# 发布产物校验

在项目根目录用 Windows PowerShell 5.1 或 PowerShell 7 执行。需要 JDK 17 或 21、Android SDK Build Tools 35.0.0 或更高稳定版。可通过 `JAVA_HOME`、`ANDROID_HOME` 或 `ANDROID_SDK_ROOT` 指定安装位置。

```powershell
.\tools\build.ps1
.\tools\verify.ps1
```

第一条命令在写入 `dist/SHA256SUMS.txt` 后自动执行完整校验。第二条可以单独重验，无需重新构建。脚本只读产物，不连接手机，不上传文件。校验通过时退出码为 0，出现错误时抛出异常，使用 `powershell.exe -File` 或 `pwsh -File` 调用会返回非零退出码。

## 检查项目

- 校验清单须包含且仅包含预览 APK、同一签名状态的正式 APK 和 AAB，以及 SpyStudio.zip 的 SHA-256。目录中其他构建遗留的文件不属于本次交付。
- 验证两个 APK 的包名、版本对应关系、最低和目标 SDK、不可调试标记和权限白名单。主应用要求 INTERNET，独立打包按项目配置检查。通用存储权限等白名单外权限会使检查失败。执行 `zipalign -c -P 16 4` 检查 APK 内文件对齐。
- 用 `apksigner verify` 验证预览版签名。正式包标为已签名时验证正式 APK，拒绝调试证书或与预览版共用的证书。用 JDK 的 `jarsigner` 验证 AAB，核对签名元数据，并通过 `keytool` 比较正式 APK 和 AAB 的证书 SHA-256。未签名交付物会检查其未签名状态。
- 检查归档路径、关键文件、四种 ABI 的 Lua 和 OCR 原生库、中文 OCR 模型及示例。完整校验还将两个 APK 的版本与 `app/build.gradle` 对照，按内容校验 APK 和 AAB 内的应用资源、API 目录以及 Studio 压缩包中的项目文件。

## 正式发布和历史包

按[签名说明](release.md)配置密钥后执行 `.\tools\build.ps1 -RequireSigning`。发布环节可再运行 `.\tools\verify.ps1 -RequireSigning`，缺少正式签名会立即失败。独立验证只需公开证书和已有产物，无需私钥。请把输出的正式证书指纹与发布方留存的可信指纹比对。

若只复核以前版本的产物，使用 `.\tools\verify.ps1 -ArchiveOnly`。此模式跳过当前工作区的源码文件和 Gradle 版本对照，仍执行包间版本、签名状态、权限、对齐、归档结构及校验和检查。构建流程始终使用完整校验。

校验清单需要来自可信渠道。自动校验无法代替发布方身份核验、真机安装与升级测试、16 KiB 页大小设备实测和渠道审核。
