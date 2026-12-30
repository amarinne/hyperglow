package com.eza.hyperglow.aod

import android.os.Bundle
import android.os.RemoteCallbackList
import android.os.SystemClock
import com.eza.hyperglow.logging.AppLog
import com.eza.hyperglow.customization.CompiledCustomization
import com.eza.hyperglow.root.customization.CompiledCustomizationBundleCodec
import kotlin.math.abs
import kotlin.math.roundToInt

data class AodDisplayState(
    val visible: Boolean,
    val playbackActive: Boolean = false,
    val pauseRetentionEligible: Boolean = false,
    val userId: Int = 0,
    val trackGeneration: Long = 0L,
    val aodEnabled: Boolean = true,
    val lockscreenEnabled: Boolean = false,
    val seamlessTransitionEnabled: Boolean = true,
    val keepAlive: Boolean = false,
    val positionFollowingEnabled: Boolean = false,
    val burnInPattern: String = "static_bottom",
    val burnInIntervalMs: Long = 60_000L,
    val suppressStockAodContent: Boolean = false,
    val aodRotateWithDevice: Boolean = false,
    val aodRotationMode: String = AOD_ROTATION_MODE_PORTRAIT,
    val aodCanvasAnchor: Float = 0.5f,
    val aodRotationSettleMs: Long = 1_000L,
    val aodCanvasAnchorLandscape: Float = 0.5f,
    val aodLandscapeTextScale: Float = 1f,
    val aodCanvasPaddingPortraitXPercent: Float = 2f,
    val aodCanvasPaddingPortraitYPercent: Float = 2f,
    val aodCanvasPaddingLandscapeXPercent: Float = 2f,
    val aodCanvasPaddingLandscapeYPercent: Float = 2f,
    val secondLine: AodDisplaySecondLine? = null,
    val wakeSignal: Long = 0L,
    val original: String = "",
    val romanized: String = "",
    val translated: String = "",
    val metadata: String = "",
    val alignedRight: Boolean = false,
    val lineLevelSync: Boolean = false,
    val lineStartMs: Long = 0L,
    val lineEndMs: Long = 0L,
    val durationMs: Long = 0L,
    val positionMs: Long = 0L,
    val sampledAtElapsedMs: Long = 0L,
    val speed: Float = 1f,
    val words: List<AodDisplayWord> = emptyList(),
    val ruby: List<AodDisplayRuby> = emptyList(),
    val layoutGroups: List<AodDisplayLayoutGroup> = emptyList(),
    val weight: String = "Medium",
    val textSizeMode: String = "normal",
    val textSizeCustom: Int = 100,
    val secondaryMode: String = "Main only",
    val animationMode: String = "Gradient",
    val glowMode: String = "Off",
    val motionMode: String = "Fluid",
    val lineSyncFillMode: String = "Top to bottom",
    val overflowMode: String = "Wrap",
    val transitionMode: String = "Fade up",
    val fontFamily: String = "noto",
    val alignmentMode: String = "auto",
    val metadataVisible: Boolean = true,
    val metadataAnchor: String = "top",
    val metadataLayout: String = "stacked",
    val adaptiveSectioning: Boolean = true,
    val sourceRowOrdinal: Int = -1
)

data class AodDisplayWord(
    val text: String,
    val romanized: String,
    val startMs: Long,
    val endMs: Long,
    val boundaryAfter: Boolean,
    val sourceStart: Int = -1,
    val sourceEnd: Int = -1
)

/**
 * One overlapping sung line kept on screen next to the primary: same timed
 * word data, own text/secondaries, own active window. Null renders solo.
 */
data class AodDisplaySecondLine(
    val text: String = "",
    val romanized: String = "",
    val translated: String = "",
    val alignedRight: Boolean = false,
    val lineStartMs: Long = 0L,
    val lineEndMs: Long = 0L,
    val words: List<AodDisplayWord> = emptyList(),
    val ruby: List<AodDisplayRuby> = emptyList(),
    val layoutGroups: List<AodDisplayLayoutGroup> = emptyList(),
    val sourceRowOrdinal: Int = -1
)

data class AodDisplayRuby(val start: Int, val end: Int, val reading: String)

data class AodDisplayLayoutGroup(
    val start: Int,
    val end: Int,
    val kind: String,
    val keepTogether: Boolean,
    val confidence: Double
)

