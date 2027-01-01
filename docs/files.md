# Lua 文件管理

脚本内置 `file` 表。基础文件功能无需无障碍服务或系统存储权限。修改操作成功返回 `true`，失败会终止当前脚本并记录原因，需要自行处理失败时用 `pcall`。文件路径和文本均使用 UTF-8。

## 两个访问范围

| 范围 | 根路径 | 文件示例 | 授权 |
| --- | --- | --- | --- |
| 应用私有工作区 | `""` | `"results/log.txt"` | 默认可读写。与脚本库、找图模板、配置和缓存隔离 |
| 用户选定的共享目录 | `"shared:"` | `"shared:/results/log.txt"` | 先在手机工具页通过系统选择器授权目录。只读授权可以浏览、读取和复制到私有区 |

同一安装内的脚本共用工作区。所有受信任脚本及已配对电脑下发的脚本都可以使用当前授权，建议选择专用测试子目录。卸载或清除应用数据会删除私有工作区。更换手机或版本前请导出重要结果。

### 在手机上管理

1. 进入「工具 → 文件」。点击文件名可查看文本或图片，点击行末菜单可以复制路径、导出、复制、移动或重命名。私有工作区还支持压缩和解压。
2. 选择「授权目录 → 选择目录」。默认只读，如需写入先勾选「允许修改和删除文件」。在系统页面中选一个专用子目录并确认。每次只保留一个目录授权。
3. 在「管理授权」中重新选择同一目录并保持复选框未勾选，即可改为只读。选择「撤销授权」会停止脚本访问，已有文件保留。

<img src="images/workspace.png" width="280" alt="脚本工作区中的截图目录和设备记录">

### 路径和容量

- 子目录使用正斜线，路径不以斜线开头或结尾。拒绝空段、`.`、`..`、控制字符、首尾空白、反斜线、冒号和其他不兼容文件名字符。单个名称最多 255 字节，完整路径最多 768 字节和 32 层。私有工作区不允许符号链接。
- 共享目录按系统返回的显示名称逐级查找，精确匹配大小写，不接受外部文件路径或 `content://` 地址。如果存储服务返回重名记录、授权失效或不支持某项修改，操作会报错。只读授权不允许写入。
- 私有区每个目录最多 512 项。脚本 `file.list` 在两个范围内均最多列出 512 项，超过时会报错。手机文件管理页可浏览最多 8192 项的共享目录，会提示已隐藏的重名或不兼容条目。大目录建议用系统文件管理器分成多个子目录。
- 每项操作最长等待约 30 秒。脚本停止后会取消等待并尝试取消存储请求，已经交给第三方存储服务的操作可能继续执行。遇到超时请先刷新目录确认结果。
- 文件 API 不会覆盖已有文件，除非写入或复制时明确传 `true`。`file.append` 专门用于追加。私有文件先写临时文件再提交。共享存储的覆盖依赖存储服务，失败时会尝试恢复。云盘断线、应用退出、其他客户端同时编辑等情况可能导致恢复失败，请预先备份重要文件。
- 共享文件可由文件管理器或云盘同步服务读取。请勿将密码、访问令牌和私人截图写入共享区或日志。

## 函数

方括号表示可选参数。请在代码中传入实际值，不输入方括号。

