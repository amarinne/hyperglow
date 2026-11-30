package com.eza.hyperglow.root.platform

import android.app.Application
import io.github.libxposed.api.XposedModule

/**
 * Top-level lifecycle contract for an OEM SystemUI host module (Xiaomi HyperOS/MIUI, Samsung
 * One UI, etc.). [com.eza.hyperglow.root.HookEntry] and
 * [com.eza.hyperglow.root.SystemUiLifecycleHook] compose registered hosts through this interface
 * without importing OEM-specific hooks or controllers directly.
 */
internal interface SystemUiOemHost {
    val id: String

    /** Registers OEM symbol filters, capability probes, and cross-module callbacks. */
    fun registerPlatformSeams()

    /** Installs hooks targeting SystemUI's default class loader. */
    fun installDefaultLoaderHooks(module: XposedModule, classLoader: ClassLoader)

    /** Installs hooks targeting dynamically loaded plugin/AOD class loaders (and default loader). */
    fun installDynamicLoaderHooks(module: XposedModule, classLoader: ClassLoader)

    /** Runs once SystemUI's [Application.onCreate] completes (and after hot reload). */
    fun onSystemUiBootstrap(application: Application) = Unit

    /** Returns false to reject hot reload while the host owns active AOD lifetime/power state. */
    fun canHotReload(): Boolean = true

    /** Cancels pending host-owned delayed work before hot reload retires this generation. */
    fun prepareHotReload() = Unit
}
