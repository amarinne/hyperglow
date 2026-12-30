package com.eza.hyperglow.root.render

import android.view.Choreographer
import android.view.Display
import android.view.View

internal const val EFFECTIVE_ALPHA_THRESHOLD = 0.01f

internal data class EffectiveCadenceInputs(
    val attached: Boolean,
    val sceneActive: Boolean,
    val ownVisible: Boolean,
    val windowVisible: Boolean,
    val aggregatedVisible: Boolean,
    val effectiveAlpha: Float,
    val timedOrTransitionActive: Boolean,
    val handoffActive: Boolean = false,
    val verifiedDozeHost: Boolean = false,
    val panelDark: Boolean = false
)

internal fun isEffectiveCadenceActive(inputs: EffectiveCadenceInputs): Boolean =
    isEffectiveCadenceActive(
        attached = inputs.attached,
        sceneActive = inputs.sceneActive,
        ownVisible = inputs.ownVisible,
        windowVisible = inputs.windowVisible,
        aggregatedVisible = inputs.aggregatedVisible,
        effectiveAlpha = inputs.effectiveAlpha,
        timedOrTransitionActive = inputs.timedOrTransitionActive,
        handoffActive = inputs.handoffActive,
        verifiedDozeHost = inputs.verifiedDozeHost,
        panelDark = inputs.panelDark
    )

internal fun isEffectiveCadenceActive(
    attached: Boolean,
    sceneActive: Boolean,
    ownVisible: Boolean,
    windowVisible: Boolean,
    aggregatedVisible: Boolean,
    effectiveAlpha: Float,
    timedOrTransitionActive: Boolean,
    handoffActive: Boolean,
    verifiedDozeHost: Boolean,
    panelDark: Boolean
): Boolean =
    attached &&
        !panelDark &&
        sceneActive &&
        ownVisible &&
        timedOrTransitionActive &&
        (verifiedDozeHost ||
            windowVisible &&
            aggregatedVisible &&
            (handoffActive || effectiveAlpha > EFFECTIVE_ALPHA_THRESHOLD))

/**
 * A dark panel shows no frame, so a frame loop on one only burns CPU. A phone in a pocket keeps the
 * AOD surface attached with its display off for as long as the music plays. The owner has to
 * re-evaluate the cadence when the display lights up: a view gets `onScreenStateChanged`, but a view
 * in an overlay does not, so the AOD surface does it from its display listener.
 */
internal fun isPanelDark(view: View): Boolean = view.display?.state == Display.STATE_OFF

/**
 * Whether an `onDraw` pass needs to re-evaluate cadence. A draw requested by the active cadence
 * tick just checked cadence on the same frame; non-cadence draws (initial draw, ancestor alpha
 * reveal, or external invalidation) still re-sync so cadence can start.
 */
internal fun shouldSyncCadenceOnDraw(
    fromCadenceTick: Boolean,
    cadenceActive: Boolean
): Boolean = !fromCadenceTick || !cadenceActive

internal enum class CadenceChange { NONE, START, STOP }

internal class EffectiveCadenceGate {
    private var active = false

    val isActive: Boolean get() = active

    fun update(nextActive: Boolean): CadenceChange = when {
        nextActive && !active -> {
            active = true
            CadenceChange.START
        }
        !nextActive && active -> {
            active = false
            CadenceChange.STOP
        }
        else -> CadenceChange.NONE
    }
}

internal fun frameIntervalForTiming(
    contentVisible: Boolean,
    timingActive: Boolean,
    exitTransitionActive: Boolean = false
): Long = if (contentVisible && (timingActive || exitTransitionActive)) 16L else 0L

internal fun shouldDrawOnVsyncFrame(
    frameTimeNanos: Long,
    lastDrawnFrameTimeNanos: Long,
    minIntervalNanos: Long
): Boolean = minIntervalNanos <= 0L ||
    lastDrawnFrameTimeNanos <= 0L ||
    frameTimeNanos < lastDrawnFrameTimeNanos ||
    frameTimeNanos - lastDrawnFrameTimeNanos >= minIntervalNanos

/**
 * Detects BLAST BufferQueue saturation during low-power doze VSync pacing: when SurfaceFlinger's
 * VSync clock drifts faster than the panel hardware TE (or an external clock redraw injects an
 * off-beat buffer), `ThreadedRenderer.syncAndDrawFrame()` stalls waiting for RenderThread's
 * `dequeueBuffer()`. Skipping a single beat after consecutive stalls drains the extra queued buffer.
 */
internal class VsyncBackpressureTracker(
    private val minIntervalNanos: Long,
    private val stallThresholdNanos: Long = DEFAULT_BACKPRESSURE_THRESHOLD_NANOS,
    private val consecutiveTriggerCount: Int = 2
) {
    private var consecutiveStalls = 0
    private var drainPending = false
    private var drainCount = 0

    fun recordPostDrawSyncNanos(elapsedNanos: Long): Boolean {
        if (minIntervalNanos <= 0L) return false
        if (elapsedNanos >= stallThresholdNanos) {
            consecutiveStalls++
            if (consecutiveStalls >= consecutiveTriggerCount) {
                consecutiveStalls = 0
                drainPending = true
                return true
            }
        } else {
            consecutiveStalls = 0
        }
        return false
    }

    fun effectiveMinIntervalNanos(): Long =
        if (drainPending && minIntervalNanos > 0L) minIntervalNanos * 2L else minIntervalNanos

    fun onFrameDrawn() {
        if (drainPending) {
            drainPending = false
            drainCount++
        }
    }

    fun consumeDrainCount(): Int {
        val count = drainCount
        drainCount = 0
        return count
    }

    fun reset() {
        consecutiveStalls = 0
        drainPending = false
        drainCount = 0
    }

    companion object {
        internal const val DEFAULT_BACKPRESSURE_THRESHOLD_NANOS = 5_000_000L
    }
}

