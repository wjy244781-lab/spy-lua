package dev.spy.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.text.Editable
import android.text.InputType
import android.text.Spanned
import android.text.TextWatcher
import android.text.style.ForegroundColorSpan
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.LinearLayout

/** Separate gutter keeps line numbers fixed while the text scrolls horizontally. */
internal class LuaEditor(context: Context) : LinearLayout(context) {
    var changed: () -> Unit = {}
    var save: () -> Unit = {}
    private var loading = false
    private val syntax = Runnable { highlight() }
    val code = EditText(context).apply {
        setOnKeyListener { _, key, event ->
            when {
                event.isCtrlPressed && key == KeyEvent.KEYCODE_S -> {
                    if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) save()
                    true
                }
                key == KeyEvent.KEYCODE_TAB && !event.isShiftPressed -> {
                    if (event.action == KeyEvent.ACTION_DOWN) insert("    ")
                    true
                }
                else -> false
            }
        }
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
            InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        importantForAutofill = IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        setHorizontallyScrolling(true)
        gravity = Gravity.TOP or Gravity.START
        background = null
        setTextColor(context.tones.ink)
        setHintTextColor(context.tones.muted)
        hint = "-- 在这里编写 Lua 脚本"
        contentDescription = "Lua 脚本源码"
        textSize = 14f
        typeface = Typeface.MONOSPACE
        setLineSpacing(context.dp(4).toFloat(), 1f)
        includeFontPadding = false
        pad(10, 12)
        isVerticalScrollBarEnabled = true
        isSaveEnabled = false
    }
    private val gutter = object : View(context) {
        private val pen = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.RIGHT
            typeface = Typeface.MONOSPACE
            textSize = code.textSize * 0.86f
            color = context.tones.muted
        }

        override fun onDraw(canvas: Canvas) {
            val layout = code.layout ?: return
            val offset = code.totalPaddingTop - code.scrollY
            val first = layout.getLineForVertical(-offset)
            val last = layout.getLineForVertical(height - offset)
            for (line in first..last) {
                val number = (line + 1).toString()
                val scale = (width - context.dp(6)) / pen.measureText(number)
                canvas.save()
                val y = (layout.getLineBaseline(line) + offset).toFloat()
                if (scale < 1f) canvas.scale(scale, scale, width.toFloat(), y)
                canvas.drawText(number, (width - context.dp(7)).toFloat(), y, pen)
                canvas.restore()
            }
        }
    }
    init {
        setBackgroundColor(context.tones.card)
        gutter.setBackgroundColor(context.tones.page)
        put(gutter, 43, LayoutParams.MATCH_PARENT)
        put(code, 0, LayoutParams.MATCH_PARENT, 1f)
        code.setOnScrollChangeListener { _, _, _, _, _ -> gutter.invalidate() }
        code.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable) {
                gutter.invalidate()
                code.removeCallbacks(syntax)
                code.postDelayed(syntax, if (loading) 0L else 170L)
                if (!loading) changed()
            }
        })
    }

    fun load(value: String, cursor: Int = 0) {
        loading = true
        code.setText(value)
        code.setSelection(cursor.coerceIn(0, value.length))
        loading = false
    }

    fun undo() = code.onTextContextMenuItem(android.R.id.undo)

    fun insert(value: String, offset: Int = value.length) {
        val start = minOf(code.selectionStart, code.selectionEnd).coerceAtLeast(0)
        val end = maxOf(code.selectionStart, code.selectionEnd).coerceAtLeast(start)
        code.requestFocus()
        code.text.replace(start, end, value)
        code.setSelection((start + offset).coerceIn(0, code.length()))
    }

    private class ColorToken(tint: Int) : ForegroundColorSpan(tint)
    private val keywords = setOf(
        "and", "break", "do", "else", "elseif", "end", "false", "for", "function",
        "goto", "if", "in", "local", "nil", "not", "or", "repeat", "return", "then",
        "true", "until", "while"
    )

    // A bounded scan prevents huge imports or unterminated strings from stalling input.
    private fun highlight() {
        val source = code.text
        source.getSpans(0, source.length, ColorToken::class.java).forEach(source::removeSpan)
        if (source.length > 48 * 1024) return
        val palette = context.tones
        val literal = if (context.dark) 0xfff6be86.toInt() else 0xff9e4d04.toInt()
        val keyword = if (context.dark) 0xffd1b6ff.toInt() else 0xff713f9f.toInt()
        val s = source.toString()
        var pos = 0
        var count = 0
        while (pos < s.length && count < 2500) {
            val start = pos
            val c = s[pos++]
            val tint = when {
                s.startsWith("--[[", start) || s.startsWith("[[", start) -> {
                    val close = s.indexOf("]]", pos + 1)
                    pos = if (close < 0) s.length else close + 2
                    if (c == '-') palette.muted else literal
                }
                s.startsWith("--", start) -> {
                    val newline = s.indexOf('\n', pos)
                    pos = if (newline < 0) s.length else newline
                    palette.muted
                }
                c == '"' || c == '\'' -> {
                    while (pos < s.length) {
                        val next = s[pos++]
                        if (next == c || next == '\n') break
                        if (next == '\\' && pos < s.length) pos++
                    }
                    literal
                }
                c.isDigit() -> {
                    while (pos < s.length && (s[pos].isLetterOrDigit() || s[pos] == '.')) pos++
                    palette.blue
                }
                c.isLetter() || c == '_' -> {
                    while (pos < s.length && (s[pos].isLetterOrDigit() || s[pos] == '_')) pos++
                    when {
                        s.substring(start, pos) in keywords -> keyword
                        s.getOrNull(pos) == '(' -> palette.accent
                        else -> continue
                    }
                }
                else -> continue
            }
            source.setSpan(ColorToken(tint), start, pos, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            count++
        }
    }
}
