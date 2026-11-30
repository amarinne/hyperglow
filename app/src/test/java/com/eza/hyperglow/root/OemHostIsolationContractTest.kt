package com.eza.hyperglow.root

import com.eza.hyperglow.root.capability.XiaomiCapability
import com.eza.hyperglow.root.platform.HostCapabilityRegistry
import com.eza.hyperglow.root.samsung.SamsungAodHostAdapter
import com.eza.hyperglow.root.samsung.SamsungAodPluginFingerprint
import com.eza.hyperglow.root.samsung.SamsungHostModule
import com.eza.hyperglow.root.samsung.SamsungSymbolFilter
import com.eza.hyperglow.root.symbols.SymbolRequest
import com.eza.hyperglow.root.symbols.SymbolResolver
import com.eza.hyperglow.root.xiaomi.XiaomiHostModule
import com.eza.hyperglow.root.xiaomi.aod.XiaomiAodHostAdapter
import com.eza.hyperglow.root.xiaomi.model.XiaomiCapabilityProbes
import com.eza.hyperglow.root.xiaomi.model.XiaomiSymbolFilter
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class OemHostIsolationContractTest {

    @Before
    fun setUp() {
        HostCapabilityRegistry.resetForTest()
        SymbolResolver.resetForUnitTest()
        XiaomiCapabilityProbes.reset()
    }

    @After
    fun tearDown() {
        HostCapabilityRegistry.resetForTest()
        SymbolResolver.resetForUnitTest()
        XiaomiCapabilityProbes.reset()
    }

    @Test
    fun xiaomiAndSamsungHostModulesExposeDistinctIds() {
        val hosts = listOf(XiaomiHostModule, SamsungHostModule)
        val ids = hosts.map { it.id }
        assertEquals(listOf("xiaomi", "samsung"), ids)
        assertEquals(ids.size, ids.toSet().size)
    }

    @Test
    fun oemHostAdaptersExposeDistinctIdentitiesAndNeutralDefaultsWhenDetached() {
        assertNotEquals(XiaomiAodHostAdapter.hostId, SamsungAodHostAdapter.hostId)
        assertEquals("xiaomi-hyperos", XiaomiAodHostAdapter.hostId)
        assertEquals("samsung-oneui", SamsungAodHostAdapter.hostId)
        assertFalse(SamsungAodHostAdapter.supportsFullAod())
        assertFalse(SamsungAodHostAdapter.supportsVideoDepth())
        assertFalse(SamsungAodHostAdapter.isHandoffActive())
        assertFalse(SamsungAodHostAdapter.holdsSurfaceAlpha())
        assertFalse(SamsungAodHostAdapter.isTransitionFailedHidden())
    }

    @Test
    fun xiaomiAndSamsungSymbolFiltersClaimDisjointNamespaces() {
        val xiaomiRequest = SymbolRequest("com.miui.aod.AODView", "<class>")
        val xiaomiKeyguardRequest = SymbolRequest("com.android.keyguard.panel.KeyguardPanelViewController", "<class>")
        val samsungContainerRequest = SymbolRequest(SamsungAodPluginFingerprint.SAMSUNG_AOD_OVERLAY_CONTAINER, "<class>")
        val samsungDozeRequest = SymbolRequest.method(
            SamsungAodPluginFingerprint.SAMSUNG_DOZE_SERVICE,
            "startAlwaysOnDisplay"
        )
        val neutralRequest = SymbolRequest("com.android.systemui.SystemUIApplication", "<class>")

        assertTrue(XiaomiSymbolFilter.ownsSymbol(xiaomiRequest))
        assertTrue(XiaomiSymbolFilter.ownsSymbol(xiaomiKeyguardRequest))
        assertFalse(XiaomiSymbolFilter.ownsSymbol(samsungContainerRequest))
        assertFalse(XiaomiSymbolFilter.ownsSymbol(samsungDozeRequest))
        assertFalse(XiaomiSymbolFilter.ownsSymbol(neutralRequest))

        assertTrue(SamsungSymbolFilter.ownsSymbol(samsungContainerRequest))
        assertTrue(SamsungSymbolFilter.ownsSymbol(samsungDozeRequest))
        assertFalse(SamsungSymbolFilter.ownsSymbol(xiaomiRequest))
        assertFalse(SamsungSymbolFilter.ownsSymbol(xiaomiKeyguardRequest))
        assertFalse(SamsungSymbolFilter.ownsSymbol(neutralRequest))
    }

    @Test
    fun registeringBothOemHostsWiresCapabilityProbesWithoutCrossPollination() {
        XiaomiHostModule.registerPlatformSeams()
        SamsungHostModule.registerPlatformSeams()

        val testLoader = OemHostIsolationContractTest::class.java.classLoader!!
        HostCapabilityRegistry.observeDefaultLoader(testLoader)
        HostCapabilityRegistry.observeDynamicLoader(testLoader)

        // Plain JVM test classpath has neither Xiaomi nor Samsung SystemUI symbols.
        assertFalse(HostCapabilityRegistry.hasCapability(XiaomiCapability.AOD_SURFACE))
        assertFalse(HostCapabilityRegistry.hasCapability(XiaomiCapability.LOCKSCREEN_HOST))
    }
}
