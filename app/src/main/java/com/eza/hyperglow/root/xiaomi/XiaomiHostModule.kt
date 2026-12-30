package com.eza.hyperglow.root.xiaomi

import android.app.Application
import com.eza.hyperglow.customization.AodBrightnessMode
import com.eza.hyperglow.root.capability.HookInstallOutcome
import com.eza.hyperglow.root.capability.HookInstallTarget
import com.eza.hyperglow.root.platform.HostCapabilityRegistry
import com.eza.hyperglow.root.platform.HookLogger
import com.eza.hyperglow.root.platform.SystemUiOemHost
import com.eza.hyperglow.root.projection.SystemUiLyricProjection
import com.eza.hyperglow.root.projection.SystemUiLyricProjectionRuntime
import com.eza.hyperglow.root.symbols.SymbolResolver
import com.eza.hyperglow.root.xiaomi.aod.AodPositionHook
import com.eza.hyperglow.root.xiaomi.aod.AodSurfaceHook
import com.eza.hyperglow.root.xiaomi.lockscreen.LockscreenEditorGestureController
import com.eza.hyperglow.root.xiaomi.lockscreen.LockscreenEditorGestureHook
import com.eza.hyperglow.root.xiaomi.lockscreen.LockscreenSurfaceHook
import com.eza.hyperglow.root.xiaomi.lockscreen.RaiseToAodController
import com.eza.hyperglow.root.xiaomi.lockscreen.RaiseToAodHook
import com.eza.hyperglow.root.xiaomi.model.XiaomiAodHostResolver
import com.eza.hyperglow.root.xiaomi.model.XiaomiCapabilityProbes
import com.eza.hyperglow.root.xiaomi.model.XiaomiSymbolFilter
import com.eza.hyperglow.root.xiaomi.power.AodBrightnessController
import com.eza.hyperglow.root.xiaomi.power.AodBrightnessHook
import com.eza.hyperglow.root.xiaomi.power.AodLifetimeController
import com.eza.hyperglow.root.xiaomi.power.AodLifetimeHook
import com.eza.hyperglow.root.xiaomi.power.AodPowerCoordinator
import com.eza.hyperglow.root.xiaomi.power.AodWakeBroker
import com.eza.hyperglow.root.xiaomi.transition.AodDisplayStateHook
import com.eza.hyperglow.root.xiaomi.transition.LinkageTransitionCoordinator
import com.eza.hyperglow.root.xiaomi.transition.LinkageTransitionHook
import com.eza.hyperglow.root.xiaomi.transition.SystemUiClockMorphHook
import io.github.libxposed.api.XposedModule
import java.util.WeakHashMap

/**
 * Top-level Xiaomi HyperOS / MIUI host module registered with [com.eza.hyperglow.root.HookEntry].
 */
internal object XiaomiHostModule : SystemUiOemHost {
    private const val TAG = "XiaomiHostModule"
    private const val FEATURE_ID = "xiaomi-host"
    private val HOST_CLASSES = listOf(
        "com.android.keyguard.panel.KeyguardPanelViewController",
        "com.miui.aod.AODView"
    )

    private val awaitingAodHosts = BootstrapRetryQueue<ClassLoader, XposedModule>()

    override val id: String = "xiaomi"

    override fun registerPlatformSeams() {
        SymbolResolver.registerFallbackFilter(XiaomiSymbolFilter)
        HostCapabilityRegistry.registerProvider(XiaomiCapabilityProbes)
        LinkageTransitionCoordinator.aodLinkageModeProvider = AodPositionHook::isLinkageMode
    }

    override fun installDefaultLoaderHooks(module: XposedModule, classLoader: ClassLoader) {
        install(classLoader, HookInstallTarget.LOCKSCREEN_SURFACE) {
            LockscreenSurfaceHook.install(module, classLoader)
        }
        install(classLoader, HookInstallTarget.LINKAGE_TRANSITION) {
            LinkageTransitionHook.install(module, classLoader)
        }
        install(classLoader, HookInstallTarget.CLOCK_MORPH) {
            SystemUiClockMorphHook.install(module, classLoader)
        }
        install(classLoader, HookInstallTarget.RAISE_TO_AOD) {
            RaiseToAodHook.install(module, classLoader)
        }
        install(classLoader, HookInstallTarget.LOCKSCREEN_EDITOR_GESTURE) {
            LockscreenEditorGestureHook.install(module, classLoader)
        }
    }

