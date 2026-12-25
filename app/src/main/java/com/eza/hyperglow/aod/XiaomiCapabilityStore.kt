package com.eza.hyperglow.aod

import android.content.Context
import android.os.Bundle
import com.eza.hyperglow.root.capability.HookInstallOutcome
import com.eza.hyperglow.root.capability.HookInstallTarget
import com.eza.hyperglow.root.capability.SurfacePresentationStatus
import com.eza.hyperglow.root.capability.XiaomiCapability
import com.eza.hyperglow.root.capability.XiaomiCapabilityBundleCodec
import com.eza.hyperglow.root.capability.XiaomiProfileState
import com.eza.hyperglow.root.capability.XiaomiSymbolProbe
import com.eza.hyperglow.root.capability.isValidPresentationMarker

internal enum class XiaomiRuntimeSupportState(val displayName: String) {
    NO_SYSTEM_UI_REPORT("No SystemUI report"),
    AVAILABLE("Available"),
    UNSUPPORTED_PROFILE("Unsupported profile"),

    /** Retired with the version pin; still decoded for reports an older build persisted or sent. */
    VERIFIED_PROFILE("Verified profile"),
    VERIFIED_PROFILE_MISSING_SYMBOLS("Verified profile missing symbols"),
    EXPERIMENTAL_ELIGIBLE("Experimental eligible"),
    EXPERIMENTAL_ACTIVE("Experimental active")
}

internal data class StoredXiaomiCapabilityReport(
    val protocolVersion: Int = 0,
    val reportedAtUtcMillis: Long = 0L,
    val systemUiVersion: String = "unknown",
    val aodVersion: String = "unknown",
    val verifiedRuntimeProfile: Boolean = false,
    val capabilities: Set<String> = emptySet(),
    val profileState: XiaomiProfileState = XiaomiProfileState.UNSUPPORTED_PROFILE,
    val experimentalModeActive: Boolean = false,
    val rawProbes: Map<String, Boolean> = emptyMap(),
    val hookInstallOutcomes: Map<String, String> = emptyMap(),
    val presentationMarkers: Set<String> = emptySet(),
    val summary: String = "No SystemUI capability report yet"
) {
    val hasReport: Boolean
        get() = protocolVersion in 1..XiaomiCapabilityBundleCodec.CURRENT_PROTOCOL

    fun has(capability: XiaomiCapability): Boolean = hasReport && capability.name in capabilities

    val presentationStatus: SurfacePresentationStatus
        get() = SurfacePresentationStatus.fromMarkers(presentationMarkers)

    val failedHooks: Set<String>
        get() = hookInstallOutcomes
            .filterValues { it == HookInstallOutcome.FAILED.wireValue }
            .keys

    fun isHookHealthy(target: HookInstallTarget): Boolean =
        hookInstallOutcomes[target.wireKey] != HookInstallOutcome.FAILED.wireValue

    fun supportState(): XiaomiRuntimeSupportState = when {
        !hasReport -> XiaomiRuntimeSupportState.NO_SYSTEM_UI_REPORT
        profileState == XiaomiProfileState.AVAILABLE -> XiaomiRuntimeSupportState.AVAILABLE
        profileState == XiaomiProfileState.VERIFIED_PROFILE ->
            XiaomiRuntimeSupportState.VERIFIED_PROFILE
        profileState == XiaomiProfileState.VERIFIED_PROFILE_MISSING_SYMBOLS ->
            XiaomiRuntimeSupportState.VERIFIED_PROFILE_MISSING_SYMBOLS
        profileState == XiaomiProfileState.EXPERIMENTAL_ELIGIBLE ->
            XiaomiRuntimeSupportState.EXPERIMENTAL_ELIGIBLE
        profileState == XiaomiProfileState.EXPERIMENTAL_ACTIVE ->
            XiaomiRuntimeSupportState.EXPERIMENTAL_ACTIVE
        else -> XiaomiRuntimeSupportState.UNSUPPORTED_PROFILE
    }

    /** How many capabilities resolved, out of the full set. The app shows this instead of a label. */
    val availableCapabilityCount: Int
        get() = if (hasReport) {
            capabilities.count { name -> XiaomiCapability.entries.any { it.name == name } }
        } else {
            0
        }

    val totalCapabilityCount: Int get() = XiaomiCapability.entries.size
}

