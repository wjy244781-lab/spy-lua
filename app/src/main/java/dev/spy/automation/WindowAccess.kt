package dev.spy.automation

import android.app.KeyguardManager
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo as Node
import org.json.JSONArray
import org.json.JSONObject

/** Only the default display is exposed by the gesture and screenshot APIs in this app. */
internal data class Scope(val id: Int, val bounds: Rect, val covered: List<Rect>) {
    fun requireInside(start: Point, end: Point) {
        val pathBounds = Rect(
            minOf(start.x, end.x), minOf(start.y, end.y),
            maxOf(start.x, end.x) + 1, maxOf(start.y, end.y) + 1
        )
        require(bounds.contains(pathBounds) && covered.none { Rect.intersects(it, pathBounds) }) {
            "手势超出目标窗口，或有其他窗口遮挡"
        }
    }
}

internal class WindowAccess(
    private val service: AutomationService,
    private val target: String,
    private val checkpoint: () -> Unit,
) {
    private val keyguard = requireNotNull(service.getSystemService(KeyguardManager::class.java))

    fun requireUnlocked() {
        check(AutomationService.current === service) { "无障碍服务已断开" }
        check(!keyguard.isKeyguardLocked) { "设备已锁定，请先解锁" }
    }

    fun activePackage(): String = service.rootInActiveWindow?.packageName?.toString().orEmpty()

    private fun permitted(node: Node) = target.isEmpty() || node.packageName?.toString() == target

    private fun root(): Node? {
        requireUnlocked()
        val node = service.rootInActiveWindow ?: return null
        return node.takeIf { permitted(it) }
    }

    fun requireActive(windowId: Int? = null) {
        requireUnlocked()
        if (target.isEmpty() && windowId == null) return
        val root = root() ?: error("目标应用不在前台或窗口不可用")
        check(windowId == null || root.windowId == windowId) { "活动窗口已发生变化" }
    }

    /** Re-evaluate the foreground app and overlays immediately before injecting coordinates. */
    fun scope(expected: Int? = null): Scope? {
        requireActive(expected)
        if (target.isEmpty()) return null
        val node = root() ?: error("目标应用不在前台")
        val windows = service.windows
        val index = windows.indexOfFirst { it.id == node.windowId }
        check(index >= 0) { "目标窗口不可见或不在主屏幕" }
        val bounds = Rect().also { windows[index].getBoundsInScreen(it) }
        val above = windows.take(index).map { window -> Rect().also(window::getBoundsInScreen) }
        return Scope(node.windowId, bounds, above.filter { Rect.intersects(bounds, it) })
    }

    // Never return or search password fields, including when queried by id.
    private fun privateField(node: Node): Boolean = node.isPassword ||
        (Build.VERSION.SDK_INT >= 34 && node.isAccessibilityDataSensitive)

    private fun eligible(node: Node) = node.isVisibleToUser && permitted(node) && !privateField(node)

    fun find(kind: String, query: String): Node? {
        require(query.isNotBlank() && query.length <= 4096) { "控件查询长度应为 1 到 4096" }
        val root = root() ?: return null
        val matches = when (kind) {
            "Id" -> {
                val id = if (':' in query) query else "${root.packageName}:id/$query"
                root.findAccessibilityNodeInfosByViewId(id)
            }
            "Text", "Desc" -> root.findAccessibilityNodeInfosByText(query)
            else -> error("未知控件属性 $kind")
        }
        return matches.firstOrNull {
            eligible(it) && when (kind) {
                "Text" -> it.text?.toString() == query
                "Desc" -> it.contentDescription?.toString() == query
                else -> true
            }
        }
    }

    fun click(node: Node, tap: (Point, Int) -> Boolean): Boolean {
        if (!node.isEnabled || !eligible(node)) return false
        var ancestor: Node? = node
        var depth = 0
        while (ancestor != null && depth++ < 24) {
            if (!eligible(ancestor) || !ancestor.isEnabled || ancestor.windowId != node.windowId) return false
            if (ancestor.isClickable) {
                checkpoint()
                requireActive(node.windowId)
                if (ancestor.performAction(Node.ACTION_CLICK)) return true
                break
            }
            ancestor = ancestor.parent
        }
        val bounds = Rect().also(node::getBoundsInScreen)
        return !bounds.isEmpty && tap(Point(bounds.centerX(), bounds.centerY()), node.windowId)
    }

    fun input(text: String): Boolean {
        require(text.length <= 16_384) { "输入文字过长" }
        val node = root()?.findFocus(Node.FOCUS_INPUT) ?: return false
        if (!eligible(node) || !node.isEditable || !node.isEnabled) return false
        val args = Bundle().apply { putCharSequence(Node.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text) }
        checkpoint()
        requireActive(node.windowId)
        return node.performAction(Node.ACTION_SET_TEXT, args)
    }

    fun inspect(): JSONArray {
        val result = JSONArray()
        val active = root() ?: return result
        val pending = ArrayDeque<Node>()
        pending.addLast(active)
        // Bound both node reads (even for cyclic virtual trees) and the bridge response.
        var inspected = 0
        while (pending.isNotEmpty() && inspected < 2048 && result.length() < 500) {
            if (inspected++ % 16 == 0) checkpoint()
            val node = pending.removeLast()
            if (!permitted(node) || privateField(node)) continue
            val bounds = Rect().also(node::getBoundsInScreen)
            if (node.isVisibleToUser && !bounds.isEmpty) {
                result.put(JSONObject().apply {
                    put("text", node.text?.toString().orEmpty().take(256))
                    put("desc", node.contentDescription?.toString().orEmpty().take(256))
                    put("className", node.className?.toString().orEmpty().take(192))
                    put("id", node.viewIdResourceName.orEmpty().take(192))
                    put("clickable", node.isClickable && node.isEnabled)
                    put("left", bounds.left)
                    put("top", bounds.top)
                    put("right", bounds.right)
                    put("bottom", bounds.bottom)
                })
            }
            val count = minOf(node.childCount, 2048 - inspected - pending.size)
            for (i in count - 1 downTo 0) {
                if (i % 16 == 0) checkpoint()
                node.getChild(i)?.let { pending.addLast(it) }
            }
        }
        requireActive(active.windowId)
        return result
    }

    fun select(limit: Int, accepts: (Node) -> Boolean): List<Node> {
        val active = root() ?: return emptyList()
        val matches = mutableListOf<Node>()
        val pending = ArrayDeque<Node>()
        pending.addLast(active)
        var visited = 0
        while (pending.isNotEmpty() && visited < 2048 && matches.size < limit) {
            if (visited++ % 16 == 0) checkpoint()
            val node = pending.removeLast()
            if (node.windowId != active.windowId || !permitted(node) || privateField(node)) continue
            if (node.isVisibleToUser && accepts(node)) matches += node
            val count = minOf(node.childCount, 2048 - visited - pending.size)
            for (i in count - 1 downTo 0) {
                if (i % 16 == 0) checkpoint()
                node.getChild(i)?.let { pending.addLast(it) }
            }
        }
        requireActive(active.windowId)
        return matches
    }

    fun act(node: Node, action: Int, args: Bundle? = null): Boolean {
        checkpoint()
        requireActive(node.windowId)
        if (!node.refresh() || !node.isEnabled || !eligible(node)) return false
        return node.performAction(action, args)
    }
}