    override fun installDynamicLoaderHooks(module: XposedModule, classLoader: ClassLoader) {
        install(classLoader, HookInstallTarget.AOD_SURFACE) {
            AodSurfaceHook.install(module, classLoader)
        }
        if (XiaomiAodHostResolver.isInconclusive(classLoader)) {
            if (!awaitingAodHosts.enqueue(classLoader, module)) {
                retryAodHosts(listOf(classLoader to module))
            }
        }
        install(classLoader, HookInstallTarget.AOD_LIFETIME) {
            AodLifetimeHook.install(module, classLoader)
        }
        install(classLoader, HookInstallTarget.AOD_BRIGHTNESS) {
            AodBrightnessHook.install(module, classLoader)
        }
        install(classLoader, HookInstallTarget.AOD_POSITION) {
            AodPositionHook.install(module, classLoader)
        }
        install(classLoader, HookInstallTarget.AOD_DISPLAY_STATE) {
            AodDisplayStateHook.install(module, classLoader)
        }
        install(classLoader, HookInstallTarget.AOD_WAKE_BROKER) {
            AodWakeBroker.install(module, classLoader)
        }
    }

    /**
     * One hook family failing never stops the next. The failure is reported only for a loader that
     * holds Xiaomi's keyguard or AOD, because installs also run on every unrelated class loader.
     */
    private fun install(classLoader: ClassLoader, target: HookInstallTarget, block: () -> Unit) {
        try {
            block()
        } catch (error: Exception) {
            HookLogger.w(TAG, "Hook family unavailable target=${target.wireKey}", error)
            val hostLoader = HOST_CLASSES.any {
                SymbolResolver.resolveClass(classLoader, FEATURE_ID, it) != null
            } || XiaomiAodHostResolver.looksLikeAodLoader(classLoader)
            if (hostLoader) {
                HostCapabilityRegistry.recordHookInstall(target, HookInstallOutcome.FAILED)
            }
        }
    }

    /**
     * Repeats the AOD host lookup for loaders that arrived before the application context DexKit
     * needs. Nothing else revisits a loader, so without this the AOD surface stayed unhooked.
     */
    private fun retryAodHosts(waiting: List<Pair<ClassLoader, XposedModule>>) {
        if (waiting.isEmpty()) return
        SymbolResolver.withBridgeScope {
            waiting.forEach { (classLoader, module) ->
                HostCapabilityRegistry.observeDynamicLoader(classLoader)
                install(classLoader, HookInstallTarget.AOD_SURFACE) {
                    AodSurfaceHook.install(module, classLoader)
                }
            }
        }
    }

    override fun onSystemUiBootstrap(application: Application) {
        retryAodHosts(awaitingAodHosts.drainAtBootstrap())
        AodWakeBroker.observeContext(application)
        SystemUiLyricProjectionRuntime.projection.registerConfigurationObserver("raise-to-aod") { cfg ->
            RaiseToAodController.setEnabled(cfg?.raiseToAod == true)
        }
        SystemUiLyricProjectionRuntime.projection.registerConfigurationObserver("editor-gesture") { cfg ->
            LockscreenEditorGestureController.setEnabled(
                cfg?.suppressLockscreenEditorLongPress == true
            )
        }
        registerAodBrightnessObserver(SystemUiLyricProjectionRuntime.projection)
        SystemUiLyricProjectionRuntime.projection.attach(AodPowerCoordinator, application)
        HookLogger.bootstrap(TAG, "systemui_power_subscriber_attached")
    }

    override fun canHotReload(): Boolean = !AodLifetimeController.isLyricActive()

    override fun prepareHotReload() {
        AodLifetimeController.cancelPendingForReload()
        AodBrightnessController.cancelPendingForReload()
        awaitingAodHosts.reset()
    }
}

/**
 * Holds work that has to wait for the application context. Class loaders arrive on any thread, so
 * one can finish its early lookup just after bootstrap drained the queue; [enqueue] then refuses it
 * and the caller retries at once, because no second drain follows.
 */
internal class BootstrapRetryQueue<K, V> {
    private val waiting = WeakHashMap<K, V>()
    private var bootstrapped = false

    @Synchronized
    fun enqueue(key: K, value: V): Boolean {
        if (bootstrapped) return false
        waiting[key] = value
        return true
    }

    @Synchronized
    fun drainAtBootstrap(): List<Pair<K, V>> {
        bootstrapped = true
        return waiting.toList().also { waiting.clear() }
    }

    @Synchronized
    fun reset() {
        bootstrapped = false
        waiting.clear()
    }
}

internal fun registerAodBrightnessObserver(
    projection: SystemUiLyricProjection,
    applyMode: (AodBrightnessMode) -> Unit = AodBrightnessController::setBrightnessMode
) {
    projection.registerConfigurationObserver("aod-brightness") { cfg ->
        applyMode(AodBrightnessMode.fromPrefValue(cfg?.aodBrightnessMode))
    }
}
