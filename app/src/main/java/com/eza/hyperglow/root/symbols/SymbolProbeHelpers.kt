package com.eza.hyperglow.root.symbols

/**
 * Reusable reflection/DexKit probe helpers shared by OEM capability probe providers.
 *
 * Keeps exact fail-closed probe semantics aligned with hook call sites: fields walk superclasses
 * (matching [com.eza.hyperglow.root.platform.readHierarchyField]), while methods check only the
 * exact declaring class so probes never falsely match `android.view.View`.
 */
internal object SymbolProbeHelpers {
    private const val CAPABILITY_FEATURE = "capability-probe"

    fun hasClass(classLoader: ClassLoader, className: String): Boolean =
        SymbolResolver.resolveClass(classLoader, CAPABILITY_FEATURE, className) != null

    fun hasNoArgMethod(
        classLoader: ClassLoader,
        className: String,
        methodName: String
    ): Boolean = hasMethod(classLoader, className, methodName)

    /** Walks the superclass chain, matching runtime hierarchy field lookup. */
    fun hasField(
        classLoader: ClassLoader,
        className: String,
        fieldName: String,
        expectedTypeName: String? = null
    ): Boolean = SymbolResolver.resolveField(
        classLoader,
        CAPABILITY_FEATURE,
        SymbolRequest.field(className, fieldName, expectedTypeName)
    ) != null

    /** Checks only exact declaring class so hook-site binding matches probe answers. */
    fun hasMethod(
        classLoader: ClassLoader,
        className: String,
        methodName: String,
        vararg parameterTypeNames: String
    ): Boolean = SymbolResolver.resolveMethod(
        classLoader,
        CAPABILITY_FEATURE,
        SymbolRequest.method(className, methodName, *parameterTypeNames)
    ) != null

    fun hasAnyMethod(
        classLoader: ClassLoader,
        vararg requests: SymbolRequest
    ): Boolean = SymbolResolver.resolveMethodInOrder(
        classLoader,
        CAPABILITY_FEATURE,
        requests.toList()
    ) != null
}
