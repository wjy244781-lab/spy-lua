# 脚本参数与对话框

在手机上将 Spy Lua 保持在前台，然后运行脚本。以下接口都会等待用户操作。每个对话框最多等待约 3 分钟，超时或在后台发起调用会抛出 Lua 错误。显示期间切到其他应用会取消当前对话框。无人值守的定时脚本建议直接使用脚本内的参数。

## 一次收集多个参数

```lua
local config = showConfig({
    {name="任务名", default="巡检"},
    {name="次数", type="number", min=1, max=20, integer=true, default=3},
    {name="间隔", type="number", min=0.1, max=5, default=0.5},
    {name="模式", type="select", options={"快速", "普通"}, default="普通"},
    {name="检查项", type="multi", options={"蓝牙", "网络", "电量"}, default={"电量"}},
    {name="显示进度", type="switch", default=true}
}, {title="巡检参数", remember=true, preset="daily"})

if config == nil then return end
local summary = string.format("%s将运行 %d 次，检查项为%s",
    config["任务名"], config["次数"], table.concat(config["检查项"], "、"))
if not dialog.confirm(summary, "开始巡检吗？") then return end

for i = 1, config["次数"] do
    if config["显示进度"] then log(config["模式"], i) end
    for _, item in ipairs(config["检查项"]) do
        if item == "电量" then log("电量", device.battery().percent)
        elseif item == "蓝牙" then log("支持蓝牙", bluetooth.status().supported)
        elseif item == "网络" then log("网络类型", device.network().type) end
    end
    if i < config["次数"] then sleep(math.floor(config["间隔"] * 1000)) end
end
dialog.alert("巡检完成，请查看运行日志。")
```

`showConfig(fields[, options])` 接受 1 到 12 个参数。每项必须有唯一的 `name`，限 1 到 40 个字符的非空单行文字。点“继续”会返回按名称索引的表，取消返回 `nil`。可省略第二个参数。可选的 `options.title` 是 1 到 60 个字符的单行标题。

| type | 表单控件与返回值 | 省略 default 时 |
| --- | --- | --- |
| `input` 或省略 | 单行文本，返回字符串，最多 256 个字符 | 空字符串 |
| `switch` | 勾选开关，返回布尔值 | `false` |
| `number` | 返回数字，可设 `min`、`max`、`integer` | 留空，提交前必须填写 |
| `select` | 下拉单选，返回所选文字 | 第一项 |
| `multi` | 勾选多项，按 `options` 的顺序返回文字数组 | 空数组 |

- 数字范围包含上下限。填写普通十进制数字，小数点可用点号或逗号。`integer=true` 要求上下限、默认值和输入值均为整数，绝对值不超过 9007199254740991。脚本中的数字要直接写成数值。用户输入不符合要求时，表单会保留已有内容并提示修正。
- 每个选择字段的 `options` 是 1 到 32 项的连续数组，每项为 1 到 64 个字符的非空单行文字，不能重复。单选默认值填写选项文字，多选默认值填写不重复的选项文字数组。字段定义错误会在显示前报错。
- 界面长度按 Android 的 UTF-16 代码单元计算，部分表情占两个单位。

## 选择是否记住配置

默认不读取或保存预设。需要记忆时，脚本必须传入 `remember=true` 和 1 到 64 个字符的单行 `preset`。用户每次都要勾选“保存本次配置”并点“继续”，才会写入或更新本机预设。

- 预设由运行脚本的文件名和 `preset` 共同区分。换名后使用另一套预设。删除或改名脚本会保留原名下的预设。
- 再次打开会回填同名、同类型且仍符合约束的值。其余字段使用脚本默认值。点“继续”前，Lua 收不到本次表单内容。
- 不勾选保存时原预设保持不变。点“清除预设并取消”会删除这一份预设，脚本只收到 `nil`。

**不要填写或保存密码、令牌及个人隐私信息。** 预设以明文保存在应用私有目录。同名脚本可能已由已配对电脑或其他来源替换。提交前请核对脚本和表单内容，脚本可使用或记录你提交的值。

## 简单提示、确认和输入

```lua
local label = dialog.input("请输入批次名称", "第一批", "本次任务")
if label == nil then return end
if label == "" then
    dialog.alert("未填写批次名称，任务已取消。")
    return
end
if dialog.confirm("运行“" .. label .. "”吗？") then
    log("开始运行", label)
end
```

| 调用 | 点肯定按钮 | 取消或返回 |
| --- | --- | --- |
| `dialog.alert(message[, title])` | `true` | `false` |
| `dialog.confirm(message[, title])` | `true` | `false` |
| `dialog.input(message[, initial[, title]])` | 字符串，允许空字符串 | `nil` |

消息为 1 到 4096 个字符的非空文字。可选标题最多 60 个字符。输入框默认值 `initial` 和输入结果最多 256 个字符。对话框不会保存输入。只设标题时可写 `dialog.input("批次名称", nil, "本次任务")`。
