package com.eza.hyperglow.diagnostics

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import com.eza.hyperglow.BuildConfig
import com.eza.hyperglow.logging.DiagnosticLoggingPreferences
import com.eza.hyperglow.aod.AodRenderConfig
import com.eza.hyperglow.aod.AodRenderPreferences
import com.eza.hyperglow.aod.AodStateBridge
import com.eza.hyperglow.aod.StoredXiaomiCapabilityReport
import com.eza.hyperglow.aod.XiaomiCapabilityStore
import com.eza.hyperglow.bridge.SpicyBridgeDocument
import com.eza.hyperglow.bridge.SpicyBridgeDocumentStore
import com.eza.hyperglow.bridge.SpicyBridgeState
import com.eza.hyperglow.bridge.SpicyBridgeStore
import com.eza.hyperglow.aod.CustomizationRepository
import com.eza.hyperglow.customization.SceneCompiler
import java.time.Instant
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Everything the report states about this device, read once before assembly. */
internal data class DiagnosticReportInputs(
    val reportId: String,
    val category: HyperGlowReportCategory,
    val description: String,
    val startedAtUtcMillis: Long?,
    val finishedAtUtcMillis: Long,
    val previousDiagnosticLogging: Boolean?,
    val captured: CapturedDiagnosticData,
    val commonMetadata: DiagnosticCommonMetadata,
    val capability: StoredXiaomiCapabilityReport,
    val capabilityAgeMs: Long?,
    val renderPreferences: AodRenderConfig,
    val aodConfigured: Boolean,
    val lockscreenConfigured: Boolean,
    val systemUiCallbackPresent: Boolean,
    val diagnosticLoggingEnabled: Boolean,
    val producer: SpicyBridgeState?,
    val producerAgeMs: Long?,
    val lyricDocument: SpicyBridgeDocument?
)

internal object DiagnosticReportFactory {
    suspend fun createCapturedReport(
        context: Context,
        capture: FinishedDiagnosticCapture
    ): DiagnosticReportEnvelope = withContext(Dispatchers.IO) {
        create(
            context = context,
            reportId = capture.session.reportId,
            category = capture.session.category,
            description = capture.session.description,
            startedAtUtcMillis = capture.session.startedAtUtcMillis,
            finishedAtUtcMillis = capture.finishedAtUtcMillis,
            previousDiagnosticLogging = capture.session.previousDiagnosticLogging,
            captured = capture.data
        )
    }

    private fun create(
        context: Context,
        reportId: String,
        category: HyperGlowReportCategory,
        description: String,
        startedAtUtcMillis: Long?,
        finishedAtUtcMillis: Long,
        previousDiagnosticLogging: Boolean?,
        captured: CapturedDiagnosticData
    ): DiagnosticReportEnvelope {
        require(isValidDiagnosticDescription(description))
        val capability = XiaomiCapabilityStore.read(context)
        val document = CustomizationRepository.loadDocument(context)
        val renderPreferences = AodRenderPreferences.read(context)
        val aodConfigured = document.profiles[SceneCompiler.SURFACE_AOD]?.enabled
            ?: renderPreferences.aodEnabled
        val lockscreenConfigured = document.profiles[SceneCompiler.SURFACE_LOCKSCREEN]?.enabled
            ?: renderPreferences.lockscreenEnabled
        val producer = SpicyBridgeStore.state.value?.takeIf { SpicyBridgeStore.isCurrentActive(it) }
        return assemble(
            DiagnosticReportInputs(
                reportId = reportId,
                category = category,
                description = description,
                startedAtUtcMillis = startedAtUtcMillis,
                finishedAtUtcMillis = finishedAtUtcMillis,
                previousDiagnosticLogging = previousDiagnosticLogging,
                captured = captured,
                commonMetadata = collectCommonMetadata(context),
                capability = capability,
                capabilityAgeMs = capability.reportedAtUtcMillis
                    .takeIf { capability.hasReport && it > 0L }
                    ?.let { (System.currentTimeMillis() - it).coerceAtLeast(0L) },
                renderPreferences = renderPreferences,
                aodConfigured = aodConfigured,
                lockscreenConfigured = lockscreenConfigured,
                systemUiCallbackPresent = AodStateBridge.hasSystemUiCallback(),
                diagnosticLoggingEnabled = DiagnosticLoggingPreferences.read(context),
                producer = producer,
                producerAgeMs = producer?.let {
                    (SystemClock.elapsedRealtime() - it.receivedAtElapsedMs).coerceAtLeast(0L)
                },
                lyricDocument = SpicyBridgeDocumentStore.state.value?.takeIf { lyrics ->
                    producer != null && lyrics.matches(producer)
                }
            )
        )
    }

