# 构建、签名与发布

## 版本及交付物

| 文件 | 用途 |
| --- | --- |
| [SpyLua-preview.apk](../dist/SpyLua-preview.apk) | 可直接安装，包名 `dev.spy.lua.preview`，不允许调试，使用本机 Android 测试证书 |
| [SpyStudio.zip](../dist/SpyStudio.zip) | 电脑端，解压后打开 `studio/start.cmd` 或运行 `node studio/server.mjs` |
| [SpyLua-release-unsigned.apk](../dist/SpyLua-release-unsigned.apk) | 正式构建，包名 `dev.spy.lua`，尚未签名，不可以直接安装 |
| [SpyLua-release-unsigned.aab](../dist/SpyLua-release-unsigned.aab) | 未签名的 Android App Bundle，正式分发前需配置上传密钥 |
| [SHA256SUMS.txt](../dist/SHA256SUMS.txt) | 本次四个产物的 SHA-256 |

手机与电脑可以分别使用。生成的正式版文件在 `dist` 目录，调试 APK 和报告在 `app/build`。预览版与正式版不能共享脚本库，迁移请使用导入导出。

## 开发环境

- JDK 17 或 21、Android SDK Platform 36、Build Tools 35.0.0 和 Platform-Tools。
- NDK r28c（28.2.13676358）。安装到 SDK 的标准 NDK 目录，或用 `SPY_NDK` 指定目录。本机另有 `.local/android-ndk-r28c` 可直接复用。
- 项目附 Gradle 8.13 Wrapper，插件为 AGP 8.13.1 和 Kotlin 2.0.21。官方 Lua 5.4.8 源码随项目提供，Android.mk 仅编译所需库。
- Studio 使用 Node.js 22 及以上和现代浏览器。本机使用 Node.js 24。本项目无需 npm install。

在 Windows PowerShell 中从根目录运行。脚本优先使用环境变量指定的 JDK 和 SDK。若本地存在此次构建保存的 `.local/m2`，默认离线运行。其他机器首次构建需要联网下载 Gradle 及依赖。

```powershell
.\tools\build.ps1
```

使用 `-Online` 可跳过本地仓库走常规 Google Maven 和 Maven Central。Android Studio 直接打开根目录，按需设置 SDK 与 Gradle JDK。在其他系统也可单独运行以下命令。

```sh
./gradlew app:assemblePreview app:testDebugUnitTest app:lintDebug
./gradlew app:assembleRelease app:bundleRelease
node --test studio/test/*.test.mjs
```

原生构建包含 arm64-v8a、armeabi-v7a、x86_64 和 x86。资源较大的部分来自随包的中文 OCR 模型。构建采用 ndk-build，兼容 16 KiB 页对齐。构建输入不包含临时目录、测试手机数据和签名私钥。

## 正式签名

发布前先确认应用名称、正式包名、版本、分发渠道和签名归属。目前版本名为 `1.0.0-rc4`，版本号为 4，修改位置在 `app/build.gradle`。独立应用的发布身份单独设置，详见[独立打包](standalone.md)。上传更新包需要使用正确的签名流程和递增版本号。不得用预览证书发布。构建后会自动执行[产物校验](preflight.md)。

在持有密钥的电脑或 CI 中，使用受保护的环境变量提供 `SPY_KEYSTORE`（绝对路径）、`SPY_STORE_PASSWORD`、`SPY_KEY_ALIAS` 和 `SPY_KEY_PASSWORD`。密钥及口令应由发布方备份，不要写入源码或提交。然后运行以下命令。

```powershell
.\tools\build.ps1 -RequireSigning
```

检查 `dist/SpyLua-release-signed.apk` 和 `dist/SpyLua-release-signed.aab`。使用 Android SDK 的 `apksigner verify --verbose --print-certs` 核对 APK 签名证书，用 JDK 的 `jarsigner -verify` 验证 AAB，并对拟提交文件单独做安装和升级验收。参考 [Android 官方签名说明](https://developer.android.com/studio/publish/app-signing)。

## 发布前检查

1. 先按 [验证记录](verification.md) 在目标真机验收，尤其是无障碍断线、锁屏、系统节电、目标应用限制、长时间运行和模板精度。用非敏感测试数据，确认应急停止入口随时可用。
2. 确认预览版和正式版的授权说明、第三方依赖许可、隐私说明、联系信息、素材和数据披露与实际发布渠道一致。应用内「工具 → 第三方许可」提供组件信息。
3. 如选择 Google Play，阅读 [AccessibilityService 使用政策](https://support.google.com/googleplay/android-developer/answer/10964491?hl=zh-Hans)。本项目为通用自动化工具，未声明为残障辅助工具。需要为所发布的实际用途核对范围、显著披露、用户同意、声明表和审核演示。可执行用户编写的规则脚本并不意味着通用脚本平台必然获准上架。
4. 如需公开发版，请先完成发布方签名、渠道要求和最终包真机测试，再使用对应控制台提交。本仓库不包含上传行为和第三方账号。

## RC4 真机检查

- 核对实际站点、数据用途、第三方组件与[ML Kit 数据披露](https://developers.google.com/ml-kit/android-data-disclosure)。对联网版验证拒绝、限本次、记住版本、修改模块、撤销、断网、超时和同名下载。独立离线包需核对 INTERNET 已移除。
- 在目标 ARM 设备验证数据库满额与恢复、不同屏幕密度下的模板倍率与点阵识别、双指捏合录制、独立项目覆盖升级及定时执行。

- 在非敏感测试页面录制、暂停、切换应用和回放，检查锁屏停止、窗口切换、手势坐标和姿态变化。检查调试中断开电脑时手机端仍可停止。
- 从旧版升级，检查定时迁移、星期与时区切换、跨日和重启。用不同安装包测试备份恢复、同名冲突、损坏归档与磁盘不足。
- 依据真实发行主体、反馈和删除渠道补齐对外隐私政策及渠道披露，核对[应用内权限说明](../app/src/main/assets/privacy.txt)。

- 在 Android 11 和 Android 12 以上各准备一台设备，分别检查拒绝权限、仅授予大致位置、关闭系统定位、撤销附近设备授权、没有蓝牙或闪光灯时的提示。核对能在系统设置中恢复授权。
- 用自有 BLE 信标和经典蓝牙外设检查发现、配对取消、配对成功、串口连接和断开。用测试外设协议验证字节收发、超时、暂停及中止时释放连接。
- 用专用测试网络核对 Wi-Fi 扫描、缓存标记、确认保存、重复添加和取消。用系统设置检查最终连接的 SSID。不要在脚本内写入真实密码。
- 在测试目录检查只读、读写、重选、撤销、重启保留、名称冲突、磁盘空间不足时的错误提示。用测试图片检查截图和导出，用备份副本测试 ZIP。
- 在前台检查传感器返回、剪贴板取消、振动、手电筒自动关闭、通知权限和媒体音量。用完后还原音量并清理测试文件。