/**
 * Host-supplied frame-scheduling strategy for [AodLyricCanvasView].
 *
 * Different hosts have incompatible doze pacing mechanics (lockscreen unthrottled VSync,
 * Xiaomi 16 ms Handler doze cadence, or Choreographer-paced doze with BufferQueue backpressure
 * draining). Implementing this contract keeps the canvas renderer unaware of OEM scheduling details.
 */
internal interface CanvasCadenceDriver {
    val modeTag: String
    val suppressesOffBeatInvalidation: Boolean

    fun scheduleNext(
        view: View,
        delayMs: Long,
        isActive: () -> Boolean,
        onInactive: () -> Unit,
        onTick: () -> Unit,
        minIntervalFloorNanos: Long = 0L
    )

    fun onDrawFinished(view: View, isGateActive: () -> Boolean) = Unit

    fun cancel(view: View)

    fun consumeDiagnosticSuffix(): String = ""
}

/** Interactive surfaces follow display VSync unless the profile limits animation. */
internal class InteractiveVsyncCadence : PacedVsyncCadence(0L)

/**
 * Host-neutral Choreographer-paced doze cadence with post-draw BufferQueue backpressure draining.
 * OEM adapters supply their target minimum interval and stall threshold.
 */
internal open class PacedVsyncCadence(
    private val minIntervalNanos: Long,
    stallThresholdNanos: Long = VsyncBackpressureTracker.DEFAULT_BACKPRESSURE_THRESHOLD_NANOS,
    override val modeTag: String = if (minIntervalNanos > 0L) "vsync30" else "vsync"
) : CanvasCadenceDriver {
    override val suppressesOffBeatInvalidation: Boolean = minIntervalNanos > 0L

    private val backpressureTracker = VsyncBackpressureTracker(
        minIntervalNanos = minIntervalNanos,
        stallThresholdNanos = stallThresholdNanos
    )
    private var vsyncCallbackScheduled = false
    private var lastDrawnFrameTimeNanos = 0L
    private var lastDrawFinishedAtNanos = 0L
    private var requestedMinIntervalFloorNanos = 0L
    private var afterDrawCheckPending = false
    private var activeCheck: (() -> Boolean)? = null
    private var inactiveCallback: (() -> Unit)? = null
    private var tickCallback: (() -> Unit)? = null
    private var gateActiveCheck: (() -> Boolean)? = null

    private val afterDrawCheck = Runnable {
        afterDrawCheckPending = false
        val finishedAt = lastDrawFinishedAtNanos
        if (finishedAt <= 0L || gateActiveCheck?.invoke() != true) return@Runnable
        val elapsedNanos = (System.nanoTime() - finishedAt).coerceAtLeast(0L)
        backpressureTracker.recordPostDrawSyncNanos(elapsedNanos)
    }

    private val vsyncFrameCallback = Choreographer.FrameCallback { frameTimeNanos ->
        vsyncCallbackScheduled = false
        if (activeCheck?.invoke() != true) {
            inactiveCallback?.invoke()
            return@FrameCallback
        }
        val effectiveInterval = maxOf(
            backpressureTracker.effectiveMinIntervalNanos(),
            // Allow for fractional display clocks (e.g. 59.94 Hz) and timestamp rounding.
            requestedMinIntervalFloorNanos - 500_000L
        )
        if (!shouldDrawOnVsyncFrame(frameTimeNanos, lastDrawnFrameTimeNanos, effectiveInterval)) {
            postVsyncCallback()
            return@FrameCallback
        }
        backpressureTracker.onFrameDrawn()
        lastDrawnFrameTimeNanos = frameTimeNanos
        tickCallback?.invoke()
    }

    override fun scheduleNext(
        view: View,
        delayMs: Long,
        isActive: () -> Boolean,
        onInactive: () -> Unit,
        onTick: () -> Unit,
        minIntervalFloorNanos: Long
    ) {
        activeCheck = isActive
        inactiveCallback = onInactive
        tickCallback = onTick
        requestedMinIntervalFloorNanos = minIntervalFloorNanos.coerceAtLeast(0L)
        postVsyncCallback()
    }

    override fun onDrawFinished(view: View, isGateActive: () -> Boolean) {
        if (minIntervalNanos <= 0L || !isGateActive()) return
        gateActiveCheck = isGateActive
        lastDrawFinishedAtNanos = System.nanoTime()
        if (!afterDrawCheckPending) {
            afterDrawCheckPending = true
            view.post(afterDrawCheck)
        }
    }

    override fun cancel(view: View) {
        if (afterDrawCheckPending) {
            afterDrawCheckPending = false
            view.removeCallbacks(afterDrawCheck)
        }
        lastDrawFinishedAtNanos = 0L
        backpressureTracker.reset()
        if (vsyncCallbackScheduled) {
            vsyncCallbackScheduled = false
            Choreographer.getInstance().removeFrameCallback(vsyncFrameCallback)
        }
        lastDrawnFrameTimeNanos = 0L
        requestedMinIntervalFloorNanos = 0L
        activeCheck = null
        inactiveCallback = null
        tickCallback = null
        gateActiveCheck = null
    }

    override fun consumeDiagnosticSuffix(): String =
        if (minIntervalNanos > 0L) " drains=${backpressureTracker.consumeDrainCount()}" else ""

    private fun postVsyncCallback() {
        if (vsyncCallbackScheduled) return
        vsyncCallbackScheduled = true
        Choreographer.getInstance().postFrameCallback(vsyncFrameCallback)
    }
}