    /** Builds and validates the report from values already read, so tests cover the shipped path. */
    internal fun assemble(inputs: DiagnosticReportInputs): DiagnosticReportEnvelope = with(inputs) {
        val profileState = if (capability.hasReport) {
            capability.profileState.wireValue
        } else {
            "no_systemui_report"
        }
        val presentation = capability.presentationStatus
        val diagnosticPresentation = DiagnosticPresentationStatus(
            aodSurfaceAttached = presentation.aodSurfaceAttached,
            aodFirstFrameRendered = presentation.aodFirstFrameRendered,
            lockscreenSurfaceAttached = presentation.lockscreenSurfaceAttached,
            lockscreenFirstFrameRendered = presentation.lockscreenFirstFrameRendered,
            evidenceMarkers = presentation.evidenceMarkers.sorted()
        )
        val setupChecks = resolveHyperGlowSetupChecks(
            HyperGlowSetupInput(
                rootAccessStatus = captured.rootAccessStatus,
                capabilityReportPresent = capability.hasReport,
                systemUiCallbackPresent = systemUiCallbackPresent,
                profileState = profileState,
                spotifyProducerBridgePresent = producer != null,
                systemUiPackagePresent = commonMetadata.packageVersions["systemui"]?.present == true,
                xiaomiAodPackagePresent =
                    commonMetadata.packageVersions["xiaomi_aod"]?.present == true,
                spicyExPackagePresent =
                    commonMetadata.packageVersions["spicy_ex"]?.present == true,
                spotifyPackagePresent = commonMetadata.packageVersions["spotify"]?.present == true,
                spicySetup = captured.spicySetup,
                hookInstallOutcomes = capability.hookInstallOutcomes,
                aodConfigured = aodConfigured,
                lockscreenConfigured = lockscreenConfigured,
                presentationStatus = diagnosticPresentation
            )
        )
        DiagnosticReportEnvelope(
            reportId = reportId,
            createdAtUtc = Instant.ofEpochMilli(finishedAtUtcMillis).toString(),
            category = category.wireValue,
            description = description,
            commonMetadata = commonMetadata,
            productMetadata = HyperGlowProductMetadata(
                capabilityReportProtocol = capability.protocolVersion,
                capabilityReportAgeMs = capabilityAgeMs,
                profileState = profileState,
                rawSymbolProbes = capability.rawProbes.toSortedMap(),
                resolvedCapabilities = if (capability.hasReport) {
                    capability.capabilities.sorted()
                } else {
                    emptyList()
                },
                hookInstallOutcomes = capability.hookInstallOutcomes.toSortedMap(),
                presentationStatus = diagnosticPresentation,
                configuredSurfaces = linkedMapOf(
                    "aod" to aodConfigured,
                    "lockscreen" to lockscreenConfigured
                ),
                systemUiCallbackPresent = systemUiCallbackPresent,
                spotifyProducerStatePresent = producer != null,
                spotifyProducerSafeStatus = producer?.status ?: "absent",
                spotifyProducerPlaying = producer?.playing,
                spotifyProducerStateAgeMs = producerAgeMs,
                diagnosticLoggingAvailable = BuildConfig.TRACE_LOGGING_AVAILABLE,
                diagnosticLoggingEnabled = diagnosticLoggingEnabled,
                rootAccessStatus = captured.rootAccessStatus,
                currentMediaEvidence = producer?.let { state ->
                    val boundedTrackUri = state.trackUri.utf8Prefix(DiagnosticLimits.MEDIA_METADATA_BYTES)
                    val boundedTitle = state.title.trim().utf8Prefix(DiagnosticLimits.MEDIA_METADATA_BYTES)
                    if (!boundedTrackUri.startsWith("spotify:track:") || boundedTitle.isBlank()) {
                        null
                    } else {
                        DiagnosticMediaEvidence(
                            present = true,
                            trackUri = boundedTrackUri,
                            title = boundedTitle,
                            artist = state.artist.utf8Prefix(DiagnosticLimits.MEDIA_METADATA_BYTES),
                            album = state.album.utf8Prefix(DiagnosticLimits.MEDIA_METADATA_BYTES),
                            source = "hyperglow_bridge",
                            provider = lyricDocument?.provider.orEmpty()
                                .utf8Prefix(DiagnosticLimits.MEDIA_METADATA_BYTES),
                            language = lyricDocument?.language.orEmpty()
                                .utf8Prefix(DiagnosticLimits.MEDIA_METADATA_BYTES),
                            timingType = lyricDocument?.type.orEmpty()
                                .utf8Prefix(DiagnosticLimits.MEDIA_METADATA_BYTES),
                            lineIndex = state.lineIndex.coerceIn(-1, 5_000),
                            originalLine = state.line.utf8Prefix(DiagnosticLimits.LYRIC_LINE_BYTES),
                            romanizedLine = state.romanizedLine
                                .utf8Prefix(DiagnosticLimits.LYRIC_LINE_BYTES),
                            translatedLine = state.translatedLine
                                .utf8Prefix(DiagnosticLimits.LYRIC_LINE_BYTES),
                            stateAgeMs = producerAgeMs
                        )
                    }
                } ?: emptyMediaEvidence(),
                setupChecks = setupChecks
            ),
            capture = DiagnosticCaptureMetadata(
                outcome = captured.outcome,
                startedAtUtc = startedAtUtcMillis?.let { Instant.ofEpochMilli(it).toString() },
                finishedAtUtc = Instant.ofEpochMilli(finishedAtUtcMillis).toString(),
                previousDiagnosticLoggingEnabled = previousDiagnosticLogging,
                rootAccessStatus = captured.rootAccessStatus,
                commandFailures = captured.commandFailures,
                truncationFlags = captured.truncationFlags
            ),
            rawDiagnostics = DiagnosticRawData(
                diagnosticEventsAndLogs = captured.logs,
                crashExcerpt = captured.crashExcerpt,
                lsposedModuleLines = captured.lsposedLines,
                runtimeSettings = DiagnosticRuntimeSetting.entries.associate {
                    it.wireKey to runtimeSettingValue(it)
                }
            )
        ).let(::fitWithinClientBodyLimit).also { DiagnosticReportCodec.encode(it) }
    }

