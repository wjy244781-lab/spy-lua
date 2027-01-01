package dev.spy.ui

import android.app.AlertDialog
import android.graphics.Typeface
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.widget.TextView
import dev.spy.system.AdvancedCatalog

private val reference = buildList {
    add("log('开始运行')" to "向控制台输出日志，支持多个参数。也可用 print")
    add("sleep(1000)" to "等待 1000 毫秒")
    add("local cfg = showConfig({{type='number', name='次数', min=1, max=30, integer=true, default=3}})" to "参数表单。支持 input、switch、number、select、multi 与预设。取消返回 nil")
    add("tap(240, 500)" to "点击坐标，动作返回是否成功")
    add("longPress(240, 500, 800)" to "在指定坐标长按 800 毫秒")
    add("swipe(240, 800, 240, 300, 350)" to "从起点滑到终点，耗时 350 毫秒")
    add("multitouch({{200, 300, 100, 300}, {400, 300, 500, 300}}, 350)" to "双指向外滑动，各行分别指定起点和终点")
    add("back()" to "返回上一页")
    add("home()" to "回到桌面")
    add("recents()" to "显示最近任务")
    add("runApp('com.android.settings')" to "按包名打开应用")
    add("local pkg = currentPackage()" to "获取当前前台应用包名")
    add("inputText('你好')" to "填写当前获得焦点的输入框")
    for ((suffix, field, sample) in listOf(
        Triple("Text", "文字", "确定"), Triple("Id", "控件 ID", "com.example.demo:id/ok"),
        Triple("Desc", "内容描述", "确定")
    )) {
        add("click$suffix('$sample')" to "根据$field 寻找并点击控件")
        add("local found = exists$suffix('$sample')" to "检查匹配$field 的控件是否存在")
        add("local found = wait$suffix('$sample', 5000)" to "等待匹配$field 的控件出现，超时 5000 毫秒")
    }
    add("local w, h = getScreenSize()" to "读取屏幕宽度和高度")
    add("setScreenSize(1080, 2400)" to "设置脚本使用的基准分辨率")
    add("local rgb = getColor(240, 500)" to "读取指定坐标的 RGB 颜色。也可用 getPixel")
    add("local ok = compareColor(240, 500, 0x57E7C5, 0.9)" to "比较像素与给定颜色的相似度")
    add("local x, y = findColor(0x57E7C5, 90, 0, 0, 500, 700)" to "区域找色，未找到返回 -1, -1")
    add("local x, y = findMultiColor(0x57E7C5, {{5, 2, 0xFFFFFF}}, 90, 0, 0, 500, 700)" to "按主色和相对偏移找多点颜色，未找到返回 -1, -1")
    add("local x, y = findImage('target.png', 0.9)" to "返回模板中心坐标，可追加区域边界。未找到返回 -1, -1")
    add("local items = ocr(0, 0, 500, 700)" to "识别区域文字，各行包含 text、中心 x、y 和四边坐标。省略参数可识别整屏")
    add("clickOcr('确定')" to "根据 OCR 识别结果点击指定文字")
    add("local util = require('util')" to "加载脚本库中的 util.lua 模块")
}

internal fun MainActivity.apiHelp(insert: Boolean) {
    val panel = column().apply { pad(19, 8) }
    val filter = panel.put(entry("搜索函数名或用途"))
    panel.put(label(if (insert) "点击示例插入编辑器" else "点击示例复制代码", 13, tones.muted), top = 9)
    val list = column()
    val scroller = panel.put(scroll(list), h = (resources.configuration.screenHeightDp / 2).coerceIn(145, 560), weight = 1f, top = 6)
    val dialog = AlertDialog.Builder(this).setTitle(if (insert) "插入函数" else "API 速查")
        .setView(panel).setNegativeButton("关闭", null).create()
    val rows = (reference + AdvancedCatalog.entries(this@apiHelp)).map { (code, detail) ->
        val item = column().apply {
            pad(6, 10)
            put(label(code, 14, tones.accent).apply { typeface = Typeface.MONOSPACE })
            put(label(detail, 13, tones.muted), top = 4)
            action {
                if (insert) {
                    editor.insert(code)
                    dialog.dismiss()
                } else copy(code)
            }
        }
        list.put(item)
        item to "$code $detail"
    }
    val empty: TextView = list.put(label("找不到匹配的函数", 14, tones.muted).apply {
        pad(4, 14)
        visibility = View.GONE
    })
    filter.addTextChangedListener(object : TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
        override fun afterTextChanged(s: Editable) {
            val query = s.toString().trim()
            var found = false
            rows.forEach { (row, body) ->
                val visible = body.contains(query, ignoreCase = true)
                row.visibility = if (visible) View.VISIBLE else View.GONE
                found = found || visible
            }
            empty.visibility = if (found) View.GONE else View.VISIBLE
            scroller.scrollTo(0, 0)
        }
    })
    dialog.show()
}
