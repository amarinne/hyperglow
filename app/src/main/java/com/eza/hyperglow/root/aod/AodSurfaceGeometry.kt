package com.eza.hyperglow.root.aod

import android.graphics.Rect
import android.view.View
import android.view.ViewGroup
import java.lang.ref.WeakReference
import kotlin.math.roundToInt

internal data class AodSurfaceRect(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int
) {
    val width: Int get() = right - left
    val height: Int get() = bottom - top
}

internal data class AodCanvasSize(
    val width: Int,
    val height: Int
)

internal data class AodRenderedClockBounds(
    val top: Int,
    val bottom: Int
) {
    val height: Int get() = bottom - top
}

/** Canvas padding, in root pixels, that keeps lyric content clear of stock AOD chrome. */
internal data class AodStockReserve(val topPx: Int, val bottomPx: Int)

/** A stock AOD view the module hid, with the visibility to put back on exit. */
internal class HiddenStockContent(
    val view: WeakReference<View>,
    val priorVisibility: Int
)

internal enum class AodDrawWakePulseResult {
    SUCCESS,
    MISSING_WAKE_LOCK,
    MISSING_METHOD,
    INVOCATION_FAILED
}

internal fun shouldLogDrawWakePulseResult(
    previous: AodDrawWakePulseResult?,
    current: AodDrawWakePulseResult
): Boolean = previous != current

/** Where an unmeasurable stock AOD clock is assumed to start, as a share of the panel height. */
internal const val UNMEASURED_AOD_CLOCK_TOP_FRACTION = 0.45f

/** Measured bounds at least this tall describe the container, not the clock. */
internal const val UNMEASURED_AOD_CLOCK_SPAN_FRACTION = 0.9f

/**
 * Stock clock bounds safe to reserve against.
 *
 * Bounds that span nearly the entire panel describe the container rather than the clock itself;
 * treat an unmeasurable clock as the lower band a stock AOD clock occupies so lyrics keep the
 * top half instead of collapsing to zero height.
 */
internal fun usableAodClockBounds(
    bounds: AodRenderedClockBounds,
    rootHeight: Int
): AodRenderedClockBounds {
    if (rootHeight <= 0) return bounds
    val spanningHeight = (rootHeight * UNMEASURED_AOD_CLOCK_SPAN_FRACTION).roundToInt()
    if (bounds.height in 1 until spanningHeight) return bounds
    return AodRenderedClockBounds(
        (rootHeight * UNMEASURED_AOD_CLOCK_TOP_FRACTION).roundToInt(),
        rootHeight
    )
}

internal fun calculateAodSurfaceRect(
    rootWidth: Int,
    rootHeight: Int,
    stockBottom: Int,
    margin: Int,
    desiredWidth: Int,
    desiredHeight: Int,
    translationX: Int = 0,
    safeBottom: Int? = null,
    anchor: String = "below_stock_clock",
    verticalBias: Float = 0.5f
): AodSurfaceRect {
    val boundedWidth = desiredWidth.coerceIn(0, rootWidth.coerceAtLeast(0))
    val maxLeft = (rootWidth - boundedWidth).coerceAtLeast(0)
    val left = ((rootWidth - boundedWidth) / 2 + translationX).coerceIn(0, maxLeft)
    val visibleBottom = (minOf(rootHeight, safeBottom ?: rootHeight) - margin).coerceAtLeast(0)
    val safeTop = (stockBottom + margin).coerceIn(0, visibleBottom)
    val height = desiredHeight.coerceIn(0, visibleBottom - safeTop)
    val top = when (anchor) {
        "screen_center" -> safeTop + (visibleBottom - safeTop - height) / 2
        "screen_bottom_safe" -> visibleBottom - height
        "custom_vertical_bias" -> safeTop +
            ((visibleBottom - safeTop - height) * verticalBias.coerceIn(0f, 1f)).roundToInt()
        else -> safeTop
    }
    return AodSurfaceRect(left, top, left + boundedWidth, top + height)
}

