package com.eza.hyperglow.root.xiaomi.model

import android.view.View
import com.eza.hyperglow.root.aod.AodDrawWakePulseResult
import com.eza.hyperglow.root.aod.shouldActivateSurfaceOnlyDrawWakeRenewal
import com.eza.hyperglow.root.projection.shouldRenewAodDraw
import com.eza.hyperglow.root.render.CanvasCadenceDriver
import com.eza.hyperglow.root.render.InteractiveVsyncCadence
import com.eza.hyperglow.root.render.PacedVsyncCadence
import com.eza.hyperglow.root.surface.LyricSurfaceKind

internal const val XIAOMI_FALLBACK_DOZE_MIN_VSYNC_INTERVAL_NANOS = 30_000_000L
internal const val XIAOMI_FALLBACK_REVEAL_DELAY_MS = 24L

/**
 * Full Xiaomi HyperOS / MIUI hosts expose `AODView.mWakeLock` and/or `AOD_LIFETIME_GUARD` and
 * require Handler-paced 16 ms frames because HyperOS throttles `Choreographer` in doze. Partially
 * supported builds without either seam fall back to paced VSync, preserving baseline parity.
 */
internal fun shouldUseXiaomiDozeHandlerCadence(
    hasHostWakeLock: Boolean,
    hasLifetimeGuard: Boolean
): Boolean = hasHostWakeLock || hasLifetimeGuard

internal fun createXiaomiCadenceDriver(
    hasHostWakeLock: Boolean,
    hasLifetimeGuard: Boolean
): CanvasCadenceDriver = if (shouldUseXiaomiDozeHandlerCadence(hasHostWakeLock, hasLifetimeGuard)) {
    XiaomiHandlerDozeCadence()
} else {
    PacedVsyncCadence(XIAOMI_FALLBACK_DOZE_MIN_VSYNC_INTERVAL_NANOS)
}

/**
 * Xiaomi draw-wake renewal policy preserving both full-capability (`AOD_LIFETIME_GUARD` present)
 * and partial-capability (`AOD_SURFACE` only) builds.
 */
internal fun shouldActivateXiaomiDrawWakeRenewal(
    surfaceKind: LyricSurfaceKind,
    hasAodSurface: Boolean,
    hasLifetimeGuard: Boolean,
    attached: Boolean,
    sceneActive: Boolean,
    effectivelyVisible: Boolean,
    pendingStockMotion: Boolean,
    keepAlive: Boolean,
    playbackActive: Boolean,
    animationActive: Boolean
): Boolean {
    if (surfaceKind != LyricSurfaceKind.AOD || !attached || !sceneActive) return false
    if (hasLifetimeGuard) {
        return shouldRenewAodDraw(
            surfaceKind = surfaceKind,
            attached = attached,
            sceneActive = sceneActive,
            effectivelyVisible = effectivelyVisible,
            pendingStockMotion = pendingStockMotion,
            keepAlive = keepAlive
        )
    }
    return shouldActivateSurfaceOnlyDrawWakeRenewal(
        surfaceKind = surfaceKind,
        hasAodSurface = hasAodSurface,
        attached = attached,
        sceneActive = sceneActive,
        effectivelyVisible = effectivelyVisible,
        keepAlive = keepAlive,
        playbackActive = playbackActive,
        animationActive = animationActive
    )
}

/**
 * Xiaomi fullscreen stock suppression only engages once `mTableModeContainer` actually holds
 * stock content children so orientation sensors do not arm prematurely on an empty container.
 */
internal fun shouldSuppressXiaomiContainer(containerChildCount: Int): Boolean =
    containerChildCount > 0

/**
 * Xiaomi HyperOS / MIUI 16 ms Handler doze cadence driver.
 */
internal class XiaomiHandlerDozeCadence(
    private val postDelayed: (View, Runnable, Long) -> Unit = { view, action, delay ->
        view.postDelayed(action, delay)
    },
    private val removeCallbacks: (View, Runnable) -> Unit = { view, action ->
        view.removeCallbacks(action)
    }
) : CanvasCadenceDriver {
    override val modeTag: String = "handler"
    override val suppressesOffBeatInvalidation: Boolean = false

    private var activeCheck: (() -> Boolean)? = null
    private var inactiveCallback: (() -> Unit)? = null
    private var tickCallback: (() -> Unit)? = null
    private val frameRunnable = Runnable {
        if (activeCheck?.invoke() != true) {
            inactiveCallback?.invoke()
            return@Runnable
        }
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
        val floorMs = (minIntervalFloorNanos / 1_000_000L).coerceAtLeast(0L)
        removeCallbacks(view, frameRunnable)
        postDelayed(view, frameRunnable, maxOf(delayMs, floorMs))
    }

    override fun cancel(view: View) {
        removeCallbacks(view, frameRunnable)
        activeCheck = null
        inactiveCallback = null
        tickCallback = null
    }
}

/**
 * Lockscreen cadence that survives full-screen AOD, where the keyguard keeps drawing while the
 * panel dozes: display VSync while interactive, the AOD Handler pacing while [isDozing].
 */
internal class DozeSwitchingCadence(
    private val isDozing: () -> Boolean,
    private val interactive: CanvasCadenceDriver = InteractiveVsyncCadence(),
    private val doze: CanvasCadenceDriver = XiaomiHandlerDozeCadence()
) : CanvasCadenceDriver {
    private var active = interactive

    override val modeTag: String get() = active.modeTag
    override val suppressesOffBeatInvalidation: Boolean get() = active.suppressesOffBeatInvalidation

    override fun scheduleNext(
        view: View,
        delayMs: Long,
        isActive: () -> Boolean,
        onInactive: () -> Unit,
        onTick: () -> Unit,
        minIntervalFloorNanos: Long
    ) {
        val next = if (isDozing()) doze else interactive
        if (next !== active) {
            active.cancel(view)
            active = next
        }
        active.scheduleNext(view, delayMs, isActive, onInactive, onTick, minIntervalFloorNanos)
    }

    override fun onDrawFinished(view: View, isGateActive: () -> Boolean) =
        active.onDrawFinished(view, isGateActive)

    override fun cancel(view: View) = active.cancel(view)

    override fun consumeDiagnosticSuffix(): String = active.consumeDiagnosticSuffix()
}

internal class HostDrawWakeAttempt(
    val result: AodDrawWakePulseResult,
    val error: Exception? = null
)

/**
 * Pulses `AODView.mWakeLock` through the two plugin methods HyperOS exposes. They belong to a
 * plugin class that varies by AOD build, so anything but [AodDrawWakePulseResult.SUCCESS] means the
 * caller has no draw lock and must take its own.
 */
internal fun pulseHostDrawWakeLock(wakeLock: Any, timeoutMs: Long): HostDrawWakeAttempt {
    val type = wakeLock.javaClass
    val setMaximum = runCatching {
        type.getMethod("setMaxAcquireTime", Long::class.javaPrimitiveType)
    }.getOrNull()
    val acquire = runCatching { type.getMethod("acquire", String::class.java) }.getOrNull()
    if (setMaximum == null || acquire == null) {
        return HostDrawWakeAttempt(AodDrawWakePulseResult.MISSING_METHOD)
    }
    return try {
        setMaximum.isAccessible = true
        acquire.isAccessible = true
        setMaximum.invoke(wakeLock, timeoutMs)
        acquire.invoke(wakeLock, "HyperGlowUpdate")
        HostDrawWakeAttempt(AodDrawWakePulseResult.SUCCESS)
    } catch (error: Exception) {
        HostDrawWakeAttempt(AodDrawWakePulseResult.INVOCATION_FAILED, error)
    }
}