fun shouldRepublish(lastPublished: AodDisplayState?, next: AodDisplayState): Boolean {
    if (lastPublished == null) return true
    if (lastPublished.copy(positionMs = 0L, sampledAtElapsedMs = 0L) !=
        next.copy(positionMs = 0L, sampledAtElapsedMs = 0L)
    ) return true
    val expectedPosition = lastPublished.positionMs +
        ((next.sampledAtElapsedMs - lastPublished.sampledAtElapsedMs) * lastPublished.speed).toLong()
    return abs(next.positionMs - expectedPosition) > 750L
}

object AodStateBridge {
    private val callbacks = RemoteCallbackList<IAodLyricCallback>()
    private var currentRevision = 0L
    private var latestMessage: AodStateWireMessage = AodStateWireMessage.Hidden(
        revision = 0L,
        userId = 0,
        updatedAtElapsedMs = SystemClock.elapsedRealtime(),
        keepAlive = false,
        wakeSignal = 0L
    )
    private var latest = AodStateWireBundleCodec.toBundle(
        requireNotNull(AodStateWireCodec.encode(latestMessage))
    )
    private var latestConfiguration: Bundle? = null
    private var lastConfigurationHash = ""
    private var lastPublished: AodDisplayState? = null
    private var lastFullPublishAtElapsedMs = Long.MIN_VALUE

    @Synchronized
    fun register(callback: IAodLyricCallback) {
        callbacks.register(callback)
        latestConfiguration?.let { configuration ->
            try {
                callback.onConfiguration(Bundle(configuration))
            } catch (error: Exception) {
                AppLog.w(TAG, "Initial configuration delivery failed", error)
            }
        }
        val replayEnvelope = AodStateWireCodec.encode(latestMessage) ?: return
        try {
            callback.onState(AodStateWireBundleCodec.toBundle(replayEnvelope))
        } catch (error: Exception) {
            AppLog.w(TAG, "Initial state delivery failed", error)
        }
    }

    @Synchronized
    fun unregister(callback: IAodLyricCallback) {
        callbacks.unregister(callback)
    }

    @Synchronized
    fun hasSystemUiCallback(): Boolean = callbacks.registeredCallbackCount > 0

    @Synchronized
    fun publish(state: AodDisplayState) {
        val publishedState = normalizeAodDisplayState(state)
        if (!shouldRepublish(lastPublished, publishedState)) return
        lastPublished = publishedState
        currentRevision++
        val publication = encodeNormalizedAodStatePublication(
            state = publishedState,
            revision = currentRevision,
            updatedAtElapsedMs = SystemClock.elapsedRealtime()
        )
        latestMessage = publication.message
        latest = AodStateWireBundleCodec.toBundle(publication.envelope)
        lastFullPublishAtElapsedMs = publication.message.updatedAtElapsedMs
        broadcast(latest)
    }

    @Synchronized
    fun publishConfiguration(configuration: CompiledCustomization, userId: Int) {
        if (configuration.hash == lastConfigurationHash) return
        val bundle = CompiledCustomizationBundleCodec.toBundle(configuration, userId)
        lastConfigurationHash = configuration.hash
        latestConfiguration = bundle
        val count = callbacks.beginBroadcast()
        try {
            for (index in 0 until count) {
                try {
                    callbacks.getBroadcastItem(index).onConfiguration(Bundle(bundle))
                } catch (error: Exception) {
                    AppLog.w(TAG, "Configuration delivery failed", error)
                }
            }
        } finally {
            callbacks.finishBroadcast()
        }
    }

    @Synchronized
    fun refreshVisibleState() {
        val current = latestMessage as? AodStateWireMessage.Snapshot ?: return
        val updatedAt = SystemClock.elapsedRealtime()
        val refreshed = refreshAodStateWireSnapshot(current, updatedAt)
        latestMessage = refreshed
        val republish = shouldRepublishFullSnapshot(updatedAt, lastFullPublishAtElapsedMs)
        val message: AodStateWireMessage = if (republish) refreshed else AodStateWireMessage.KeepAlive(
            revision = current.revision,
            userId = current.userId,
            updatedAtElapsedMs = updatedAt,
            keepAlive = current.keepAlive,
            wakeSignal = current.wakeSignal,
            playbackActive = current.playbackActive,
            pauseRetentionEligible = current.pauseRetentionEligible
        )
        val envelope = AodStateWireCodec.encode(message) ?: return
        if (republish) lastFullPublishAtElapsedMs = updatedAt
        broadcast(AodStateWireBundleCodec.toBundle(envelope))
    }

