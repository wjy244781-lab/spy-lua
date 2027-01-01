package dev.spy.automation

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.os.SystemClock
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.roundToInt
import kotlin.math.sqrt

internal class Ocr(private val device: Device, private val check: () -> Unit) {
    companion object {
        private val busy = AtomicBoolean(false)
        private val direct = Executor { it.run() }
    }

    fun call(op: String, args: JSONArray, tap: (Point, Rect) -> Boolean): JSONArray {
        val query = if (op == "clickOcr") args.string(0).trim() else null
        val options = if (op == "ocrEx") VisualOptions(args, 0, "filter", "zoom") else null
        val coords = options?.region ?: args
        require(query == null || query.isNotEmpty()) { "OCR 查询文字不能为空" }
        val start = if (query == null) 0 else 1
        require(coords.length() == start || coords.length() == start + 4) { "OCR 区域须为左、上、右、下四个坐标" }
        // A click must use what is currently displayed, even during a frozen-frame analysis.
        val image = if (query == null) device.screenshot() else device.liveScreenshot()
        val screen = Rect(0, 0, image.width, image.height)
        val x = device.horizontal(image.width)
        val y = device.vertical(image.height)
        val region: Rect
        val input: Bitmap
        try {
            region = if (coords.length() == start) screen else Rect(
                x.pixel(coords.integer(start)), y.pixel(coords.integer(start + 1)),
                x.toPhysical(coords.integer(start + 2)), y.toPhysical(coords.integer(start + 3)),
            )
            require(region.width() >= 32 && region.height() >= 32) { "OCR 区域至少需要 32 × 32 物理像素" }
            input = crop(image, region, options)
        } finally {
            image.recycle()
        }
        val inputWidth = input.width
        val inputHeight = input.height
        val text = recognize(input)
        check()

        // ML Kit returns coordinates relative to the scaled crop, not the display.
        fun physical(box: Rect?): Rect? {
            val clipped = Rect(box ?: return null)
            if (!clipped.intersect(0, 0, inputWidth, inputHeight)) return null
            fun u(px: Int) = region.left + (px.toDouble() * region.width() / inputWidth).roundToInt()
            fun v(py: Int) = region.top + (py.toDouble() * region.height() / inputHeight).roundToInt()
            return Rect(u(clipped.left), v(clipped.top), u(clipped.right), v(clipped.bottom))
        }

        val lines = JSONArray()
        for (block in text.textBlocks) {
            for (line in block.lines) {
                if (query != null) {
                    val hit = if (line.text.trim() == query) line.boundingBox else
                        line.elements.firstOrNull { it.text.trim() == query }?.boundingBox
                    val result = physical(hit) ?: continue
                    return JSONArray().put(tap(Point(result.centerX(), result.centerY()), screen))
                }
                val box = physical(line.boundingBox) ?: continue
                lines.put(JSONObject().apply {
                    put("text", line.text.take(1024))
                    put("x", x.toLogical(box.centerX()))
                    put("y", y.toLogical(box.centerY()))
                    put("left", x.toLogical(box.left))
                    put("top", y.toLogical(box.top))
                    put("right", x.toLogical(box.right))
                    put("bottom", y.toLogical(box.bottom))
                })
                if (lines.length() == 500) return JSONArray().put(lines)
            }
        }
        return if (query == null) JSONArray().put(lines) else JSONArray().put(false)
    }

    private fun crop(image: Bitmap, region: Rect, options: VisualOptions?): Bitmap {
        val scale = minOf(options?.zoom ?: 1.0, sqrt(3_000_000.0 / region.width() / region.height()))
        val width = maxOf(32, (region.width() * scale).roundToInt())
        val height = maxOf(32, (region.height() * scale).roundToInt())
        val output = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        try {
            Canvas(output).drawBitmap(image, region, Rect(0, 0, width, height), Paint(Paint.FILTER_BITMAP_FLAG))
            options?.filter?.render(output, check)
            return output
        } catch (failure: Throwable) {
            output.recycle()
            throw failure
        }
    }

    /** A stopped script may abandon its result, but the bitmap must outlive ML Kit's async task. */
    private fun recognize(input: Bitmap): Text {
        if (!busy.compareAndSet(false, true)) {
            input.recycle()
            error("上一次文字识别仍在执行")
        }
        val done = CountDownLatch(1)
        var client: TextRecognizer? = null
        var taskOwnsInput = false
        fun release() {
            try {
                client?.close()
            } finally {
                input.recycle()
                busy.set(false)
                done.countDown()
            }
        }
        try {
            check()
            val recognizer = TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())
            client = recognizer
            val task = recognizer.process(InputImage.fromBitmap(input, 0))
            task.addOnCompleteListener(direct) { release() }
            taskOwnsInput = true
            val deadline = SystemClock.elapsedRealtime() + 15_000
            while (!done.await(80, TimeUnit.MILLISECONDS)) {
                check()
                if (SystemClock.elapsedRealtime() >= deadline) error("文字识别超时，请缩小识别区域")
            }
            if (!task.isSuccessful) error("文字识别失败：${task.exception?.message.orEmpty()}")
            return task.result
        } finally {
            if (!taskOwnsInput) release()
        }
    }
}
