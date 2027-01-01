@file:Suppress("DEPRECATION")
package dev.spy.ui

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.inputmethod.InputMethodManager
import android.widget.*
import android.window.OnBackInvokedDispatcher
import dev.spy.BuildConfig
import dev.spy.Spy
import dev.spy.system.SystemPrompt

internal enum class Tab(val title: String, val symbol: Icon) {
    LIBRARY("脚本", Icon.FOLDER), EDITOR("编辑", Icon.CODE),
    LOGS("运行", Icon.CONSOLE), TOOLS("工具", Icon.TOOLS)
}

class MainActivity : Activity() {
    private lateinit var body: FrameLayout
    private lateinit var nav: LinearLayout
    private val prefs by lazy { getSharedPreferences("spy_lua_ui", Context.MODE_PRIVATE) }
    private val handler = Handler(Looper.getMainLooper())
    private var page = Tab.LIBRARY
    private var back: (() -> Unit)? = null
    private var keyboard = false
    private var resumed = false
    private var shownState = ""
    internal var tick: () -> Unit = {}
    internal lateinit var editor: LuaEditor
    internal var selected = ""
        private set
    private var original = ""
    internal var dirty = false
        private set
    private var cursor = 0
    private var yScroll = 0
    private var xScroll = 0
    internal var exportName = ""
    internal val workspace by lazy { WorkspaceBrowser(this) }
    internal var refreshAdvanced: (() -> Unit)? = null
    private val saveDraft = Runnable { persist() }
    private val poll = object : Runnable {
        override fun run() {
            if (!resumed) return
            val busy = Spy.state != "idle"
            if (Spy.state != shownState) updateNavigation()
            guard(tick)
            handler.postDelayed(this, if (busy) 400L else 1000L)
        }
    }

    override fun onCreate(state: Bundle?) {
        if (dark) setTheme(android.R.style.Theme_Material_NoActionBar)
        super.onCreate(state)
        window.setDecorFitsSystemWindows(false)
        window.navigationBarColor = Color.TRANSPARENT
        window.statusBarColor = Color.TRANSPARENT
        window.isNavigationBarContrastEnforced = false
        val bars = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
            WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
        val root = column()
        root.setBackgroundColor(tones.page)
        body = root.put(FrameLayout(this), h = 0, weight = 1f)
        nav = root.put(row())
        nav.setBackgroundColor(tones.card)
        root.setOnApplyWindowInsetsListener { view, insets ->
            val safe = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            keyboard = insets.isVisible(WindowInsets.Type.ime())
            nav.visibility = if (keyboard) View.GONE else View.VISIBLE
            view.setPadding(safe.left, safe.top, safe.right, maxOf(safe.bottom, insets.getInsets(WindowInsets.Type.ime()).bottom))
            insets
        }
        setContentView(root)
        // Window's decor may not exist until setContentView; the attached view owns the controller.
        root.post { root.windowInsetsController?.setSystemBarsAppearance(if (dark) 0 else bars, bars) }
        if (BuildConfig.STANDALONE) {
            selected = "main.lua"
            val start = if (Spy.state == "idle") Tab.LIBRARY else Tab.LOGS
            val index = state?.getInt("tab") ?: start.ordinal
            navigate(Tab.entries.getOrElse(index) { start }, initial = true)
            if (state != null) workspace.restore(state)
            return
        }
        editor = LuaEditor(this)
        editor.changed = {
            dirty = !TextUtils.equals(editor.code.text, original)
            handler.removeCallbacks(saveDraft)
            handler.postDelayed(saveDraft, 900L)
            tick()
        }
        editor.save = { saveCurrent() }
        val names = Spy.scripts()
        val draft = prefs.getString("draft", null)
        val last = prefs.getString("selection", "").orEmpty()
        val savedCursor = prefs.getInt("cursor", 0)
        if (draft != null && last.isNotEmpty()) {
            selected = last
            original = prefs.getString("base", "").orEmpty()
            editor.load(draft, savedCursor)
            dirty = draft != original || last !in names
        } else {
            guard { select(if (last in names) last else names.firstOrNull().orEmpty()) }
        }
        cursor = state?.getInt("cursor") ?: savedCursor
        yScroll = state?.getInt("yScroll") ?: 0
        xScroll = state?.getInt("xScroll") ?: 0
        exportName = state?.getString("exportName").orEmpty()
        val index = state?.getInt("tab") ?: if (Spy.state == "idle") Tab.LIBRARY.ordinal else Tab.LOGS.ordinal
        navigate(Tab.entries.getOrElse(index) { Tab.LIBRARY }, initial = true)
        if (state != null) workspace.restore(state)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (Spy.state != "idle") navigate(Tab.LOGS)
    }

