# Spy Lua 与触动精灵的功能对照

本次以触动精灵公开手册为对照，按实际工作流程核对 Android 端和 Spy Studio。触动精灵的基础版、专业版、企业版和打包平台能力不同。表内的“支持”指 Spy Lua 有对应能力，不代表脚本语法、返回值或项目格式完全一致。具体实测范围见[验证记录](verification.md)。

| 流程 | 触动精灵公开资料 | Spy Lua RC2 | Spy Lua RC4 与剩余差距 |
| --- | --- | --- | --- |
| 写脚本和调试 | [开发者工具](https://www.touchsprite.com/developer)介绍编辑、检错、远程运行、调试和打包 | Lua 5.4、编辑器、日志、电脑运行与暂停 | 手机与电脑都有语法检查、主脚本断点、单步、局部变量和调用栈快照。暂不支持跨模块断点、展开复杂表或调试时修改变量 |
| 录制与回放 | [手册前言](https://helpdoc.touchsprite.com/dev_docs/598.html)介绍录制和脚本编程 | 仅 Studio 预览区域录制 | 在选定应用内[录制与回放](interaction.md)单指及多指轨迹，保留各指起始时间与时长。录制仅采集手势，未提供跨应用全局录制和按键录制 |
| 控件 | [按组合条件查找](https://helpdoc.touchsprite.com/dev_docs/29/4.html) | 精确文字、描述、ID | 增加多属性筛选、包含匹配、批量结果、等待消失、长按、滚动和定向输入。未提供完整控件树关系查询 |
| 图色与模板 | [保持画面](https://helpdoc.touchsprite.com/dev_docs/5.html)、[多点比色](https://helpdoc.touchsprite.com/dev_docs/17/9.html)、[返回多个坐标](https://helpdoc.touchsprite.com/dev_docs/17/19.html) | 单点读色、多点找色、单个模板、中文 OCR | 增加[多倍率模板、逐点偏色、四方向遍历、二值化与增强 OCR](vision.md)，以及[自定义点阵识别](glyphs.md)。点阵字库通过 Lua 定义，尚无可视化字库编辑器 |
| 脚本参数 | [脚本 UI](https://helpdoc.touchsprite.com/dev_docs/12/1.html)、[表单示例](https://helpdoc.touchsprite.com/dev_docs/12/22.html) | 文本和开关 | 增加数字校验、下拉、多选、用户选择保存的预设、提示与确认。尚无自定义多页面布局和可编程悬浮界面 |
| 数据与记录 | [日志接口](https://helpdoc.touchsprite.com/dev_docs/10/8.html)和[扩展库](https://www.touchsprite.com/developer) | 本机工作区、授权目录、JSON、ZIP、控制台 | 新增[HTTPS 请求与下载](network.md)、[SQLite 参数绑定与事务](database.md)、历史摘要及批量备份。未接入 FTP，SQL 支持范围见数据库手册 |
| 脚本分发 | [开发者页的打包服务](https://www.touchsprite.com/developer) | Studio 导出单脚本及模板 | 手机 ZIP 可迁移多个脚本、模块和模板。Studio 可导出项目，通过[本地打包器](standalone.md)生成自带运行时的 APK 和 AAB。包内保留源码，尚缺加密分发、授权计费和脚本市场 |
| 运行与管理 | [开放 API](https://helpdoc.touchsprite.com/dev_docs/2183/437/438.html)、[版本与平台说明](https://www.touchsprite.com/developer) | 每日一个计划、本机 USB/ADB | 增加多脚本、星期选择、冲突处理和触发结果。单设备一次执行一个脚本。没有云控、设备集群、并发 Lua 执行或 iOS 端 |

## 迁移已有脚本

1. 使用 UTF-8 文本和 Lua 5.4。当前提供 `mSleep`、`nLog`、`toast`、`isColor` 和 `multiColor` 等常用入口，只覆盖[本项目文档](interaction.md)列出的参数。没有直接加载触动精灵专用二进制库或加密包的能力。
2. 本项目屏幕区域采用左上闭、右下开。`findMultiColor` 使用偏移数组，`findImage` 返回中心坐标。对照[图色手册](vision.md)重写区域、阈值和偏移量，不要把其他工具生成的参数串直接传入。
3. 将脚本依赖的 Lua 模块和图片同步到手机。检查目标包名与权限。先用语法检查和只读脚本确认坐标，之后再开启会改变数据的操作。

## 上线判断

目前可在已授权的 Android 测试设备部署预览版。[正式发布](release.md)还需要发布者证书、真机验收、隐私政策与商店资料。无障碍服务的使用范围、告知、声明和同意流程应在正式提交前按[所选渠道政策](https://support.google.com/googleplay/android-developer/answer/10964491?hl=zh-Hans)核对。
