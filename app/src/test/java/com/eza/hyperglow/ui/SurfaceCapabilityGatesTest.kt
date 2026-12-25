package com.eza.hyperglow.ui

import com.eza.hyperglow.aod.StoredXiaomiCapabilityReport
import com.eza.hyperglow.root.capability.HookInstallOutcome
import com.eza.hyperglow.root.capability.HookInstallTarget
import com.eza.hyperglow.root.capability.XiaomiCapability
import com.eza.hyperglow.root.capability.XiaomiProfileState
import com.eza.hyperglow.root.capability.XiaomiSymbolProbe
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

    @Test
    fun failedBrightnessAndPositionHooksDisableTheirFeatureGates() {
        val report = StoredXiaomiCapabilityReport(
            protocolVersion = 2,
            capabilities = setOf(
                XiaomiCapability.AOD_SURFACE.name,
                XiaomiCapability.AOD_LIFETIME_GUARD.name
            ),
            profileState = XiaomiProfileState.AVAILABLE,
            rawProbes = mapOf(
                XiaomiSymbolProbe.AOD_BRIGHTNESS.name to true,
                XiaomiSymbolProbe.AOD_POSITION_UPDATE.name to true
            ),
            hookInstallOutcomes = mapOf(
                HookInstallTarget.AOD_BRIGHTNESS.wireKey to HookInstallOutcome.FAILED.wireValue,
                HookInstallTarget.AOD_POSITION.wireKey to HookInstallOutcome.FAILED.wireValue
            )
        )
        val gates = resolveSurfaceCapabilityGates(report)

        assertTrue(gates.aodSurface)
        assertTrue(gates.aodLifetime)
        assertFalse(gates.aodBrightness)
        assertFalse(gates.aodBrightnessBlockedByFullAod)
        assertFalse(gates.aodPositionFollowing)
    }

    @Test
    fun movementIntervalShowsOnlyWhereItMovesSomething() {
        val xiaomi = resolveSurfaceCapabilityGates(
            report(XiaomiCapability.AOD_SURFACE, XiaomiCapability.AOD_POSITION_UPDATES)
        )
        val samsung = resolveSurfaceCapabilityGates(report(XiaomiCapability.AOD_SURFACE))
        val unsupported = resolveSurfaceCapabilityGates(StoredXiaomiCapabilityReport())

        // Stock content hidden: the lyrics shift whatever clock placement is stored.
        assertTrue(xiaomi.usesMovementInterval(true, false, "static_top"))
        assertTrue(samsung.usesMovementInterval(true, false, "static_top"))
        assertFalse(unsupported.usesMovementInterval(true, true, "six_zone"))

        // Stock content shown: only a moving clock placement uses it.
        assertTrue(xiaomi.usesMovementInterval(false, true, "six_zone"))
        assertFalse(xiaomi.usesMovementInterval(false, true, "static_bottom"))
        assertFalse(xiaomi.usesMovementInterval(false, false, "six_zone"))
        assertFalse(samsung.usesMovementInterval(false, true, "six_zone"))
    }

    private fun report(vararg capabilities: XiaomiCapability) = StoredXiaomiCapabilityReport(
        protocolVersion = 2,
        capabilities = capabilities.mapTo(linkedSetOf()) { it.name },
        profileState = XiaomiProfileState.AVAILABLE
    )
}