    override fun onSaveInstanceState(out: Bundle) {
        rememberPosition()
        out.putInt("tab", page.ordinal)
        out.putInt("cursor", cursor)
        out.putInt("yScroll", yScroll)
        out.putInt("xScroll", xScroll)
        out.putString("exportName", exportName)
        workspace.save(out)
        super.onSaveInstanceState(out)
    }

    override fun onResume() {
        super.onResume()
        SystemPrompt.attach(this)
        ScriptForm.attach(this)
        refreshAdvanced?.let { guard(it) }
        resumed = true
        guard { if (!dirty && syncFile()) navigate(page) }
        handler.post(poll)
    }

    override fun onPause() {
        SystemPrompt.detach(this)
        ScriptForm.detach(this)
        resumed = false
        handler.removeCallbacks(poll)
        handler.removeCallbacks(saveDraft)
        persist()
        super.onPause()
    }

    override fun onDestroy() {
        refreshAdvanced = null
        workspace.close()
        handler.removeCallbacksAndMessages(null)
        back?.invoke()
        super.onDestroy()
    }

    private fun rememberPosition() {
        if (page == Tab.EDITOR && editor.isAttachedToWindow) {
            cursor = editor.code.selectionStart.coerceAtLeast(0)
            yScroll = editor.code.scrollY
            xScroll = editor.code.scrollX
        }
    }

    private fun persist() {
        if (BuildConfig.STANDALONE) return
        rememberPosition()
        val edit = prefs.edit().putString("selection", selected).putInt("cursor", cursor)
        if (dirty) {
            edit.putString("base", original).putString("draft", editor.code.text.toString())
        } else {
            edit.remove("draft").remove("base")
        }
        edit.apply()
    }

    /** Reload saved changes from the desktop without replacing local drafts. */
    private fun syncFile(): Boolean {
        if (BuildConfig.STANDALONE || dirty) return false
        val names = Spy.scripts()
        val file = if (selected in names) selected else names.firstOrNull().orEmpty()
        if (file == selected && (file.isEmpty() || runCatching { Spy.read(file) }.getOrNull() == original)) return false
        select(file)
        return true
    }

    internal fun select(file: String) {
        val source = if (file.isEmpty()) "" else Spy.read(file)
        selected = file
        original = source
        dirty = false
        cursor = 0
        yScroll = 0
        xScroll = 0
        editor.load(source)
        persist()
    }

    internal fun saveCurrent(then: (() -> Unit)? = null) {
        if (selected.isEmpty()) return
        guard {
            val current = if (selected in Spy.scripts()) Spy.read(selected) else null
            val code = editor.code.text.toString()
            fun save() {
                guard {
                    Spy.save(selected, code)
                    original = code
                    dirty = false
                    persist()
                    tick()
                    if (then == null) toast("已保存 $selected") else then()
                }
            }
            if (current == original || current == code) {
                save()
            } else {
                AlertDialog.Builder(this)
                    .setTitle("文件已在其他地方更改")
                    .setMessage("保存将覆盖 $selected 的最新版本。也可以另存一份，保留两边的修改。")
                    .setNegativeButton("取消", null)
                    .setPositiveButton("覆盖保存") { _, _ -> save() }
                    .setNeutralButton("另存为") { _, _ ->
                        newFile(code, "副本") {
                            if (then == null) navigate(Tab.EDITOR) else then()
                        }
                    }.show()
            }
        }
    }

    internal fun beforeSwitch(action: () -> Unit) {
        if (!dirty || selected.isEmpty()) {
            guard(action)
            return
        }
        AlertDialog.Builder(this).setTitle("保存当前脚本？")
            .setMessage("$selected 有尚未保存的修改。")
            .setNegativeButton("取消", null)
            .setPositiveButton("保存") { _, _ -> saveCurrent { guard(action) } }
            .setNeutralButton("放弃修改") { _, _ ->
                guard {
                    select(selected.takeIf { it in Spy.scripts() }.orEmpty())
                    action()
                    if (page == Tab.LIBRARY) navigate(page)
                }
            }.show()
    }

    internal fun runSelected(breaks: Set<Int> = emptySet()) {
        if (Spy.state != "idle") {
            navigate(Tab.LOGS)
            return
        }
        if (selected.isEmpty()) {
            navigate(Tab.LIBRARY)
            return
        }
        if (BuildConfig.STANDALONE) {
            guard {
                Spy.run(selected, Spy.read(selected), "独立应用")
                navigate(Tab.LOGS)
            }
            return
        }
        val run = {
            guard {
                if (syncFile()) {
                    navigate(Tab.EDITOR)
                    toast("脚本已在其他地方更改，请核对内容后再运行")
                    return@guard
                }
                check(selected.isNotEmpty()) { "脚本不存在，请重新选择" }
                Spy.run(selected, original, if (breaks.isEmpty()) "手机" else "手机调试", breaks)
                navigate(Tab.LOGS)
            }
        }
        if (dirty) saveCurrent(run) else run()
    }

