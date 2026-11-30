package com.eza.hyperglow.root

import android.app.Application
import android.os.Handler
import android.os.Looper
import com.eza.hyperglow.root.platform.HostCapabilityRegistry
import com.eza.hyperglow.root.platform.HookLogger
import com.eza.hyperglow.root.platform.HookRegistry
import com.eza.hyperglow.root.platform.SystemUiOemHost
import com.eza.hyperglow.root.platform.loaderTag
import com.eza.hyperglow.root.projection.SystemUiLyricProjectionRuntime
import com.eza.hyperglow.root.symbols.SymbolRequest
import com.eza.hyperglow.root.symbols.SymbolResolver
import io.github.libxposed.api.XposedInterface.Chain
import io.github.libxposed.api.XposedInterface.Hooker
import io.github.libxposed.api.XposedModule
import java.util.Collections

internal object SystemUiLifecycleHook {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val loggedMissingSeams = Collections.synchronizedSet(mutableSetOf<String>())

    @Volatile
    private var registeredHosts: List<SystemUiOemHost> = emptyList()

    /**
     * Two independent installs on purpose: if an application class renames, the user-tracker hook
     * still installs independently.
     */
    fun install(
        module: XposedModule,
        classLoader: ClassLoader,
        oemHosts: List<SystemUiOemHost> = HookEntry.OEM_HOSTS
    ) {
        registeredHosts = oemHosts
        installApplicationHook(module, classLoader)
        installUserTrackerHook(module, classLoader)
    }

    private fun installApplicationHook(module: XposedModule, classLoader: ClassLoader) {
        for (candidate in APPLICATION_CLASS_CANDIDATES) {
            val applicationClass = SymbolResolver.resolveClass(classLoader, FEATURE_ID, candidate)
                ?: continue
            val onCreate = SymbolResolver.resolveMethod(
                classLoader,
                FEATURE_ID,
                SymbolRequest.method(applicationClass.name, "onCreate")
            )
            if (onCreate == null) {
                missingSeam(classLoader, "${applicationClass.name}#onCreate")
                continue
            }
            runCatching { HookRegistry.hook(module, FEATURE_ID, onCreate, ApplicationCreateHooker) }
                .onSuccess {
                    HookLogger.bootstrap(
                        TAG,
                        "systemui_application_hook_installed class=${applicationClass.name} " +
                            "loader=${loaderTag(classLoader)}"
                    )
                }
                .onFailure { HookLogger.w(TAG, "systemui_application_hook_failed", it) }
            return
        }
        installApplicationFactoryDiscovery(module, classLoader)
    }

    private fun installApplicationFactoryDiscovery(module: XposedModule, classLoader: ClassLoader) {
        val instantiate = SymbolResolver.resolveMethod(
            classLoader,
            FEATURE_ID,
            SymbolRequest.method(
                APP_COMPONENT_FACTORY,
                "instantiateApplication",
                "java.lang.ClassLoader",
                "java.lang.String"
            )
        )
        if (instantiate == null) {
            missingSeam(
                classLoader,
                "application-class candidates=${APPLICATION_CLASS_CANDIDATES.joinToString(",")}"
            )
            return
        }
        runCatching {
            HookRegistry.hook(module, FEATURE_ID, instantiate, ApplicationFactoryHooker(module))
        }.onSuccess {
            HookLogger.bootstrap(TAG, "systemui_application_factory_hook_installed")
        }.onFailure { HookLogger.w(TAG, "systemui_application_factory_hook_failed", it) }
    }

    private fun installUserTrackerHook(module: XposedModule, classLoader: ClassLoader) {
        val setUserId = SymbolResolver.resolveMethod(
            classLoader,
            FEATURE_ID,
            SymbolRequest.method(USER_TRACKER_IMPL, "setUserIdInternal", "int")
        )
        if (setUserId == null) {
            missingSeam(classLoader, "$USER_TRACKER_IMPL#setUserIdInternal(int)")
            return
        }
        runCatching { HookRegistry.hook(module, FEATURE_ID, setUserId, UserChangedHooker) }
            .onSuccess {
                HookLogger.bootstrap(
                    TAG,
                    "systemui_user_tracker_hook_installed loader=${loaderTag(classLoader)}"
                )
            }
            .onFailure { HookLogger.w(TAG, "systemui_user_tracker_hook_failed", it) }
    }

    private fun missingSeam(classLoader: ClassLoader?, seam: String) {
        val tag = classLoader?.let { loaderTag(it) } ?: "unknown"
        if (!loggedMissingSeams.add("$seam@$tag")) return
        HookLogger.w(TAG, "systemui lifecycle seam unresolved $seam loader=$tag")
    }

    /** Re-runs the application-create bootstrap for a re-derived host, e.g. after hot reload. */
    fun bootstrap(
        application: Application,
        oemHosts: List<SystemUiOemHost> = registeredHosts.ifEmpty { HookEntry.OEM_HOSTS }
    ) {
        HostCapabilityRegistry.observeContext(application)
        SymbolResolver.observeContext(application)
        SystemUiLyricProjectionRuntime.projection.bootstrap(application)
        HookLogger.bootstrap(TAG, "systemui_projection_bootstrapped")
        oemHosts.forEach { host -> host.onSystemUiBootstrap(application) }
    }

    private object ApplicationCreateHooker : Hooker {
        override fun intercept(chain: Chain): Any? {
            HookLogger.bootstrap(TAG, "systemui_application_oncreate_entered")
            val result = chain.proceed()
            val application = chain.thisObject as? Application ?: return result
            bootstrap(application)
            return result
        }
    }

    private class ApplicationFactoryHooker(private val module: XposedModule) : Hooker {
        override fun intercept(chain: Chain): Any? {
            val result = chain.proceed()
            val application = result as? Application ?: return result
            val classLoader = chain.args.firstOrNull() as? ClassLoader
            val onCreate = runCatching {
                application.javaClass.getDeclaredMethod("onCreate")
            }.getOrNull()
            if (onCreate == null) {
                missingSeam(classLoader, "${application.javaClass.name}#onCreate")
                return result
            }
            runCatching { HookRegistry.hook(module, FEATURE_ID, onCreate, ApplicationCreateHooker) }
                .onSuccess {
                    HookLogger.bootstrap(
                        TAG,
                        "systemui_application_hook_installed class=${application.javaClass.name} " +
                            "via=factory loader=${classLoader?.let(::loaderTag) ?: "unknown"}"
                    )
                }
                .onFailure { HookLogger.w(TAG, "systemui_application_hook_failed via=factory", it) }
            return result
        }
    }

    private object UserChangedHooker : Hooker {
        override fun intercept(chain: Chain): Any? {
            val userId = chain.args.firstOrNull() as? Int
            mainHandler.post {
                SystemUiLyricProjectionRuntime.projection.onUserChanged(userId)
            }
            return chain.proceed()
        }
    }

    private val APPLICATION_CLASS_CANDIDATES = listOf(
        "com.android.systemui.SystemUIApplication",
        "com.android.systemui.application.impl.SystemUIApplicationImpl"
    )
    private const val APP_COMPONENT_FACTORY =
        "com.android.systemui.SystemUIAppComponentFactoryBase"
    private const val USER_TRACKER_IMPL = "com.android.systemui.settings.UserTrackerImpl"
    private const val FEATURE_ID = "systemui-lifecycle"
    private const val TAG = "SystemUiLifecycle"
}
