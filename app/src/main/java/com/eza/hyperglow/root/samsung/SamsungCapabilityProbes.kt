package com.eza.hyperglow.root.samsung

import com.eza.hyperglow.root.capability.XiaomiSymbolSnapshot
import com.eza.hyperglow.root.platform.HostCapabilityProbeProvider
import com.eza.hyperglow.root.symbols.SymbolPolicy
import com.eza.hyperglow.root.symbols.SymbolProbeHelpers
import com.eza.hyperglow.root.symbols.SymbolResolver

/**
 * Samsung One UI AOD capability probe provider.
 *
 * Samsung keeps its AOD UI in `com.samsung.android.app.aodservice`, while every AOD generation is
 * driven from SystemUI's `DozeService.startAlwaysOnDisplay()` and mounts into
 * `AODOverlayContainer`.
 */
internal object SamsungCapabilityProbes : HostCapabilityProbeProvider {
    override val id: String = "samsung"
    override val aodPackageName: String = SamsungAodPluginFingerprint.SAMSUNG_AOD_PACKAGE

    private var snapshot = XiaomiSymbolSnapshot()

    @Synchronized
    override fun observeDefaultLoader(classLoader: ClassLoader) {
        val samsungHost = SymbolResolver.currentPolicy() == SymbolPolicy.DEXKIT_ONLY ||
            isSamsungSystemUiHost(classLoader)
        snapshot = XiaomiSymbolSnapshot(
            aodSurface = samsungHost && SymbolProbeHelpers.hasNoArgMethod(
                classLoader,
                SamsungAodPluginFingerprint.SAMSUNG_DOZE_SERVICE,
                "startAlwaysOnDisplay"
            ),
            aodHostContainer = samsungHost && SymbolProbeHelpers.hasClass(
                classLoader,
                SamsungAodPluginFingerprint.SAMSUNG_AOD_OVERLAY_CONTAINER
            )
        )
    }

    @Synchronized
    override fun observeDynamicLoader(classLoader: ClassLoader) = Unit

    @Synchronized
    override fun currentSnapshot(): XiaomiSymbolSnapshot = snapshot

    @Synchronized
    override fun reset() {
        snapshot = XiaomiSymbolSnapshot()
    }
}
