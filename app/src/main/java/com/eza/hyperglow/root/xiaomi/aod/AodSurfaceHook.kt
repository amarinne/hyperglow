package com.eza.hyperglow.root.xiaomi.aod

import android.view.View
import android.view.ViewGroup
import com.eza.hyperglow.root.aod.AodSurfaceController
import com.eza.hyperglow.root.capability.HookInstallOutcome
import com.eza.hyperglow.root.capability.HookInstallTarget
import com.eza.hyperglow.root.platform.HostCapabilityRegistry
import com.eza.hyperglow.root.platform.HookLogger
import com.eza.hyperglow.root.platform.HookRegistry
import com.eza.hyperglow.root.symbols.SymbolRequest
import com.eza.hyperglow.root.symbols.SymbolResolver
import com.eza.hyperglow.root.xiaomi.model.XiaomiAodHostResolver
import io.github.libxposed.api.XposedInterface.Chain
import io.github.libxposed.api.XposedInterface.Hooker
import io.github.libxposed.api.XposedModule
import java.util.Collections
import java.util.WeakHashMap

object AodSurfaceHook {
    private const val FEATURE_ID = "aod-surface"
    @Volatile
    private var loggedMissingHost = false
    private val hookedClassLoaders = Collections.synchronizedSet(
        Collections.newSetFromMap(WeakHashMap<ClassLoader, Boolean>())
    )
    private var visibilitySeamInstalled = false

    fun install(module: XposedModule, classLoader: ClassLoader) {
        // Framework seam: enforced once per process, not per loader.
        if (!visibilitySeamInstalled) {
            visibilitySeamInstalled = true
            runCatching {
                val setVisibility = View::class.java.getDeclaredMethod(
                    "setVisibility",
                    Int::class.javaPrimitiveType
                )
                HookRegistry.hook(module, FEATURE_ID, setVisibility, StockVisibilityHooker)
                HookLogger.bootstrap(TAG, "stock_visibility_seam_installed")
                HookLogger.i(TAG, "Stock visibility enforcement seam installed")
            }.onFailure { error ->
                HookLogger.w(TAG, "Stock visibility enforcement unavailable", error)
            }
        }
        val aodViewClass = XiaomiAodHostResolver.resolve(classLoader) ?: run {
            if (XiaomiAodHostResolver.looksLikeAodLoader(classLoader)) {
                if (!loggedMissingHost) {
                    loggedMissingHost = true
                    HookLogger.w(
                        TAG,
                        "AOD host class unresolved (checked AODView + structure) " +
                            "loader=${classLoader.javaClass.simpleName}"
                    )
                }
                HostCapabilityRegistry.recordHookInstall(
                    HookInstallTarget.AOD_SURFACE,
                    HookInstallOutcome.FAILED
                )
            }
            return
        }
        if (!hookedClassLoaders.add(classLoader)) return
        val hostClassName = aodViewClass.name
        val attached = SymbolResolver.resolveMethod(
            classLoader, FEATURE_ID, SymbolRequest.method(hostClassName, "onAttachedToWindow")
        ) ?: run {
            HostCapabilityRegistry.recordHookInstall(
                HookInstallTarget.AOD_SURFACE,
                HookInstallOutcome.FAILED
            )
            return
        }
        val detached = SymbolResolver.resolveMethod(
            classLoader, FEATURE_ID, SymbolRequest.method(hostClassName, "onDetachedFromWindow")
        ) ?: run {
            HostCapabilityRegistry.recordHookInstall(
                HookInstallTarget.AOD_SURFACE,
                HookInstallOutcome.FAILED
            )
            return
        }
        HookRegistry.hook(module, FEATURE_ID, attached, AttachedHooker())
        HookRegistry.hook(module, FEATURE_ID, detached, DetachedHooker())
        HostCapabilityRegistry.recordHookInstall(
            HookInstallTarget.AOD_SURFACE,
            HookInstallOutcome.INSTALLED
        )
        HookLogger.i(TAG, "Direct AOD hooks installed")
    }

    class AttachedHooker : Hooker {
        override fun intercept(chain: Chain): Any? {
            val result = chain.proceed()
            try {
                (chain.thisObject as? ViewGroup)?.let { root ->
                    AodSurfaceController.attach(root, XiaomiAodHostAdapter)
                }
            } catch (error: Exception) {
                HookLogger.e(TAG, "Attach failed", error)
            }
            return result
        }
    }

    class DetachedHooker : Hooker {
        override fun intercept(chain: Chain): Any? {
            val result = chain.proceed()
            try {
                (chain.thisObject as? ViewGroup)?.let(AodSurfaceController::detach)
            } catch (error: Exception) {
                HookLogger.e(TAG, "Detach failed", error)
            }
            return result
        }
    }

    /**
     * Upstream suppress seam. Xiaomi re-shows its clock container through its own
     * show paths while lyrics play, so a visibility flag alone does not stick:
     * any non-GONE request for our suppressed container is forced back to GONE
     * at the call boundary. GONE requests pass through, so no recursion.
     */
    private object StockVisibilityHooker : Hooker {
        override fun intercept(chain: Chain): Any? {
            val requested = chain.args.firstOrNull() as? Int
            if (requested != null && requested != View.GONE &&
                XiaomiAodHostAdapter.isStockSuppressEnforced(chain.thisObject)
            ) {
                return chain.proceed(arrayOf(View.GONE))
            }
            return chain.proceed()
        }
    }

    private const val TAG = "AodSurfaceHook"
}
