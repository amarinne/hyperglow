package com.eza.hyperglow.root.samsung

import android.view.ViewGroup
import android.widget.FrameLayout
import com.eza.hyperglow.root.aod.AodSurfaceController
import com.eza.hyperglow.root.capability.HookInstallOutcome
import com.eza.hyperglow.root.capability.HookInstallTarget
import com.eza.hyperglow.root.platform.HostCapabilityRegistry
import com.eza.hyperglow.root.platform.HookLogger
import com.eza.hyperglow.root.platform.HookRegistry
import com.eza.hyperglow.root.platform.SurfaceEvidence
import com.eza.hyperglow.root.platform.readHierarchyField
import com.eza.hyperglow.root.symbols.SymbolRequest
import com.eza.hyperglow.root.symbols.SymbolResolver
import io.github.libxposed.api.XposedInterface.Chain
import io.github.libxposed.api.XposedInterface.Hooker
import io.github.libxposed.api.XposedModule
import java.lang.ref.WeakReference
import java.util.Collections
import java.util.WeakHashMap

/**
 * Samsung surface seam.
 *
 * Samsung does not render AOD in a SystemUI view class the way Xiaomi does. The AOD UI lives in
 * `com.samsung.android.app.aodservice`, loaded as a plugin into SystemUI's process. Every AOD
 * generation reaches the plugin through `DozeService.startAlwaysOnDisplay()`, whose notification
 * panel view owns the AOD overlay container and plugin-rendered rows.
 */
object SamsungAodSurfaceHook {
    private const val DOZE_SERVICE_CLASS = "com.android.systemui.doze.DozeService"
    private const val DOZE_SERVICE_HOST_FIELD = "mDozeServiceHost"
    private const val PANEL_VIEW_GETTER = "getNotificationPanelView"

    private const val FEATURE_ID = "aod-surface-samsung"
    private const val PLUGIN_FEATURE_ID = "aod-plugin-entry-samsung"
    private const val TAG = "SamsungAodSurfaceHook"

    private val pluginHookedLoaders = Collections.synchronizedSet(
        Collections.newSetFromMap(WeakHashMap<ClassLoader, Boolean>())
    )

    @Volatile
    private var installed = false

    /** Kept so `stopAlwaysOnDisplay()` can name the root that was attached. */
    private var attachedRoot: WeakReference<ViewGroup>? = null

    fun install(module: XposedModule, classLoader: ClassLoader) {
        installPluginEntryHook(module, classLoader)
        if (installed) return
        if (!isSamsungSystemUiHost(classLoader)) return
        if (SymbolResolver.resolveClass(classLoader, FEATURE_ID, DOZE_SERVICE_CLASS) == null) return
        val started = SymbolResolver.resolveMethod(
            classLoader,
            FEATURE_ID,
            SymbolRequest.method(DOZE_SERVICE_CLASS, "startAlwaysOnDisplay")
        )
        val stopped = SymbolResolver.resolveMethod(
            classLoader,
            FEATURE_ID,
            SymbolRequest.method(DOZE_SERVICE_CLASS, "stopAlwaysOnDisplay")
        )
        if (started == null) {
            HostCapabilityRegistry.recordHookInstall(
                HookInstallTarget.AOD_SURFACE,
                HookInstallOutcome.FAILED
            )
            HookLogger.w(TAG, "Samsung doze service found but startAlwaysOnDisplay is missing")
            return
        }
        HookRegistry.hook(module, FEATURE_ID, started, StartHooker())
        if (stopped != null) {
            HookRegistry.hook(module, FEATURE_ID, stopped, StopHooker())
        }
        installed = true
        HostCapabilityRegistry.recordHookInstall(
            HookInstallTarget.AOD_SURFACE,
            HookInstallOutcome.INSTALLED
        )
        HookLogger.bootstrap(
            TAG,
            "samsung_aod_surface_hooks_installed start=true stop=${stopped != null}"
        )
    }

    private fun installPluginEntryHook(module: XposedModule, classLoader: ClassLoader) {
        if (pluginHookedLoaders.contains(classLoader)) return
        val entry = SamsungAodPluginResolver.resolveEntry(classLoader, PLUGIN_FEATURE_ID)
            ?: return
        runCatching {
            HookRegistry.hook(module, PLUGIN_FEATURE_ID, entry, PluginEntryHooker)
        }.onSuccess {
            pluginHookedLoaders.add(classLoader)
            HookLogger.bootstrap(
                TAG,
                "samsung_aod_plugin_entry_hook_installed " +
                    "class=${entry.declaringClass.name} method=${entry.name}"
            )
        }.onFailure {
            HookLogger.w(TAG, "Samsung AOD plugin entry hook failed", it)
        }
    }

    internal fun attachedRoot(): ViewGroup? = attachedRoot?.get()

    private fun panelView(dozeService: Any): ViewGroup? {
        val host = readHierarchyField(dozeService, DOZE_SERVICE_HOST_FIELD) ?: return null
        return runCatching {
            host.javaClass.getMethod(PANEL_VIEW_GETTER).invoke(host) as? ViewGroup
        }.getOrNull()
    }

    private class StartHooker : Hooker {
        override fun intercept(chain: Chain): Any? {
            val result = chain.proceed()
            try {
                if (result != true) {
                    SurfaceEvidence.once("samsung_aod_plugin_declined_start")
                    return result
                }
                val dozeService = chain.thisObject ?: return result
                val root = panelView(dozeService) ?: run {
                    SurfaceEvidence.once("samsung_aod_panel_view_missing")
                    return result
                }
                val container = root.findViewWithTag<FrameLayout>(SAMSUNG_STOCK_CONTAINER_TAG)
                if (container == null) SurfaceEvidence.once("samsung_aod_container_missing")
                attachedRoot = WeakReference(root)
                HookLogger.i(
                    TAG,
                    "AOD started; attaching surface root=${root.javaClass.simpleName} " +
                        "root=${root.width}x${root.height} " +
                        "container=${container?.let { "${it.width}x${it.height}" } ?: "none"}"
                )
                SurfaceEvidence.once("samsung_aod_surface_attached")
                AodSurfaceController.attach(root, SamsungAodHostAdapter)
            } catch (error: Exception) {
                SurfaceEvidence.once("samsung_aod_attach_failed")
                HookLogger.e(TAG, "AOD attach failed", error)
            }
            return result
        }
    }

    private class StopHooker : Hooker {
        override fun intercept(chain: Chain): Any? {
            try {
                attachedRoot?.get()?.let { root ->
                    HookLogger.i(TAG, "AOD stopped; detaching surface")
                    AodSurfaceController.detach(root)
                }
                attachedRoot = null
            } catch (error: Exception) {
                HookLogger.e(TAG, "AOD detach failed", error)
            }
            return chain.proceed()
        }
    }

    private object PluginEntryHooker : Hooker {
        override fun intercept(chain: Chain): Any? = chain.proceed()
    }
}
