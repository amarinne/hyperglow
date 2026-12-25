package com.eza.hyperglow.aod

import com.eza.hyperglow.root.capability.HookInstallOutcome
import com.eza.hyperglow.root.capability.HookInstallTarget
import com.eza.hyperglow.root.capability.SurfacePresentationStatus
import com.eza.hyperglow.root.capability.XiaomiCapability
import com.eza.hyperglow.root.capability.XiaomiCapabilityReport
import com.eza.hyperglow.root.capability.XiaomiProfileState
import com.eza.hyperglow.root.capability.XiaomiSymbolProbe
import com.eza.hyperglow.root.capability.XiaomiSymbolSnapshot
import com.eza.hyperglow.root.projection.capabilityReportSignature
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class XiaomiCapabilityStoreTest {
    @Test
    fun ignoresTransientPartialAodDowngradeWithinGraceOnSameRom() {
        assertTrue(
            shouldIgnorePartialAodDowngrade(
                incomingAodSurfaceProbe = false,
                incomingSystemUiVersion = "16.0(1)",
                incomingAodVersion = "22344(1)",
                existingProfileState = XiaomiProfileState.AVAILABLE,
                existingAodSurfaceProbe = true,
                existingSystemUiVersion = "16.0(1)",
                existingAodVersion = "22344(1)",
                existingAgeMs = 60_000L
            )
        )
    }

    @Test
    fun acceptsDowngradeAfterGraceOrRomVersionChangeOrFullReport() {
        assertFalse(
            shouldIgnorePartialAodDowngrade(
                incomingAodSurfaceProbe = false,
                incomingSystemUiVersion = "16.0(1)",
                incomingAodVersion = "22344(1)",
                existingProfileState = XiaomiProfileState.AVAILABLE,
                existingAodSurfaceProbe = true,
                existingSystemUiVersion = "16.0(1)",
                existingAodVersion = "22344(1)",
                existingAgeMs = PARTIAL_AOD_DOWNGRADE_GRACE_MS + 1L
            )
        )
        assertFalse(
            shouldIgnorePartialAodDowngrade(
                incomingAodSurfaceProbe = false,
                incomingSystemUiVersion = "17.0(2)",
                incomingAodVersion = "22344(1)",
                existingProfileState = XiaomiProfileState.AVAILABLE,
                existingAodSurfaceProbe = true,
                existingSystemUiVersion = "16.0(1)",
                existingAodVersion = "22344(1)",
                existingAgeMs = 1_000L
            )
        )
        assertFalse(
            shouldIgnorePartialAodDowngrade(
                incomingAodSurfaceProbe = true,
                incomingSystemUiVersion = "16.0(1)",
                incomingAodVersion = "22344(1)",
                existingProfileState = XiaomiProfileState.AVAILABLE,
                existingAodSurfaceProbe = true,
                existingSystemUiVersion = "16.0(1)",
                existingAodVersion = "22344(1)",
                existingAgeMs = 1_000L
            )
        )
    }

    @Test
    fun capabilityReportSignatureIgnoresTimestampAndDetectsProbeChanges() {
        val base = XiaomiCapabilityReport(
            protocolVersion = 2,
            reportedAtUtcMillis = 1_000L,
            systemUiVersion = "16.0(1)",
            aodVersion = "22344(1)",
            symbols = XiaomiSymbolSnapshot(),
            verifiedRuntimeProfile = false,
            capabilities = setOf(XiaomiCapability.LOCKSCREEN_HOST),
            profileState = XiaomiProfileState.UNSUPPORTED_PROFILE,
            experimentalModeActive = false,
            rawProbes = mapOf(XiaomiSymbolProbe.AOD_SURFACE_LIFECYCLE to false)
        )
        assertEquals(
            capabilityReportSignature(base),
            capabilityReportSignature(base.copy(reportedAtUtcMillis = 99_999L))
        )
        assertNotEquals(
            capabilityReportSignature(base),
            capabilityReportSignature(
                base.copy(
                    capabilities = setOf(
                        XiaomiCapability.LOCKSCREEN_HOST,
                        XiaomiCapability.AOD_SURFACE
                    ),
                    profileState = XiaomiProfileState.AVAILABLE,
                    rawProbes = mapOf(XiaomiSymbolProbe.AOD_SURFACE_LIFECYCLE to true)
                )
            )
        )
        assertNotEquals(
            capabilityReportSignature(base),
            capabilityReportSignature(
                base.copy(
                    hookInstallOutcomes = mapOf(
                        HookInstallTarget.AOD_POSITION to HookInstallOutcome.FAILED
                    )
                )
            )
        )
        assertNotEquals(
            capabilityReportSignature(base),
            capabilityReportSignature(
                base.copy(
                    presentationStatus = SurfacePresentationStatus.fromMarkers(
                        setOf("aod_surface_attached")
                    )
                )
            )
        )
    }
}
