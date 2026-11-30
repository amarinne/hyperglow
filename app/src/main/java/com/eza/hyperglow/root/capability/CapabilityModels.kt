package com.eza.hyperglow.root.capability

import java.util.EnumSet

internal enum class XiaomiCapability {
    AOD_SURFACE,
    AOD_POSITION_UPDATES,
    AOD_LIFETIME_GUARD,
    AOD_WAKE_BROKER,
    LOCKSCREEN_HOST,
    LOCKSCREEN_GEOMETRY,
    LINKAGE_DIRECTION,
    LINKAGE_GEOMETRY,
    RAISE_TO_AOD,
    LOCKSCREEN_EDITOR_GESTURE,
    FULL_AOD,
    VIDEO_DEPTH
}

internal enum class XiaomiSymbolProbe {
    AOD_SURFACE_LIFECYCLE,
    AOD_HOST_CONTAINER,
    AOD_POSITION_UPDATE,
    AOD_POSITION_TARGET,
    AOD_LIFETIME_POLICY,
    AOD_WAKE_SEAM,
    LOCKSCREEN_SECTION_LIFECYCLE,
    LOCKSCREEN_CONTROLLER,
    LOCKSCREEN_HOST_CONTAINER,
    LOCKSCREEN_CLOCK_GEOMETRY,
    LINKAGE_DIRECTION,
    LINKAGE_GEOMETRY,
    RAISE_TO_AOD,
    LOCKSCREEN_EDITOR_GESTURE,
    FULL_AOD,
    VIDEO_DEPTH
}

internal enum class XiaomiProfileState(val wireValue: String) {
    /** A usable surface resolved. How much works is the resolved capability count, not this state. */
    AVAILABLE("available"),

    /** No usable surface resolved, so nothing can run. */
    UNSUPPORTED_PROFILE("unsupported_profile"),

    /**
     * No longer produced. Kept so reports persisted by an older build, or sent by a hook process
     * that has not restarted yet, still decode instead of being rejected.
     */
    VERIFIED_PROFILE("verified_profile"),
    VERIFIED_PROFILE_MISSING_SYMBOLS("verified_profile_missing_symbols"),
    EXPERIMENTAL_ELIGIBLE("experimental_eligible"),
    EXPERIMENTAL_ACTIVE("experimental_active");

    companion object {
        fun fromWireValue(value: String): XiaomiProfileState? = entries.firstOrNull {
            it.wireValue == value
        }
    }
}

internal data class XiaomiSymbolSnapshot(
    val aodSurface: Boolean = false,
    val aodHostContainer: Boolean = false,
    val aodPositionUpdates: Boolean = false,
    val aodPositionTarget: Boolean = false,
    val aodLifetimeGuard: Boolean = false,
    val aodWakeBroker: Boolean = false,
    val lockscreenHost: Boolean = false,
    val lockscreenController: Boolean = false,
    val lockscreenHostContainer: Boolean = false,
    val lockscreenGeometry: Boolean = false,
    val linkageDirection: Boolean = false,
    val linkageGeometry: Boolean = false,
    val raiseToAod: Boolean = false,
    val lockscreenEditorGesture: Boolean = false,
    val fullAod: Boolean = false,
    val videoDepth: Boolean = false
) {
    fun rawProbes(): Map<XiaomiSymbolProbe, Boolean> = linkedMapOf(
        XiaomiSymbolProbe.AOD_SURFACE_LIFECYCLE to aodSurface,
        XiaomiSymbolProbe.AOD_HOST_CONTAINER to aodHostContainer,
        XiaomiSymbolProbe.AOD_POSITION_UPDATE to aodPositionUpdates,
        XiaomiSymbolProbe.AOD_POSITION_TARGET to aodPositionTarget,
        XiaomiSymbolProbe.AOD_LIFETIME_POLICY to aodLifetimeGuard,
        XiaomiSymbolProbe.AOD_WAKE_SEAM to aodWakeBroker,
        XiaomiSymbolProbe.LOCKSCREEN_SECTION_LIFECYCLE to lockscreenHost,
        XiaomiSymbolProbe.LOCKSCREEN_CONTROLLER to lockscreenController,
        XiaomiSymbolProbe.LOCKSCREEN_HOST_CONTAINER to lockscreenHostContainer,
        XiaomiSymbolProbe.LOCKSCREEN_CLOCK_GEOMETRY to lockscreenGeometry,
        XiaomiSymbolProbe.LINKAGE_DIRECTION to linkageDirection,
        XiaomiSymbolProbe.LINKAGE_GEOMETRY to linkageGeometry,
        XiaomiSymbolProbe.RAISE_TO_AOD to raiseToAod,
        XiaomiSymbolProbe.LOCKSCREEN_EDITOR_GESTURE to lockscreenEditorGesture,
        XiaomiSymbolProbe.FULL_AOD to fullAod,
        XiaomiSymbolProbe.VIDEO_DEPTH to videoDepth
    )

    fun mergeWith(other: XiaomiSymbolSnapshot): XiaomiSymbolSnapshot = XiaomiSymbolSnapshot(
        aodSurface = aodSurface || other.aodSurface,
        aodHostContainer = aodHostContainer || other.aodHostContainer,
        aodPositionUpdates = aodPositionUpdates || other.aodPositionUpdates,
        aodPositionTarget = aodPositionTarget || other.aodPositionTarget,
        aodLifetimeGuard = aodLifetimeGuard || other.aodLifetimeGuard,
        aodWakeBroker = aodWakeBroker || other.aodWakeBroker,
        lockscreenHost = lockscreenHost || other.lockscreenHost,
        lockscreenController = lockscreenController || other.lockscreenController,
        lockscreenHostContainer = lockscreenHostContainer || other.lockscreenHostContainer,
        lockscreenGeometry = lockscreenGeometry || other.lockscreenGeometry,
        linkageDirection = linkageDirection || other.linkageDirection,
        linkageGeometry = linkageGeometry || other.linkageGeometry,
        raiseToAod = raiseToAod || other.raiseToAod,
        lockscreenEditorGesture = lockscreenEditorGesture || other.lockscreenEditorGesture,
        fullAod = fullAod || other.fullAod,
        videoDepth = videoDepth || other.videoDepth
    )
}