    internal fun navigate(next: Tab, initial: Boolean = false) {
        if (BuildConfig.STANDALONE && next == Tab.EDITOR) return navigate(Tab.LIBRARY, initial)
        if (!initial) rememberPosition()
        if (next != Tab.EDITOR && keyboard) {
            getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(body.windowToken, 0)
        }
        if (next == Tab.LIBRARY || next == Tab.EDITOR) guard { syncFile() }
        if (::editor.isInitialized) (editor.parent as? ViewGroup)?.removeView(editor)
        tick = {}
        page = next
        val content = when (next) {
            Tab.LIBRARY -> if (BuildConfig.STANDALONE) projectHome() else library()
            Tab.EDITOR -> editorPage()
            Tab.LOGS -> logsPage()
            Tab.TOOLS -> toolsPage()
        }
        body.removeAllViews()
        body.addView(content, -1, -1)
        if (next == Tab.EDITOR && selected.isNotEmpty()) {
            editor.code.setSelection(cursor.coerceIn(0, editor.code.length()))
            editor.code.post {
                if (page == Tab.EDITOR && (xScroll > 0 || yScroll > 0)) {
                    editor.code.scrollTo(xScroll, yScroll)
                }
            }
        }
        updateNavigation()
        guard(tick)
        back?.invoke()
        back = null
        if (Build.VERSION.SDK_INT >= 33 && page != Tab.LIBRARY) {
            val callback = android.window.OnBackInvokedCallback { navigate(Tab.LIBRARY) }
            onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, callback)
            back = { onBackInvokedDispatcher.unregisterOnBackInvokedCallback(callback) }
        }
    }

    // Android 13+ uses the OnBackInvokedCallback registered in navigate(). Android 11/12
    // lack that dispatcher and still need the legacy system button/gesture callback.
    @SuppressLint("GestureBackNavigation")
    @Deprecated("Used for Android 11 and 12")
    override fun onBackPressed() {
        if (page != Tab.LIBRARY) navigate(Tab.LIBRARY) else super.onBackPressed()
    }

    private fun updateNavigation() {
        shownState = Spy.state
        nav.removeAllViews()
        val small = resources.configuration.screenHeightDp < 460
        nav.pad(8, if (small) 3 else 6)
        Tab.entries.forEach { tab ->
            if (BuildConfig.STANDALONE && tab == Tab.EDITOR) return@forEach
            val current = tab == page
            val tint = if (current) tones.accent else tones.muted
            val caption = if (BuildConfig.STANDALONE && tab == Tab.LIBRARY) "首页"
            else if (tab == Tab.LOGS) when (shownState) {
                "running" -> "运行中"
                "paused" -> "已暂停"
                "stopping" -> "停止中"
                else -> tab.title
            } else tab.title
            val item = if (small) row() else column()
            item.gravity = Gravity.CENTER
            val symbol = if (BuildConfig.STANDALONE && tab == Tab.LIBRARY) Icon.PLAY else tab.symbol
            item.put(mark(symbol, tint), if (small) 28 else 52, if (small) 30 else 28)
                .background = round(if (current) tones.soft else 0, 18)
            item.put(label(caption, 12, tint, current), -2, top = if (small) 0 else 2)
            item.isSelected = current
            item.contentDescription = caption
            item.action { if (page != tab || page == Tab.LIBRARY) navigate(tab) }
            nav.put(item, 0, if (small) 44 else 55, 1f)
        }
    }

    internal fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_SHORT).show()
    internal fun guard(block: () -> Unit) {
        try {
            block()
        } catch (e: Exception) {
            toast(e.message ?: "操作失败")
        }
    }
    internal fun copy(text: String) {
        getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("Spy Lua", text))
        if (Build.VERSION.SDK_INT < 33) toast("已复制")
    }
    internal fun titleRow(title: String): LinearLayout = row().apply {
        pad(16, 7)
        put(label(title, 22, tones.ink, true).oneLine(), 0, weight = 1f)
        minimumHeight = dp(60)
    }

    @Deprecated("Framework document picker")
    override fun onActivityResult(request: Int, result: Int, intent: Intent?) {
        super.onActivityResult(request, result, intent)
        if (SystemPrompt.result(request, result, intent)) return
        if (libraryBackupResult(request, result, intent)) return
        if (workspace.onResult(request, result, intent)) return
        if (result == RESULT_OK) intent?.data?.let { documentResult(request, it) }
    }

    @Deprecated("Framework permission callback")
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        advancedPermissionResult(requestCode)
    }
}
