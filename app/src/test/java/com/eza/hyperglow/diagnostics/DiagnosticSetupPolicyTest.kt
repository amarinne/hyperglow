package com.eza.hyperglow.diagnostics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DiagnosticSetupPolicyTest {
    @Test
    fun completeVerifiedSetupIsReady() {
        val result = resolveHyperGlowSetupChecks(completeInput())

        assertEquals("ready", result.setupState)
        assertTrue(result.setupFailures.isEmpty())
        assertTrue(result.profileSupported)
        assertTrue(result.requiredPackagesPresent)
    }

    @Test
    fun unsupportedProfileAndRootDenialFailClosed() {
        val result = resolveHyperGlowSetupChecks(
            completeInput().copy(
                rootAccessStatus = "denied",
                profileState = "unsupported_profile"
            )
        )

        assertEquals("failed", result.setupState)
        assertTrue(result.setupFailures.contains("root_access"))
        assertTrue(result.setupFailures.contains("unsupported_profile"))
        assertFalse(result.profileSupported)
    }

    @Test
    fun experimentalActiveProfileIsReadyNotAnUnsupportedFailure() {
        val result = resolveHyperGlowSetupChecks(
            completeInput().copy(profileState = "experimental_active")
        )

        assertEquals("ready", result.setupState)
        assertTrue(result.setupFailures.isEmpty())
        assertTrue(result.profileSupported)
    }

    @Test
    fun verifiedProfileMissingSymbolsIsReadyNotAnUnsupportedFailure() {
        val result = resolveHyperGlowSetupChecks(
            completeInput().copy(profileState = "verified_profile_missing_symbols")
        )

        assertEquals("ready", result.setupState)
        assertTrue(result.profileSupported)
    }

    @Test
    fun retiredExperimentalEligibleProfileStillFailsClosed() {
        val result = resolveHyperGlowSetupChecks(
            completeInput().copy(profileState = "experimental_eligible")
        )

        assertEquals("failed", result.setupState)
        assertTrue(result.setupFailures.contains("unsupported_profile"))
        assertFalse(result.profileSupported)
    }

    @Test
    fun absentCapabilityReportDoesNotAlsoReportUnsupportedProfile() {
        val result = resolveHyperGlowSetupChecks(
            completeInput().copy(
                capabilityReportPresent = false,
                profileState = "no_systemui_report"
            )
        )

        assertEquals("failed", result.setupState)
        assertTrue(result.setupFailures.contains("capability_report"))
        assertFalse(result.setupFailures.contains("unsupported_profile"))
    }

    @Test
    fun absentSpotifyProducerIsWarningNotFalseCompatibilityFailure() {
        val result = resolveHyperGlowSetupChecks(
            completeInput().copy(spotifyProducerBridgePresent = false)
        )

        assertEquals("warning", result.setupState)
        assertEquals(listOf("spotify_bridge"), result.setupFailures)
    }

    @Test
    fun absentSpicyExIsHardRequirementFailure() {
        val result = resolveHyperGlowSetupChecks(
            completeInput().copy(spicyExPackagePresent = false)
        )

        assertEquals("failed", result.setupState)
        assertEquals(listOf("spicy_ex_package"), result.setupFailures)
        assertFalse(result.spicyExPackagePresent)
        assertFalse(result.requiredPackagesPresent)
    }

    @Test
    fun absentProducerReportsEachConfirmedConfigurationFailure() {
        val result = resolveHyperGlowSetupChecks(
            completeInput().copy(
                spotifyProducerBridgePresent = false,
                spicySetup = SpicySetupEvidence("disabled", "not_selected", "default_disabled")
            )
        )

        assertEquals("warning", result.setupState)
        assertEquals(
            listOf("spotify_bridge", "spicy_ex_module_disabled", "spicy_ex_spotify_scope_missing",
                "spicy_ex_publishing_disabled"),
            result.setupFailures
        )
        assertEquals("disabled", result.spicyExModuleStatus)
        assertEquals("not_selected", result.spicyExSpotifyScopeStatus)
        assertEquals("default_disabled", result.spicyExPublishingStatus)
    }

    @Test
    fun workingProducerDoesNotTreatConfiguredScopeAsRuntimeFailure() {
        val result = resolveHyperGlowSetupChecks(
            completeInput().copy(spicySetup = SpicySetupEvidence("disabled", "not_selected", "disabled"))
        )

        assertEquals("ready", result.setupState)
        assertTrue(result.setupFailures.isEmpty())
        assertEquals("disabled", result.spicyExPublishingStatus)
    }

    @Test
    fun missingSpicyPackageDoesNotAddConfigurationFailures() {
        val result = resolveHyperGlowSetupChecks(
            completeInput().copy(
                spicyExPackagePresent = false,
                spotifyProducerBridgePresent = false,
                spicySetup = SpicySetupEvidence("disabled", "not_selected", "disabled")
            )
        )

        assertEquals(listOf("spicy_ex_package", "spotify_bridge"), result.setupFailures)
    }

    @Test
    fun failedHookInstallsAndBlockedPresentationPreventReadyStatus() {
        val hookFailed = resolveHyperGlowSetupChecks(
            completeInput().copy(
                hookInstallOutcomes = mapOf(
                    "aod_surface" to "installed",
                    "aod_brightness" to "failed",
                    "aod_position" to "failed"
                )
            )
        )
        assertEquals("warning", hookFailed.setupState)
        assertTrue("hook_install_failed" in hookFailed.setupFailures)

        val blockedAod = resolveHyperGlowSetupChecks(
            completeInput().copy(
                aodConfigured = true,
                presentationStatus = DiagnosticPresentationStatus(
                    aodSurfaceAttached = false,
                    aodFirstFrameRendered = false,
                    evidenceMarkers = listOf("aod_surface_disabled_container")
                )
            )
        )
        assertEquals("warning", blockedAod.setupState)
        assertTrue("aod_presentation_blocked" in blockedAod.setupFailures)

        val renderedAod = resolveHyperGlowSetupChecks(
            completeInput().copy(
                aodConfigured = true,
                presentationStatus = DiagnosticPresentationStatus(
                    aodSurfaceAttached = true,
                    aodFirstFrameRendered = true,
                    evidenceMarkers = listOf("aod_surface_attached", "lyrics_first_frame_aod")
                )
            )
        )
        assertEquals("ready", renderedAod.setupState)
        assertTrue(renderedAod.setupFailures.isEmpty())
    }

    private fun completeInput() = HyperGlowSetupInput(
        rootAccessStatus = "granted",
        capabilityReportPresent = true,
        systemUiCallbackPresent = true,
        profileState = "verified_profile",
        spotifyProducerBridgePresent = true,
        systemUiPackagePresent = true,
        xiaomiAodPackagePresent = true,
        spicyExPackagePresent = true,
        spotifyPackagePresent = true
    )

    @Test
    fun fullScreenAodIsNotBlockedWhileTheLockscreenSurfaceCarriesTheLyrics() {
        val yielded = DiagnosticPresentationStatus(
            aodSurfaceAttached = true,
            lockscreenSurfaceAttached = true,
            evidenceMarkers = listOf("aod_surface_attached", "aod_surface_disabled_full_screen")
        )
        val carried = resolveHyperGlowSetupChecks(
            completeInput().copy(aodConfigured = true, presentationStatus = yielded)
        )
        assertFalse("aod_presentation_blocked" in carried.setupFailures)

        val nobody = resolveHyperGlowSetupChecks(
            completeInput().copy(
                aodConfigured = true,
                presentationStatus = yielded.copy(lockscreenSurfaceAttached = false)
            )
        )
        assertTrue("aod_presentation_blocked" in nobody.setupFailures)
    }
}
