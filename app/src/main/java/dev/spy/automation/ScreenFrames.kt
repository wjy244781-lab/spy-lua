package dev.spy.automation

/**
 * Owns at most one retained image for a single script worker. A failed refresh or a
 * window change must not silently mix pixels from different frames in a batch.
 */
internal class ScreenFrames<T : Any, K : Any>(
    private val capture: () -> T,
    private val identity: () -> K,
    private val release: (T) -> Unit,
) : AutoCloseable {
    private var pinned = false
    private var frame: T? = null
    private var key: K? = null

    fun keep(enabled: Boolean) {
        close()
        if (!enabled) return
        pinned = true
        key = identity()
        frame = capture()
        validate()
    }

    fun invalidate() {
        val previous = frame
        frame = null
        key = null
        if (previous != null) release(previous)
    }

    private fun validate(): T {
        val current = frame ?: error("固定帧已失效，请重新调用 keepScreen(true) 或取消固定")
        try {
            check(key == identity()) { "活动窗口或屏幕已改变，请重新调用 keepScreen(true) 或取消固定" }
        } catch (e: Exception) {
            invalidate()
            throw e
        }
        return current
    }

    /** Only the owner recycles the image. The callback must not retain it. */
    fun <R> read(block: (T) -> R): R {
        if (pinned) return block(validate())
        val temporary = capture()
        return try {
            block(temporary)
        } finally {
            release(temporary)
        }
    }

    /** Callers that manage their own lifetime get a copy when a frame is retained. */
    fun owned(copy: (T) -> T): T = if (pinned) copy(validate()) else capture()

    override fun close() {
        pinned = false
        invalidate()
    }
}
