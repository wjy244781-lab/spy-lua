package dev.spy.ui

import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.*
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.*
import kotlin.math.roundToInt

internal val Context.dark: Boolean
    get() = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK ==
        Configuration.UI_MODE_NIGHT_YES

internal class Palette(private val night: Boolean) {
    private fun paint(light: Long, dark: Long) = (if (night) dark else light).toInt()
    val page = paint(0xfff3f6f9, 0xff10171f)
    val card = paint(0xffffffff, 0xff19232e)
    val ink = paint(0xff13263d, 0xffedf4fb)
    val muted = paint(0xff5c6d80, 0xffa7b9ca)
    val line = paint(0xffdce5eb, 0xff2e3f50)
    val accent = paint(0xff006e65, 0xff69e3cd)
    val soft = paint(0xffdef5ee, 0xff173f3b)
    val danger = paint(0xffad3141, 0xffff9ca4)
    val redSoft = paint(0xffffecee, 0xff482531)
    val blue = paint(0xff315d9c, 0xff92bdff)
    val blueSoft = paint(0xffe8f0ff, 0xff213854)
}

private val day = Palette(false)
private val night = Palette(true)
internal val Context.tones get() = if (dark) night else day
internal fun Context.dp(value: Int) = (value * resources.displayMetrics.density).roundToInt()
internal fun View.pad(horizontal: Int, vertical: Int = horizontal) =
    setPadding(context.dp(horizontal), context.dp(vertical), context.dp(horizontal), context.dp(vertical))

internal fun Context.round(color: Int, radius: Int = 14, border: Int = 0) =
    GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
        if (border != 0) setStroke(dp(1), border)
    }

internal fun View.action(color: Int = 0, radius: Int = 12, click: () -> Unit) {
    val ink = ColorStateList.valueOf(if (context.dark) 0x29ffffff else 0x21165176)
    background = RippleDrawable(ink, context.round(color, radius), context.round(Color.WHITE, radius))
    isFocusable = true
    setOnClickListener { click() }
}

internal fun Context.column() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
internal fun Context.row() = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
internal fun Context.card() = column().apply { background = round(tones.card, 16, tones.line) }
internal fun Context.scroll(content: View) = ScrollView(this).apply {
    isFillViewport = true
    clipToPadding = false
    addView(content, MATCH_PARENT, WRAP_CONTENT)
}

internal fun <T : View> LinearLayout.put(
    child: T, w: Int = MATCH_PARENT, h: Int = WRAP_CONTENT,
    weight: Float = 0f, top: Int = 0, start: Int = 0
): T {
    fun px(value: Int) = if (value > 0) context.dp(value) else value
    addView(child, LinearLayout.LayoutParams(px(w), px(h), weight).apply {
        topMargin = context.dp(top)
        marginStart = context.dp(start)
    })
    return child
}

internal fun LinearLayout.rule() {
    put(View(context).apply { setBackgroundColor(context.tones.line) }, h = 1)
}

internal fun Context.label(
    value: CharSequence, size: Int = 14, color: Int = tones.ink, bold: Boolean = false
) = TextView(this).apply {
    text = value
    setTextColor(color)
    setTextSize(TypedValue.COMPLEX_UNIT_SP, size.toFloat())
    if (bold) typeface = Typeface.DEFAULT_BOLD
    includeFontPadding = false
    setLineSpacing(0f, 1.09f)
}

internal fun TextView.oneLine() = apply {
    setSingleLine()
    ellipsize = TextUtils.TruncateAt.END
}

internal fun Context.entry(description: String, value: String = "") = EditText(this).apply {
    hint = description
    contentDescription = description
    setSingleLine()
    setTextColor(tones.ink)
    setHintTextColor(tones.muted)
    setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
    setText(value)
    setSelection(value.length)
    background = round(tones.page, 10, tones.line)
    pad(12, 11)
    minimumHeight = dp(48)
}

