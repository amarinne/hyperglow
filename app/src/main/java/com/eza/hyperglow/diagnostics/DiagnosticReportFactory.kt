package com.eza.hyperglow.diagnostics

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import com.eza.hyperglow.BuildConfig
import com.eza.hyperglow.logging.DiagnosticLoggingPreferences
import com.eza.hyperglow.aod.AodRenderPreferences
import com.eza.hyperglow.aod.AodStateBridge
import com.eza.hyperglow.aod.XiaomiCapabilityStore
import com.eza.hyperglow.bridge.SpicyBridgeStore
import com.eza.hyperglow.bridge.SpicyBridgeDocumentStore
import com.eza.hyperglow.aod.CustomizationRepository
import com.eza.hyperglow.customization.SceneCompiler
import java.time.Instant
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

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
        val producerAge = producer?.let {
            (SystemClock.elapsedRealtime() - it.receivedAtElapsedMs).coerceAtLeast(0L)
        }
        val lyricDocument = SpicyBridgeDocumentStore.state.value?.takeIf { document ->
            producer != null && document.matches(producer)
        }
        val capabilityAge = capability.reportedAtUtcMillis.takeIf { capability.hasReport && it > 0L }
            ?.let { (System.currentTimeMillis() - it).coerceAtLeast(0L) }
        val profileState = if (capability.hasReport) {
            capability.profileState.wireValue
        } else {
            "no_systemui_report"
        }
        val commonMetadata = collectCommonMetadata(context)
        val systemUiCallbackPresent = AodStateBridge.hasSystemUiCallback()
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
                spicySetup = captured.spicySetup
            )
        )
        return DiagnosticReportEnvelope(
            reportId = reportId,
            createdAtUtc = Instant.ofEpochMilli(finishedAtUtcMillis).toString(),
            category = category.wireValue,
            description = description,
            commonMetadata = commonMetadata,
            productMetadata = HyperGlowProductMetadata(
                capabilityReportProtocol = capability.protocolVersion,
                capabilityReportAgeMs = capabilityAge,
                profileState = profileState,
                rawSymbolProbes = capability.rawProbes.toSortedMap(),
                resolvedCapabilities = if (capability.hasReport) {
                    capability.capabilities.sorted()
                } else {
                    emptyList()
                },
                configuredSurfaces = linkedMapOf(
                    "aod" to aodConfigured,
                    "lockscreen" to lockscreenConfigured
                ),
                systemUiCallbackPresent = systemUiCallbackPresent,
                spotifyProducerStatePresent = producer != null,
                spotifyProducerSafeStatus = producer?.status ?: "absent",
                spotifyProducerPlaying = producer?.playing,
                spotifyProducerStateAgeMs = producerAge,
                diagnosticLoggingAvailable = BuildConfig.TRACE_LOGGING_AVAILABLE,
                diagnosticLoggingEnabled = DiagnosticLoggingPreferences.read(context),
                rootAccessStatus = captured.rootAccessStatus,
                currentMediaEvidence = producer?.takeIf {
                    it.trackUri.startsWith("spotify:track:") && it.title.isNotBlank()
                }?.let {
                    DiagnosticMediaEvidence(
                        present = true,
                        trackUri = it.trackUri.utf8Prefix(DiagnosticLimits.MEDIA_METADATA_BYTES),
                        title = it.title.utf8Prefix(DiagnosticLimits.MEDIA_METADATA_BYTES),
                        artist = it.artist.utf8Prefix(DiagnosticLimits.MEDIA_METADATA_BYTES),
                        album = it.album.utf8Prefix(DiagnosticLimits.MEDIA_METADATA_BYTES),
                        source = "hyperglow_bridge",
                        provider = lyricDocument?.provider.orEmpty()
                            .utf8Prefix(DiagnosticLimits.MEDIA_METADATA_BYTES),
                        language = lyricDocument?.language.orEmpty()
                            .utf8Prefix(DiagnosticLimits.MEDIA_METADATA_BYTES),
                        timingType = lyricDocument?.type.orEmpty()
                            .utf8Prefix(DiagnosticLimits.MEDIA_METADATA_BYTES),
                        lineIndex = it.lineIndex.coerceIn(-1, 5_000),
                        originalLine = it.line.utf8Prefix(DiagnosticLimits.LYRIC_LINE_BYTES),
                        romanizedLine = it.romanizedLine
                            .utf8Prefix(DiagnosticLimits.LYRIC_LINE_BYTES),
                        translatedLine = it.translatedLine
                            .utf8Prefix(DiagnosticLimits.LYRIC_LINE_BYTES),
                        stateAgeMs = producerAge
                    )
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
                runtimeSettings = linkedMapOf(
                    "aodConfigured" to aodConfigured.toString(),
                    "lockscreenConfigured" to lockscreenConfigured.toString(),
                    "keepAodActive" to renderPreferences.keepAwake.toString(),
                    "keepAodActiveWithoutTimedLyrics" to
                        renderPreferences.keepAwakeUnsynced.toString(),
                    "keepAodActiveDurationMs" to renderPreferences.keepAwakeDurationMs.toString(),
                    "noLyricsBehavior" to renderPreferences.noLyricsBehavior,
                    "lockscreenKeepAwake" to renderPreferences.lockscreenKeepAwake.toString(),
                    "raiseToAod" to renderPreferences.raiseToAod.toString(),
                    "positionFollowing" to
                        renderPreferences.experimentalPositionFollowing.toString(),
                    "burnInPattern" to
                        renderPreferences.burnInPattern,
                    "diagnosticLogging" to
                        DiagnosticLoggingPreferences.read(context).toString(),
                    "diagnosticLoggingDuringCapture" to
                        (startedAtUtcMillis != null && BuildConfig.TRACE_LOGGING_AVAILABLE).toString()
                )
            )
        ).also { DiagnosticReportCodec.encode(it) }
    }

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
            xiaomiOsProperties = readProperties(XIAOMI_PROPERTY_KEYS),
            locales = context.resources.configuration.locales.toLanguageTags()
                .split(',')
                .filter(String::isNotBlank)
                .take(8)
                .map { it.utf8Prefix(64) },
            packageVersions = linkedMapOf(
                "hyperglow" to packageVersion(context, context.packageName),
                "systemui" to packageVersion(context, "com.android.systemui"),
                "xiaomi_aod" to packageVersion(context, "com.miui.aod"),
                "spicy_ex" to packageVersion(context, SPICY_EX_PACKAGE),
                "spotify" to packageVersion(context, "com.spotify.music")
            )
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

    private val XIAOMI_PROPERTY_KEYS = listOf(
        "ro.mi.os.version.name",
        "ro.mi.os.version.incremental",
        "ro.miui.ui.version.name",
        "ro.miui.ui.version.code",
        "ro.product.mod_device",
        "ro.miui.build.region"
    )

    private const val SPICY_EX_PACKAGE = "com.eza.spicyex"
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
