package com.eza.hyperglow.root.capability

import android.os.Bundle

internal object XiaomiCapabilityBundleCodec {
    internal const val CURRENT_PROTOCOL = 2
    private const val LEGACY_PROTOCOL = 1

    fun toBundle(report: XiaomiCapabilityReport): Bundle = Bundle().apply {
        putInt(KEY_PROTOCOL, CURRENT_PROTOCOL)
        putLong(KEY_REPORTED_AT, report.reportedAtUtcMillis)
        putString(KEY_SYSTEM_UI, report.systemUiVersion)
        putString(KEY_AOD, report.aodVersion)
        putBoolean(KEY_VERIFIED, report.verifiedRuntimeProfile)
        putString(KEY_PROFILE_STATE, report.profileState.wireValue)
        putBoolean(KEY_EXPERIMENTAL_ACTIVE, report.experimentalModeActive)
        putStringArrayList(
            KEY_PROBE_NAMES,
            ArrayList(report.rawProbes.keys.map { it.name }.take(MAX_PROBES))
        )
        putStringArrayList(
            KEY_PRESENT_PROBES,
            ArrayList(report.rawProbes.filterValues { it }.keys.map { it.name }.take(MAX_PROBES))
        )
        putStringArrayList(
            KEY_CAPABILITIES,
            ArrayList(report.capabilities.map { it.name }.take(MAX_CAPABILITIES))
        )
        val orderedHooks = report.hookInstallOutcomes.entries
            .sortedBy { it.key.wireKey }
            .take(MAX_HOOK_OUTCOMES)
        putStringArrayList(
            KEY_HOOK_TARGETS,
            ArrayList(orderedHooks.map { it.key.wireKey })
        )
        putStringArrayList(
            KEY_HOOK_OUTCOMES,
            ArrayList(orderedHooks.map { it.value.wireValue })
        )
        putStringArrayList(
            KEY_PRESENTATION_MARKERS,
            ArrayList(report.presentationStatus.evidenceMarkers.sorted().take(MAX_PRESENTATION_MARKERS))
        )
    }

    fun fromBundle(bundle: Bundle): XiaomiCapabilityReport? = decodeXiaomiCapabilityPayload(
        XiaomiCapabilityWirePayload(
            protocolVersion = bundle.getInt(KEY_PROTOCOL, 0),
            reportedAtUtcMillis = bundle.getLong(KEY_REPORTED_AT, 0L),
            systemUiVersion = bundle.getString(KEY_SYSTEM_UI).orEmpty(),
            aodVersion = bundle.getString(KEY_AOD).orEmpty(),
            verifiedRuntimeProfile = bundle.getBoolean(KEY_VERIFIED, false),
            profileState = bundle.getString(KEY_PROFILE_STATE).orEmpty(),
            experimentalModeActive = bundle.getBoolean(KEY_EXPERIMENTAL_ACTIVE, false),
            probeNames = bundle.getStringArrayList(KEY_PROBE_NAMES).orEmpty(),
            presentProbeNames = bundle.getStringArrayList(KEY_PRESENT_PROBES).orEmpty(),
            capabilityNames = bundle.getStringArrayList(KEY_CAPABILITIES).orEmpty(),
            hookInstallTargets = bundle.getStringArrayList(KEY_HOOK_TARGETS).orEmpty(),
            hookInstallOutcomes = bundle.getStringArrayList(KEY_HOOK_OUTCOMES).orEmpty(),
            presentationMarkers = bundle.getStringArrayList(KEY_PRESENTATION_MARKERS).orEmpty()
        )
    )

    internal fun decodeXiaomiCapabilityPayload(
        payload: XiaomiCapabilityWirePayload
    ): XiaomiCapabilityReport? {
        if (payload.capabilityNames.size > MAX_CAPABILITIES) return null
        return when (payload.protocolVersion) {
            LEGACY_PROTOCOL -> decodeLegacy(payload)
            CURRENT_PROTOCOL -> decodeCurrent(payload)
            else -> null
        }
    }

    private fun decodeLegacy(payload: XiaomiCapabilityWirePayload): XiaomiCapabilityReport {
        val capabilities = decodeCapabilities(payload.capabilityNames)
        val verified = payload.verifiedRuntimeProfile
        val profileState = if (verified && LEGACY_BASELINE_CAPABILITIES.all(capabilities::contains)) {
            XiaomiProfileState.VERIFIED_PROFILE
        } else if (verified) {
            XiaomiProfileState.VERIFIED_PROFILE_MISSING_SYMBOLS
        } else {
            XiaomiProfileState.UNSUPPORTED_PROFILE
        }
        return XiaomiCapabilityReport(
            protocolVersion = LEGACY_PROTOCOL,
            systemUiVersion = boundedVersion(payload.systemUiVersion),
            aodVersion = boundedVersion(payload.aodVersion),
            verifiedRuntimeProfile = verified,
            capabilities = capabilities,
            profileState = profileState,
            rawProbes = emptyMap()
        )
    }

