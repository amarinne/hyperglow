package com.eza.hyperglow.ui

import com.eza.hyperglow.aod.StoredXiaomiCapabilityReport
import com.eza.hyperglow.root.capability.HookInstallTarget
import com.eza.hyperglow.root.capability.XiaomiCapability
import com.eza.hyperglow.root.capability.XiaomiSymbolProbe

/**
 * UI gates mirror the capability required by each runtime feature.
 *
 * AOD surface attachment is shared with Samsung, while lifetime and brightness currently use
 * Xiaomi-only seams. Keeping those gates separate prevents a usable surface from advertising an
 * inert control on another host.
 */
internal data class SurfaceCapabilityGates(
    val aodSurface: Boolean,
    val aodLifetime: Boolean,
    val aodBrightness: Boolean,
    val aodBrightnessBlockedByFullAod: Boolean,
    val aodPositionFollowing: Boolean,
    val raiseToAod: Boolean,
    val suppressStockAod: Boolean,
    val lockscreenHost: Boolean,
    val lockscreenEditorGesture: Boolean
)

internal fun resolveSurfaceCapabilityGates(
    report: StoredXiaomiCapabilityReport,
    fullScreenAodActive: Boolean = false
): SurfaceCapabilityGates {
    val aodSurface = report.has(XiaomiCapability.AOD_SURFACE)
    val aodLifetime = report.has(XiaomiCapability.AOD_LIFETIME_GUARD)
    val hasExplicitBrightnessEvidence =
        XiaomiSymbolProbe.AOD_BRIGHTNESS.name in report.rawProbes ||
            HookInstallTarget.AOD_BRIGHTNESS.wireKey in report.hookInstallOutcomes ||
            report.has(XiaomiCapability.AOD_BRIGHTNESS)
    val brightnessHookSupported = if (hasExplicitBrightnessEvidence) {
        report.has(XiaomiCapability.AOD_BRIGHTNESS) &&
            report.isHookHealthy(HookInstallTarget.AOD_BRIGHTNESS)
    } else {
        aodLifetime
    }
    val aodBrightnessBlockedByFullAod = aodLifetime && brightnessHookSupported && fullScreenAodActive
    return SurfaceCapabilityGates(
        aodSurface = aodSurface,
        aodLifetime = aodLifetime,
        // Brightness mode targets the Xiaomi standard-AOD doze adapter. Samsung has no resolved
        // brightness adapter, and Xiaomi Full-screen AOD skips setDozeScreenBrightness entirely.
        aodBrightness = aodLifetime && brightnessHookSupported && !fullScreenAodActive,
        aodBrightnessBlockedByFullAod = aodBrightnessBlockedByFullAod,
        aodPositionFollowing = report.has(XiaomiCapability.AOD_POSITION_UPDATES) &&
            report.isHookHealthy(HookInstallTarget.AOD_POSITION),
        raiseToAod = report.has(XiaomiCapability.RAISE_TO_AOD),
        suppressStockAod = aodSurface,
        lockscreenHost = report.has(XiaomiCapability.LOCKSCREEN_HOST) &&
            report.has(XiaomiCapability.LOCKSCREEN_GEOMETRY),
        lockscreenEditorGesture = report.has(XiaomiCapability.LOCKSCREEN_EDITOR_GESTURE)
    )
}

/**
 * Whether the stored movement interval changes anything on AOD. With stock content hidden, the lyrics
 * shift on it whatever clock placement is stored; otherwise only a moving clock placement uses it.
 */
internal fun SurfaceCapabilityGates.usesMovementInterval(
    suppressStockAodContent: Boolean,
    positionFollowing: Boolean,
    burnInPattern: String
): Boolean = aodSurface && (
    suppressStockAodContent ||
        (aodPositionFollowing && positionFollowing && !burnInPattern.isStaticClockPlacement())
    )