    /**
     * JSON escaping (newlines, quotes, control escapes like `\u001b`) can expand raw log buffers
     * past [DiagnosticLimits.CLIENT_BODY_BYTES] even when each raw buffer stayed within its own
     * cap. Shrink the raw text buffers and mark their truncation flags rather than failing report
     * creation on a dense log capture.
     */
    private fun fitWithinClientBodyLimit(
        report: DiagnosticReportEnvelope
    ): DiagnosticReportEnvelope {
        var current = report
        repeat(6) {
            val encodedSize = DiagnosticReportCodec.encodedByteSize(current)
            if (encodedSize <= DiagnosticLimits.CLIENT_BODY_BYTES) return current
            val raw = current.rawDiagnostics
            val logsBytes = raw.diagnosticEventsAndLogs.utf8Size()
            val crashBytes = raw.crashExcerpt.utf8Size()
            val lsposedBytes = raw.lsposedModuleLines.utf8Size()
            val rawTotal = logsBytes + crashBytes + lsposedBytes
            if (rawTotal <= 0) return current
            val overflow = encodedSize - DiagnosticLimits.CLIENT_BODY_BYTES
            // Subtract slightly more than the raw overflow to account for JSON escaping expansion.
            val targetTotal = (rawTotal - overflow - 1_024).coerceAtLeast(0)
            val ratio = targetTotal.toDouble() / rawTotal.toDouble()
            val logs = truncateDiagnosticLines(
                raw.diagnosticEventsAndLogs,
                (logsBytes * ratio).toInt().coerceAtLeast(0)
            )
            val crash = truncateDiagnosticLines(
                raw.crashExcerpt,
                (crashBytes * ratio).toInt().coerceAtLeast(0)
            )
            val lsposed = truncateDiagnosticLines(
                raw.lsposedModuleLines,
                (lsposedBytes * ratio).toInt().coerceAtLeast(0)
            )
            val flags = LinkedHashMap(current.capture.truncationFlags)
            if (logs.truncated) flags["diagnosticEventsAndLogs"] = true
            if (crash.truncated) flags["crashExcerpt"] = true
            if (lsposed.truncated) flags["lsposedModuleLines"] = true
            current = current.copy(
                capture = current.capture.copy(truncationFlags = flags),
                rawDiagnostics = raw.copy(
                    diagnosticEventsAndLogs = logs.text,
                    crashExcerpt = crash.text,
                    lsposedModuleLines = lsposed.text
                )
            )
        }
        return current
    }