internal const val PARTIAL_AOD_DOWNGRADE_GRACE_MS = 10 * 60 * 1000L

/**
 * Guards against a transient SystemUI capability report sent before the dynamic `com.miui.aod`
 * dex loads overwriting a recently persisted full `AVAILABLE` report on the same ROM versions.
 */
internal fun shouldIgnorePartialAodDowngrade(
    incomingAodSurfaceProbe: Boolean,
    incomingSystemUiVersion: String,
    incomingAodVersion: String,
    existingProfileState: XiaomiProfileState,
    existingAodSurfaceProbe: Boolean,
    existingSystemUiVersion: String,
    existingAodVersion: String,
    existingAgeMs: Long,
    graceMs: Long = PARTIAL_AOD_DOWNGRADE_GRACE_MS
): Boolean = !incomingAodSurfaceProbe &&
    existingProfileState == XiaomiProfileState.AVAILABLE &&
    existingAodSurfaceProbe &&
    incomingSystemUiVersion == existingSystemUiVersion &&
    incomingAodVersion == existingAodVersion &&
    existingAgeMs in 0..graceMs

/** Drops names another build stored, which the diagnostic report validator would reject. */
internal fun knownCapabilityNames(stored: Set<String>): Set<String> =
    XiaomiCapability.entries.mapNotNullTo(linkedSetOf()) { it.name.takeIf(stored::contains) }

internal object XiaomiCapabilityStore {
    internal const val PREFS = "xiaomi_capabilities"

    fun save(context: Context, bundle: Bundle) {
        val report = XiaomiCapabilityBundleCodec.fromBundle(bundle) ?: return
        val now = System.currentTimeMillis()
        val existing = read(context)
        if (existing.hasReport && shouldIgnorePartialAodDowngrade(
                incomingAodSurfaceProbe =
                    report.rawProbes[XiaomiSymbolProbe.AOD_SURFACE_LIFECYCLE] == true,
                incomingSystemUiVersion = report.systemUiVersion,
                incomingAodVersion = report.aodVersion,
                existingProfileState = existing.profileState,
                existingAodSurfaceProbe =
                    existing.rawProbes[XiaomiSymbolProbe.AOD_SURFACE_LIFECYCLE.name] == true,
                existingSystemUiVersion = existing.systemUiVersion,
                existingAodVersion = existing.aodVersion,
                existingAgeMs = now - existing.reportedAtUtcMillis
            )
        ) {
            return
        }
        val reportedAt = report.reportedAtUtcMillis.takeIf { it > 0L } ?: now
        val probeNames = report.rawProbes.keys.map { it.name }.toSet()
        val presentProbes = report.rawProbes.filterValues { it }.keys.map { it.name }.toSet()
        val encodedHooks = report.hookInstallOutcomes.entries
            .mapTo(linkedSetOf()) { "${it.key.wireKey}=${it.value.wireValue}" }
        val presentationMarkers = report.presentationStatus.evidenceMarkers
            .filterTo(linkedSetOf(), ::isValidPresentationMarker)
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putInt(KEY_PROTOCOL, report.protocolVersion)
            .putLong(KEY_REPORTED_AT, reportedAt)
            .putString(KEY_SYSTEM_UI, report.systemUiVersion)
            .putString(KEY_AOD, report.aodVersion)
            .putBoolean(KEY_VERIFIED, report.verifiedRuntimeProfile)
            .putStringSet(KEY_CAPABILITIES, report.capabilities.map { it.name }.toSet())
            .putString(KEY_PROFILE_STATE, report.profileState.wireValue)
            .putBoolean(KEY_EXPERIMENTAL_ACTIVE, report.experimentalModeActive)
            .putStringSet(KEY_PROBE_NAMES, probeNames)
            .putStringSet(KEY_PRESENT_PROBES, presentProbes)
            .putStringSet(KEY_HOOK_OUTCOMES, encodedHooks)
            .putStringSet(KEY_PRESENTATION_MARKERS, presentationMarkers)
            .putString(KEY_SUMMARY, report.summary())
            .apply()
    }

