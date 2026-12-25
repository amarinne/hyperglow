package com.eza.hyperglow.root.capability

import java.util.EnumSet

internal enum class XiaomiCapability {
    AOD_SURFACE,
    AOD_POSITION_UPDATES,
    AOD_LIFETIME_GUARD,
    AOD_BRIGHTNESS,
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
    AOD_BRIGHTNESS,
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

internal enum class HookInstallOutcome(val wireValue: String) {
    INSTALLED("installed"),
    FAILED("failed");

    companion object {
        fun fromWireValue(value: String): HookInstallOutcome? = entries.firstOrNull {
            it.wireValue == value
        }
    }
}

internal enum class HookInstallTarget(val wireKey: String) {
    AOD_SURFACE("aod_surface"),
    AOD_POSITION("aod_position"),
    AOD_LIFETIME("aod_lifetime"),
    AOD_BRIGHTNESS("aod_brightness"),
    AOD_DISPLAY_STATE("aod_display_state"),
    AOD_WAKE_BROKER("aod_wake_broker"),
    LOCKSCREEN_SURFACE("lockscreen_surface"),
    LINKAGE_TRANSITION("linkage_transition"),
    CLOCK_MORPH("clock_morph"),
    RAISE_TO_AOD("raise_to_aod"),
    LOCKSCREEN_EDITOR_GESTURE("lockscreen_editor_gesture");

    companion object {
        fun fromWireKey(key: String): HookInstallTarget? = entries.firstOrNull {
            it.wireKey == key
        }
    }
}

internal data class SurfacePresentationStatus(
    val aodSurfaceAttached: Boolean = false,
    val aodFirstFrameRendered: Boolean = false,
    val lockscreenSurfaceAttached: Boolean = false,
    val lockscreenFirstFrameRendered: Boolean = false,
    val evidenceMarkers: Set<String> = emptySet()
) {
    companion object {
        fun fromMarkers(markers: Set<String>): SurfacePresentationStatus {
            val clean = markers.filterTo(linkedSetOf(), ::isValidPresentationMarker)
            return SurfacePresentationStatus(
                aodSurfaceAttached = "aod_surface_attached" in clean ||
                    "samsung_aod_surface_attached" in clean,
                aodFirstFrameRendered = "lyrics_first_frame_aod" in clean ||
                    FULL_SCREEN_AOD_FIRST_FRAME in clean,
                lockscreenSurfaceAttached = "lockscreen_surface_attached" in clean,
                lockscreenFirstFrameRendered = "lyrics_first_frame_lockscreen" in clean,
                evidenceMarkers = clean
            )
        }
    }
}

/** The AOD root is transparent in Xiaomi full-screen AOD, so the lockscreen surface draws instead. */
internal const val FULL_SCREEN_AOD_YIELDED = "aod_surface_disabled_full_screen"
internal const val FULL_SCREEN_AOD_FIRST_FRAME = "lyrics_first_frame_aod_full_screen"

internal fun isValidPresentationMarker(token: String): Boolean =
    token.length in 1..64 && token.all { it in 'a'..'z' || it in '0'..'9' || it == '_' }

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
    val aodBrightness: Boolean = false,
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
        XiaomiSymbolProbe.AOD_BRIGHTNESS to aodBrightness,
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
        aodBrightness = aodBrightness || other.aodBrightness,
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
internal fun resolveXiaomiCapabilities(
    symbols: XiaomiSymbolSnapshot,
    hookOutcomes: Map<HookInstallTarget, HookInstallOutcome> = emptyMap()
): Set<XiaomiCapability> = EnumSet.noneOf(XiaomiCapability::class.java).apply {
    fun hookHealthy(target: HookInstallTarget): Boolean =
        hookOutcomes[target] != HookInstallOutcome.FAILED

    val aodSurfaceEligible = symbols.aodSurface && symbols.aodHostContainer &&
        hookHealthy(HookInstallTarget.AOD_SURFACE)
    val lockscreenHostEligible = symbols.lockscreenHost && symbols.lockscreenController &&
        symbols.lockscreenHostContainer && hookHealthy(HookInstallTarget.LOCKSCREEN_SURFACE)
    val lockscreenGeometryEligible = lockscreenHostEligible && symbols.lockscreenGeometry
    if (aodSurfaceEligible) add(XiaomiCapability.AOD_SURFACE)
    if (aodSurfaceEligible && symbols.aodPositionUpdates &&
        hookHealthy(HookInstallTarget.AOD_POSITION)
    ) {
        add(XiaomiCapability.AOD_POSITION_UPDATES)
    }
    if (aodSurfaceEligible && symbols.aodLifetimeGuard &&
        hookHealthy(HookInstallTarget.AOD_LIFETIME)
    ) {
        add(XiaomiCapability.AOD_LIFETIME_GUARD)
    }
    if (aodSurfaceEligible && symbols.aodBrightness &&
        hookHealthy(HookInstallTarget.AOD_BRIGHTNESS)
    ) {
        add(XiaomiCapability.AOD_BRIGHTNESS)
    }
    if (symbols.aodWakeBroker && hookHealthy(HookInstallTarget.AOD_WAKE_BROKER)) {
        add(XiaomiCapability.AOD_WAKE_BROKER)
    }
    if (lockscreenHostEligible) add(XiaomiCapability.LOCKSCREEN_HOST)
    if (lockscreenGeometryEligible) add(XiaomiCapability.LOCKSCREEN_GEOMETRY)
    if (lockscreenHostEligible && symbols.linkageDirection &&
        hookHealthy(HookInstallTarget.LINKAGE_TRANSITION)
    ) {
        add(XiaomiCapability.LINKAGE_DIRECTION)
    }
    if (lockscreenGeometryEligible && symbols.linkageDirection && symbols.linkageGeometry &&
        hookHealthy(HookInstallTarget.LINKAGE_TRANSITION)
    ) {
        add(XiaomiCapability.LINKAGE_GEOMETRY)
    }
    if (symbols.raiseToAod && hookHealthy(HookInstallTarget.RAISE_TO_AOD)) {
        add(XiaomiCapability.RAISE_TO_AOD)
    }
    if (symbols.lockscreenEditorGesture &&
        hookHealthy(HookInstallTarget.LOCKSCREEN_EDITOR_GESTURE)
    ) {
        add(XiaomiCapability.LOCKSCREEN_EDITOR_GESTURE)
    }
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
    val rawProbes: Map<XiaomiSymbolProbe, Boolean> = symbols.rawProbes(),
    val hookInstallOutcomes: Map<HookInstallTarget, HookInstallOutcome> = emptyMap(),
    val presentationStatus: SurfacePresentationStatus = SurfacePresentationStatus()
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
        if (hookInstallOutcomes.isNotEmpty()) {
            append(" hooks=")
            append(
                hookInstallOutcomes.entries
                    .sortedBy { it.key.wireKey }
                    .joinToString(",") { "${it.key.wireKey}:${it.value.wireValue}" }
            )
        }
        if (presentationStatus.evidenceMarkers.isNotEmpty()) {
            append(" presentation=")
            append(presentationStatus.evidenceMarkers.sorted().joinToString(","))
        }
    }
}