    private fun DiagnosticReportInputs.runtimeSettingValue(
        setting: DiagnosticRuntimeSetting
    ): String = when (setting) {
        DiagnosticRuntimeSetting.AOD_CONFIGURED -> aodConfigured
        DiagnosticRuntimeSetting.LOCKSCREEN_CONFIGURED -> lockscreenConfigured
        DiagnosticRuntimeSetting.KEEP_AOD_ACTIVE -> renderPreferences.keepAwake
        DiagnosticRuntimeSetting.KEEP_AOD_ACTIVE_WITHOUT_TIMED_LYRICS ->
            renderPreferences.keepAwakeUnsynced
        DiagnosticRuntimeSetting.KEEP_AOD_ACTIVE_DURATION_MS -> renderPreferences.keepAwakeDurationMs
        DiagnosticRuntimeSetting.NO_LYRICS_BEHAVIOR -> renderPreferences.noLyricsBehavior
        DiagnosticRuntimeSetting.LOCKSCREEN_KEEP_AWAKE -> renderPreferences.lockscreenKeepAwake
        DiagnosticRuntimeSetting.RAISE_TO_AOD -> renderPreferences.raiseToAod
        DiagnosticRuntimeSetting.POSITION_FOLLOWING -> renderPreferences.experimentalPositionFollowing
        DiagnosticRuntimeSetting.BURN_IN_PATTERN -> renderPreferences.burnInPattern
        DiagnosticRuntimeSetting.DIAGNOSTIC_LOGGING -> diagnosticLoggingEnabled
        DiagnosticRuntimeSetting.DIAGNOSTIC_LOGGING_DURING_CAPTURE ->
            startedAtUtcMillis != null && BuildConfig.TRACE_LOGGING_AVAILABLE
    }.toString()

