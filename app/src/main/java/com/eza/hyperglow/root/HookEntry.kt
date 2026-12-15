package com.eza.hyperglow.root

import android.app.Application
import android.os.Build
import com.eza.hyperglow.BuildConfig
import com.eza.hyperglow.root.capability.missingProbeNames
import com.eza.hyperglow.root.platform.HostCapabilityRegistry
import com.eza.hyperglow.root.platform.HookLogger
import com.eza.hyperglow.root.platform.HookRegistry
import com.eza.hyperglow.root.platform.PlatformVersion
import com.eza.hyperglow.root.platform.SystemUiOemHost
import com.eza.hyperglow.root.projection.SystemUiLyricProjectionRuntime
import com.eza.hyperglow.root.render.AodOrientationMonitor
import com.eza.hyperglow.root.samsung.SamsungHostModule
import com.eza.hyperglow.root.symbols.DexKitRuntime
import com.eza.hyperglow.root.symbols.SymbolResolver
import com.eza.hyperglow.root.symbols.SymbolSourceLog
import com.eza.hyperglow.root.xiaomi.XiaomiHostModule
import io.github.libxposed.api.XposedInterface.Chain
import io.github.libxposed.api.XposedInterface.Hooker
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface.HotReloadedParam
import io.github.libxposed.api.XposedModuleInterface.HotReloadingParam
import io.github.libxposed.api.XposedModuleInterface.ModuleLoadedParam
import io.github.libxposed.api.XposedModuleInterface.PackageLoadedParam

class HookEntry : XposedModule() {
    override fun onModuleLoaded(param: ModuleLoadedParam) {
        super.onModuleLoaded(param)
        HookLogger.module = this
        HookLogger.bootstrap(
            TAG,
            "module_loaded version=${BuildConfig.VERSION_CODE} " +
                "minApi=$LIBXPOSED_MIN_API targetApi=$LIBXPOSED_TARGET_API " +
                "process=${processClass(param.processName)}"
        )
        HookLogger.i(TAG, "Module loaded")
    }

    override fun onPackageLoaded(param: PackageLoadedParam) {
        if (param.packageName != SYSTEM_UI_PACKAGE) return
        val processName = runCatching { Application.getProcessName() }.getOrDefault("")
        PlatformVersion.confirmFromSystemUiClassLoader(param.defaultClassLoader)
        HookLogger.bootstrap(
            TAG,
            "systemui_package_loaded os4=${PlatformVersion.isHyperOs4OrNewer} " +
                "sdk=${Build.VERSION.SDK_INT} osName=${PlatformVersion.rawVersionName ?: "-"} " +
                "process=${processClass(processName)}"
        )
        if (processName.contains(':')) {
            HookLogger.bootstrap(TAG, "systemui_secondary_process_skipped")
            return
        }

        SymbolResolver.install(this)
        OEM_HOSTS.forEach(SystemUiOemHost::registerPlatformSeams)
        SymbolResolver.observeApplicationInfo(param.applicationInfo)
        SymbolResolver.withBridgeScope {
            HostCapabilityRegistry.observeDefaultLoader(param.defaultClassLoader)
            HostCapabilityRegistry.observeDynamicLoader(param.defaultClassLoader)
            reportDefaultLoaderProbes()
            installDefaultLoaderHooks(this, param.defaultClassLoader)
            installDynamicLoaderHooks(this, param.defaultClassLoader)
        }
        installClassLoaderHook(this)
        HookLogger.bootstrap(TAG, "symbol_resolution ${SymbolResolver.statsLine()} ${SymbolSourceLog.summary()}")
    }

    /**
     * Rejects reload while any OEM host owns active AOD lifetime/power; otherwise retires
     * this generation's hooks and pending callbacks so the new generation starts clean.
     */
    override fun onHotReloading(param: HotReloadingParam): Boolean {
        if (OEM_HOSTS.any { !it.canHotReload() }) {
            HookLogger.w(TAG, "Hot reload rejected: lyric session active")
            return false
        }
        OEM_HOSTS.forEach(SystemUiOemHost::prepareHotReload)
        AodOrientationMonitor.stop()
        val retired = HookRegistry.retireGeneration()
        SymbolResolver.clearCaches()
        param.setSavedInstanceState(BuildConfig.VERSION_CODE)
        HookLogger.bootstrap(
            TAG,
            "hot_reload_accepted retired=$retired generation=${HookRegistry.currentGeneration()}"
        )
        return true
    }

