package com.eza.hyperglow.root.xiaomi.transition

import android.os.SystemClock
import com.eza.hyperglow.root.capability.HookInstallOutcome
import com.eza.hyperglow.root.capability.HookInstallTarget
import com.eza.hyperglow.root.platform.HostCapabilityRegistry
import com.eza.hyperglow.root.platform.HookLogger
import com.eza.hyperglow.root.platform.HookRegistry
import com.eza.hyperglow.root.platform.loaderTag
import com.eza.hyperglow.root.symbols.SymbolRequest
import com.eza.hyperglow.root.symbols.SymbolResolver
import com.eza.hyperglow.root.xiaomi.model.LinkageDirectionDebouncer
import io.github.libxposed.api.XposedInterface.Chain
import io.github.libxposed.api.XposedInterface.Hooker
import io.github.libxposed.api.XposedModule
import java.util.Collections
import java.util.WeakHashMap

internal object LinkageTransitionHook {
    private val directionDebouncer = LinkageDirectionDebouncer()
    private val hookedClassLoaders = Collections.synchronizedSet(
        Collections.newSetFromMap(WeakHashMap<ClassLoader, Boolean>())
    )

    fun install(module: XposedModule, classLoader: ClassLoader) {
        if (!hookedClassLoaders.add(classLoader)) return
        var anyInstalled = false
        val primary = SymbolResolver.resolveMethod(
            classLoader,
            FEATURE_ID,
            SymbolRequest.method(
                CONTROLLER_CLASS,
                "linkageViewAnim\$default",
                CONTROLLER_CLASS,
                "boolean",
                "java.lang.String",
                "int"
            )
        )
        if (primary != null) {
            runCatching {
                HookRegistry.hook(module, FEATURE_ID, primary, PrimaryHooker)
            }.onSuccess {
                anyInstalled = true
                HookLogger.i(TAG, "Primary linkage direction hook installed loader=${loaderTag(classLoader)}")
            }.onFailure {
                HookLogger.w(TAG, "Primary linkage direction hook failed", it)
            }
        } else {
            HookLogger.w(
                TAG,
                "Primary linkage seam unresolved $CONTROLLER_CLASS#linkageViewAnim\$default " +
                    "loader=${loaderTag(classLoader)}"
            )
        }
        val fallback = SymbolResolver.resolveMethodInOrder(
            classLoader,
            FEATURE_ID,
            DO_ANIMATION_TO_AOD_CANDIDATES
        )
        if (fallback == null) {
            HookLogger.w(
                TAG,
                "Fallback linkage seam unresolved $ANIMATION_HELPER_CLASS#doAnimationToAod " +
                    "loader=${loaderTag(classLoader)}"
            )
        } else {
            runCatching {
                HookRegistry.hook(module, FEATURE_ID, fallback, FallbackHooker)
            }.onSuccess {
                anyInstalled = true
                HookLogger.i(TAG, "Fallback linkage direction hook installed loader=${loaderTag(classLoader)}")
            }.onFailure {
                HookLogger.w(TAG, "Fallback linkage direction hook failed", it)
            }
        }
        val hostPresent = primary != null || fallback != null ||
            SymbolResolver.resolveClass(classLoader, FEATURE_ID, CONTROLLER_CLASS) != null ||
            SymbolResolver.resolveClass(classLoader, FEATURE_ID, ANIMATION_HELPER_CLASS) != null
        if (anyInstalled) {
            HostCapabilityRegistry.recordHookInstall(
                HookInstallTarget.LINKAGE_TRANSITION,
                HookInstallOutcome.INSTALLED
            )
        } else if (hostPresent) {
            HostCapabilityRegistry.recordHookInstall(
                HookInstallTarget.LINKAGE_TRANSITION,
                HookInstallOutcome.FAILED
            )
        }
    }

    private object PrimaryHooker : Hooker {
        override fun intercept(chain: Chain): Any? {
            val toLockscreen = chain.args.getOrNull(1) as? Boolean
            HookLogger.i(
                TAG,
                "Primary linkage invoked args=${chain.args.size} toLockscreen=$toLockscreen"
            )
            dispatchDirection(toLockscreen)
            return chain.proceed()
        }
    }

    private object FallbackHooker : Hooker {
        override fun intercept(chain: Chain): Any? {
            val toAod = chain.args.firstOrNull() as? Boolean
            val toLockscreen = toAod?.not()
            HookLogger.i(
                TAG,
                "Fallback linkage invoked args=${chain.args.size} toAod=$toAod " +
                    "toLockscreen=$toLockscreen"
            )
            dispatchDirection(toLockscreen)
            return chain.proceed()
        }
    }

    private fun dispatchDirection(toLockscreen: Boolean?) {
        if (toLockscreen != null &&
            directionDebouncer.accept(toLockscreen, SystemClock.elapsedRealtime())
        ) {
            LinkageTransitionCoordinator.onLinkage(toLockscreen)
        }
    }

    /**
     * Ordered exact candidates for the fallback arm, each verified on a known build: HyperOS 4 /
     * Android 17 declares the five-argument form, earlier builds the three-argument form. Argument 0
     * is `toAod` in both, which is what [FallbackHooker] reads.
     */
    private val DO_ANIMATION_TO_AOD_CANDIDATES = listOf(
        SymbolRequest.method(
            ANIMATION_HELPER_CLASS, "doAnimationToAod",
            "boolean", "boolean", "boolean", "boolean", ANIMATION_TRACKER_CLASS
        ),
        SymbolRequest.method(
            ANIMATION_HELPER_CLASS, "doAnimationToAod",
            "boolean", "boolean", "boolean"
        )
    )
    private const val CONTROLLER_CLASS = "com.android.keyguard.panel.KeyguardPanelViewController"
    private const val ANIMATION_HELPER_CLASS = "com.android.keyguard.clock.animation.AnimationHelper"
    private const val ANIMATION_TRACKER_CLASS = "com.android.keyguard.clock.animation.AnimationTracker"
    private const val TAG = "LinkageTransitionHook"
    private const val FEATURE_ID = "linkage"
}
