package com.eza.hyperglow.diagnostics

import com.eza.hyperglow.aod.AodRenderConfig
import com.eza.hyperglow.aod.StoredXiaomiCapabilityReport
import com.eza.hyperglow.aod.knownCapabilityNames
import com.eza.hyperglow.bridge.SpicyBridgeState
import com.eza.hyperglow.root.capability.FULL_SCREEN_AOD_YIELDED
import com.eza.hyperglow.root.capability.HookInstallOutcome
import com.eza.hyperglow.root.capability.HookInstallTarget
import com.eza.hyperglow.root.capability.XiaomiCapability
import com.eza.hyperglow.root.capability.XiaomiProfileState
import com.eza.hyperglow.root.capability.XiaomiSymbolProbe
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [DiagnosticReportFactory.assemble] validates its own result and throws, so a key the factory writes
 * and the validator does not know fails here instead of on someone's phone.
 */
class DiagnosticReportFactoryTest {
    @Test
    fun everyKnownKeyTogetherMakesAValidReport() {
        for (profileState in XiaomiProfileState.entries) {
            val report = DiagnosticReportFactory.assemble(
                inputs(
                    capability = fullCapability(profileState),
                    captured = captured(failing = { true }),
                    producer = producer("ready")
                )
            )

            assertEquals(report, DiagnosticReportCodec.decodeOrNull(DiagnosticReportCodec.encode(report)))
            assertEquals(XiaomiSymbolProbe.entries.size, report.productMetadata.rawSymbolProbes.size)
            assertEquals(XiaomiCapability.entries.size, report.productMetadata.resolvedCapabilities.size)
            assertEquals(HookInstallTarget.entries.size, report.productMetadata.hookInstallOutcomes.size)
        }
    }

    @Test
    fun aReportWithNothingInstalledIsValid() {
        val report = DiagnosticReportFactory.assemble(
            inputs(
                capability = StoredXiaomiCapabilityReport(),
                captured = DiagnosticCaptureCollector { _, _ -> DiagnosticRootCommandResult(1, "") }
                    .collect(STARTED_AT),
                producer = null,
                packagesPresent = false,
                systemUiCallbackPresent = false
            )
        )

        assertEquals("no_systemui_report", report.productMetadata.profileState)
        assertEquals("metadata_only_root_denied", report.capture.outcome)
    }

    @Test
    fun everyProducerStatusAndCaptureResultIsValid() {
        for (status in listOf("loading", "ready", "no_lyrics")) {
            DiagnosticReportFactory.assemble(inputs(producer = producer(status)))
        }
        for (failing in listOf<(String) -> Boolean>({ false }, { true })) {
            DiagnosticReportFactory.assemble(inputs(captured = captured(failing)))
        }
        val timedOut = DiagnosticCaptureCollector { _, _ ->
            DiagnosticRootCommandResult(-1, "", timedOut = true)
        }.collect(STARTED_AT)
        assertEquals("error", timedOut.rootAccessStatus)
        DiagnosticReportFactory.assemble(inputs(captured = timedOut))
    }

    /** The most failures one report can carry must fit the limit the server shares. */
    @Test
    fun theWorstSetupIsValid() {
        val spicySetups = SPICY_MODULE_STATUSES.flatMap { module ->
            SPICY_SCOPE_STATUSES.flatMap { scope ->
                SPICY_PUBLISHING_STATUSES.map { SpicySetupEvidence(module, scope, it) }
            }
        }
        val seen = hashSetOf<String>()
        for (setup in spicySetups) for (packagesPresent in listOf(true, false)) {
            for (callback in listOf(true, false)) for (capability in listOf(
                StoredXiaomiCapabilityReport(),
                fullCapability(XiaomiProfileState.UNSUPPORTED_PROFILE)
            )) {
                val report = DiagnosticReportFactory.assemble(
                    inputs(
                        capability = capability,
                        captured = captured { false }.copy(
                            rootAccessStatus = "denied",
                            spicySetup = setup
                        ),
                        packagesPresent = packagesPresent,
                        spicyExPresent = true,
                        systemUiCallbackPresent = callback
                    )
                )
                seen += report.productMetadata.setupChecks.setupFailures
            }
        }
        assertTrue("aod_presentation_blocked" in seen)
        assertTrue("spicy_ex_publishing_disabled" in seen)
    }