    private fun decodeCurrent(payload: XiaomiCapabilityWirePayload): XiaomiCapabilityReport? {
        val probeNames = payload.probeNames
        val presentProbeNames = payload.presentProbeNames
        if (probeNames.size > MAX_PROBES || presentProbeNames.size > MAX_PROBES) return null
        if (!probeNames.toSet().containsAll(presentProbeNames)) return null
        if (payload.hookInstallTargets.size != payload.hookInstallOutcomes.size ||
            payload.hookInstallTargets.size > MAX_HOOK_OUTCOMES
        ) return null
        if (payload.presentationMarkers.size > MAX_PRESENTATION_MARKERS) return null
        val probes = probeNames.mapNotNull { name ->
            XiaomiSymbolProbe.entries.firstOrNull { it.name == name }
        }.distinct()
        val present = presentProbeNames.toSet()
        val hookOutcomes = LinkedHashMap<HookInstallTarget, HookInstallOutcome>()
        for (index in payload.hookInstallTargets.indices) {
            val target = HookInstallTarget.fromWireKey(payload.hookInstallTargets[index]) ?: continue
            val outcome = HookInstallOutcome.fromWireValue(payload.hookInstallOutcomes[index])
                ?: return null
            hookOutcomes[target] = outcome
        }
        val presentationMarkers = payload.presentationMarkers
            .filterTo(linkedSetOf(), ::isValidPresentationMarker)
        val profileState = XiaomiProfileState.fromWireValue(
            payload.profileState
        ) ?: return null
        if (!isConsistentProfileState(
                profileState,
                payload.verifiedRuntimeProfile,
                payload.experimentalModeActive
            )
        ) return null
        return XiaomiCapabilityReport(
            protocolVersion = CURRENT_PROTOCOL,
            reportedAtUtcMillis = payload.reportedAtUtcMillis.coerceAtLeast(0L),
            systemUiVersion = boundedVersion(payload.systemUiVersion),
            aodVersion = boundedVersion(payload.aodVersion),
            verifiedRuntimeProfile = payload.verifiedRuntimeProfile,
            capabilities = decodeCapabilities(payload.capabilityNames),
            profileState = profileState,
            experimentalModeActive = payload.experimentalModeActive,
            rawProbes = probes.associateWith { it.name in present },
            hookInstallOutcomes = hookOutcomes,
            presentationStatus = SurfacePresentationStatus.fromMarkers(presentationMarkers)
        )
    }

    private fun decodeCapabilities(names: List<String>): Set<XiaomiCapability> {
        return names.take(MAX_CAPABILITIES)
            .mapNotNull { name -> XiaomiCapability.entries.firstOrNull { it.name == name } }
            .toSet()
    }

    private fun boundedVersion(value: String): String = value.take(MAX_VERSION_CHARS)

    // The verified/experimental flags described the retired version comparison. A current report
    // carries neither, and the retired states keep their original pairing so an older report still
    // validates instead of being dropped.
    private fun isConsistentProfileState(
        state: XiaomiProfileState,
        verifiedRuntimeProfile: Boolean,
        experimentalModeActive: Boolean
    ): Boolean = when (state) {
        XiaomiProfileState.AVAILABLE ->
            !verifiedRuntimeProfile && !experimentalModeActive
        XiaomiProfileState.VERIFIED_PROFILE,
        XiaomiProfileState.VERIFIED_PROFILE_MISSING_SYMBOLS ->
            verifiedRuntimeProfile && !experimentalModeActive
        XiaomiProfileState.UNSUPPORTED_PROFILE,
        XiaomiProfileState.EXPERIMENTAL_ELIGIBLE ->
            !verifiedRuntimeProfile && !experimentalModeActive
        XiaomiProfileState.EXPERIMENTAL_ACTIVE ->
            !verifiedRuntimeProfile && experimentalModeActive
    }

    private val LEGACY_BASELINE_CAPABILITIES = setOf(
        XiaomiCapability.AOD_SURFACE,
        XiaomiCapability.LOCKSCREEN_HOST,
        XiaomiCapability.LOCKSCREEN_GEOMETRY
    )

    private const val MAX_VERSION_CHARS = 100
    private const val MAX_PROBES = 32
    private const val MAX_CAPABILITIES = 32
    private const val MAX_HOOK_OUTCOMES = 32
    private const val MAX_PRESENTATION_MARKERS = 32
    private const val KEY_PROTOCOL = "protocol"
    private const val KEY_REPORTED_AT = "reportedAtUtcMillis"
    private const val KEY_SYSTEM_UI = "systemUiVersion"
    private const val KEY_AOD = "aodVersion"
    private const val KEY_VERIFIED = "verified"
    private const val KEY_PROFILE_STATE = "profileState"
    private const val KEY_EXPERIMENTAL_ACTIVE = "experimentalModeActive"
    private const val KEY_PROBE_NAMES = "probeNames"
    private const val KEY_PRESENT_PROBES = "presentProbes"
    private const val KEY_CAPABILITIES = "capabilities"
    private const val KEY_HOOK_TARGETS = "hookInstallTargets"
    private const val KEY_HOOK_OUTCOMES = "hookInstallOutcomes"
    private const val KEY_PRESENTATION_MARKERS = "presentationMarkers"
}

internal data class XiaomiCapabilityWirePayload(
    val protocolVersion: Int,
    val reportedAtUtcMillis: Long = 0L,
    val systemUiVersion: String = "",
    val aodVersion: String = "",
    val verifiedRuntimeProfile: Boolean = false,
    val profileState: String = "",
    val experimentalModeActive: Boolean = false,
    val probeNames: List<String> = emptyList(),
    val presentProbeNames: List<String> = emptyList(),
    val capabilityNames: List<String> = emptyList(),
    val hookInstallTargets: List<String> = emptyList(),
    val hookInstallOutcomes: List<String> = emptyList(),
    val presentationMarkers: List<String> = emptyList()
)
