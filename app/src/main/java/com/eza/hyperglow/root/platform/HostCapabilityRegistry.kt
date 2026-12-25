package com.eza.hyperglow.root.platform

import android.content.Context
import android.os.Build
import com.eza.hyperglow.root.capability.HookInstallOutcome
import com.eza.hyperglow.root.capability.HookInstallTarget
import com.eza.hyperglow.root.capability.SurfacePresentationStatus
import com.eza.hyperglow.root.capability.XiaomiCapability
import com.eza.hyperglow.root.capability.XiaomiCapabilityReport
import com.eza.hyperglow.root.capability.XiaomiSymbolSnapshot
import com.eza.hyperglow.root.capability.isValidPresentationMarker
import com.eza.hyperglow.root.capability.resolveXiaomiCapabilities
import com.eza.hyperglow.root.capability.resolveXiaomiProfileState
import java.util.EnumMap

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
    private const val MAX_PRESENTATION_MARKERS = 32

    private val providers = LinkedHashMap<String, HostCapabilityProbeProvider>()
    private val hookOutcomes = EnumMap<HookInstallTarget, HookInstallOutcome>(HookInstallTarget::class.java)
    private val presentationMarkers = LinkedHashSet<String>()
    private var systemUiVersion = "unknown"
    private var aodVersion = "unknown"
    private var lastSummary = ""
    /** [hasCapability] runs several times per lyric frame; everything it depends on changes rarely. */
    private var cachedCapabilities: Set<XiaomiCapability>? = null
    @Volatile
    private var reportChangedListener: (() -> Unit)? = null

    fun setReportChangedListener(listener: (() -> Unit)?) {
        reportChangedListener = listener
    }

    fun recordHookInstall(target: HookInstallTarget, outcome: HookInstallOutcome) {
        val changed = synchronized(this) {
            val current = hookOutcomes[target]
            // Sticky success: once a hook installs on its owning loader, a skip/failure on an
            // unrelated dynamic class loader must not downgrade it.
            if (current == HookInstallOutcome.INSTALLED && outcome == HookInstallOutcome.FAILED) {
                return@synchronized false
            }
            if (current == outcome) return@synchronized false
            hookOutcomes[target] = outcome
            cachedCapabilities = null
            logIfChanged()
            true
        }
        if (changed) reportChangedListener?.invoke()
    }

    fun recordPresentationMarker(marker: String) {
        if (!isValidPresentationMarker(marker)) return
        val changed = synchronized(this) {
            if (presentationMarkers.size >= MAX_PRESENTATION_MARKERS) return@synchronized false
            if (!presentationMarkers.add(marker)) return@synchronized false
            logIfChanged()
            true
        }
        if (changed) reportChangedListener?.invoke()
    }

    @Synchronized
    fun registerProvider(provider: HostCapabilityProbeProvider) {
        providers[provider.id] = provider
        cachedCapabilities = null
    }

    @Synchronized
    fun observeDefaultLoader(classLoader: ClassLoader) {
        providers.values.forEach { it.observeDefaultLoader(classLoader) }
        cachedCapabilities = null
        logIfChanged()
    }

    @Synchronized
    fun observeDynamicLoader(classLoader: ClassLoader) {
        providers.values.forEach { it.observeDynamicLoader(classLoader) }
        cachedCapabilities = null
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
        val outcomesSnapshot = EnumMap(hookOutcomes)
        val capabilities = resolveXiaomiCapabilities(merged, outcomesSnapshot)
        val profileState = resolveXiaomiProfileState(capabilities)
        val presentationStatus = SurfacePresentationStatus.fromMarkers(presentationMarkers)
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
            rawProbes = merged.rawProbes(),
            hookInstallOutcomes = outcomesSnapshot,
            presentationStatus = presentationStatus
        )
    }

    @Synchronized
    fun hasCapability(capability: XiaomiCapability): Boolean =
        capability in (cachedCapabilities ?: snapshot().capabilities.also { cachedCapabilities = it })

    @Synchronized
    fun resetForTest() {
        providers.values.forEach(HostCapabilityProbeProvider::reset)
        providers.clear()
        hookOutcomes.clear()
        presentationMarkers.clear()
        cachedCapabilities = null
        systemUiVersion = "unknown"
        aodVersion = "unknown"
        lastSummary = ""
        reportChangedListener = null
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
