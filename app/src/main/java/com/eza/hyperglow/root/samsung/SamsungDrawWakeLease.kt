package com.eza.hyperglow.root.samsung

import android.os.Handler
import android.os.Looper
import android.view.ViewGroup
import com.eza.hyperglow.root.aod.AodDrawWakeReleaseMode
import com.eza.hyperglow.root.aod.SystemDrawWakeLease
import com.eza.hyperglow.root.aod.resolveDrawWakeReleaseMode
import com.eza.hyperglow.root.aod.shouldActivateSurfaceOnlyDrawWakeRenewal
import com.eza.hyperglow.root.surface.LyricSurfaceKind

/**
 * Draw-wake renewal policy for Samsung One UI `DozeService`, whose AOD idles in
 * `STATE_DOZE_SUSPEND`.
 */
internal fun shouldActivateSamsungDrawWakeRenewal(
    surfaceKind: LyricSurfaceKind,
    hasAodSurface: Boolean,
    attached: Boolean,
    sceneActive: Boolean,
    effectivelyVisible: Boolean,
    keepAlive: Boolean,
    playbackActive: Boolean,
    animationActive: Boolean
): Boolean = shouldActivateSurfaceOnlyDrawWakeRenewal(
    surfaceKind = surfaceKind,
    hasAodSurface = hasAodSurface,
    attached = attached,
    sceneActive = sceneActive,
    effectivelyVisible = effectivelyVisible,
    keepAlive = keepAlive,
    playbackActive = playbackActive,
    animationActive = animationActive
)

/**
 * Samsung-named wrapper over host-neutral [SystemDrawWakeLease] managing bounded
 * `PowerManager.DRAW_WAKE_LOCK` (`0x80`) leases and 500 ms settle pulses.
 */
internal class SamsungDrawWakeLease(
    mainHandlerProvider: () -> Handler = { Handler(Looper.getMainLooper()) },
    rootProvider: () -> ViewGroup?,
    isSceneActiveProvider: () -> Boolean
) {
    private val delegate = SystemDrawWakeLease(
        logTag = TAG,
        mainHandlerProvider = mainHandlerProvider,
        rootProvider = rootProvider,
        isSceneActiveProvider = isSceneActiveProvider
    )

    val isRenewalActive: Boolean get() = delegate.isRenewalActive

    fun setRenewalActive(active: Boolean, settle: Boolean = false) =
        delegate.setRenewalActive(active, settle)

    fun shouldSkipRedundantPulse(wakeRequired: Boolean): Boolean =
        delegate.shouldSkipRedundantPulse(wakeRequired)

    fun pulseForActiveState(root: ViewGroup) = delegate.pulseForActiveState(root)

    fun pulseSettle(root: ViewGroup) = delegate.pulseSettle(root)

    fun detach() = delegate.detach()

    companion object {
        private const val TAG = "SamsungDrawWakeLease"

        internal fun releaseMode(
            attached: Boolean,
            sceneActive: Boolean,
            surfaceWasVisible: Boolean
        ): AodDrawWakeReleaseMode = resolveDrawWakeReleaseMode(
            attached = attached,
            sceneActive = sceneActive,
            surfaceWasVisible = surfaceWasVisible
        )
    }
}