    private fun collectCommonMetadata(context: Context): DiagnosticCommonMetadata =
        DiagnosticCommonMetadata(
            appVersionName = BuildConfig.VERSION_NAME.utf8Prefix(256),
            appVersionCode = BuildConfig.VERSION_CODE,
            buildType = BuildConfig.BUILD_TYPE.utf8Prefix(64),
            manufacturer = Build.MANUFACTURER.orEmpty().utf8Prefix(256),
            brand = Build.BRAND.orEmpty().utf8Prefix(256),
            model = Build.MODEL.orEmpty().utf8Prefix(256),
            device = Build.DEVICE.orEmpty().utf8Prefix(256),
            product = Build.PRODUCT.orEmpty().utf8Prefix(256),
            androidRelease = Build.VERSION.RELEASE.orEmpty().utf8Prefix(64),
            androidApi = Build.VERSION.SDK_INT,
            androidSecurityPatch = Build.VERSION.SECURITY_PATCH.orEmpty().utf8Prefix(64),
            androidDisplay = Build.DISPLAY.orEmpty().utf8Prefix(256),
            androidIncremental = Build.VERSION.INCREMENTAL.orEmpty().utf8Prefix(256),
            buildFingerprint = Build.FINGERPRINT.orEmpty().utf8Prefix(1_024),
            xiaomiOsProperties = readProperties(DIAGNOSTIC_XIAOMI_PROPERTIES),
            locales = context.resources.configuration.locales.toLanguageTags()
                .split(',')
                .filter(String::isNotBlank)
                .take(8)
                .map { it.utf8Prefix(64) },
            packageVersions = DIAGNOSTIC_PACKAGES.mapValues { packageVersion(context, it.value) }
        )

    @Suppress("DEPRECATION")
    private fun packageVersion(context: Context, packageName: String): DiagnosticPackageVersion =
        try {
            val info = context.packageManager.getPackageInfo(packageName, 0)
            DiagnosticPackageVersion(
                present = true,
                versionName = info.versionName.orEmpty().utf8Prefix(256),
                versionCode = info.longVersionCode
            )
        } catch (_: PackageManager.NameNotFoundException) {
            DiagnosticPackageVersion(false, "missing", 0L)
        } catch (_: Exception) {
            DiagnosticPackageVersion(false, "unavailable", 0L)
        }

    private fun readProperties(keys: List<String>): Map<String, String> = try {
        val process = ProcessBuilder("/system/bin/getprop").redirectErrorStream(true).start()
        var output = ""
        val reader = Thread {
            output = runCatching {
                process.inputStream.bufferedReader().use { it.readText() }
            }.getOrDefault("")
        }.apply {
            isDaemon = true
            start()
        }
        val exited = process.waitFor(PROPERTY_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        if (!exited) {
            process.destroyForcibly()
            reader.join(100L)
            emptyMap()
        } else {
            reader.join(PROPERTY_TIMEOUT_MS)
            if (reader.isAlive) emptyMap() else parseGetpropOutput(output, keys)
        }
    } catch (_: Exception) {
        emptyMap()
    }

    internal fun parseGetpropOutput(output: String, keys: List<String>): Map<String, String> {
        val wanted = keys.toHashSet()
        val found = HashMap<String, String>(keys.size)
        for (line in output.lineSequence()) {
            if (!line.startsWith("[")) continue
            val separator = line.indexOf("]: [")
            if (separator <= 1 || !line.endsWith("]")) continue
            val key = line.substring(1, separator)
            if (key !in wanted) continue
            val value = line.substring(separator + 4, line.length - 1).trim().utf8Prefix(256)
            if (value.isNotEmpty()) found[key] = value
        }
        val ordered = LinkedHashMap<String, String>(found.size)
        for (key in keys) {
            found[key]?.let { ordered[key] = it }
        }
        return ordered
    }

    private const val PROPERTY_TIMEOUT_MS = 500L

    private fun emptyMediaEvidence() = DiagnosticMediaEvidence(
        present = false,
        trackUri = "",
        title = "",
        artist = "",
        album = "",
        source = "",
        provider = "",
        language = "",
        timingType = "",
        lineIndex = -1,
        originalLine = "",
        romanizedLine = "",
        translatedLine = "",
        stateAgeMs = null
    )
}