    @Synchronized
    fun refreshActiveHiddenState() {
        val updatedAt = SystemClock.elapsedRealtime()
        val refreshed = refreshHiddenPlaybackMessage(latestMessage, updatedAt) ?: return
        latestMessage = refreshed
        val keepAlive = AodStateWireMessage.KeepAlive(
            revision = refreshed.revision,
            userId = refreshed.userId,
            updatedAtElapsedMs = updatedAt,
            keepAlive = refreshed.keepAlive,
            wakeSignal = refreshed.wakeSignal,
            playbackActive = refreshed.playbackActive,
            pauseRetentionEligible = refreshed.pauseRetentionEligible
        )
        val envelope = AodStateWireCodec.encode(keepAlive) ?: return
        broadcast(AodStateWireBundleCodec.toBundle(envelope))
    }

    @Synchronized
    fun hasVisibleState(): Boolean = latestMessage is AodStateWireMessage.Snapshot

    private fun broadcast(state: Bundle) {
        val count = callbacks.beginBroadcast()
        // Publishing into an empty room looks identical to publishing normally from this side, and
        // the consumer's projection expires a few seconds later as if the app had gone quiet.
        if (count != lastBroadcastCount) {
            lastBroadcastCount = count
            AppLog.i(TAG, "State subscribers=$count")
        }
        try {
            for (index in 0 until count) {
                try {
                    callbacks.getBroadcastItem(index).onState(Bundle(state))
                } catch (error: Exception) {
                    AppLog.w(TAG, "State delivery failed", error)
                }
            }
        } finally {
            callbacks.finishBroadcast()
        }
    }

    private var lastBroadcastCount = -1

    private const val TAG = "AodStateBridge"
}

internal data class AodStatePublication(
    val message: AodStateWireMessage,
    val envelope: AodStateWireEnvelope
)

/**
 * Whether a heartbeat should carry the whole snapshot instead of a keepalive.
 *
 * A keepalive can only renew a projection the consumer still holds: one that expired has no
 * revision to match and rejects every heartbeat, so the consumer stays dark until the song happens
 * to change a line. Re-sending the full snapshot on a slow cadence bounds that recovery without
 * paying the payload on every beat.
 */
internal fun shouldRepublishFullSnapshot(
    nowElapsedMs: Long,
    lastFullPublishAtElapsedMs: Long,
    intervalMs: Long = FULL_SNAPSHOT_REPUBLISH_MS
): Boolean = lastFullPublishAtElapsedMs == Long.MIN_VALUE ||
    nowElapsedMs - lastFullPublishAtElapsedMs >= intervalMs

/** Three heartbeats of margin against the consumer's freshness window. */
internal const val FULL_SNAPSHOT_REPUBLISH_MS = 4_500L

internal fun refreshAodStateWireSnapshot(
    snapshot: AodStateWireMessage.Snapshot,
    updatedAtElapsedMs: Long
): AodStateWireMessage.Snapshot = snapshot.copy(
    updatedAtElapsedMs = updatedAtElapsedMs.coerceAtLeast(snapshot.updatedAtElapsedMs)
)

internal fun refreshHiddenPlaybackMessage(
    message: AodStateWireMessage,
    updatedAtElapsedMs: Long
): AodStateWireMessage.Hidden? {
    val hidden = message as? AodStateWireMessage.Hidden ?: return null
    if (!hidden.playbackActive) return null
    return hidden.copy(
        updatedAtElapsedMs = updatedAtElapsedMs.coerceAtLeast(hidden.updatedAtElapsedMs)
    )
}

