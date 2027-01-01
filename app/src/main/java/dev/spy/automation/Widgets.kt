package dev.spy.automation

import android.graphics.Rect
import android.os.Bundle
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo as Node
import org.json.JSONArray
import org.json.JSONObject

@Suppress("DEPRECATION") // Use the boolean checked state supported from Android 11 onward.
internal class Widgets(
    private val access: WindowAccess, private val x: Axis, private val y: Axis, private val check: () -> Unit
) {
    private fun predicate(query: JSONObject): (Node) -> Boolean {
        val rules = mutableListOf<(Node) -> Boolean>()
        require(query.length() in 1..16) { "请提供至少一个控件条件" }
        for (key in query.keys()) {
            when (key) {
                "text", "desc", "textContains", "descContains", "className", "id", "packageName" -> {
                    val value = query.opt(key) as? String
                    require(value != null && value.isNotBlank() && value.length <= 1024) { "控件条件 $key 应为非空文本" }
                    rules.add { node ->
                        when (key) {
                            "id" -> node.viewIdResourceName == if (':' in value) value else "${node.packageName}:id/$value"
                            "text" -> node.text?.toString() == value
                            "desc" -> node.contentDescription?.toString() == value
                            "textContains" -> node.text?.contains(value) == true
                            "descContains" -> node.contentDescription?.contains(value) == true
                            "packageName" -> node.packageName?.toString() == value
                            else -> node.className?.toString() == value
                        }
                    }
                }
                "clickable", "enabled", "checked", "selected", "editable", "scrollable", "focused", "longClickable" -> {
                    val value = query.opt(key) as? Boolean ?: error("控件条件 $key 需要布尔值")
                    rules.add { node ->
                        when (key) {
                            "clickable" -> node.isClickable == value
                            "enabled" -> node.isEnabled == value
                            "checked" -> node.isCheckable && node.isChecked == value
                            "selected" -> node.isSelected == value
                            "editable" -> node.isEditable == value
                            "scrollable" -> node.isScrollable == value
                            "focused" -> node.isFocused == value
                            else -> node.isLongClickable == value
                        }
                    }
                }
                else -> error("不支持的控件条件 $key")
            }
        }
        return { node -> rules.all { it(node) } && !Rect().also(node::getBoundsInScreen).isEmpty }
    }

    private fun info(n: Node) = JSONObject().apply {
        put("text", n.text?.toString().orEmpty().take(512))
        put("desc", n.contentDescription?.toString().orEmpty().take(512))
        put("className", n.className?.toString().orEmpty().take(192))
        put("id", n.viewIdResourceName.orEmpty().take(192))
        put("packageName", n.packageName?.toString().orEmpty().take(255))
        put("clickable", n.isClickable).put("enabled", n.isEnabled).put("selected", n.isSelected)
        put("checkable", n.isCheckable).put("checked", n.isChecked).put("longClickable", n.isLongClickable)
        put("editable", n.isEditable).put("scrollable", n.isScrollable).put("focused", n.isFocused)
        val rect = Rect().also(n::getBoundsInScreen)
        val width = x.toPhysical(x.logical)
        val height = y.toPhysical(y.logical)
        if (rect.intersect(0, 0, width, height)) {
            put("x", x.toLogical(rect.centerX())).put("y", y.toLogical(rect.centerY()))
            put("left", x.toLogical(rect.left)).put("top", y.toLogical(rect.top))
            put("right", x.toLogical(rect.right)).put("bottom", y.toLogical(rect.bottom))
        }
    }

    fun call(op: String, args: JSONArray, tap: (Point, Int) -> Boolean): JSONArray {
        val accepts = predicate(args.optJSONObject(0) ?: error("需要控件条件表"))
        fun reply(result: Any) = JSONArray().put(result)
        if (op == "widget.findAll") {
            val max = args.integer(1, 50)
            require(max in 1..100) { "控件数量范围 1 至 100" }
            return reply(JSONArray(access.select(max, accepts).map(::info)))
        }
        val timeout = if (op == "widget.wait" || op == "widget.waitGone") args.integer(1, 5000) else 0
        require(timeout in 0..3600000) { "等待时间超出范围" }
        val index = when (op) {
            "widget.wait", "widget.waitGone" -> 1
            "widget.setText", "widget.scroll" -> args.integer(2, 1)
            else -> args.integer(1, 1)
        }
        require(index in 1..100) { "控件序号范围 1 至 100" }
        val end = SystemClock.elapsedRealtime() + timeout
        while (true) {
            check()
            val node = access.select(index, accepts).getOrNull(index - 1)
            if (op == "widget.waitGone") {
                if (node == null) return reply(true)
            } else if (node != null) {
                return reply(when (op) {
                    "widget.find", "widget.wait" -> info(node)
                    "widget.click" -> access.click(node, tap)
                    "widget.longClick" -> node.isLongClickable && access.act(node, Node.ACTION_LONG_CLICK)
                    "widget.scroll" -> {
                        val action = when (args.string(1)) {
                            "forward" -> Node.ACTION_SCROLL_FORWARD
                            "backward" -> Node.ACTION_SCROLL_BACKWARD
                            else -> error("方向需要 forward 或 backward")
                        }
                        node.isScrollable && access.act(node, action)
                    }
                    "widget.setText" -> {
                        val value = args.string(1)
                        require(value.length <= 16384) { "输入文字过长" }
                        node.isEditable && access.act(node, Node.ACTION_SET_TEXT,
                            Bundle().apply { putCharSequence(Node.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value) })
                    }
                    else -> error("未知控件操作")
                })
            }
            val delay = end - SystemClock.elapsedRealtime()
            if (delay <= 0) return reply(false)
            SystemClock.sleep(minOf(120L, delay))
        }
    }
}