/**
 * Capabilities follow the resolved symbols alone. The verified runtime profile is a reported fact,
 * not a precondition: attempting the hooks is the only way an unverified build ever produces
 * capability evidence, and every hook site keeps its own guard so the fail-closed unit is the
 * individual symbol rather than the build number.
 */
internal fun resolveXiaomiCapabilities(symbols: XiaomiSymbolSnapshot): Set<XiaomiCapability> =
    EnumSet.noneOf(XiaomiCapability::class.java).apply {
        val aodSurfaceEligible = symbols.aodSurface && symbols.aodHostContainer
        val lockscreenHostEligible = symbols.lockscreenHost && symbols.lockscreenController &&
            symbols.lockscreenHostContainer
        val lockscreenGeometryEligible = lockscreenHostEligible && symbols.lockscreenGeometry
        if (aodSurfaceEligible) add(XiaomiCapability.AOD_SURFACE)
        if (aodSurfaceEligible && symbols.aodPositionUpdates) {
            add(XiaomiCapability.AOD_POSITION_UPDATES)
        }
        if (aodSurfaceEligible && symbols.aodLifetimeGuard) {
            add(XiaomiCapability.AOD_LIFETIME_GUARD)
        }
        if (symbols.aodWakeBroker) add(XiaomiCapability.AOD_WAKE_BROKER)
        if (lockscreenHostEligible) add(XiaomiCapability.LOCKSCREEN_HOST)
        if (lockscreenGeometryEligible) add(XiaomiCapability.LOCKSCREEN_GEOMETRY)
        if (lockscreenHostEligible && symbols.linkageDirection) {
            add(XiaomiCapability.LINKAGE_DIRECTION)
        }
        if (lockscreenGeometryEligible && symbols.linkageDirection && symbols.linkageGeometry) {
            add(XiaomiCapability.LINKAGE_GEOMETRY)
        }
        if (symbols.raiseToAod) add(XiaomiCapability.RAISE_TO_AOD)
        if (symbols.lockscreenEditorGesture) add(XiaomiCapability.LOCKSCREEN_EDITOR_GESTURE)
        if (aodSurfaceEligible && symbols.fullAod) add(XiaomiCapability.FULL_AOD)
        if (lockscreenHostEligible && symbols.videoDepth) add(XiaomiCapability.VIDEO_DEPTH)
    }

/**
 * Whether anything can run at all. A build with a usable surface is [XiaomiProfileState.AVAILABLE];
 * how much of it works is the resolved capability count, which the app reports as a ratio rather
 * than collapsing into a confidence label.
 */
internal fun resolveXiaomiProfileState(
    capabilities: Set<XiaomiCapability>
): XiaomiProfileState {
    val surfaceAvailable = XiaomiCapability.AOD_SURFACE in capabilities ||
        XiaomiCapability.LOCKSCREEN_GEOMETRY in capabilities
    return if (surfaceAvailable) {
        XiaomiProfileState.AVAILABLE
    } else {
        XiaomiProfileState.UNSUPPORTED_PROFILE
    }
}

/**
 * Which probes did not resolve, for the bootstrap log.
 */
internal fun missingProbeNames(rawProbes: Map<XiaomiSymbolProbe, Boolean>): String =
    rawProbes.filterValues { !it }.keys
        .joinToString(",") { it.name }
        .ifEmpty { "none" }

internal data class XiaomiCapabilityReport(
    val protocolVersion: Int = 2,
    val reportedAtUtcMillis: Long = 0L,
    val systemUiVersion: String = "unknown",
    val aodVersion: String = "unknown",
    val symbols: XiaomiSymbolSnapshot = XiaomiSymbolSnapshot(),
    val verifiedRuntimeProfile: Boolean = false,
    val capabilities: Set<XiaomiCapability> = emptySet(),
    val profileState: XiaomiProfileState = XiaomiProfileState.UNSUPPORTED_PROFILE,
    val experimentalModeActive: Boolean = false,
    val rawProbes: Map<XiaomiSymbolProbe, Boolean> = symbols.rawProbes()
) {
    fun summary(): String = buildString {
        append("systemui=").append(systemUiVersion)
        append(" aod=").append(aodVersion)
        append(" state=").append(profileState.wireValue)
        append(" available=").append(capabilities.size)
            .append('/').append(XiaomiCapability.entries.size)
        append(" capabilities=")
        append(
            XiaomiCapability.entries.joinToString(",") { capability ->
                "${capability.name}:${if (capability in capabilities) 1 else 0}"
            }
        )
    }
}
