package com.eza.hyperglow.ui

import com.eza.hyperglow.aod.StoredXiaomiCapabilityReport
import com.eza.hyperglow.root.capability.XiaomiCapability
import com.eza.hyperglow.root.capability.XiaomiProfileState
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SurfaceCapabilityGatesTest {
    @Test
    fun samsungSurfaceEnablesRenderingButNotXiaomiOnlyControls() {
        val gates = resolveSurfaceCapabilityGates(report(XiaomiCapability.AOD_SURFACE))

        assertTrue(gates.aodSurface)
        assertTrue(gates.suppressStockAod)
        assertFalse(gates.aodLifetime)
        assertFalse(gates.aodBrightness)
        assertFalse(gates.aodBrightnessBlockedByFullAod)
        assertFalse(gates.aodPositionFollowing)
    }

    @Test
    fun completeXiaomiReportEnablesTheExistingAodFeatureFamilies() {
        val gates = resolveSurfaceCapabilityGates(
            report(
                XiaomiCapability.AOD_SURFACE,
                XiaomiCapability.AOD_LIFETIME_GUARD,
                XiaomiCapability.AOD_POSITION_UPDATES,
                XiaomiCapability.RAISE_TO_AOD,
                XiaomiCapability.LOCKSCREEN_HOST,
                XiaomiCapability.LOCKSCREEN_GEOMETRY,
                XiaomiCapability.LOCKSCREEN_EDITOR_GESTURE
            )
        )

        assertTrue(gates.aodSurface)
        assertTrue(gates.aodLifetime)
        assertTrue(gates.aodBrightness)
        assertFalse(gates.aodBrightnessBlockedByFullAod)
        assertTrue(gates.aodPositionFollowing)
        assertTrue(gates.raiseToAod)
        assertTrue(gates.lockscreenHost)
        assertTrue(gates.lockscreenEditorGesture)
    }

    @Test
    fun missingReportDisablesEveryRuntimeGate() {
        val gates = resolveSurfaceCapabilityGates(StoredXiaomiCapabilityReport())

        assertFalse(gates.aodSurface)
        assertFalse(gates.aodLifetime)
        assertFalse(gates.aodBrightness)
        assertFalse(gates.aodBrightnessBlockedByFullAod)
        assertFalse(gates.suppressStockAod)
        assertFalse(gates.lockscreenHost)
    }

    @Test
    fun fullScreenAodDisablesXiaomiBrightnessControlWithReasonFlag() {
        val gates = resolveSurfaceCapabilityGates(
            report(
                XiaomiCapability.AOD_SURFACE,
                XiaomiCapability.AOD_LIFETIME_GUARD,
                XiaomiCapability.FULL_AOD
            ),
            fullScreenAodActive = true
        )

        assertTrue(gates.aodLifetime)
        assertFalse(gates.aodBrightness)
        assertTrue(gates.aodBrightnessBlockedByFullAod)
    }

    private fun report(vararg capabilities: XiaomiCapability) = StoredXiaomiCapabilityReport(
        protocolVersion = 2,
        capabilities = capabilities.mapTo(linkedSetOf()) { it.name },
        profileState = XiaomiProfileState.AVAILABLE
    )
}
