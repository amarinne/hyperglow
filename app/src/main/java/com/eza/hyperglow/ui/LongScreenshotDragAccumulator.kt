package com.eza.hyperglow.ui

/**
 * Pure vertical drag accumulator backing [LongScreenshotScrollProxyView].
 *
 * MIUI scrolling screenshots inject upward drag gestures and watch `View.getScrollY()` deltas to
 * decide whether more content remains. Capping accumulated scroll prevents runaway capture on
 * short screens, and resetting after [SESSION_GAP_MS] allows subsequent captures to start clean.
 */
internal class LongScreenshotDragAccumulator(
    private val maxScrollPx: Int = DEFAULT_MAX_SCROLL_PX
) {
    private var lastY = Float.NaN
    private var lastEventMs = 0L
    private var total = 0

    val scrollY: Int get() = total

    fun onDown(y: Float, nowMs: Long) {
        if (total >= maxScrollPx && nowMs - lastEventMs >= SESSION_GAP_MS) total = 0
        lastY = y
        lastEventMs = nowMs
    }

    fun onMove(y: Float, nowMs: Long) {
        if (lastY.isNaN()) return
        total = minOf(total + (lastY - y).toInt(), maxScrollPx)
        lastY = y
        lastEventMs = nowMs
    }

    fun onEnd(nowMs: Long) {
        lastY = Float.NaN
        lastEventMs = nowMs
    }

    companion object {
        const val DEFAULT_MAX_SCROLL_PX = 60_000
        private const val SESSION_GAP_MS = 1_500L
    }
}
