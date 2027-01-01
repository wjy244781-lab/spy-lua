package dev.spy.ui

import android.app.AlertDialog
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.InputFilter
import android.text.InputType
import android.view.View
import android.widget.ArrayAdapter
import android.widget.CheckBox
import android.widget.EditText
import android.widget.Spinner
import dev.spy.Spy
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.lang.ref.WeakReference
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** Only the visible Spy activity can present a script form. No cross-app dialogs. */
internal object ScriptForm {
    private val main = Handler(Looper.getMainLooper())
    private var owner = WeakReference<MainActivity>(null)
    private var visible: AlertDialog? = null

    fun attach(activity: MainActivity) { owner = WeakReference(activity) }
    fun detach(activity: MainActivity) {
        if (owner.get() === activity) {
            visible?.dismiss()
            owner.clear()
        }
    }

    fun request(items: JSONArray, check: () -> Unit): JSONArray {
        val spec = FormSpec(items)
        val script = Spy.name
        val key = spec.key(script)
        val prefs = key?.let { Spy.context.getSharedPreferences("form_presets", Context.MODE_PRIVATE) }
        val saved = key?.let { prefs?.getString(it, null) }?.let {
            try { JSONObject(it) } catch (_: JSONException) { null }
        }
        val done = CountDownLatch(1)
        val cancelled = AtomicBoolean()
        val output = JSONArray()
        var dialog: AlertDialog? = null
        var failure: Exception? = null
        main.post {
            if (cancelled.get()) return@post
            try {
                val activity = owner.get() ?: error("请先将应用切到前台再使用参数表单与对话框")
                val content = FormContent(activity, spec, script, saved)
                val builder = AlertDialog.Builder(activity).setTitle(activity.getString(dev.spy.R.string.app_name) + " · " + when (spec.kind) {
                    "form" -> "脚本参数"
                    "alert" -> "脚本提示"
                    "confirm" -> "脚本确认"
                    else -> "脚本输入"
                }).setView(activity.scroll(content.body))
                if (spec.kind != "alert") builder.setNegativeButton("取消", null)
                if (saved != null && prefs != null) {
                    // Let the user forget a preset without returning its contents to this script.
                    builder.setNeutralButton("清除预设并取消") { _, _ ->
                        if (!cancelled.get()) prefs.edit().remove(key).apply()
                    }
                }
                val positive = when (spec.kind) {
                    "alert" -> "知道了"
                    "form" -> "继续"
                    else -> "确定"
                }
                val shown = builder.setPositiveButton(positive, null)
                    .setOnDismissListener {
                        if (visible === it) visible = null
                        done.countDown()
                    }.show()
                dialog = shown
                visible = shown
                // Attach after show so invalid input does not dismiss the form or lose other edits.
                shown.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                    if (cancelled.get() || !shown.isShowing || owner.get() !== activity) return@setOnClickListener
                    try {
                        val result = content.submit() ?: return@setOnClickListener
                        if (content.remember && prefs != null && result is JSONObject) {
                            prefs.edit().putString(key, spec.save(result)).apply()
                        }
                        output.put(result)
                    } catch (e: Exception) {
                        failure = e
                    }
                    shown.dismiss()
                }
            } catch (e: Exception) {
                failure = e
                done.countDown()
            }
        }
        try {
            val timeout = SystemClock.elapsedRealtime() + 180_000
            while (!done.await(50, TimeUnit.MILLISECONDS)) {
                check()
                if (SystemClock.elapsedRealtime() > timeout) error("等待脚本对话框超时")
            }
            failure?.let { throw it }
            return output
        } finally {
            cancelled.set(true)
            main.post { dialog?.dismiss() }
        }
    }
}

