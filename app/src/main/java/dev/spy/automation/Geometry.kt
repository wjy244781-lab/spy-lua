package dev.spy.automation

import kotlin.math.roundToInt

/** Maps pixel centres and rectangle boundaries separately. Rectangles use exclusive ends. */
internal class Axis(val logical: Int, private val physical: Int) {
    init {
        require(logical > 0 && physical > 0) { "屏幕尺寸无效" }
    }

    private fun scale(value: Int, from: Int, to: Int): Int {
        require(value in 0..from) { "坐标 $value 超出范围 0..$from" }
        if (value == from) return to
        return (value.toDouble() * to / from).roundToInt().coerceAtMost(to - 1)
    }

    fun toPhysical(value: Int) = scale(value, logical, physical)
    fun toLogical(value: Int) = scale(value, physical, logical)

    fun pixel(value: Int): Int {
        require(value in 0 until logical) { "坐标 $value 超出像素范围 0..${logical - 1}" }
        return toPhysical(value)
    }

    fun delta(value: Int): Int {
        require(value in -logical..logical) { "偏移量超出屏幕范围" }
        return (value.toDouble() * physical / logical).roundToInt()
    }

    /** Apply both scale factors in floating point so small templates are rounded only once. */
    fun scaledLength(size: Int, factor: Double): Int =
        maxOf(1, (size * factor * physical / logical).roundToInt())
}

internal data class Point(val x: Int, val y: Int)
internal data class ColorOffset(val dx: Int, val dy: Int, val rgb: Int, val deviation: Int? = null)