| 调用 | 结果和约束 |
| --- | --- |
| `file.list([path])` | 仅列出直接子项，默认私有根。目录排在前面，最多 512 项。 |
| `file.stat(path)` | 返回单个条目，项目不存在时报错。 |
| `file.exists(path)` | 返回布尔值。非法路径、缺少授权等错误会抛出异常。 |
| `file.mkdir(path)` | 新建一级目录，要求父目录存在。 |
| `file.read(path)` | 严格读取 UTF-8 文本，最多 768 KiB。 |
| `file.write(path, text[, overwrite])` | 新建 UTF-8 文本。每次最多写 256 KiB，覆盖时第三个参数为 `true`。 |
| `file.append(path, text)` | 向 UTF-8 文本末尾追加，文件不存在时新建。每次最多 256 KiB，追加后总大小最多 8 MiB。换行由调用者添加。 |
| `file.readBase64(path)` | 返回标准 Base64 字符串，原始二进制文件最多 576 KiB。 |
| `file.writeBase64(path, data[, overwrite])` | 向文件写入 Base64 解码的二进制。输入必须是纯 Base64，最大 256 KiB，对应原始数据最多 192 KiB。 |
| `file.screenshot(path[, overwrite])` | 将当前画面保存为 PNG，文件名必须以 `.png` 结尾，最多 8 MiB。需开启无障碍服务并受目标应用限制。默认禁止覆盖，传入 `true` 可覆盖已有文件。成功返回 `true`。 |
| `file.copy(src, dst[, overwrite])` | 复制单个文件，最多 8 MiB。可以跨私有和共享区，目标为完整文件路径。 |
| `file.rename(path, newName)` | 在原目录内更名，第二个参数只含新名称，不含路径。目标须不存在。 |
| `file.move(src, dst)` | 在同一访问范围内移动文件或目录，目标须不存在。共享目录跨文件夹移动时保留原名，需要更名请分开执行。 |
| `file.delete(path[, confirm])` | 删除单个文件或空目录。共享条目须显式传 `true`，禁止删除根目录。删除不可撤销。 |
| `file.zip(src, dst)` | 仅私有区。将单个文件或指定目录的内容压成新 ZIP。目标必须位于源目录之外。 |
| `file.unzip(src, dst)` | 仅私有区，解压到新目录，不合并原目录。条目异常、校验失败、展开体积超限时不发布临时结果。 |

`file.list` 的每个条目与 `file.stat` 使用相同字段。可直接将 `path` 传给其他函数。

| 字段 | 含义 |
| --- | --- |
| `name` | 文件或目录名 |
| `path` | 包含作用域前缀的完整脚本路径 |
| `isDir` | 是否为目录 |
| `size` | 字节数。目录为 0，共享服务未报告时为 -1 |
| `modified` | 最后修改时间的 Unix 毫秒数。未知时为 0 |

ZIP 文件上限为 8 MiB，展开后的数据总量最多 16 MiB，最多 512 个条目，含自动创建的目录。解压时逐段校验目标路径，按实际输出字节计数并校验 CRC，只创建普通文件和目录。压缩和解压均不接受共享路径。可以先将共享 ZIP 复制到私有区。

## 示例

### 持久化脚本结果

```lua
if not file.exists("runs") then
    file.mkdir("runs")
end
local path = "runs/latest.txt"
file.write(path, "本次任务开始\n", true)
file.append(path, "执行结束\n")
log(file.read(path))

for _, entry in ipairs(file.list("runs")) do
    log(entry.name, entry.isDir, entry.size)
end
```

### 导出到已授权的共享目录

```lua
local ok, err = pcall(function()
    -- 默认保留已存在的文件
    file.copy("runs/latest.txt", "shared:/本次结果.txt")
end)
if not ok then
    log("导出未完成", err)
else
    log("导出成功")
end
```

### 备份并验证内容

```lua
file.zip("runs", "runs.zip")
file.unzip("runs.zip", "restored")
assert(file.read("restored/latest.txt") == file.read("runs/latest.txt"))
```

再次执行备份示例时请换用新的压缩文件名和解压目录。

### 将画面保存到私有工作区

```lua
log("请在三秒内切到要截取的页面")
sleep(3000)
local ok, result = pcall(file.screenshot, "screen.png")
if ok then
    log("截图已保存", file.stat("screen.png").size, "字节")
else
    log("未保存截图", result)
end
```

截图可能包含个人信息，请先核对画面。此示例使用默认的不覆盖策略，若已存在 `screen.png` 会提示失败。

开发文档参考 [Android 通过系统文件选择器访问文档与目录](https://developer.android.com/training/data-storage/shared/documents-files) 和 [DocumentsContract 的移动与重命名接口](https://developer.android.com/reference/android/provider/DocumentsContract)。