internal fun stockBottomInRoot(rootWindowY: Int, childWindowY: Int, childHeight: Int): Int =
    childWindowY - rootWindowY + childHeight

internal fun hasUsableAodRootSize(width: Int, height: Int): Boolean = width > 0 && height > 0

/**
 * Native-style logical landscape frame: long axis x short axis. Layout runs in this frame as if
 * the window itself rotated; one rigid draw transform maps it onto the fullscreen portrait view.
 */
internal fun aodLandscapeCanvasSize(rootWidth: Int, rootHeight: Int): AodCanvasSize = AodCanvasSize(
    width = maxOf(rootWidth, rootHeight).coerceAtLeast(0),
    height = minOf(rootWidth, rootHeight).coerceAtLeast(0)
)

internal fun didLayoutBoundsChange(
    left: Int,
    top: Int,
    right: Int,
    bottom: Int,
    oldLeft: Int,
    oldTop: Int,
    oldRight: Int,
    oldBottom: Int
): Boolean = left != oldLeft || top != oldTop || right != oldRight || bottom != oldBottom

internal fun shouldReuseAodSurfaceLayout(
    surfaceVisible: Boolean,
    surfaceLeft: Int,
    surfaceTop: Int,
    surfaceRight: Int,
    surfaceBottom: Int,
    rootWidth: Int,
    rootHeight: Int,
    canvasWidth: Int,
    canvasHeight: Int,
    expectedCanvasWidth: Int,
    layoutRequested: Boolean
): Boolean = surfaceVisible &&
    !layoutRequested &&
    rootWidth > 0 &&
    rootHeight > 0 &&
    surfaceLeft == 0 &&
    surfaceTop == 0 &&
    surfaceRight == rootWidth &&
    surfaceBottom == rootHeight &&
    canvasWidth == expectedCanvasWidth &&
    canvasHeight == rootHeight

internal fun smoothAodRevealProgress(progress: Float): Float {
    val value = progress.coerceIn(0f, 1f)
    return value * value * (3f - 2f * value)
}

/**
 * Reusable zero-allocation collector measuring the clipped, effectively-visible vertical bounds
 * of descendants inside a stock AOD container in root coordinates.
 */
internal class RenderedBoundsCollector(
    private val minVisibleAlpha: Float = 0.02f
) {
    private val rootLocation = IntArray(2)
    private val union = Rect()
    private val scratch = Rect()

    fun measure(
        root: ViewGroup,
        container: ViewGroup,
        previous: AodRenderedClockBounds?
    ): AodRenderedClockBounds? {
        root.getLocationInWindow(rootLocation)
        union.setEmpty()
        var found = false
        for (index in 0 until container.childCount) {
            found = collect(container.getChildAt(index), container.alpha, root) || found
        }
        if (!found || union.bottom <= union.top) return null
        return previous?.takeIf { it.top == union.top && it.bottom == union.bottom }
            ?: AodRenderedClockBounds(union.top, union.bottom)
    }

    private fun collect(
        view: View,
        inheritedAlpha: Float,
        root: ViewGroup
    ): Boolean {
        if (view.visibility != View.VISIBLE || view.width <= 0 || view.height <= 0) return false
        val effectiveAlpha = inheritedAlpha * view.alpha
        if (effectiveAlpha <= minVisibleAlpha) return false
        if (view is ViewGroup && view.childCount > 0) {
            var childRendered = false
            for (index in 0 until view.childCount) {
                childRendered = collect(view.getChildAt(index), effectiveAlpha, root) || childRendered
            }
            if (childRendered) return true
            if (view.background == null && view.willNotDraw()) return false
        }
        if (!view.getGlobalVisibleRect(scratch) || scratch.height() <= 0) return false
        scratch.offset(-rootLocation[0], -rootLocation[1])
        if (!scratch.intersect(0, 0, root.width, root.height)) return false
        if (union.isEmpty) union.set(scratch) else union.union(scratch)
        return true
    }
}