internal fun encodeNormalizedAodStatePublication(
    state: AodDisplayState,
    revision: Long,
    updatedAtElapsedMs: Long
): AodStatePublication {
    val intendedMessage = state.toWireMessage(revision, updatedAtElapsedMs)
    val intendedEnvelope = AodStateWireCodec.encode(intendedMessage)
    val deliveredMessage = if (intendedEnvelope == null) {
        AodStateWireMessage.Hidden(
            revision = revision,
            userId = state.userId,
            updatedAtElapsedMs = updatedAtElapsedMs,
            keepAlive = false,
            wakeSignal = state.wakeSignal,
            playbackActive = state.playbackActive,
            pauseRetentionEligible = state.pauseRetentionEligible
        )
    } else {
        intendedMessage
    }
    val envelope = intendedEnvelope ?: requireNotNull(AodStateWireCodec.encode(deliveredMessage))
    return AodStatePublication(deliveredMessage, envelope)
}

private fun String.sanitizeUtf16(): String {
    var needsFix = false
    var i = 0
    while (i < length) {
        val ch = this[i]
        if (ch.isHighSurrogate()) {
            if (i + 1 < length && this[i + 1].isLowSurrogate()) {
                i += 2
                continue
            }
            needsFix = true
            break
        } else if (ch.isLowSurrogate()) {
            needsFix = true
            break
        }
        i++
    }
    if (!needsFix) return this
    val out = StringBuilder(length)
    var index = 0
    while (index < length) {
        val ch = this[index]
        when {
            ch.isHighSurrogate() -> {
                if (index + 1 < length && this[index + 1].isLowSurrogate()) {
                    out.append(ch).append(this[index + 1])
                    index += 2
                } else {
                    out.append('\uFFFD')
                    index++
                }
            }
            ch.isLowSurrogate() -> {
                out.append('\uFFFD')
                index++
            }
            else -> {
                out.append(ch)
                index++
            }
        }
    }
    return out.toString()
}

private fun clampToTrackDuration(valueMs: Long, durationMs: Long): Long {
    val nonNegative = valueMs.coerceAtLeast(0L)
    return if (durationMs > 0L) nonNegative.coerceAtMost(durationMs) else nonNegative
}

private fun normalizedDisplayWords(
    words: List<AodDisplayWord>,
    sourceTextLength: Int,
    trimmedTextLength: Int,
    trimOffset: Int,
    maxWords: Int,
    durationMs: Long
): List<AodDisplayWord> = words.asSequence()
    .take(maxWords.coerceAtLeast(0))
    .map { word ->
        val range = trimAodSourceRange(
            sourceTextLength = sourceTextLength,
            trimmedTextLength = trimmedTextLength,
            trimOffset = trimOffset,
            start = word.sourceStart,
            end = word.sourceEnd
        )
        val startMs = clampToTrackDuration(word.startMs, durationMs)
        word.copy(
            text = word.text.sanitizeUtf16().takeUtf16Prefix(AodStateWireLimits.MAX_LYRIC_CHARS),
            romanized = word.romanized.sanitizeUtf16()
                .takeUtf16Prefix(AodStateWireLimits.MAX_LYRIC_CHARS),
            startMs = startMs,
            endMs = clampToTrackDuration(word.endMs, durationMs).coerceAtLeast(startMs),
            sourceStart = range.first,
            sourceEnd = range.second
        )
    }
    .toList()

private fun normalizedDisplayRuby(
    ruby: List<AodDisplayRuby>,
    trimmedTextLength: Int,
    trimOffset: Int,
    maxRuby: Int
): List<AodDisplayRuby> = ruby.asSequence()
    .take(maxRuby.coerceAtLeast(0))
    .mapNotNull { item ->
        val start = (item.start - trimOffset).coerceAtLeast(0)
        val end = (item.end - trimOffset).coerceAtMost(trimmedTextLength)
        if (end <= start) null else item.copy(
            start = start,
            end = end,
            reading = item.reading.sanitizeUtf16()
                .takeUtf16Prefix(AodStateWireLimits.MAX_LYRIC_CHARS)
        )
    }
    .toList()

private fun normalizedDisplayLayoutGroups(
    layoutGroups: List<AodDisplayLayoutGroup>,
    trimmedTextLength: Int,
    trimOffset: Int,
    maxGroups: Int
): List<AodDisplayLayoutGroup> = layoutGroups.asSequence()
    .take(maxGroups.coerceAtLeast(0))
    .mapNotNull { group ->
        val start = (group.start - trimOffset).coerceAtLeast(0)
        val end = (group.end - trimOffset).coerceAtMost(trimmedTextLength)
        if (end <= start) null else group.copy(
            start = start,
            end = end,
            kind = group.kind.sanitizeUtf16()
                .takeUtf16Prefix(AodStateWireLimits.MAX_METADATA_CHARS),
            confidence = group.confidence.takeIf { it.isFinite() }?.coerceIn(0.0, 1.0) ?: 0.0
        )
    }
    .toList()