    override fun onHotReloaded(param: HotReloadedParam) {
        super.onHotReloaded(param)
        HookLogger.module = this
        val unhooked = HookRegistry.unhookPrevious(param.oldHookHandles)
        val savedVersion = param.savedInstanceState as? Int
        val application = currentSystemUiApplication()
        if (application == null) {
            HookLogger.e(
                TAG,
                "Hot reload reinstall unavailable: host application not found, " +
                    "unhooked=$unhooked restart SystemUI"
            )
            return
        }
        val classLoader = application.classLoader
        SymbolResolver.install(this)
        OEM_HOSTS.forEach(SystemUiOemHost::registerPlatformSeams)
        SymbolResolver.observeContext(application)
        SymbolResolver.withBridgeScope {
            HostCapabilityRegistry.observeDefaultLoader(classLoader)
            HostCapabilityRegistry.observeDynamicLoader(classLoader)
            reportDefaultLoaderProbes()
            installDefaultLoaderHooks(this, classLoader)
            installDynamicLoaderHooks(this, classLoader)
        }
        installClassLoaderHook(this)
        SystemUiLifecycleHook.bootstrap(application, OEM_HOSTS)
        HookLogger.bootstrap(
            TAG,
            "hot_reloaded unhooked=$unhooked active=${HookRegistry.activeCount()} " +
                "savedVersion=$savedVersion symbol_resolution ${SymbolResolver.statsLine()} " +
                SymbolSourceLog.summary()
        )
    }

    private fun reportDefaultLoaderProbes() {
        val capabilityReport = HostCapabilityRegistry.snapshot()
        val presentProbes = capabilityReport.rawProbes.values.count { it }
        HookLogger.bootstrap(
            TAG,
            "systemui_capability_probes_default_loader probes=$presentProbes/" +
                "${capabilityReport.rawProbes.size} " +
                "profile=${capabilityReport.profileState.wireValue} " +
                "missing=${missingProbeNames(capabilityReport.rawProbes)}"
        )
    }

    private class ClassLoaderHooker(private val module: XposedModule) : Hooker {
        override fun intercept(chain: Chain): Any? {
            val result = chain.proceed()
            val loader = chain.thisObject as? ClassLoader ?: return result
            if (DexKitRuntime.isFrameworkOnlyLoader(loader)) return result
            SymbolResolver.withBridgeScope {
                HostCapabilityRegistry.observeDynamicLoader(loader)
                SystemUiLyricProjectionRuntime.projection.reportCapabilities()
                installDynamicLoaderHooks(module, loader)
            }
            return result
        }
    }

    companion object {
        private const val TAG = "HookEntry"
        private const val SYSTEM_UI_PACKAGE = "com.android.systemui"
        private const val LIBXPOSED_MIN_API = 101
        private const val LIBXPOSED_TARGET_API = 102
        private const val CLASS_LOADER_FEATURE_ID = "classloader"

        internal val OEM_HOSTS: List<SystemUiOemHost> = listOf(
            XiaomiHostModule,
            SamsungHostModule
        )

        private fun processClass(processName: String): String = when {
            processName.isBlank() -> "unknown"
            processName.contains(':') -> "secondary"
            processName == SYSTEM_UI_PACKAGE -> "primary"
            else -> "unexpected"
        }

        private fun installDefaultLoaderHooks(module: XposedModule, classLoader: ClassLoader) {
            try {
                SystemUiLifecycleHook.install(module, classLoader, OEM_HOSTS)
            } catch (error: Exception) {
                HookLogger.w(TAG, "SystemUI lifecycle hooks unavailable", error)
            }
            OEM_HOSTS.forEach { host -> host.installDefaultLoaderHooks(module, classLoader) }
        }

        private fun installDynamicLoaderHooks(module: XposedModule, classLoader: ClassLoader) {
            OEM_HOSTS.forEach { host -> host.installDynamicLoaderHooks(module, classLoader) }
        }

        private fun installClassLoaderHook(module: XposedModule) {
            try {
                val loaderClass = Class.forName("dalvik.system.BaseDexClassLoader")
                for (constructor in loaderClass.declaredConstructors) {
                    HookRegistry.hook(
                        module,
                        CLASS_LOADER_FEATURE_ID,
                        constructor,
                        ClassLoaderHooker(module)
                    )
                }
                HookLogger.i(TAG, "Dynamic class-loader hooks installed")
            } catch (error: Exception) {
                HookLogger.e(TAG, "Class-loader hook failed", error)
            }
        }

        /** Re-derives the live host application; null fails closed to a SystemUI restart. */
        private fun currentSystemUiApplication(): Application? = runCatching {
            val threadClass = Class.forName("android.app.ActivityThread")
            threadClass.getDeclaredMethod("currentApplication").invoke(null) as? Application
        }.getOrNull()
    }
}