internal fun Context.button(
    title: String, icon: Icon? = null, tint: Int = tones.accent, fill: Int = tones.soft,
    click: () -> Unit
) = label(title, 14, tint, true).oneLine().apply {
    gravity = Gravity.CENTER
    minimumHeight = dp(44)
    pad(10, 7)
    if (icon != null) {
        // TextView centers only the text; shift the leading icon by the same free space.
        val glyph = Glyph(context, icon, tint, 18) {
            val line = layout
            if (line == null || line.lineCount == 0) 0f else {
                val inset = (width - compoundPaddingLeft - compoundPaddingRight - line.getLineWidth(0)) / 2f
                if (layoutDirection == View.LAYOUT_DIRECTION_RTL) -inset.coerceAtLeast(0f) else inset.coerceAtLeast(0f)
            }
        }
        setCompoundDrawablesRelativeWithIntrinsicBounds(glyph, null, null, null)
        compoundDrawablePadding = dp(5)
    }
    action(fill, 11, click)
}

internal fun Context.mark(icon: Icon, tint: Int, size: Int = 22) = ImageView(this).apply {
    scaleType = ImageView.ScaleType.CENTER
    setImageDrawable(Glyph(context, icon, tint, size))
}

internal fun Context.iconButton(title: String, icon: Icon, tint: Int = tones.ink, click: () -> Unit) =
    mark(icon, tint).apply {
        contentDescription = title
        tooltipText = title
        action(click = click)
    }

internal enum class Icon {
    FOLDER, CODE, CONSOLE, TOOLS, FILE, PLUS, PLAY, PAUSE, STOP, MORE, CHEVRON,
    IMPORT, EXPORT, SAVE, UNDO, COPY, CLEAR, CLOCK, BOOK, TARGET, PHONE, IMAGE,
    OVERLAY, ACCESS, CLOSE, CHECK, BLUETOOTH, WIFI, UP, REFRESH, SLIDERS
}