internal fun normalizeAodDisplayState(state: AodDisplayState): AodDisplayState {
    val duration = state.durationMs.coerceIn(0L, AodStateWireLimits.MAX_MEDIA_DURATION_MS)
    val sanitizedOriginal = state.original.sanitizeUtf16()
    val original = sanitizedOriginal.trim().takeUtf16Prefix(AodStateWireLimits.MAX_LYRIC_CHARS)
    val trimOffset = sanitizedOriginal.length - sanitizedOriginal.trimStart().length
    val words = normalizedDisplayWords(
        state.words, sanitizedOriginal.length, original.length, trimOffset,
        AodStateWireLimits.MAX_WORDS, duration
    )
    val ruby = normalizedDisplayRuby(
        state.ruby, original.length, trimOffset, AodStateWireLimits.MAX_RUBY
    )
    val layoutGroups = normalizedDisplayLayoutGroups(
        state.layoutGroups, original.length, trimOffset,
        AodStateWireLimits.MAX_LAYOUT_GROUPS
    )
    // The concurrent line shares the wire budgets with the primary, so it is
    // capped against the remainder to keep the combined snapshot encodable.
    val incomingSecond = state.secondLine?.takeIf { it.text.isNotBlank() }
    val sanitizedSecondText = incomingSecond?.text?.sanitizeUtf16().orEmpty()
    val secondText = sanitizedSecondText.trim()
        .takeUtf16Prefix(AodStateWireLimits.MAX_LYRIC_CHARS)
    val secondTrimOffset = sanitizedSecondText.length - sanitizedSecondText.trimStart().length
    val secondLine = if (incomingSecond == null || secondText.isBlank()) {
        null
    } else {
        val secondStart = clampToTrackDuration(incomingSecond.lineStartMs, duration)
        incomingSecond.copy(
            text = secondText,
            romanized = incomingSecond.romanized.sanitizeUtf16().trim()
                .takeUtf16Prefix(AodStateWireLimits.MAX_LYRIC_CHARS),
            translated = incomingSecond.translated.sanitizeUtf16().trim()
                .takeUtf16Prefix(AodStateWireLimits.MAX_LYRIC_CHARS),
            lineStartMs = secondStart,
            lineEndMs = clampToTrackDuration(incomingSecond.lineEndMs, duration)
                .coerceAtLeast(secondStart),
            words = normalizedDisplayWords(
                incomingSecond.words, sanitizedSecondText.length, secondText.length,
                secondTrimOffset,
                AodStateWireLimits.MAX_WORDS - words.size,
                duration
            ),
            ruby = normalizedDisplayRuby(
                incomingSecond.ruby, secondText.length, secondTrimOffset,
                AodStateWireLimits.MAX_RUBY - ruby.size
            ),
            layoutGroups = normalizedDisplayLayoutGroups(
                incomingSecond.layoutGroups, secondText.length, secondTrimOffset,
                AodStateWireLimits.MAX_LAYOUT_GROUPS - layoutGroups.size
            )
        )
    }
    val lineStart = clampToTrackDuration(state.lineStartMs, duration)
    val position = state.positionMs.coerceAtLeast(0L).let {
        if (duration > 0L) it.coerceAtMost(duration) else it
    }
    return state.copy(
        visible = state.visible && original.isNotEmpty(),
        pauseRetentionEligible = state.pauseRetentionEligible &&
            !state.visible && !state.playbackActive,
        userId = state.userId.coerceAtLeast(0),
        trackGeneration = state.trackGeneration.coerceAtLeast(0L),
        burnInPattern = normalizeAodBurnInPattern(state.burnInPattern),
        burnInIntervalMs = normalizeAodBurnInInterval(state.burnInIntervalMs),
        aodRotationMode = normalizeAodRotationMode(state.aodRotationMode),
        aodCanvasAnchor = normalizeAodCanvasAnchor(state.aodCanvasAnchor),
        aodRotationSettleMs = normalizeAodRotationSettleMs(state.aodRotationSettleMs),
        aodCanvasAnchorLandscape = normalizeAodCanvasAnchor(state.aodCanvasAnchorLandscape),
        aodLandscapeTextScale = normalizeAodLandscapeTextScale(state.aodLandscapeTextScale),
        aodCanvasPaddingPortraitXPercent = normalizeAodCanvasPaddingPercent(
            state.aodCanvasPaddingPortraitXPercent
        ),
        aodCanvasPaddingPortraitYPercent = normalizeAodCanvasPaddingPercent(
            state.aodCanvasPaddingPortraitYPercent
        ),
        aodCanvasPaddingLandscapeXPercent = normalizeAodCanvasPaddingPercent(
            state.aodCanvasPaddingLandscapeXPercent
        ),
        aodCanvasPaddingLandscapeYPercent = normalizeAodCanvasPaddingPercent(
            state.aodCanvasPaddingLandscapeYPercent
        ),
        original = original,
        romanized = state.romanized.sanitizeUtf16().trim()
            .takeUtf16Prefix(AodStateWireLimits.MAX_LYRIC_CHARS),
        translated = state.translated.sanitizeUtf16().trim()
            .takeUtf16Prefix(AodStateWireLimits.MAX_LYRIC_CHARS),
        metadata = state.metadata.sanitizeUtf16().trim()
            .takeUtf16Prefix(AodStateWireLimits.MAX_METADATA_CHARS),
        lineStartMs = lineStart,
        lineEndMs = clampToTrackDuration(state.lineEndMs, duration).coerceAtLeast(lineStart),
        durationMs = duration,
        positionMs = position,
        sampledAtElapsedMs = state.sampledAtElapsedMs.coerceAtLeast(0L),
        speed = state.speed.takeIf {
            it.isFinite() && it in 0f..AodStateWireLimits.MAX_PLAYBACK_SPEED
        } ?: 1f,
        words = words,
        ruby = ruby,
        layoutGroups = layoutGroups,
        secondLine = secondLine,
        weight = normalizeAodWeight(state.weight),
        textSizeMode = normalizeAodTextSize(state.textSizeMode),
        textSizeCustom = state.textSizeCustom.coerceIn(0, 500),
        secondaryMode = normalizeAodSecondary(state.secondaryMode),
        animationMode = normalizeAodAnimation(state.animationMode),
        glowMode = normalizeAodGlow(state.glowMode),
        motionMode = "Fluid",
        lineSyncFillMode = normalizeAodLineSyncFill(state.lineSyncFillMode.trim()),
        overflowMode = normalizeAodOverflow(state.overflowMode),
        transitionMode = normalizeAodTransition(state.transitionMode.trim()),
        fontFamily = normalizeAodFontFamily(state.fontFamily),
        alignmentMode = normalizeAodAlignment(state.alignmentMode),
        metadataAnchor = normalizeAodMetadataAnchor(state.metadataAnchor),
        metadataLayout = normalizeAodMetadataLayout(state.metadataLayout)
    )
}

