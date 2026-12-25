package com.eza.hyperglow.root.xiaomi.lockscreen

import com.eza.hyperglow.root.capability.HookInstallOutcome
import com.eza.hyperglow.root.capability.HookInstallTarget
import com.eza.hyperglow.root.capability.XiaomiCapability
import com.eza.hyperglow.root.platform.HostCapabilityRegistry
import com.eza.hyperglow.root.platform.HookLogger
import com.eza.hyperglow.root.platform.HookRegistry
import com.eza.hyperglow.root.symbols.SymbolRequest
import com.eza.hyperglow.root.symbols.SymbolResolver
import com.eza.hyperglow.root.xiaomi.power.AodWakeBroker
import io.github.libxposed.api.XposedInterface.Chain
import io.github.libxposed.api.XposedInterface.Hooker
import io.github.libxposed.api.XposedModule

internal object RaiseToAodController {
    @Volatile
    private var enabled = false

    fun setEnabled(value: Boolean) {
        enabled = value
    }

    fun shouldSuppress(details: String?): Boolean = shouldSuppressPickupWake(
        enabled = enabled,
        wakeHookSupported = HostCapabilityRegistry.hasCapability(XiaomiCapability.RAISE_TO_AOD),
        details = details
    )
}

internal object RaiseToAodHook {
    private var installed = false

    @Synchronized
    fun install(module: XposedModule, classLoader: ClassLoader) {
        if (installed) return
        // PowerManager exists on every ROM; only a Xiaomi keyguard sends the pickup wake.
        if (SymbolResolver.resolveClass(classLoader, FEATURE_ID, KEYGUARD_SENSOR_INJECTOR) == null) return
        val wakeUp = SymbolResolver.resolveMethod(
            classLoader,
            FEATURE_ID,
            SymbolRequest.method(POWER_MANAGER, "wakeUp", "long", "java.lang.String")
        ) ?: run {
            HostCapabilityRegistry.recordHookInstall(
                HookInstallTarget.RAISE_TO_AOD,
                HookInstallOutcome.FAILED
            )
            return
        }
        HookRegistry.hook(module, FEATURE_ID, wakeUp, WakeUpHooker)
        installed = true
        HostCapabilityRegistry.recordHookInstall(
            HookInstallTarget.RAISE_TO_AOD,
            HookInstallOutcome.INSTALLED
        )
        HookLogger.i(TAG, "Pickup wake remap hook installed")
    }

    private object WakeUpHooker : Hooker {
        override fun intercept(chain: Chain): Any? {
            val details = chain.args.getOrNull(1) as? String
            if (!RaiseToAodController.shouldSuppress(details)) return chain.proceed()
            if (AodWakeBroker.requestPickupWake()) {
                HookLogger.i(TAG, "Requested pickup AOD and suppressed full wake")
                return null
            } else {
                // If the wake broker cannot dispatch (for example while Xiaomi's AOD master
                // switch is disabled or the host has already been torn down), preserve the
                // platform pickup wake. Suppressing it without a successful AOD request leaves
                // the user with no visible wake at all.
                HookLogger.i(TAG, "Pickup AOD unavailable; allowing full wake")
                return chain.proceed()
            }
        }
    }

    private const val POWER_MANAGER = "android.os.PowerManager"
    private const val KEYGUARD_SENSOR_INJECTOR =
        "com.android.keyguard.injector.KeyguardSensorInjector"
    private const val FEATURE_ID = "raise-to-aod"
    private const val TAG = "RaiseToAodHook"
}

internal fun shouldSuppressPickupWake(
    enabled: Boolean,
    wakeHookSupported: Boolean,
    details: String?
): Boolean = enabled && wakeHookSupported && details == PICKUP_WAKE_DETAILS

private const val PICKUP_WAKE_DETAILS = "com.android.systemui:PICK_UP"