    @Test
    fun whitespacePrefixedTitleAndDenseEscapedLogsStillProduceValidReportWithinClientLimit() {
        val denseLogs = "\u001b\"\\\n".repeat(40_000).take(DiagnosticLimits.LOGCAT_BYTES)
        val denseCrash = "\u001b\"\\\n".repeat(16_000).take(DiagnosticLimits.CRASH_BYTES)
        val denseLsposed = "\u001b\"\\\n".repeat(16_000).take(DiagnosticLimits.LSPOSED_BYTES)
        val denseCaptured = CapturedDiagnosticData(
            outcome = "captured",
            rootAccessStatus = "granted",
            logs = denseLogs,
            crashExcerpt = denseCrash,
            lsposedLines = denseLsposed,
            commandFailures = emptyList(),
            truncationFlags = linkedMapOf(
                "diagnosticEventsAndLogs" to false,
                "crashExcerpt" to false,
                "lsposedModuleLines" to false
            )
        )
        val whitespacePrefixed = producer("ready").copy(
            title = " ".repeat(DiagnosticLimits.MEDIA_METADATA_BYTES + 20) + "Actual Title"
        )

        val report = DiagnosticReportFactory.assemble(
            inputs(captured = denseCaptured, producer = whitespacePrefixed)
        )

        val encoded = DiagnosticReportCodec.encode(report)
        assertTrue(encoded.utf8Size() <= DiagnosticLimits.CLIENT_BODY_BYTES)
        assertEquals("Actual Title", report.productMetadata.currentMediaEvidence.title)
        assertTrue(report.capture.truncationFlags["diagnosticEventsAndLogs"] == true)
        assertTrue(report.capture.truncationFlags["crashExcerpt"] == true)
        assertTrue(report.capture.truncationFlags["lsposedModuleLines"] == true)
    }

    @Test
    fun aCapabilityStoredByAnotherBuildIsDropped() {
        assertEquals(
            setOf("AOD_SURFACE"),
            knownCapabilityNames(setOf("RETIRED_CAPABILITY", "AOD_SURFACE"))
        )
    }

    /**
     * The intake server silently drops a key it does not list. When this fails, add the key to
     * `diagnostic-intake` and have it live before releasing the build, then update the list here.
     */
    @Test
    fun keysTheServerMustKnowAreUnchanged() {
        assertEquals(
            setOf(
                "aodConfigured", "lockscreenConfigured", "keepAodActive",
                "keepAodActiveWithoutTimedLyrics", "keepAodActiveDurationMs", "noLyricsBehavior",
                "lockscreenKeepAwake", "raiseToAod", "positionFollowing", "burnInPattern",
                "diagnosticLogging", "diagnosticLoggingDuringCapture"
            ),
            DiagnosticRuntimeSetting.entries.mapTo(hashSetOf()) { it.wireKey }
        )
        assertEquals(
            setOf(
                "AOD_SURFACE_LIFECYCLE", "AOD_HOST_CONTAINER", "AOD_POSITION_UPDATE",
                "AOD_POSITION_TARGET", "AOD_LIFETIME_POLICY", "AOD_BRIGHTNESS", "AOD_WAKE_SEAM",
                "LOCKSCREEN_SECTION_LIFECYCLE", "LOCKSCREEN_CONTROLLER", "LOCKSCREEN_HOST_CONTAINER",
                "LOCKSCREEN_CLOCK_GEOMETRY", "LINKAGE_DIRECTION", "LINKAGE_GEOMETRY", "RAISE_TO_AOD",
                "LOCKSCREEN_EDITOR_GESTURE", "FULL_AOD", "VIDEO_DEPTH"
            ),
            XiaomiSymbolProbe.entries.mapTo(hashSetOf()) { it.name }
        )
        assertEquals(
            setOf("hyperglow", "systemui", "xiaomi_aod", "spicy_ex", "spotify"),
            DIAGNOSTIC_PACKAGES.keys
        )
    }

