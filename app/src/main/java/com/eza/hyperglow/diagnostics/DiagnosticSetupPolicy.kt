package com.eza.hyperglow.diagnostics

import com.eza.hyperglow.root.capability.FULL_SCREEN_AOD_YIELDED
import com.eza.hyperglow.root.capability.HookInstallOutcome

internal data class HyperGlowSetupInput(
    val rootAccessStatus: String,
    val capabilityReportPresent: Boolean,
    val systemUiCallbackPresent: Boolean,
    val profileState: String,
    val spotifyProducerBridgePresent: Boolean,
    val systemUiPackagePresent: Boolean,
    val xiaomiAodPackagePresent: Boolean,
    val spicyExPackagePresent: Boolean,
    val spotifyPackagePresent: Boolean,
    val spicySetup: SpicySetupEvidence = SpicySetupEvidence(),
    val hookInstallOutcomes: Map<String, String> = emptyMap(),
    val aodConfigured: Boolean = false,
    val lockscreenConfigured: Boolean = false,
    val presentationStatus: DiagnosticPresentationStatus = DiagnosticPresentationStatus()
)

/**
 * States whose build runs what its symbols support. Only a build with no usable surface is
 * unsupported. `available` is the current state; the rest were produced by the retired version
 * comparison and stay here so a report from an older build still classifies. Keep this in parity
 * with the runtime gate in MainActivity.
 */
private val RUNNABLE_PROFILE_STATES = setOf(
    "available",
    "verified_profile",
    "verified_profile_missing_symbols",
    "experimental_active"
)

internal fun resolveHyperGlowSetupChecks(input: HyperGlowSetupInput): HyperGlowSetupChecks {
    val failures = mutableListOf<String>()
    var hardFailure = false

    when (input.rootAccessStatus) {
        "granted" -> Unit
        "not_checked" -> failures += "root_access"
        else -> {
            failures += "root_access"
            hardFailure = true
        }
    }
    if (!input.capabilityReportPresent) {
        failures += "capability_report"
        hardFailure = true
    }
    if (!input.systemUiCallbackPresent) {
        failures += "systemui_hook"
        hardFailure = true
    }
    val profileSupported = input.profileState in RUNNABLE_PROFILE_STATES
    if (input.capabilityReportPresent && !profileSupported) {
        failures += "unsupported_profile"
        hardFailure = true
    }
    if (!input.systemUiPackagePresent) {
        failures += "systemui_package"
        hardFailure = true
    }
    if (!input.xiaomiAodPackagePresent) {
        failures += "xiaomi_aod_package"
        hardFailure = true
    }
    if (!input.spicyExPackagePresent) {
        failures += "spicy_ex_package"
        hardFailure = true
    }
    if (!input.spotifyPackagePresent) {
        failures += "spotify_package"
        hardFailure = true
    }
    if (input.capabilityReportPresent &&
        input.hookInstallOutcomes.values.any { it == HookInstallOutcome.FAILED.wireValue }
    ) {
        failures += "hook_install_failed"
    }
    if (input.capabilityReportPresent && input.systemUiCallbackPresent) {
        val markers = input.presentationStatus.evidenceMarkers
        // Full-screen AOD hands the lyrics to the lockscreen surface; it only blocks without one.
        val aodMarkers = if (input.presentationStatus.lockscreenSurfaceAttached) {
            markers - FULL_SCREEN_AOD_YIELDED
        } else {
            markers
        }
        if (input.aodConfigured && hasAodPresentationBlockMarker(aodMarkers) &&
            !input.presentationStatus.aodFirstFrameRendered
        ) {
            failures += "aod_presentation_blocked"
        }
        if (input.lockscreenConfigured && hasLockscreenPresentationBlockMarker(markers) &&
            !input.presentationStatus.lockscreenFirstFrameRendered
        ) {
            failures += "lockscreen_presentation_blocked"
        }
    }
    if (!input.spotifyProducerBridgePresent) failures += "spotify_bridge"
    // Configuration can differ from an already running or LSPatch-patched Spotify process.
    // Only diagnose these prerequisites when no live producer state establishes working playback.
    if (!input.spotifyProducerBridgePresent && input.spicyExPackagePresent) {
        if (input.spicySetup.moduleStatus in setOf("disabled", "not_registered")) {
            failures += "spicy_ex_module_disabled"
        }
        if (input.spicySetup.spotifyScopeStatus == "not_selected") {
            failures += "spicy_ex_spotify_scope_missing"
        }
        if (input.spicySetup.publishingStatus in setOf("disabled", "default_disabled")) {
            failures += "spicy_ex_publishing_disabled"
        }
    }

    return HyperGlowSetupChecks(
        setupState = when {
            hardFailure -> "failed"
            failures.isNotEmpty() -> "warning"
            else -> "ready"
        },
        setupFailures = failures,
        rootAccessStatus = input.rootAccessStatus,
        capabilityReportPresent = input.capabilityReportPresent,
        systemUiHookActive = input.systemUiCallbackPresent,
        profileSupported = profileSupported,
        spotifyProducerBridgePresent = input.spotifyProducerBridgePresent,
        spicyExPackagePresent = input.spicyExPackagePresent,
        spicyExModuleStatus = input.spicySetup.moduleStatus,
        spicyExSpotifyScopeStatus = input.spicySetup.spotifyScopeStatus,
        spicyExPublishingStatus = input.spicySetup.publishingStatus,
        requiredPackagesPresent = input.systemUiPackagePresent &&
            input.xiaomiAodPackagePresent && input.spicyExPackagePresent &&
            input.spotifyPackagePresent
    )
}

private fun hasAodPresentationBlockMarker(markers: List<String>): Boolean = markers.any { marker ->
    marker.startsWith("aod_surface_disabled_") ||
        marker == "aod_surface_attach_failed" ||
        marker == "samsung_aod_plugin_declined_start" ||
        marker == "samsung_aod_panel_view_missing" ||
        marker == "samsung_aod_container_missing" ||
        marker == "samsung_aod_attach_failed"
}

private fun hasLockscreenPresentationBlockMarker(markers: List<String>): Boolean = markers.any {
    it.startsWith("lockscreen_surface_disabled_")
}