/** Small line icons in a 24 × 24 viewport. */
internal class Glyph(
    ctx: Context, private val icon: Icon, color: Int, size: Int,
    private val labelOffset: (() -> Float)? = null
) : Drawable() {
    private val side = ctx.dp(size)
    private val pen = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = color
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
        strokeWidth = 1.85f
    }
    override fun getIntrinsicWidth() = side
    override fun getIntrinsicHeight() = side
    override fun setAlpha(alpha: Int) { pen.alpha = alpha; invalidateSelf() }
    override fun setColorFilter(filter: ColorFilter?) { pen.colorFilter = filter; invalidateSelf() }
    @Deprecated("Deprecated in Android")
    override fun getOpacity() = PixelFormat.TRANSLUCENT

    override fun draw(canvas: Canvas) {
        canvas.save()
        canvas.translate(bounds.left + (labelOffset?.invoke() ?: 0f), bounds.top.toFloat())
        canvas.scale(bounds.width() / 24f, bounds.height() / 24f)
        fun line(vararg points: Int) {
            val path = Path()
            path.moveTo(points[0].toFloat(), points[1].toFloat())
            for (i in 2 until points.size step 2) path.lineTo(points[i].toFloat(), points[i+1].toFloat())
            canvas.drawPath(path, pen)
        }
        fun box(l: Int, t: Int, r: Int, b: Int) =
            canvas.drawRoundRect(l.toFloat(), t.toFloat(), r.toFloat(), b.toFloat(), 2f, 2f, pen)
        fun circle(x: Int, y: Int, radius: Float) = canvas.drawCircle(x.toFloat(), y.toFloat(), radius, pen)
        pen.style = Paint.Style.STROKE
        when (icon) {
            Icon.FOLDER -> { line(2,7,2,4,9,4,12,7,21,7,21,19,2,19,2,7); line(2,8,10,8) }
            Icon.CODE -> { line(7,7,2,12,7,17); line(17,7,22,12,17,17); line(14,4,10,20) }
            Icon.CONSOLE -> { box(2,4,22,20); line(6,9,9,12,6,15); line(12,15,17,15) }
            Icon.TOOLS -> { box(3,3,10,10); box(14,3,21,10); box(3,14,10,21); box(14,14,21,21) }
            Icon.FILE -> { line(5,2,14,2,19,7,19,22,5,22,5,2); line(14,2,14,7,19,7); line(9,12,15,12); line(9,16,13,16) }
            Icon.PLUS -> { line(5,12,19,12); line(12,5,12,19) }
            Icon.PLAY -> { pen.style = Paint.Style.FILL_AND_STROKE; line(6,4,19,12,6,20,6,4) }
            Icon.PAUSE -> { pen.strokeWidth = 4f; line(8,5,8,19); line(16,5,16,19) }
            Icon.STOP -> { pen.style = Paint.Style.FILL; box(5,5,19,19) }
            Icon.MORE -> { pen.style = Paint.Style.FILL; listOf(5,12,19).forEach { circle(12,it,1.8f) } }
            Icon.CHEVRON -> line(9,6,15,12,9,18)
            Icon.IMPORT, Icon.EXPORT -> {
                line(4,15,4,20,20,20,20,15); line(12,3,12,15)
                if (icon == Icon.IMPORT) line(7,10,12,15,17,10) else line(7,8,12,3,17,8)
            }
            Icon.SAVE -> { line(3,3,16,3,21,8,21,21,3,21,3,3); line(7,3,7,9,15,9,15,3); line(7,21,7,14,17,14,17,21) }
            Icon.UNDO -> { line(9,5,3,11,9,17); line(3,11,14,11); canvas.drawArc(7f,11f,21f,25f,270f,90f,false,pen) }
            Icon.COPY -> { box(8,8,21,21); line(5,16,3,16,3,3,16,3,16,5) }
            Icon.CLEAR -> { line(3,6,21,6); line(5,6,6,21,18,21,19,6); line(9,6,9,3,15,3,15,6); line(10,10,10,17); line(14,10,14,17) }
            Icon.CLOCK -> { circle(12,12,9f); line(12,7,12,12,16,14) }
            Icon.BOOK -> { box(3,3,21,21); line(12,3,12,21); line(6,8,9,8); line(15,8,18,8) }
            Icon.TARGET -> { circle(12,12,8f); circle(12,12,3f); line(12,1,12,5); line(12,19,12,23); line(1,12,5,12); line(19,12,23,12) }
            Icon.PHONE -> { box(5,2,19,22); line(10,18,14,18) }
            Icon.IMAGE -> { box(3,3,21,21); circle(8,8,1.5f); line(3,18,9,12,12,15,16,11,21,16) }
            Icon.OVERLAY -> { box(3,4,16,15); box(9,10,21,20) }
            Icon.ACCESS -> { circle(12,4,2f); line(3,8,12,10,21,8); line(12,10,12,14); line(7,21,12,14,17,21) }
            Icon.CLOSE -> { line(6,6,18,18); line(6,18,18,6) }
            Icon.CHECK -> line(4,12,9,17,20,6)
            Icon.BLUETOOTH -> line(5,6,18,17,12,22,12,2,18,7,5,18)
            Icon.WIFI -> {
                listOf(6, 11, 16).forEach { r ->
                    canvas.drawArc(12f-r, 20f-r, 12f+r, 20f+r, 227f, 86f, false, pen)
                }
                pen.style = Paint.Style.FILL
                circle(12,20,1.5f)
            }
            Icon.UP -> { line(5,11,12,4,19,11); line(12,4,12,20) }
            Icon.REFRESH -> {
                canvas.drawArc(4f,4f,20f,20f,28f,298f,false,pen)
                line(19,3,19,8,14,8)
            }
            Icon.SLIDERS -> {
                line(3,7,7,7); circle(10,7,3f); line(13,7,21,7)
                line(3,17,11,17); circle(14,17,3f); line(17,17,21,17)
            }
        }
        canvas.restore()
    }
}
