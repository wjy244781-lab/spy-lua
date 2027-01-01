package dev.spy.automation

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityService.ScreenshotResult
import android.accessibilityservice.AccessibilityService.TakeScreenshotCallback
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.os.Build
import android.os.SystemClock
import android.view.Display
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/** Serializes preview, OCR, and Lua capture requests. All blocking work runs off the main thread. */
internal class Captures(private val service: AutomationService) {
    private val lock = ReentrantLock(true)
    private var nextCapture = 0L
    private data class Reply(val shot: ScreenshotResult? = null, val error: Int = 0)

    fun capture(access: WindowAccess, display: () -> Rect, checkpoint: () -> Unit): Bitmap {
        repeat(3) {
            checkpoint()
            val bitmap = lock.withLock {
                val delay = nextCapture - SystemClock.elapsedRealtime()
                if (delay > 0) Thread.sleep(delay)
                // Don't queue a stale request after waiting for the preceding frame.
                val scope = access.scope()
                val size = display()
                require(size.width().toLong() * size.height() <= 12_000_000L) { "屏幕过大，暂不支持截屏" }
                nextCapture = SystemClock.elapsedRealtime() + 380
                request(scope, size, access, display)
            }
            if (bitmap != null) return bitmap
        }
        error("系统限制截屏频率，请稍后重试")
    }

    /** null requests a retry only for the system rate limit. */
    private fun request(scope: Scope?, size: Rect, access: WindowAccess, display: () -> Rect): Bitmap? {
        val future = CompletableFuture<Reply>()
        val callback = object : TakeScreenshotCallback {
            override fun onSuccess(screenshot: ScreenshotResult) {
                // A late callback after cancellation still owns its hardware buffer.
                if (!future.complete(Reply(screenshot))) screenshot.hardwareBuffer.close()
            }
            override fun onFailure(errorCode: Int) {
                future.complete(Reply(error = errorCode))
            }
        }
        try {
            if (scope != null && Build.VERSION.SDK_INT >= 34) {
                service.takeScreenshotOfWindow(scope.id, service.mainExecutor, callback)
            } else {
                service.takeScreenshot(Display.DEFAULT_DISPLAY, service.mainExecutor, callback)
            }
            val reply = future.get(3500, TimeUnit.MILLISECONDS)
            if (reply.error == AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT) return null
            val shot = reply.shot ?: error("截屏失败，系统错误码 ${reply.error}（请检查窗口是否允许截屏）")
            check(display() == size && access.scope() == scope) { "截屏期间目标窗口或屏幕发生变化，请重试" }
            val image = Bitmap.wrapHardwareBuffer(shot.hardwareBuffer, shot.colorSpace)
                ?: error("无法读取系统截图")
            val software = try {
                image.copy(Bitmap.Config.ARGB_8888, true) ?: error("无法复制系统截图")
            } finally {
                image.recycle()
            }
            return normalize(software, size, scope)
        } catch (_: TimeoutException) {
            error("等待系统截图超时")
        } finally {
            if (!future.cancel(false)) future.getNow(null)?.shot?.hardwareBuffer?.close()
        }
    }

    /** Preserve physical coordinates for a scoped window. Mask all pixels outside it on Android 11–13. */
    private fun normalize(image: Bitmap, size: Rect, scope: Scope?): Bitmap {
        if (scope != null && Build.VERSION.SDK_INT >= 34) {
            if (scope.bounds == size && image.width == size.width() && image.height == size.height()) return image
            try {
                val full = Bitmap.createBitmap(size.width(), size.height(), Bitmap.Config.ARGB_8888)
                val canvas = Canvas(full)
                canvas.drawColor(Color.BLACK)
                canvas.drawBitmap(image, null, scope.bounds, null)
                return full
            } finally {
                image.recycle()
            }
        }
        if (image.width != size.width() || image.height != size.height()) {
            image.recycle()
            error("截屏尺寸与当前显示器不一致")
        }
        if (scope != null) {
            val canvas = Canvas(image)
            val save = canvas.save()
            canvas.clipOutRect(scope.bounds)
            canvas.drawColor(Color.BLACK)
            canvas.restoreToCount(save)
            for (overlay in scope.covered) {
                val state = canvas.save()
                canvas.clipRect(overlay)
                canvas.drawColor(Color.BLACK)
                canvas.restoreToCount(state)
            }
        }
        return image
    }
}
