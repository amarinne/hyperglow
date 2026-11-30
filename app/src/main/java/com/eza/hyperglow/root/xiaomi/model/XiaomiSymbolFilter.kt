package com.eza.hyperglow.root.xiaomi.model

import android.content.Context
import com.eza.hyperglow.root.symbols.LoaderClasspath
import com.eza.hyperglow.root.symbols.SymbolFallbackFilter
import com.eza.hyperglow.root.symbols.SymbolRequest
import com.eza.hyperglow.root.symbols.isDexKitEligiblePath

/**
 * Xiaomi-owned DexKit fallback filter.
 *
 * Keeps `com.miui.aod.*` DexKit scans strictly scoped to Xiaomi AOD APKs (`com.miui.aod`) and
 * claims Xiaomi's SystemUI/keyguard namespace so foreign-OEM SystemUI loaders fail closed before
 * opening DexKit.
 */
internal object XiaomiSymbolFilter : SymbolFallbackFilter {
    private const val XIAOMI_AOD_PACKAGE = "com.miui.aod"

    override val filterId: String = "xiaomi"

    @Volatile
    private var knownXiaomiAodApkPath: String? = null

    override fun observeContext(context: Context) {
        knownXiaomiAodApkPath = runCatching {
            context.packageManager.getApplicationInfo(XIAOMI_AOD_PACKAGE, 0).sourceDir
        }.getOrNull()
    }

    override fun reset() {
        knownXiaomiAodApkPath = null
    }

    override fun ownsSymbol(request: SymbolRequest): Boolean {
        val owner = request.ownerClassName ?: return false
        return isXiaomiOnlySymbol(owner)
    }

    override fun allowDexKitFallback(
        loader: ClassLoader,
        classpath: LoaderClasspath,
        request: SymbolRequest
    ): Boolean {
        val owner = request.ownerClassName ?: return true
        if (owner.startsWith("com.miui.aod.")) {
            return classpath.eligiblePaths.any { isXiaomiAodApkPath(it, knownXiaomiAodApkPath) }
        }
        return true
    }
}

internal fun isXiaomiOnlySymbol(owner: String): Boolean =
    owner.startsWith("com.miui.") ||
        owner.startsWith("com.android.keyguard.blueprint.") ||
        owner.startsWith("com.android.keyguard.panel.") ||
        owner.startsWith("com.android.keyguard.clock.") ||
        owner.startsWith("com.android.keyguard.editor.") ||
        owner.startsWith("com.android.keyguard.injector.")

/** True when [path] is a non-framework APK belonging to Xiaomi's AOD package (`com.miui.aod`). */
internal fun isXiaomiAodApkPath(
    path: String,
    knownPackageApkPath: String? = null
): Boolean {
    if (!isDexKitEligiblePath(path)) return false
    val lower = path.trim().lowercase()
    if (!lower.endsWith(".apk")) return false
    if (!knownPackageApkPath.isNullOrEmpty() && path == knownPackageApkPath) return true
    return lower.contains("miuiaod") || lower.contains("com.miui.aod")
}
