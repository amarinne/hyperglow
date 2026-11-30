package com.eza.hyperglow.root.platform

import android.content.Context
import android.os.Build
import com.eza.hyperglow.root.capability.XiaomiCapability
import com.eza.hyperglow.root.capability.XiaomiCapabilityReport
import com.eza.hyperglow.root.capability.XiaomiSymbolSnapshot
import com.eza.hyperglow.root.capability.resolveXiaomiCapabilities
import com.eza.hyperglow.root.capability.resolveXiaomiProfileState

/**
 * OEM-owned capability probe set plugged into [HostCapabilityRegistry].
 *
 * Each OEM host probes only its own class names and combines any multi-loader invariants internally
 * (for example Xiaomi requiring both default-loader and AOD-loader symbols for `fullAod`).
 */
internal interface HostCapabilityProbeProvider {
    val id: String
    val aodPackageName: String?

    fun observeDefaultLoader(classLoader: ClassLoader)

    fun observeDynamicLoader(classLoader: ClassLoader)

    fun currentSnapshot(): XiaomiSymbolSnapshot

    fun reset()
}

/**
 * Host-neutral capability report registry aggregating registered [HostCapabilityProbeProvider]s
 * into the wire-compatible [XiaomiCapabilityReport].
 */
internal object HostCapabilityRegistry {
    private const val TAG = "XiaomiCapabilities"
    private const val SYSTEM_UI_PACKAGE = "com.android.systemui"
    private const val MISSING_VERSION = "missing"

    private val providers = LinkedHashMap<String, HostCapabilityProbeProvider>()
    private var systemUiVersion = "unknown"
    private var aodVersion = "unknown"
    private var lastSummary = ""

    @Synchronized
    fun registerProvider(provider: HostCapabilityProbeProvider) {
        providers[provider.id] = provider
    }

    @Synchronized
    fun observeDefaultLoader(classLoader: ClassLoader) {
        providers.values.forEach { it.observeDefaultLoader(classLoader) }
        logIfChanged()
    }

    @Synchronized
    fun observeDynamicLoader(classLoader: ClassLoader) {
        providers.values.forEach { it.observeDynamicLoader(classLoader) }
        logIfChanged()
    }

    @Synchronized
    fun observeContext(context: Context) {
        systemUiVersion = packageVersion(context, SYSTEM_UI_PACKAGE)
        aodVersion = providers.values
            .mapNotNull { it.aodPackageName }
            .map { packageVersion(context, it) }
            .firstOrNull { it != MISSING_VERSION } ?: MISSING_VERSION
        logIfChanged()
    }

    @Synchronized
    fun snapshot(): XiaomiCapabilityReport {
        val merged = providers.values.fold(XiaomiSymbolSnapshot()) { acc, provider ->
            acc.mergeWith(provider.currentSnapshot())
        }
        val capabilities = resolveXiaomiCapabilities(merged)
        val profileState = resolveXiaomiProfileState(capabilities)
        return XiaomiCapabilityReport(
            protocolVersion = 2,
            reportedAtUtcMillis = System.currentTimeMillis(),
            systemUiVersion = systemUiVersion,
            aodVersion = aodVersion,
            symbols = merged,
            // Both flags describe the retired version comparison. They stay on the wire at
            // protocol v2 so a hook process that has not restarted still decodes.
            verifiedRuntimeProfile = false,
            capabilities = capabilities,
            profileState = profileState,
            experimentalModeActive = false,
            rawProbes = merged.rawProbes()
        )
    }

    @Synchronized
    fun hasCapability(capability: XiaomiCapability): Boolean = capability in snapshot().capabilities

    @Synchronized
    fun resetForTest() {
        providers.values.forEach(HostCapabilityProbeProvider::reset)
        providers.clear()
        systemUiVersion = "unknown"
        aodVersion = "unknown"
        lastSummary = ""
    }

    private fun logIfChanged() {
        val summary = snapshot().summary()
        if (summary == lastSummary) return
        lastSummary = summary
        HookLogger.i(TAG, summary)
    }

    private fun packageVersion(context: Context, packageName: String): String = runCatching {
        val info = context.packageManager.getPackageInfo(packageName, 0)
        val versionName = info.versionName.orEmpty().ifBlank { "unknown" }
        val versionCode = if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else {
            @Suppress("DEPRECATION")
            info.versionCode.toLong()
        }
        "$versionName($versionCode)"
    }.getOrDefault(MISSING_VERSION)
}