private class FormContent(
    private val ctx: MainActivity,
    private val spec: FormSpec,
    script: String,
    saved: JSONObject?
) {
    val body = ctx.column().apply { pad(22, 12) }
    private val readers = linkedMapOf<String, () -> Any?>()
    private var input: EditText? = null
    private var saveBox: CheckBox? = null
    val remember get() = saveBox?.isChecked == true

    init {
        with(ctx) {
            body.put(label("来自脚本「$script」。请勿填写密码或隐私信息。", 13, tones.muted))
            if (spec.title.isNotEmpty()) body.put(label(spec.title, 17, tones.ink, true), top = 14)
            if (spec.message.isNotEmpty()) body.put(label(spec.message, 15), top = 12)
            if (spec.kind == "input") input = edit("输入文字", spec.initial)
            if (saved != null) {
                body.put(label("已载入「${spec.preset}」中仍有效的配置，请核对后继续。", 13, tones.accent), top = 10)
            }
            for (field in spec.fields) bind(field, field.restore(saved))
            if (spec.preset != null) {
                body.put(label("本机预设 · ${spec.preset}", 14, tones.ink, true), top = 18)
                body.put(label("配置会以明文保存在本应用内。同名脚本可再次显示这些值，点继续后即可读取。", 13, tones.muted), top = 6)
                saveBox = box("保存本次配置", false)
            }
        }
    }

    private fun edit(hint: String, text: String, limit: Int = 256): EditText =
        body.put(ctx.entry(hint, text).apply {
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
            filters = arrayOf(InputFilter.LengthFilter(limit))
        }, top = 6)

    private fun box(caption: String, checked: Boolean) = body.put(CheckBox(ctx).apply {
        text = caption
        isChecked = checked
        minimumHeight = ctx.dp(48)
        setTextColor(ctx.tones.ink)
    }, top = 3)

    private fun bind(field: FormField, value: Any?) {
        val name = field.name
        if (field.type != "switch") {
            val caption = if (field.type == "multi") "$name · 可多选" else name
            body.put(ctx.label(caption, 14, ctx.tones.ink, true), top = 15)
        }
        when (field.type) {
            "switch" -> {
                val toggle = box(name, value == true)
                readers[name] = { toggle.isChecked }
            }
            "number" -> {
                val rule = requireNotNull(field.numeric)
                body.put(ctx.label(rule.hint, 13, ctx.tones.muted), top = 4)
                val numeric = edit(name, (value as? Number)?.let(rule::display).orEmpty(), 384)
                var keyboard = InputType.TYPE_CLASS_NUMBER
                if (rule.allowsNegative) keyboard = keyboard or InputType.TYPE_NUMBER_FLAG_SIGNED
                if (rule.allowsDecimal) keyboard = keyboard or InputType.TYPE_NUMBER_FLAG_DECIMAL
                numeric.setRawInputType(keyboard)
                readers[name] = {
                    try {
                        rule.read(numeric.text.toString())
                    } catch (e: IllegalArgumentException) {
                        numeric.requestFocus()
                        numeric.error = e.message
                        null
                    }
                }
            }
            "select" -> {
                val choices = body.put(Spinner(ctx, Spinner.MODE_DROPDOWN).apply {
                    contentDescription = name
                    minimumHeight = ctx.dp(48)
                    adapter = ArrayAdapter(ctx, android.R.layout.simple_spinner_item, field.options).apply {
                        setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
                    }
                    setSelection(field.options.indexOf(value as String))
                }, top = 4)
                readers[name] = { field.options[choices.selectedItemPosition] }
            }
            "multi" -> {
                val selected = value as JSONArray
                val marked = List(selected.length()) { selected.getString(it) }
                val boxes = field.options.map { box(it, it in marked) }
                readers[name] = { JSONArray(field.options.filterIndexed { i, _ -> boxes[i].isChecked }) }
            }
            else -> {
                val text = edit(name, value as String)
                readers[name] = { text.text.toString() }
            }
        }
    }

    fun submit(): Any? {
        if (spec.kind != "form") return input?.text?.toString() ?: true
        val result = JSONObject()
        for ((name, read) in readers) result.put(name, read() ?: return null)
        return result
    }
}
