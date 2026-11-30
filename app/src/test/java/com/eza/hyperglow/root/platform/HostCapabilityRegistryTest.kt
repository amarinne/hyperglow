package com.eza.hyperglow.root.platform

import com.eza.hyperglow.root.capability.XiaomiCapability
import com.eza.hyperglow.root.capability.XiaomiProfileState
import com.eza.hyperglow.root.capability.XiaomiSymbolSnapshot
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class HostCapabilityRegistryTest {

    private class FakeProvider(
        override val id: String,
        override val aodPackageName: String? = null
    ) : HostCapabilityProbeProvider {
        var defaultObservedCount = 0
        var dynamicObservedCount = 0
        var snapshot = XiaomiSymbolSnapshot()

        override fun observeDefaultLoader(classLoader: ClassLoader) {
            defaultObservedCount++
        }

        override fun observeDynamicLoader(classLoader: ClassLoader) {
            dynamicObservedCount++
        }

        override fun currentSnapshot(): XiaomiSymbolSnapshot = snapshot

        override fun reset() {
            defaultObservedCount = 0
            dynamicObservedCount = 0
            snapshot = XiaomiSymbolSnapshot()
        }
    }

    @Before
    fun setUp() {
        HostCapabilityRegistry.resetForTest()
    }

    @After
    fun tearDown() {
        HostCapabilityRegistry.resetForTest()
    }

    @Test
    fun emptyRegistryReportsUnsupportedWithZeroCapabilities() {
        val report = HostCapabilityRegistry.snapshot()
        assertEquals(XiaomiProfileState.UNSUPPORTED_PROFILE, report.profileState)
        assertTrue(report.capabilities.isEmpty())
        assertFalse(HostCapabilityRegistry.hasCapability(XiaomiCapability.AOD_SURFACE))
    }

    @Test
    fun samsungOnlyProviderResolvesSurfaceOnlyProfileWithoutXiaomiCapabilities() {
        val xiaomi = FakeProvider("xiaomi", "com.miui.aod")
        val samsung = FakeProvider("samsung", "com.samsung.android.app.aodservice").apply {
            snapshot = XiaomiSymbolSnapshot(
                aodSurface = true,
                aodHostContainer = true
            )
        }
        HostCapabilityRegistry.registerProvider(xiaomi)
        HostCapabilityRegistry.registerProvider(samsung)

        val report = HostCapabilityRegistry.snapshot()
        assertEquals(XiaomiProfileState.AVAILABLE, report.profileState)
        assertEquals(setOf(XiaomiCapability.AOD_SURFACE), report.capabilities)
        assertTrue(HostCapabilityRegistry.hasCapability(XiaomiCapability.AOD_SURFACE))
        assertFalse(HostCapabilityRegistry.hasCapability(XiaomiCapability.AOD_LIFETIME_GUARD))
        assertFalse(HostCapabilityRegistry.hasCapability(XiaomiCapability.LOCKSCREEN_HOST))
    }

    @Test
    fun multipleProvidersMergeDisjointCapabilitiesAndObserveBothLoaders() {
        val loader = HostCapabilityRegistryTest::class.java.classLoader!!
        val providerA = FakeProvider("provider-a").apply {
            snapshot = XiaomiSymbolSnapshot(
                aodSurface = true,
                aodHostContainer = true,
                aodLifetimeGuard = true,
                fullAod = true
            )
        }
        val providerB = FakeProvider("provider-b").apply {
            snapshot = XiaomiSymbolSnapshot(
                aodWakeBroker = true,
                raiseToAod = true
            )
        }
        HostCapabilityRegistry.registerProvider(providerA)
        HostCapabilityRegistry.registerProvider(providerB)

        HostCapabilityRegistry.observeDefaultLoader(loader)
        HostCapabilityRegistry.observeDynamicLoader(loader)

        assertEquals(1, providerA.defaultObservedCount)
        assertEquals(1, providerA.dynamicObservedCount)
        assertEquals(1, providerB.defaultObservedCount)
        assertEquals(1, providerB.dynamicObservedCount)

        val report = HostCapabilityRegistry.snapshot()
        assertEquals(XiaomiProfileState.AVAILABLE, report.profileState)
        assertTrue(XiaomiCapability.AOD_SURFACE in report.capabilities)
        assertTrue(XiaomiCapability.AOD_LIFETIME_GUARD in report.capabilities)
        assertTrue(XiaomiCapability.FULL_AOD in report.capabilities)
        assertTrue(XiaomiCapability.AOD_WAKE_BROKER in report.capabilities)
        assertTrue(XiaomiCapability.RAISE_TO_AOD in report.capabilities)
    }
}
