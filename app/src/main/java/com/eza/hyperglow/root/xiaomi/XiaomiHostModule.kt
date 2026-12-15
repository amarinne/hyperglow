package com.eza.hyperglow.root.xiaomi

import android.app.Application
import com.eza.hyperglow.customization.AodBrightnessMode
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

/**
 * Top-level Xiaomi HyperOS / MIUI host module registered with [com.eza.hyperglow.root.HookEntry].
 */
internal object XiaomiHostModule : SystemUiOemHost {
    private const val TAG = "XiaomiHostModule"

    override val id: String = "xiaomi"

    override fun registerPlatformSeams() {
        SymbolResolver.registerFallbackFilter(XiaomiSymbolFilter)
        HostCapabilityRegistry.registerProvider(XiaomiCapabilityProbes)
        LinkageTransitionCoordinator.aodLinkageModeProvider = AodPositionHook::isLinkageMode
    }

    override fun installDefaultLoaderHooks(module: XposedModule, classLoader: ClassLoader) {
        try {
            LockscreenSurfaceHook.install(module, classLoader)
        } catch (error: Exception) {
            HookLogger.w(TAG, "Lockscreen hooks unavailable", error)
        }
        try {
            LinkageTransitionHook.install(module, classLoader)
        } catch (error: Exception) {
            HookLogger.w(TAG, "Linkage hook unavailable", error)
        }
        try {
            SystemUiClockMorphHook.install(module, classLoader)
        } catch (error: Exception) {
            HookLogger.w(TAG, "SystemUI clock morph geometry hook unavailable", error)
        }
        try {
            RaiseToAodHook.install(module, classLoader)
        } catch (error: Exception) {
            HookLogger.w(TAG, "Raise-to-AOD hook unavailable", error)
        }
        try {
            LockscreenEditorGestureHook.install(module, classLoader)
        } catch (error: Exception) {
            HookLogger.w(TAG, "Lockscreen editor gesture hook unavailable", error)
        }
    }

    override fun installDynamicLoaderHooks(module: XposedModule, classLoader: ClassLoader) {
        try {
            AodSurfaceHook.install(module, classLoader)
        } catch (error: Exception) {
            HookLogger.w(TAG, "AOD hook unavailable", error)
        }
        try {
            AodLifetimeHook.install(module, classLoader)
        } catch (error: Exception) {
            HookLogger.w(TAG, "AOD lifetime hook unavailable", error)
        }
        try {
            AodBrightnessHook.install(module, classLoader)
        } catch (error: Exception) {
            HookLogger.w(TAG, "AOD brightness hook unavailable", error)
        }
        try {
            AodPositionHook.install(module, classLoader)
        } catch (error: Exception) {
            HookLogger.w(TAG, "AOD position hook unavailable", error)
        }
        try {
            AodDisplayStateHook.install(module, classLoader)
        } catch (error: Exception) {
            HookLogger.w(TAG, "AOD display-state hook unavailable", error)
        }
        try {
            AodWakeBroker.install(module, classLoader)
        } catch (error: Exception) {
            HookLogger.w(TAG, "AOD wake broker unavailable", error)
        }
    }

    override fun onSystemUiBootstrap(application: Application) {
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
