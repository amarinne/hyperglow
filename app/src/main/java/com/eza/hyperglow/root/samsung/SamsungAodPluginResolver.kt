package com.eza.hyperglow.root.samsung

import android.content.Context
import com.eza.hyperglow.root.symbols.InterfaceMethodCandidate
import com.eza.hyperglow.root.symbols.InterfaceMethodDescriptor
import com.eza.hyperglow.root.symbols.InterfaceMethodSelection
import com.eza.hyperglow.root.symbols.InterfaceMethodSelectionStatus
import com.eza.hyperglow.root.symbols.LoaderClasspath
import com.eza.hyperglow.root.symbols.SymbolFallbackFilter
import com.eza.hyperglow.root.symbols.SymbolRequest
import com.eza.hyperglow.root.symbols.SymbolResolver
import com.eza.hyperglow.root.symbols.isDexKitEligiblePath
import com.eza.hyperglow.root.symbols.selectInterfaceMethodCandidate
import org.luckypray.dexkit.query.FindMethod
import java.lang.reflect.Method

/** Stable names and the method shape shared by Samsung's AOD plugin generations. */
internal object SamsungAodPluginFingerprint {
    const val SAMSUNG_AOD_PACKAGE = "com.samsung.android.app.aodservice"
    const val PLUGIN_INTERFACE = "com.android.systemui.plugins.aod.PluginAOD"
    const val VIEW_GROUP = "android.view.ViewGroup"
    const val SYSTEM_UI_CONFIGURATION =
        "com.android.systemui.plugins.aod.PluginAODSystemUIConfiguration"
    const val BOOLEAN = "boolean"
    const val SAMSUNG_DOZE_SERVICE = "com.android.systemui.doze.DozeService"
    const val SAMSUNG_AOD_OVERLAY_CONTAINER = "com.android.systemui.doze.AODOverlayContainer"

    val DESCRIPTOR = InterfaceMethodDescriptor(
        interfaceName = PLUGIN_INTERFACE,
        parameterTypeNames = listOf(VIEW_GROUP, SYSTEM_UI_CONFIGURATION),
        returnTypeName = BOOLEAN
    )

    /** Builds the structural query for the plugin's `onDreamingStarted` implementation. */
    fun query(): FindMethod = DESCRIPTOR.toDexKitQuery()

    fun descriptor(): String = DESCRIPTOR.wireDescriptor
}

/**
 * Samsung-owned DexKit fallback filter and plugin-entry resolver.
 *
 * Identifies Samsung SystemUI hosts via cheap reflection, scopes `PluginAOD` DexKit lookups strictly
 * to Samsung AOD plugin APKs, and claims Samsung-only symbols so non-Samsung hosts fail closed with
 * zero DexKit bridge opens.
 */
internal object SamsungSymbolFilter : SymbolFallbackFilter {
    override val filterId: String = "samsung"

    @Volatile
    private var knownSamsungAodApkPath: String? = null

    override fun observeContext(context: Context) {
        knownSamsungAodApkPath = runCatching {
            context.packageManager.getApplicationInfo(
                SamsungAodPluginFingerprint.SAMSUNG_AOD_PACKAGE,
                0
            ).sourceDir
        }.getOrNull()
    }

    override fun reset() {
        knownSamsungAodApkPath = null
    }

    internal fun knownPluginApkPath(): String? = knownSamsungAodApkPath

    override fun matchesSystemUiHost(loader: ClassLoader): Boolean = isSamsungSystemUiHost(loader)

    override fun ownsSymbol(request: SymbolRequest): Boolean {
        val owner = request.ownerClassName ?: return false
        return isSamsungOnlySymbol(owner, request.memberName)
    }

    override fun allowDexKitFallback(
        loader: ClassLoader,
        classpath: LoaderClasspath,
        request: SymbolRequest
    ): Boolean = isSamsungSystemUiHost(loader)
}

internal object SamsungAodPluginResolver {
    fun resolveEntry(loader: ClassLoader, featureId: String): Method? =
        SymbolResolver.resolveInterfaceMethod(
            loader = loader,
            featureId = featureId,
            descriptor = SamsungAodPluginFingerprint.DESCRIPTOR,
            loaderGate = { targetLoader, classpath ->
                isSamsungAodPluginLoader(
                    targetLoader,
                    classpath.eligiblePaths,
                    SamsungSymbolFilter.knownPluginApkPath()
                )
            },
            rehydrator = ::rehydrateSamsungAodPluginMethod,
            cacheMemberKey = "<samsung-aod-plugin-entry>"
        )
}

