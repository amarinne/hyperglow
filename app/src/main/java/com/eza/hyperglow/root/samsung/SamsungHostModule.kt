package com.eza.hyperglow.root.samsung

import com.eza.hyperglow.root.capability.HookInstallOutcome
import com.eza.hyperglow.root.capability.HookInstallTarget
import com.eza.hyperglow.root.platform.HostCapabilityRegistry
import com.eza.hyperglow.root.platform.HookLogger
import com.eza.hyperglow.root.platform.SystemUiOemHost
import com.eza.hyperglow.root.symbols.SymbolResolver
import io.github.libxposed.api.XposedModule

/**
 * Top-level Samsung One UI host module registered with [com.eza.hyperglow.root.HookEntry].
 */
internal object SamsungHostModule : SystemUiOemHost {
    private const val TAG = "SamsungHostModule"

    override val id: String = "samsung"

    override fun registerPlatformSeams() {
        SymbolResolver.registerFallbackFilter(SamsungSymbolFilter)
        HostCapabilityRegistry.registerProvider(SamsungCapabilityProbes)
    }

    override fun installDefaultLoaderHooks(module: XposedModule, classLoader: ClassLoader) = Unit

    override fun installDynamicLoaderHooks(module: XposedModule, classLoader: ClassLoader) {
        try {
            SamsungAodSurfaceHook.install(module, classLoader)
        } catch (error: Exception) {
            if (isSamsungSystemUiHost(classLoader)) {
                HostCapabilityRegistry.recordHookInstall(
                    HookInstallTarget.AOD_SURFACE,
                    HookInstallOutcome.FAILED
                )
            }
            HookLogger.w(TAG, "Samsung AOD hook unavailable", error)
        }
    }
}