    private fun fullCapability(profileState: XiaomiProfileState) = StoredXiaomiCapabilityReport(
        protocolVersion = 2,
        reportedAtUtcMillis = STARTED_AT,
        capabilities = XiaomiCapability.entries.mapTo(linkedSetOf()) { it.name },
        profileState = profileState,
        rawProbes = XiaomiSymbolProbe.entries.associate { it.name to true },
        hookInstallOutcomes = HookInstallTarget.entries.associate {
            it.wireKey to HookInstallOutcome.entries[it.ordinal % HookInstallOutcome.entries.size].wireValue
        },
        presentationMarkers = setOf(FULL_SCREEN_AOD_YIELDED, "lockscreen_surface_disabled_test")
    )

    private fun captured(failing: (String) -> Boolean): CapturedDiagnosticData =
        DiagnosticCaptureCollector { command, _ ->
            when {
                command == "id -u" -> DiagnosticRootCommandResult(0, "0")
                failing(command) -> DiagnosticRootCommandResult(1, "", outputTruncated = true)
                else -> DiagnosticRootCommandResult(0, "HyperGlow line")
            }
        }.collect(STARTED_AT, apkPath = "/data/app/test/base.apk")

    private fun producer(status: String) = SpicyBridgeState(
        producerId = "p", generation = 1, sequence = 1L, status = status,
        trackUri = "spotify:track:test", title = "Song", artist = "Artist", album = "Album",
        imageId = "", line = "line", romanizedLine = "", translatedLine = "", lineIndex = 0,
        positionMs = 0L, durationMs = 1_000L, sampledAtElapsedMs = 0L, speed = 1f, playing = true,
        receivedAtElapsedMs = 0L
    )

    private fun inputs(
        capability: StoredXiaomiCapabilityReport = fullCapability(XiaomiProfileState.AVAILABLE),
        captured: CapturedDiagnosticData = captured { false },
        producer: SpicyBridgeState? = null,
        packagesPresent: Boolean = true,
        spicyExPresent: Boolean = packagesPresent,
        systemUiCallbackPresent: Boolean = true
    ) = DiagnosticReportInputs(
        reportId = DiagnosticReportId.generate(),
        category = HyperGlowReportCategory.AOD_SURFACE,
        description = "Lyrics stop on the AOD",
        startedAtUtcMillis = STARTED_AT,
        finishedAtUtcMillis = STARTED_AT + 1_000L,
        previousDiagnosticLogging = false,
        captured = captured,
        commonMetadata = DiagnosticCommonMetadata(
            appVersionName = "0", appVersionCode = 1, buildType = "debug", manufacturer = "Xiaomi",
            brand = "Xiaomi", model = "m", device = "d", product = "p", androidRelease = "16",
            androidApi = 36, androidSecurityPatch = "", androidDisplay = "", androidIncremental = "",
            buildFingerprint = "", xiaomiOsProperties = DIAGNOSTIC_XIAOMI_PROPERTIES.associateWith { "1" }, locales = listOf("en-US"),
            packageVersions = DIAGNOSTIC_PACKAGES.mapValues { (key, _) ->
                val present = if (key == "spicy_ex") spicyExPresent else packagesPresent
                DiagnosticPackageVersion(present, "1", 1L)
            }
        ),
        capability = capability,
        capabilityAgeMs = 1L.takeIf { capability.hasReport },
        renderPreferences = AodRenderConfig(),
        aodConfigured = true,
        lockscreenConfigured = true,
        systemUiCallbackPresent = systemUiCallbackPresent,
        diagnosticLoggingEnabled = false,
        producer = producer,
        producerAgeMs = 1L.takeIf { producer != null },
        lyricDocument = null
    )

    private companion object {
        const val STARTED_AT = 1_780_000_000_000L
    }
}