internal fun isSamsungOnlySymbol(owner: String, memberName: String): Boolean =
    owner == SamsungAodPluginFingerprint.SAMSUNG_AOD_OVERLAY_CONTAINER ||
        owner == SamsungAodPluginFingerprint.PLUGIN_INTERFACE ||
        (owner == SamsungAodPluginFingerprint.SAMSUNG_DOZE_SERVICE &&
            (memberName == "startAlwaysOnDisplay" || memberName == "stopAlwaysOnDisplay"))

/**
 * Pure reflection check identifying Samsung SystemUI hosts without opening DexKit.
 *
 * AOSP and MIUI SystemUI both declare `com.android.systemui.doze.DozeService`, so that class name
 * alone does not distinguish Samsung. Samsung SystemUI exposes `AODOverlayContainer`, `PluginAOD`,
 * or `DozeService.startAlwaysOnDisplay()`.
 */
internal fun isSamsungSystemUiHost(loader: ClassLoader): Boolean {
    if (loadClassOrNull(loader, SamsungAodPluginFingerprint.SAMSUNG_AOD_OVERLAY_CONTAINER) != null) {
        return true
    }
    if (loadClassOrNull(loader, SamsungAodPluginFingerprint.PLUGIN_INTERFACE) != null) {
        return true
    }
    val dozeService = loadClassOrNull(loader, SamsungAodPluginFingerprint.SAMSUNG_DOZE_SERVICE)
        ?: return false
    return try {
        dozeService.getDeclaredMethod("startAlwaysOnDisplay")
        true
    } catch (_: ReflectiveOperationException) {
        false
    } catch (_: LinkageError) {
        false
    }
}

/** True when [path] is a non-framework APK belonging to Samsung's AOD plugin package. */
internal fun isSamsungAodPluginApkPath(
    path: String,
    knownPackageApkPath: String? = null
): Boolean {
    if (!isDexKitEligiblePath(path)) return false
    val lower = path.trim().lowercase()
    if (!lower.endsWith(".apk")) return false
    if (!knownPackageApkPath.isNullOrEmpty() && path == knownPackageApkPath) return true
    return lower.contains("aodservice") || lower.contains("alwaysondisplay")
}

/**
 * Cheap pre-DexKit gate for Samsung's AOD plugin loader.
 *
 * Rejects framework JARs, non-Samsung SystemUI/AOD loaders, and non-AOD Samsung plugins before
 * DexKit ever opens a bridge. Requires both a Samsung AOD plugin APK on the loader's classpath
 * and a loadable `PluginAOD` interface.
 */
internal fun isSamsungAodPluginLoader(
    loader: ClassLoader,
    eligiblePaths: List<String>,
    knownPackageApkPath: String? = null
): Boolean {
    if (eligiblePaths.none { isSamsungAodPluginApkPath(it, knownPackageApkPath) }) return false
    return loadClassOrNull(loader, SamsungAodPluginFingerprint.PLUGIN_INTERFACE) != null
}

/** Rehydrates a disk-cached Samsung AOD plugin entry via reflection and re-verifies its contract. */
internal fun rehydrateSamsungAodPluginMethod(
    loader: ClassLoader,
    declaringClassName: String,
    methodName: String
): Method? = try {
    val pluginInterface = loader.loadClass(SamsungAodPluginFingerprint.PLUGIN_INTERFACE)
    val owner = loader.loadClass(declaringClassName)
    if (!pluginInterface.isAssignableFrom(owner)) return null
    val viewGroup = loader.loadClass(SamsungAodPluginFingerprint.VIEW_GROUP)
    val config = loader.loadClass(SamsungAodPluginFingerprint.SYSTEM_UI_CONFIGURATION)
    val method = owner.getDeclaredMethod(methodName, viewGroup, config)
    if (method.returnType != Boolean::class.javaPrimitiveType) return null
    method.apply { isAccessible = true }
} catch (_: ReflectiveOperationException) {
    null
} catch (_: LinkageError) {
    null
}

private fun loadClassOrNull(loader: ClassLoader, name: String): Class<*>? = try {
    loader.loadClass(name)
} catch (_: ClassNotFoundException) {
    null
} catch (_: LinkageError) {
    null
}

internal typealias SamsungAodPluginCandidate = InterfaceMethodCandidate
internal typealias SamsungAodPluginCandidateStatus = InterfaceMethodSelectionStatus
internal typealias SamsungAodPluginCandidateSelection = InterfaceMethodSelection

internal fun selectSamsungAodPluginCandidate(
    candidates: Collection<InterfaceMethodCandidate>
): InterfaceMethodSelection = selectInterfaceMethodCandidate(
    SamsungAodPluginFingerprint.DESCRIPTOR,
    candidates
)
