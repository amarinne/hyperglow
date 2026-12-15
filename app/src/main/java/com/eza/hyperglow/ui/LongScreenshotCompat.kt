package com.eza.hyperglow.ui

import android.content.Context
import android.os.Build
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import com.eza.hyperglow.logging.AppLog

/**
 * MIUI / HyperOS scrolling-screenshot compatibility proxy for Jetpack Compose activities.
 *
 * MIUI's `LongScreenshotUtils$ContentPort.canScrollVertically` rejects `AndroidComposeView`
 * directly. Placing a transparent proxy beneath the Compose host lets MIUI select a scrollable
 * target and forward synthetic drag events to Compose on the main thread while reporting
 * accumulated vertical drag via `scrollTo`. Installed only on Xiaomi/MIUI/HyperOS devices.
 */
internal class LongScreenshotScrollProxyView(context: Context) : View(context) {
    var touchTarget: View? = null

    private val drag = LongScreenshotDragAccumulator()

    init {
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        isFocusable = false
        isClickable = false
        contentDescription = null
    }

    override fun canScrollVertically(direction: Int): Boolean = true

    private fun syncScrollOffset() {
        scrollTo(0, drag.scrollY)
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        val target = touchTarget ?: return false
        val nowMs = SystemClock.uptimeMillis()
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> drag.onDown(event.y, nowMs)
            MotionEvent.ACTION_MOVE -> drag.onMove(event.y, nowMs)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> drag.onEnd(nowMs)
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            syncScrollOffset()
            forwardToTarget(target, event)
        } else {
            val copy = MotionEvent.obtain(event)
            val posted = post {
                val current = touchTarget
                if (current != null) {
                    syncScrollOffset()
                    forwardToTarget(current, copy)
                }
                copy.recycle()
            }
            if (!posted) copy.recycle()
        }
        return false
    }

    private fun forwardToTarget(target: View, event: MotionEvent) {
        val dx = (left - target.left).toFloat()
        val dy = (top - target.top).toFloat()
        event.offsetLocation(dx, dy)
        try {
            target.dispatchTouchEvent(event)
        } finally {
            event.offsetLocation(-dx, -dy)
        }
    }
}

internal fun isXiaomiMiuiDevice(): Boolean {
    val manufacturer = Build.MANUFACTURER.orEmpty()
    val brand = Build.BRAND.orEmpty()
    return manufacturer.equals("Xiaomi", ignoreCase = true) ||
        brand.equals("Xiaomi", ignoreCase = true) ||
        brand.equals("Redmi", ignoreCase = true) ||
        brand.equals("POCO", ignoreCase = true)
}

internal fun ComponentActivity.installLongScreenshotProxy() {
    if (!isXiaomiMiuiDevice()) return
    val content = findViewById<ViewGroup>(android.R.id.content) ?: return
    if (content.getChildAt(0) is LongScreenshotScrollProxyView) return
    val host = (content.childCount - 1 downTo 0)
        .map { content.getChildAt(it) }
        .firstOrNull { it !is LongScreenshotScrollProxyView }
        ?: return
    val proxy = LongScreenshotScrollProxyView(this).apply { touchTarget = host }
    content.addView(
        proxy,
        0,
        ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        )
    )
    AppLog.i("MainActivity", "Long screenshot proxy installed host=${host.javaClass.name}")
}
