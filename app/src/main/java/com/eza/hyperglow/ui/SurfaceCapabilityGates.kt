package com.eza.hyperglow.ui

import com.eza.hyperglow.aod.StoredXiaomiCapabilityReport
import com.eza.hyperglow.root.capability.XiaomiCapability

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
    val aodBrightnessBlockedByFullAod = aodLifetime && fullScreenAodActive
    return SurfaceCapabilityGates(
        aodSurface = aodSurface,
        aodLifetime = aodLifetime,
        // Brightness mode targets the Xiaomi standard-AOD doze adapter. Samsung has no resolved
        // brightness adapter, and Xiaomi Full-screen AOD skips setDozeScreenBrightness entirely.
        aodBrightness = aodLifetime && !fullScreenAodActive,
        aodBrightnessBlockedByFullAod = aodBrightnessBlockedByFullAod,
        aodPositionFollowing = report.has(XiaomiCapability.AOD_POSITION_UPDATES),
        raiseToAod = report.has(XiaomiCapability.RAISE_TO_AOD),
        suppressStockAod = aodSurface,
        lockscreenHost = report.has(XiaomiCapability.LOCKSCREEN_HOST) &&
            report.has(XiaomiCapability.LOCKSCREEN_GEOMETRY),
        lockscreenEditorGesture = report.has(XiaomiCapability.LOCKSCREEN_EDITOR_GESTURE)
    )
}