    fun read(context: Context): StoredXiaomiCapabilityReport {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val protocolVersion = prefs.getInt(KEY_PROTOCOL, 0)
        val probeNames = prefs.getStringSet(KEY_PROBE_NAMES, emptySet()).orEmpty()
            .filterTo(linkedSetOf()) { name ->
                XiaomiSymbolProbe.entries.any { it.name == name }
            }
        val capabilities = knownCapabilityNames(
            prefs.getStringSet(KEY_CAPABILITIES, emptySet()).orEmpty()
        )
        val presentProbes = prefs.getStringSet(KEY_PRESENT_PROBES, emptySet()).orEmpty()
        val hookOutcomes = LinkedHashMap<String, String>()
        prefs.getStringSet(KEY_HOOK_OUTCOMES, emptySet()).orEmpty().forEach { entry ->
            val sep = entry.indexOf('=')
            if (sep <= 0 || sep >= entry.lastIndex) return@forEach
            val key = entry.substring(0, sep)
            val value = entry.substring(sep + 1)
            if (HookInstallTarget.fromWireKey(key) != null &&
                HookInstallOutcome.fromWireValue(value) != null
            ) {
                hookOutcomes[key] = value
            }
        }
        val presentationMarkers = prefs.getStringSet(KEY_PRESENTATION_MARKERS, emptySet()).orEmpty()
            .filterTo(linkedSetOf(), ::isValidPresentationMarker)
        val profileState = XiaomiProfileState.fromWireValue(
            prefs.getString(KEY_PROFILE_STATE, "").orEmpty()
        ) ?: legacyProfileState(
            verifiedRuntimeProfile = prefs.getBoolean(KEY_VERIFIED, false),
            capabilities = capabilities
        )
        return StoredXiaomiCapabilityReport(
            protocolVersion = protocolVersion,
            reportedAtUtcMillis = prefs.getLong(KEY_REPORTED_AT, 0L),
            systemUiVersion = prefs.getString(KEY_SYSTEM_UI, "unknown").orEmpty(),
            aodVersion = prefs.getString(KEY_AOD, "unknown").orEmpty(),
            verifiedRuntimeProfile = prefs.getBoolean(KEY_VERIFIED, false),
            capabilities = capabilities,
            profileState = profileState,
            experimentalModeActive = prefs.getBoolean(KEY_EXPERIMENTAL_ACTIVE, false),
            rawProbes = probeNames.associateWith { it in presentProbes },
            hookInstallOutcomes = hookOutcomes,
            presentationMarkers = presentationMarkers,
            summary = prefs.getString(KEY_SUMMARY, "No SystemUI capability report yet").orEmpty()
        )
    }

    private fun legacyProfileState(
        verifiedRuntimeProfile: Boolean,
        capabilities: Set<String>
    ): XiaomiProfileState = when {
        !verifiedRuntimeProfile -> XiaomiProfileState.UNSUPPORTED_PROFILE
        LEGACY_BASELINE_CAPABILITIES.all(capabilities::contains) ->
            XiaomiProfileState.VERIFIED_PROFILE
        else -> XiaomiProfileState.VERIFIED_PROFILE_MISSING_SYMBOLS
    }

    private val LEGACY_BASELINE_CAPABILITIES = setOf(
        XiaomiCapability.AOD_SURFACE.name,
        XiaomiCapability.LOCKSCREEN_HOST.name,
        XiaomiCapability.LOCKSCREEN_GEOMETRY.name
    )

    private const val KEY_PROTOCOL = "protocol_version"
    private const val KEY_REPORTED_AT = "reported_at_utc_millis"
    private const val KEY_SYSTEM_UI = "system_ui_version"
    private const val KEY_AOD = "aod_version"
    private const val KEY_VERIFIED = "verified"
    private const val KEY_CAPABILITIES = "capabilities"
    private const val KEY_PROFILE_STATE = "profile_state"
    private const val KEY_EXPERIMENTAL_ACTIVE = "experimental_active"
    private const val KEY_PROBE_NAMES = "probe_names"
    private const val KEY_PRESENT_PROBES = "present_probes"
    private const val KEY_HOOK_OUTCOMES = "hook_install_outcomes"
    private const val KEY_PRESENTATION_MARKERS = "presentation_markers"
    private const val KEY_SUMMARY = "summary"
}