private fun AodDisplayState.toWireMessage(
    revision: Long,
    updatedAtElapsedMs: Long
): AodStateWireMessage = if (!visible) {
    AodStateWireMessage.Hidden(
        revision = revision,
        userId = userId,
        updatedAtElapsedMs = updatedAtElapsedMs,
        keepAlive = keepAlive,
        wakeSignal = wakeSignal,
        playbackActive = playbackActive,
        pauseRetentionEligible = pauseRetentionEligible
    )
} else {
    AodStateWireMessage.Snapshot(
        revision = revision,
        userId = userId,
        updatedAtElapsedMs = updatedAtElapsedMs,
        keepAlive = keepAlive,
        wakeSignal = wakeSignal,
        playbackActive = playbackActive,
        pauseRetentionEligible = pauseRetentionEligible,
        value = AodStateWireSnapshot(
            trackGeneration = trackGeneration,
            aodEnabled = aodEnabled,
            lockscreenEnabled = lockscreenEnabled,
            seamlessTransitionEnabled = seamlessTransitionEnabled,
            positionFollowingEnabled = positionFollowingEnabled,
            burnInPattern = burnInPattern,
            burnInIntervalMs = burnInIntervalMs,
            suppressStockAodContent = suppressStockAodContent,
            aodRotateWithDevice = aodRotateWithDevice,
            aodRotationMode = aodRotationMode,
            aodCanvasAnchor = aodCanvasAnchor,
            aodRotationSettleMs = aodRotationSettleMs,
            aodCanvasAnchorLandscape = aodCanvasAnchorLandscape,
            aodLandscapeTextScale = aodLandscapeTextScale,
            aodCanvasPaddingDp = (aodCanvasPaddingPortraitXPercent * 4f).roundToInt()
                .coerceIn(0, 64),
            aodCanvasPaddingXPercent = aodCanvasPaddingPortraitXPercent,
            aodCanvasPaddingYPercent = aodCanvasPaddingPortraitYPercent,
            aodCanvasPaddingPortraitXPercent = aodCanvasPaddingPortraitXPercent,
            aodCanvasPaddingPortraitYPercent = aodCanvasPaddingPortraitYPercent,
            aodCanvasPaddingLandscapeXPercent = aodCanvasPaddingLandscapeXPercent,
            aodCanvasPaddingLandscapeYPercent = aodCanvasPaddingLandscapeYPercent,
            secondLine = secondLine?.let { second ->
                AodStateWireSecondLine(
                    sourceRowOrdinal = second.sourceRowOrdinal,
                    text = second.text,
                    romanized = second.romanized,
                    translated = second.translated,
                    alignedRight = second.alignedRight,
                    lineStartMs = second.lineStartMs,
                    lineEndMs = second.lineEndMs,
                    words = second.words.map { word ->
                        AodStateWireWord(
                            word.text, word.romanized, word.startMs, word.endMs,
                            word.boundaryAfter, word.sourceStart, word.sourceEnd
                        )
                    },
                    ruby = second.ruby.map { item ->
                        AodStateWireRuby(item.start, item.end, item.reading)
                    },
                    layoutGroups = second.layoutGroups.map { group ->
                        AodStateWireLayoutGroup(
                            group.start, group.end, group.kind, group.keepTogether,
                            group.confidence
                        )
                    }
                )
            },
            original = original,
            romanized = romanized,
            translated = translated,
            metadata = metadata,
            alignedRight = alignedRight,
            lineLevelSync = lineLevelSync,
            lineStartMs = lineStartMs,
            lineEndMs = lineEndMs,
            durationMs = durationMs,
            positionMs = positionMs,
            sampledAtElapsedMs = sampledAtElapsedMs,
            speed = speed,
            words = words.map { word ->
                AodStateWireWord(
                    text = word.text,
                    romanized = word.romanized,
                    startMs = word.startMs,
                    endMs = word.endMs,
                    boundaryAfter = word.boundaryAfter,
                    sourceStart = word.sourceStart,
                    sourceEnd = word.sourceEnd
                )
            },
            ruby = ruby.map { item ->
                AodStateWireRuby(item.start, item.end, item.reading)
            },
            layoutGroups = layoutGroups.map { group ->
                AodStateWireLayoutGroup(
                    start = group.start,
                    end = group.end,
                    kind = group.kind,
                    keepTogether = group.keepTogether,
                    confidence = group.confidence
                )
            },
            weight = weight,
            textSizeMode = textSizeMode,
            textSizeCustom = textSizeCustom,
            secondaryMode = secondaryMode,
            animationMode = animationMode,
            glowMode = glowMode,
            motionMode = motionMode,
            lineSyncFillMode = lineSyncFillMode,
            overflowMode = overflowMode,
            transitionMode = transitionMode,
            fontFamily = fontFamily,
            alignmentMode = alignmentMode,
            metadataVisible = metadataVisible,
            metadataAnchor = metadataAnchor,
            sourceRowOrdinal = sourceRowOrdinal,
            metadataLayout = metadataLayout,
            adaptiveSectioning = adaptiveSectioning
        )
    )
}

internal fun trimAodSourceRange(
    sourceTextLength: Int,
    trimmedTextLength: Int,
    trimOffset: Int,
    start: Int,
    end: Int
): Pair<Int, Int> {
    if (start == -1 && end == -1) return -1 to -1
    if (start < 0 || start >= end || end > sourceTextLength) return -1 to -1
    val trimmedStart = (start - trimOffset).coerceAtLeast(0)
    val trimmedEnd = (end - trimOffset).coerceAtMost(trimmedTextLength)
    return if (trimmedStart < trimmedEnd) trimmedStart to trimmedEnd else -1 to -1
}
