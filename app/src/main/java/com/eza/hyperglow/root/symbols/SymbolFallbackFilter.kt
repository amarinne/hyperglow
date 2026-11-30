package com.eza.hyperglow.root.symbols

import android.content.Context

/**
 * Pluggable OEM symbol fallback filter registered with [SymbolResolver].
 *
 * Keeps host-specific APK matching and cross-OEM DexKit gating outside the shared symbol engine:
 * when one filter claims [ownsSymbol] for a request and another registered filter claims
 * [matchesSystemUiHost] for the target loader, DexKit fallback fails closed with zero bridges
 * opened and zero cross-OEM imports.
 */
internal interface SymbolFallbackFilter {
    val filterId: String

    fun observeContext(context: Context) = Unit

    fun reset() = Unit

    /** Cheap reflection-only test for whether [loader] belongs to this OEM's SystemUI process. */
    fun matchesSystemUiHost(loader: ClassLoader): Boolean = false

    /** Whether [request] belongs to this OEM's ROM/plugin symbol namespace. */
    fun ownsSymbol(request: SymbolRequest): Boolean = false

    /**
     * Evaluates whether DexKit fallback is allowed for a request owned by this filter.
     * Invoked only after confirming no other filter claimed [loader] as its SystemUI host.
     */
    fun allowDexKitFallback(
        loader: ClassLoader,
        classpath: LoaderClasspath,
        request: SymbolRequest
    ): Boolean = true
}
