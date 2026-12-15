package com.eza.hyperglow.root.xiaomi.model

import android.view.View
import com.eza.hyperglow.root.aod.shouldActivateSurfaceOnlyDrawWakeRenewal
import com.eza.hyperglow.root.projection.shouldRenewAodDraw
import com.eza.hyperglow.root.render.CanvasCadenceDriver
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
internal class XiaomiHandlerDozeCadence : CanvasCadenceDriver {
    override val modeTag: String = "handler"
    override val suppressesOffBeatInvalidation: Boolean = false

    private var tickCallback: (() -> Unit)? = null
    private val frameRunnable = Runnable { tickCallback?.invoke() }

    override fun scheduleNext(
        view: View,
        delayMs: Long,
        isActive: () -> Boolean,
        onInactive: () -> Unit,
        onTick: () -> Unit,
        minIntervalFloorNanos: Long
    ) {
        tickCallback = onTick
        val floorMs = (minIntervalFloorNanos / 1_000_000L).coerceAtLeast(0L)
        view.postDelayed(frameRunnable, maxOf(delayMs, floorMs))
    }

    override fun cancel(view: View) {
        view.removeCallbacks(frameRunnable)
        tickCallback = null
    }
}
