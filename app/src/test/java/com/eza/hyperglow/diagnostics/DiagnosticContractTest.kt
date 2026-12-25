package com.eza.hyperglow.diagnostics

import com.eza.hyperglow.root.capability.XiaomiProfileState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DiagnosticContractTest {
    @Test
    fun compatibilityCategoryUsesUnambiguousLabel() {
        assertEquals("Compatibility", HyperGlowReportCategory.COMPATIBILITY.displayName)
    }

    @Test
    fun reportIdUsesFixedCrockfordEncoding() {
        val id = DiagnosticReportId.fromBytes(ByteArray(16))

        assertEquals("R1-00000000000000000000000000", id)
        assertTrue(isValidDiagnosticReportId(id))
        assertTrue(isValidDiagnosticReportId(DiagnosticReportId.fromBytes(ByteArray(16) { -1 })))
        assertFalse(isValidDiagnosticReportId("R1-OOOOOOOOOOOOOOOOOOOOOOOOOO"))
    }

    @Test
    fun utf8TruncationKeepsFirstQuarterAndNewestThreeQuarters() {
        val source = "start-" + "中".repeat(80) + "-newest"

        val truncated = truncateDiagnosticText(source, 100)

        assertTrue(truncated.truncated)
        assertTrue(truncated.text.startsWith("start-"))
        assertTrue(truncated.text.endsWith("-newest"))
        assertTrue(truncated.text.contains("TRUNCATED"))
        assertTrue(truncated.includedBytes <= 100)
        assertFalse(truncated.text.contains('\uFFFD'))
    }

    @Test
    fun lineTruncationDoesNotKeepPartialNewestLogLine() {
        val source = (1..40).joinToString("\n") { index ->
            "HyperGlow line-$index " + "x".repeat(24)
        }

        val truncated = truncateDiagnosticLines(source, 240)
        val retained = truncated.text.lineSequence()
            .filter { it.isNotBlank() && !it.contains("TRUNCATED") }
            .toList()

        assertTrue(truncated.truncated)
        assertTrue(retained.isNotEmpty())
        assertTrue(retained.all { it.startsWith("HyperGlow line-") })
        assertTrue(truncated.text.endsWith("HyperGlow line-40 " + "x".repeat(24)))
        assertTrue(truncated.includedBytes <= 240)
    }

    @Test
    fun reportCodecRejectsOversizedDescription() {
        val report = sampleReport(description = "界".repeat(1_334))

        assertFalse(DiagnosticReportCodec.isValidReport(report))
    }

    @Test
    fun descriptionValidationBlocksShortGibberishAndSecrets() {
        assertEquals(DiagnosticDescriptionIssue.TOO_SHORT, validateDiagnosticDescription(""))
        assertEquals(DiagnosticDescriptionIssue.TOO_SHORT, validateDiagnosticDescription("vhhb"))
        assertEquals(DiagnosticDescriptionIssue.TOO_SHORT, validateDiagnosticDescription("not work"))
        assertEquals(DiagnosticDescriptionIssue.TOO_SHORT, validateDiagnosticDescription("aaaaaaaaaa"))
        val syntheticApiKey = listOf("sk", "abcdefghijklmnopqrstuvwxyz123456").joinToString("-")
        val syntheticBearer = listOf("Bearer", "eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9").joinToString(" ")
        assertEquals(
            DiagnosticDescriptionIssue.CONTAINS_SECRET,
            validateDiagnosticDescription("token $syntheticApiKey")
        )
        assertEquals(
            DiagnosticDescriptionIssue.CONTAINS_SECRET,
            validateDiagnosticDescription(syntheticBearer)
        )
        assertEquals(DiagnosticDescriptionIssue.VALID, validateDiagnosticDescription("无法使用"))
        assertEquals(
            DiagnosticDescriptionIssue.VALID,
            validateDiagnosticDescription("AOD lyrics disappear after 5 seconds.")
        )
    }

    @Test
    fun reportCodecAcceptsEveryXiaomiProfileState() {
        // Regression coverage for the whole enum, not just one value: PROFILE_STATES fell out of
        // sync with XiaomiProfileState once already (missing "available") and broke report
        // submission on every fully-compatible device. This walks every current member so a future
        // hand-copied omission fails here instead of in the field.
        XiaomiProfileState.entries.forEach { state ->
            val report = sampleReport().let {
                it.copy(productMetadata = it.productMetadata.copy(profileState = state.wireValue))
            }

            assertTrue(
                "profileState=${state.wireValue} should validate",
                DiagnosticReportCodec.isValidReport(report)
            )
            DiagnosticReportCodec.encode(report)
        }
    }

    @Test
    fun encodedReportContainsMediaEvidenceButNoCredentialFields() {
        val encoded = DiagnosticReportCodec.encode(sampleReport())

        assertTrue(encoded.contains("spotify:track:test"))
        assertTrue(encoded.contains("Current lyric"))
        listOf(
            "artwork",
            "imageId",
            "androidId",
            "serial",
            "imei",
            "wifiSsid",
            "authToken",
            "cookie",
            "screenshot"
        ).forEach { forbidden -> assertFalse(forbidden, encoded.contains(forbidden)) }
    }

    @Test
    fun githubIssueExcludesPrivateDiagnostics() {
        val report = sampleReport(
            description = "AOD disappears after a song change.",
            privateLog = "PRIVATE_LOG_SENTINEL"
        )

        val issue = buildHyperGlowGitHubIssue(report)

        assertTrue(issue.body.contains(report.reportId))
        assertTrue(issue.body.contains(report.description))
        assertTrue(issue.body.contains("## Description"))
        assertTrue(issue.body.contains("## Report details"))
        assertTrue(issue.body.contains("## Diagnostic data"))
        assertTrue(issue.body.contains(HYPERGLOW_DIAGNOSTIC_DATA_POLICY_URL))
        assertFalse(issue.body.contains("PRIVATE_LOG_SENTINEL"))
        assertFalse(issue.body.contains("keepAodActive"))
        assertTrue(issue.body.contains("1.58.113-full"))
        assertTrue(issue.body.contains("9.1.72.1891"))
        assertTrue(issue.body.contains("Test song"))
        assertTrue(issue.body.contains("spotify:track:test"))
        assertFalse(issue.body.contains("Current lyric"))
    }

    @Test
    fun jsonPreviewIsPrettyPrintedButRoundTrips() {
        val report = sampleReport()
        val preview = DiagnosticReportCodec.encodePretty(report)

        assertTrue(preview.contains('\n'))
        assertTrue(preview.contains("    \"reportId\""))
        assertEquals(report, DiagnosticReportCodec.decodeOrNull(preview))
    }

    @Test
    fun readableJsonPreviewExpandsMultilineDiagnosticsWithoutChangingPayload() {
        val report = sampleReport(privateLog = "first event\nsecond event")
        val payload = DiagnosticReportCodec.encode(report)

        val preview = requireNotNull(DiagnosticJsonPreviewFormatter.format(payload))

        assertEquals("first event\nsecond event", preview.diagnosticEventsAndLogs)
        assertFalse(preview.reportJson.contains("rawDiagnostics"))
        assertTrue(preview.reportJson.contains("\n"))
        assertEquals(report, DiagnosticReportCodec.decodeOrNull(payload))
    }

    @Test
    fun readableJsonPreviewRejectsMalformedJson() {
        assertNull(DiagnosticJsonPreviewFormatter.format("not-json"))
    }

    @Test
    fun invalidPendingJsonIsRejected() {
        assertNull(DiagnosticReportCodec.decodeOrNull("{\"envelopeVersion\":99}"))
    }

    @Test
    fun setupProbeFailureAndExplicitUnknownStatusesRemainValidReports() {
        val report = sampleReport().let {
            it.copy(capture = it.capture.copy(outcome = "partial_capture", commandFailures = listOf("spicy_setup")))
        }

        assertTrue(DiagnosticReportCodec.isValidReport(report))
        val decoded = DiagnosticReportCodec.decodeOrNull(DiagnosticReportCodec.encode(report))
        assertEquals("unknown", decoded?.productMetadata?.setupChecks?.spicyExPublishingStatus)
        assertFalse(DiagnosticReportCodec.isValidReport(report.copy(
            productMetadata = report.productMetadata.copy(
                setupChecks = report.productMetadata.setupChecks.copy(spicyExPublishingStatus = "future")
            )
        )))
    }

    @Test
    fun reportRoundTripPreservesDistinctSetupStatusesAndFailureKeys() {
        val checks = HyperGlowSetupChecks(
            setupState = "warning",
            setupFailures = listOf("spotify_bridge", "spicy_ex_publishing_disabled"),
            spicyExModuleStatus = "enabled",
            spicyExSpotifyScopeStatus = "not_selected",
            spicyExPublishingStatus = "default_disabled"
        )
        val report = sampleReport().let {
            it.copy(productMetadata = it.productMetadata.copy(setupChecks = checks))
        }

        val decoded = DiagnosticReportCodec.decodeOrNull(DiagnosticReportCodec.encode(report))

        assertEquals(checks, decoded?.productMetadata?.setupChecks)
    }

    @Test
    fun reportRoundTripPreservesHookOutcomesAndPresentationStatusAndRejectsInvalidValues() {
        val report = sampleReport().let {
            it.copy(
                productMetadata = it.productMetadata.copy(
                    profileState = "available",
                    hookInstallOutcomes = mapOf(
                        "aod_surface" to "installed",
                        "aod_brightness" to "failed",
                        "aod_position" to "failed"
                    ),
                    presentationStatus = DiagnosticPresentationStatus(
                        aodSurfaceAttached = true,
                        aodFirstFrameRendered = false,
                        lockscreenSurfaceAttached = false,
                        lockscreenFirstFrameRendered = false,
                        evidenceMarkers = listOf("aod_surface_attached")
                    )
                )
            )
        }

        val encoded = DiagnosticReportCodec.encode(report)
        val decoded = DiagnosticReportCodec.decodeOrNull(encoded)
        assertEquals(report, decoded)

        val issue = buildHyperGlowGitHubIssue(report)
        assertTrue(issue.body.contains("aod_brightness"))
        assertTrue(issue.body.contains("aod_position"))
        assertTrue(issue.body.contains("AOD attached=true frame=false"))

        val invalidOutcome = report.copy(
            productMetadata = report.productMetadata.copy(
                hookInstallOutcomes = mapOf("aod_position" to "bogus")
            )
        )
        assertFalse(DiagnosticReportCodec.isValidReport(invalidOutcome))

        val invalidMarker = report.copy(
            productMetadata = report.productMetadata.copy(
                presentationStatus = report.productMetadata.presentationStatus.copy(
                    evidenceMarkers = listOf("Bad Marker!")
                )
            )
        )
        assertFalse(DiagnosticReportCodec.isValidReport(invalidMarker))
    }

    @Test
    fun parseGetpropOutputExtractsOrderedNonBlankXiaomiProperties() {
        val raw = """
            [ro.product.mod_device]: [houji_global]
            [ro.mi.os.version.name]: [OS3.0.12.0.WNCMIXM]
            [ro.miui.build.region]: []
            [unrelated.key]: [ignored]
            malformed line without brackets
            [ro.miui.ui.version.code]: [ 15 ]
        """.trimIndent()
        val parsed = DiagnosticReportFactory.parseGetpropOutput(
            raw,
            listOf(
                "ro.mi.os.version.name",
                "ro.miui.ui.version.code",
                "ro.product.mod_device",
                "ro.miui.build.region"
            )
        )

        assertEquals(
            listOf("ro.mi.os.version.name", "ro.miui.ui.version.code", "ro.product.mod_device"),
            parsed.keys.toList()
        )
        assertEquals("OS3.0.12.0.WNCMIXM", parsed["ro.mi.os.version.name"])
        assertEquals("15", parsed["ro.miui.ui.version.code"])
        assertEquals("houji_global", parsed["ro.product.mod_device"])
    }

    private fun sampleReport(
        description: String = "Compatibility problem",
        privateLog: String = "filtered module log"
    ) = DiagnosticReportEnvelope(
        reportId = "R1-00000000000000000000000000",
        createdAtUtc = "2026-08-01T00:00:00Z",
        category = HyperGlowReportCategory.COMPATIBILITY.wireValue,
        description = description,
        commonMetadata = DiagnosticCommonMetadata(
            appVersionName = "0.4.0",
            appVersionCode = 45,
            buildType = "debug",
            manufacturer = "Xiaomi",
            brand = "Xiaomi",
            model = "Xiaomi 14",
            device = "houji",
            product = "houji_global",
            androidRelease = "16",
            androidApi = 36,
            androidSecurityPatch = "2026-07-01",
            androidDisplay = "BP2A.test",
            androidIncremental = "test",
            buildFingerprint = "xiaomi/houji/test:user/release-keys",
            xiaomiOsProperties = mapOf("ro.mi.os.version.name" to "OS3"),
            locales = listOf("en-US"),
            packageVersions = mapOf(
                "systemui" to DiagnosticPackageVersion(true, "16.0", 1L),
                "xiaomi_aod" to DiagnosticPackageVersion(true, "3.0", 2L),
                "spicy_ex" to DiagnosticPackageVersion(true, "1.58.113-full", 388L),
                "spotify" to DiagnosticPackageVersion(true, "9.1.72.1891", 144716725L)
            )
        ),
        productMetadata = HyperGlowProductMetadata(
            capabilityReportProtocol = 2,
            capabilityReportAgeMs = 100L,
            profileState = "unsupported_profile",
            rawSymbolProbes = mapOf("AOD_SURFACE_LIFECYCLE" to true),
            resolvedCapabilities = emptyList(),
            configuredSurfaces = mapOf("aod" to true, "lockscreen" to false),
            systemUiCallbackPresent = true,
            spotifyProducerStatePresent = true,
            spotifyProducerSafeStatus = "ready",
            spotifyProducerPlaying = true,
            spotifyProducerStateAgeMs = 50L,
            diagnosticLoggingAvailable = true,
            diagnosticLoggingEnabled = false,
            rootAccessStatus = "not_checked",
            currentMediaEvidence = DiagnosticMediaEvidence(
                present = true,
                trackUri = "spotify:track:test",
                title = "Test song",
                artist = "Test artist",
                album = "Test album",
                source = "hyperglow_bridge",
                provider = "Spicy Lyrics",
                language = "ja",
                timingType = "Syllable",
                lineIndex = 3,
                originalLine = "Current lyric",
                romanizedLine = "Current reading",
                translatedLine = "Current translation",
                stateAgeMs = 50L
            )
        ),
        capture = DiagnosticCaptureMetadata(
            outcome = "not_requested",
            startedAtUtc = null,
            finishedAtUtc = "2026-08-01T00:00:01Z",
            previousDiagnosticLoggingEnabled = null,
            rootAccessStatus = "not_checked",
            commandFailures = emptyList(),
            truncationFlags = emptyMap()
        ),
        rawDiagnostics = DiagnosticRawData(
            diagnosticEventsAndLogs = privateLog,
            crashExcerpt = "",
            lsposedModuleLines = "",
            runtimeSettings = mapOf("keepAodActive" to "true")
        )
    )
}
