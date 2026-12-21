package com.eza.hyperglow.root.render

import android.graphics.Color
import com.eza.hyperglow.customization.DEFAULT_SONG_INFO_ARTIST_SIZE_PERCENT
import com.eza.hyperglow.customization.MAX_SONG_INFO_ARTIST_SIZE_PERCENT
import com.eza.hyperglow.customization.MIN_SONG_INFO_ARTIST_SIZE_PERCENT
import kotlin.math.max
import kotlin.math.roundToInt

internal data class AodCanvasWord(
    val text: String,
    val romanized: String,
    val startMs: Long,
    val endMs: Long,
    val boundaryAfter: Boolean,
    val sourceStart: Int = -1,
    val sourceEnd: Int = -1
)

internal data class AodCanvasRuby(val start: Int, val end: Int, val reading: String)

internal data class OriginalTextRun(val start: Int, val end: Int, val x: Float)

internal data class AodCanvasLayoutGroup(
    val start: Int,
    val end: Int,
    val kind: String,
    val keepTogether: Boolean,
    val confidence: Double
)

internal data class RubySpanGeometry(
    val spanX: Float,
    val spanWidth: Float,
    val baseX: Float,
    val baseWidth: Float,
    val extraWidth: Float,
    val rubyCenterX: Float
)

internal data class MetadataLayoutBounds(
    val metadataBaseline: Float,
    val lyricStart: Float,
    val lyricEnd: Float
)

internal enum class SpotlightWordState { SUNG, ACTIVE, UNSUNG }

internal data class AodCanvasContent(
    val trackGeneration: Long,
    val metadata: String,
    val original: String,
    val romanized: String,
    val translated: String,
    val alignedRight: Boolean,
    val lineLevelSync: Boolean,
    val lineStartMs: Long,
    val lineEndMs: Long,
    val positionMs: Long,
    val sampledAtElapsedMs: Long,
    val speed: Float,
    val words: List<AodCanvasWord>,
    val ruby: List<AodCanvasRuby>,
    val layoutGroups: List<AodCanvasLayoutGroup>,
    val weight: String,
    val textSizeMode: String,
    val textSizeCustom: Int,
    val secondaryMode: String,
    val animationMode: String,
    val glowMode: String,
    val motionMode: String,
    val lyricFps: Int = 0,
    val lineSyncFillMode: String,
    val overflowMode: String,
    val transitionMode: String,
    val fontFamily: String,
    val alignmentMode: String,
    val metadataVisible: Boolean,
    val metadataAnchor: String,
    val metadataLayout: String = "stacked",
    val metadataSizePercent: Int = 100,
    /** Stacked song-info artist size as a percentage of the title line. */
    val metadataArtistSizePercent: Int = DEFAULT_SONG_INFO_ARTIST_SIZE_PERCENT,
    val secondLine: AodCanvasSecondLine? = null,
    val adaptiveSectioning: Boolean,
    val palette: Map<String, String>,
    val secondaryTextBright: Boolean = true,
    val lyricLineLimit: Int = 3,
    val sourceRowOrdinal: Int = -1,
    val isCredit: Boolean = false
)

/**
 * One overlapping sung line rendered next to the primary with the same size:
 * own text, timed words, readings, and active window. Null renders solo.
 */
internal data class AodCanvasSecondLine(
    val text: String = "",
    val romanized: String = "",
    val translated: String = "",
    val alignedRight: Boolean = false,
    val lineStartMs: Long = 0L,
    val lineEndMs: Long = 0L,
    val words: List<AodCanvasWord> = emptyList(),
    val ruby: List<AodCanvasRuby> = emptyList(),
    val layoutGroups: List<AodCanvasLayoutGroup> = emptyList(),
    val sourceRowOrdinal: Int = -1
)

/**
 * Transition identity: new generation, new primary row, or second-line
 * slot change (join, leave, replacement by row). Lane revisions that only
 * refine text, end timings, or words must not restart the dissolve, or
 * settling lanes strobe the canvas while the same line sings.
 */
internal data class AodLineTransitionKey(
    val trackGeneration: Long,
    val lineStartMs: Long,
    val secondStartMs: Long?,
    val sourceRowOrdinal: Int = -1,
    val secondSourceRowOrdinal: Int? = null
)

internal fun aodLineTransitionKey(content: AodCanvasContent): AodLineTransitionKey =
    AodLineTransitionKey(
        content.trackGeneration,
        content.lineStartMs,
        content.secondLine?.lineStartMs,
        content.sourceRowOrdinal,
        content.secondLine?.sourceRowOrdinal
    )

/**
 * Whether two snapshots lay out identically: every field the builders read,
 * compared structurally. Playback progress (position, sample time, speed)
 * is excluded — heartbeats republish the same line with fresh positions, and
 * rebuilding the whole layout for that is the visible canvas churn.
 */
internal fun layoutEquivalent(a: AodCanvasContent, b: AodCanvasContent): Boolean {
    if (a.trackGeneration != b.trackGeneration ||
        a.sourceRowOrdinal != b.sourceRowOrdinal ||
        a.original != b.original ||
        a.romanized != b.romanized ||
        a.translated != b.translated ||
        a.alignedRight != b.alignedRight ||
        a.lineStartMs != b.lineStartMs ||
        a.lineEndMs != b.lineEndMs ||
        a.words.size != b.words.size ||
        a.ruby.size != b.ruby.size ||
        a.layoutGroups.size != b.layoutGroups.size ||
        a.weight != b.weight ||
        a.isCredit != b.isCredit ||
        a.textSizeMode != b.textSizeMode ||
        a.textSizeCustom != b.textSizeCustom ||
        a.secondaryMode != b.secondaryMode ||
        a.animationMode != b.animationMode ||
        a.glowMode != b.glowMode ||
        a.lineSyncFillMode != b.lineSyncFillMode ||
        a.overflowMode != b.overflowMode ||
        a.transitionMode != b.transitionMode ||
        a.fontFamily != b.fontFamily ||
        a.alignmentMode != b.alignmentMode ||
        a.metadata != b.metadata ||
        a.metadataVisible != b.metadataVisible ||
        a.metadataAnchor != b.metadataAnchor ||
        a.metadataLayout != b.metadataLayout ||
        a.metadataSizePercent != b.metadataSizePercent ||
        a.metadataArtistSizePercent != b.metadataArtistSizePercent ||
        a.adaptiveSectioning != b.adaptiveSectioning ||
        a.lyricLineLimit != b.lyricLineLimit ||
        a.palette != b.palette
    ) return false
    for (index in a.words.indices) {
        val wa = a.words[index]
        val wb = b.words[index]
        if (wa.text != wb.text || wa.romanized != wb.romanized ||
            wa.startMs != wb.startMs || wa.endMs != wb.endMs ||
            wa.boundaryAfter != wb.boundaryAfter ||
            wa.sourceStart != wb.sourceStart || wa.sourceEnd != wb.sourceEnd
        ) return false
    }
    for (index in a.ruby.indices) {
        if (a.ruby[index] != b.ruby[index]) return false
    }
    for (index in a.layoutGroups.indices) {
        if (a.layoutGroups[index] != b.layoutGroups[index]) return false
    }
    val sa = a.secondLine
    val sb = b.secondLine
    if (sa == null || sb == null) return sa == null && sb == null
    if (sa.sourceRowOrdinal != sb.sourceRowOrdinal ||
        sa.text != sb.text || sa.romanized != sb.romanized ||
        sa.translated != sb.translated || sa.alignedRight != sb.alignedRight ||
        sa.lineStartMs != sb.lineStartMs || sa.lineEndMs != sb.lineEndMs ||
        sa.words.size != sb.words.size || sa.ruby.size != sb.ruby.size ||
        sa.layoutGroups.size != sb.layoutGroups.size
    ) return false
    for (index in sa.words.indices) {
        val wa = sa.words[index]
        val wb = sb.words[index]
        if (wa.text != wb.text || wa.romanized != wb.romanized ||
            wa.startMs != wb.startMs || wa.endMs != wb.endMs ||
            wa.boundaryAfter != wb.boundaryAfter ||
            wa.sourceStart != wb.sourceStart || wa.sourceEnd != wb.sourceEnd
        ) return false
    }
    for (index in sa.ruby.indices) {
        if (sa.ruby[index] != sb.ruby[index]) return false
    }
    for (index in sa.layoutGroups.indices) {
        if (sa.layoutGroups[index] != sb.layoutGroups[index]) return false
    }
    return true
}

/**
 * Exit-pass content: identical timing, words, and fill state, but glow
 * muted so an overlapping dissolve cannot double shadow/glow brightness
 * into a flash. Animation mode stays untouched — Minimal would change
 * unsung brightness and karaoke progress presentation, and the exit copy
 * must cross over with the same word states the survivor shows.
 */
internal fun AodCanvasContent.withMutedEffects(): AodCanvasContent =
    copy(glowMode = "Off")

internal data class AodResolvedPalette(
    val primaryText: Int,
    val secondaryText: Int,
    val metadataText: Int,
    val sungText: Int,
    val unsungText: Int,
    val glow: Int,
    val accent: Int
)

internal fun resolveAodPalette(tokens: Map<String, String>): AodResolvedPalette =
    AodResolvedPalette(
        primaryText = resolvePaletteColor(tokens["primaryText"], Color.WHITE),
        secondaryText = resolvePaletteColor(tokens["secondaryText"], Color.WHITE),
        metadataText = resolvePaletteColor(tokens["metadataText"], 0xFFB3B3B3.toInt()),
        sungText = resolvePaletteColor(
            tokens["sungText"],
            resolvePaletteColor(tokens["primaryText"], Color.WHITE)
        ),
        unsungText = resolvePaletteColor(
            tokens["unsungText"],
            resolvePaletteColor(tokens["primaryText"], Color.WHITE)
        ),
        glow = resolvePaletteColor(tokens["glow"], Color.WHITE),
        accent = resolvePaletteColor(tokens["accent"], Color.WHITE)
    )

private fun resolvePaletteColor(token: String?, fallback: Int): Int = when (token) {
    "white" -> Color.WHITE
    "lavender" -> PALETTE_LAVENDER
    "mint" -> PALETTE_MINT
    "dimmed" -> opaqueRgb(
        (((fallback ushr 16) and 0xFF) * 0.72f).roundToInt(),
        (((fallback ushr 8) and 0xFF) * 0.72f).roundToInt(),
        ((fallback and 0xFF) * 0.72f).roundToInt()
    )
    else -> token?.let(::parsePaletteHexColor) ?: fallback
}

private const val PALETTE_LAVENDER = 0xFFB9A8FF.toInt()
private const val PALETTE_MINT = 0xFF62D891.toInt()

private fun parsePaletteHexColor(value: String): Int? {
    if (!value.matches(Regex("#[0-9a-fA-F]{6}"))) return null
    return value.substring(1).toLongOrNull(16)?.toInt()?.let { 0xFF000000.toInt() or it }
}

private fun opaqueRgb(red: Int, green: Int, blue: Int): Int =
    (0xFF shl 24) or
        (red.coerceIn(0, 255) shl 16) or
        (green.coerceIn(0, 255) shl 8) or
        blue.coerceIn(0, 255)

internal enum class AodTextDirection { LTR, RTL }

internal fun firstStrongAodTextDirection(text: String): AodTextDirection? {
    var index = 0
    while (index < text.length) {
        val codePoint = text.codePointAt(index)
        when (Character.getDirectionality(codePoint)) {
            Character.DIRECTIONALITY_RIGHT_TO_LEFT,
            Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC -> return AodTextDirection.RTL
            Character.DIRECTIONALITY_LEFT_TO_RIGHT -> return AodTextDirection.LTR
        }
        index += Character.charCount(codePoint)
    }
    return null
}

internal fun resolvedAodTextDirection(
    text: String,
    words: List<AodCanvasWord> = emptyList()
): AodTextDirection = firstStrongAodTextDirection(text)
    ?: words.firstOrNull { firstStrongAodTextDirection(it.text) == AodTextDirection.RTL }
        ?.let { AodTextDirection.RTL }
    ?: AodTextDirection.LTR

internal fun resolvedAodPhysicalAlignment(
    configured: String,
    oppositeAligned: Boolean,
    direction: AodTextDirection
): String {
    val start = if (direction == AodTextDirection.RTL) "end" else "start"
    val end = if (direction == AodTextDirection.RTL) "start" else "end"
    return when (configured) {
        "start" -> start
        "center" -> "center"
        "end" -> end
        else -> if (oppositeAligned) end else start
    }
}

internal fun baseTextSizeSp(text: String): Float = when {
    text.codePointCount(0, text.length) >= 30 -> 23f
    text.codePointCount(0, text.length) >= 22 -> 24f
    text.codePointCount(0, text.length) >= 14 -> 26f
    else -> 28f
} * LIVE_CARD_SIZE_MULTIPLIER

/**
 * Wrap-mode base size: fixed, never bucketed by line length. Length buckets
 * exist so single-line Clip layouts shrink long lines toward fitting, but in
 * Wrap mode every primary change to a different-length line would resize all
 * shared paints and reflow every section. A fixed base keeps all paint sizes
 * (and therefore all row heights, spans, and fit scales) stable across line
 * changes; wrapping absorbs length instead.
 */
internal const val WRAP_MODE_TEXT_SP = 26f

internal fun baseTextSizeForMode(text: String, overflowMode: String): Float =
    if (overflowMode != "Wrap") baseTextSizeSp(text)
    else WRAP_MODE_TEXT_SP * LIVE_CARD_SIZE_MULTIPLIER

internal fun originalTextSizeSp(text: String, overflow: String, mode: String,
    custom: Int, landscapeScale: Float): Float =
    baseTextSizeForMode(text, overflow) * textSizeModeMultiplier(mode, custom) * landscapeScale

internal fun AodCanvasContent.usesStaticTypography(): Boolean = isCredit ||
    isSongChangeMetadataPlaceholder(original, metadata, lineStartMs, lineEndMs,
        words.any { it.endMs > it.startMs })

internal fun AodCanvasContent.primaryTextSizeSp(landscapeScale: Float): Float {
    val baseSize = originalTextSizeSp(original, if (usesStaticTypography()) "Wrap" else overflowMode,
        textSizeMode, textSizeCustom, landscapeScale)
    return if (isCredit) baseSize * songInfoArtistScale(metadataArtistSizePercent) else baseSize
}

internal fun AodCanvasContent.sectionFitScale(
    baseScale: Float,
    widestDrawnWidth: Float,
    availableWidth: Float
): Float = if (usesStaticTypography()) baseScale
    else minOf(baseScale, resolveVisualWidthFitScale(widestDrawnWidth, availableWidth))

internal fun textSizeModeMultiplier(mode: String, custom: Int): Float = when (mode) {
    "small" -> 0.9f
    "large" -> 1.2f
    "xlarge" -> 1.5f
    "custom" -> (custom / 100f).coerceIn(0f, 5f)
    else -> 1f
}

internal fun normalizeAodOverflow(mode: String): String =
    if (mode == "Clip") "Clip" else "Wrap"

internal fun metadataLineTexts(text: String): List<String> =
    text.split('·', '\n').map { it.trim() }.filter { it.isNotEmpty() }

/** Shipped default for the stacked song-info artist line, relative to the title. */
internal const val SONG_INFO_ARTIST_SCALE = DEFAULT_SONG_INFO_ARTIST_SIZE_PERCENT / 100f

/** Stacked artist size as a multiplier of the title line, bounded by the editor's range. */
internal fun songInfoArtistScale(percent: Int): Float =
    (percent.coerceIn(MIN_SONG_INFO_ARTIST_SIZE_PERCENT, MAX_SONG_INFO_ARTIST_SIZE_PERCENT) /
        100f)

/**
 * Zero-based indexes of the stacked pieces rendered as the smaller artist line.
 * The first piece is the title; everything after it is artist credit. Single-line
 * mode joins all pieces into one title-sized line, so nothing is artist-styled.
 */
internal fun metadataArtistPieceIndexes(pieceCount: Int, layout: String): Set<Int> =
    if (layout == "single" || pieceCount <= 1) emptySet() else (1 until pieceCount).toSet()

/** Single-line song-info form: stacked pieces joined with a middle dot. */
internal fun metadataSingleLineText(text: String): String =
    metadataLineTexts(text).joinToString(" · ")

internal fun metadataTextSizeMultiplier(percent: Int): Float =
    percent.coerceIn(50, 200) / 100f

internal fun metadataWidgetHeightDp(percent: Int): Float =
    22f + 14f * metadataTextSizeMultiplier(percent)

internal fun spotlightBrightness(progress: Float): Float {
    val eased = kotlin.math.sin(progress.coerceIn(0f, 1f) * Math.PI.toFloat() / 2f)
    return 0.42f + 0.58f * eased * eased
}

internal fun spotlightAlpha(progress: Float, state: SpotlightWordState): Float = when (state) {
    SpotlightWordState.SUNG -> steadyTextAlpha(1f)
    SpotlightWordState.UNSUNG -> steadyTextAlpha(0.35f)
    SpotlightWordState.ACTIVE -> max(
        steadyTextAlpha(0.35f),
        steadyTextAlpha(1f) * spotlightBrightness(progress)
    )
}

internal fun normalizeAodMotion(mode: String): String = "Fluid"

internal fun normalizeAodAnimation(mode: String): String = when (mode) {
    "Minimal" -> "Minimal"
    else -> "Gradient"
}

internal fun isExitTransitionExpired(startedAtMs: Long, nowMs: Long, durationMs: Long): Boolean =
    startedAtMs > 0L && nowMs - startedAtMs >= durationMs

internal fun shouldStartLineTransition(
    lineChanged: Boolean,
    transitionMode: String,
    handoffActive: Boolean,
    resuming: Boolean = false
): Boolean = lineChanged && transitionMode != "None" && !handoffActive && !resuming

internal fun isSongChangeMetadataPlaceholder(
    original: String,
    metadata: String,
    lineStartMs: Long,
    lineEndMs: Long,
    hasTimedWords: Boolean
): Boolean = metadata.isNotBlank() && original == metadata &&
    lineEndMs <= lineStartMs && !hasTimedWords

internal fun shouldMorphSongChangeMetadata(
    previousOriginal: String,
    previousMetadata: String,
    previousLineStartMs: Long,
    previousLineEndMs: Long,
    previousHasTimedWords: Boolean,
    nextMetadata: String,
    nextMetadataVisible: Boolean
): Boolean = nextMetadataVisible && previousMetadata == nextMetadata &&
    isSongChangeMetadataPlaceholder(
        previousOriginal,
        previousMetadata,
        previousLineStartMs,
        previousLineEndMs,
        previousHasTimedWords
    )

internal fun interpolateAodColor(start: Int, end: Int, progress: Float): Int {
    val value = progress.coerceIn(0f, 1f)
    fun channel(from: Int, to: Int): Int = (from + (to - from) * value).roundToInt()
    return Color.argb(
        channel(Color.alpha(start), Color.alpha(end)),
        channel(Color.red(start), Color.red(end)),
        channel(Color.green(start), Color.green(end)),
        channel(Color.blue(start), Color.blue(end))
    )
}

internal data class AodCanvasVerticalBounds(val top: Float, val bottom: Float)

internal fun unionAodCanvasVerticalBounds(
    first: AodCanvasVerticalBounds?,
    second: AodCanvasVerticalBounds?
): AodCanvasVerticalBounds? = when {
    first == null -> second
    second == null -> first
    else -> AodCanvasVerticalBounds(
        top = minOf(first.top, second.top),
        bottom = maxOf(first.bottom, second.bottom)
    )
}

internal fun shouldUseSharedLineLevelSweep(
    lineLevelSync: Boolean,
    hasOriginalLines: Boolean,
    animationMode: String,
    lineStartMs: Long,
    lineEndMs: Long
): Boolean = lineLevelSync && hasOriginalLines && animationMode != "Minimal" &&
    lineEndMs > lineStartMs

internal fun hasActiveCanvasTiming(
    lineLevelSync: Boolean,
    lineSyncFillMode: String,
    lineStartMs: Long,
    lineEndMs: Long,
    words: List<AodCanvasWord>,
    speed: Float = 1f
): Boolean {
    if (speed <= 0f) return false
    if (lineLevelSync && resolvedLineSyncFillMode(true, lineSyncFillMode) == "None") return false
    if (lineEndMs > lineStartMs) return true
    return words.any { it.endMs > it.startMs }
}

internal fun resolvedLineSyncFillMode(lineLevelSync: Boolean, configuredMode: String): String =
    if (!lineLevelSync) configuredMode
    else when (configuredMode) {
        "None" -> "None"
        "Left to right (whole block)" -> "Left to right (whole block)"
        "Left to right",
        "Left to right (main only)",
        "Left to right (sentence)" -> "Left to right (main only)"
        else -> "Top to bottom"
    }

internal fun resolvedLyricLayoutLineLimit(
    configuredLimit: Int,
    originalLength: Int,
    wordCount: Int
): Int = if (configuredLimit in 1..5) {
    configuredLimit
} else {
    maxOf(originalLength, wordCount, 1)
}

internal enum class AodCanvasVerticalAlignment { TOP, CENTER }

private const val LIVE_CARD_SIZE_MULTIPLIER = 0.68f
private const val AOD_DIMMING_BOOST = 1.6f // Sanctioned AOD dimming delta; preserves hardware contrast.

internal fun steadyTextAlpha(factor: Float): Float = if (factor < 0.5f) {
    max(0.35f * AOD_DIMMING_BOOST, 0.55f)
} else {
    minOf(1f, 0.85f * AOD_DIMMING_BOOST)
}

internal fun staticSecondaryTextFactor(bright: Boolean): Float = if (bright) 1f else 0.35f

/**
 * Identity of one sung line for duet slot memory. Source row ordinals distinguish
 * co-timed lines and survive text corrections and primary/companion role changes.
 * Unknown ordinals retain the legacy timing identity.
 *
 * A known ordinal *is* the identity, so the window comparison only applies without
 * one. A lane revision that settles the row's audible end ([lineEndMs], the
 * document's fill end) is the same benign refinement [aodLineTransitionKey]
 * already tolerates to keep the dissolve from restarting; comparing the end for
 * every id retired the section instead — its slot anchor, committed draw scale,
 * frozen wrap, presentation decision, and transition-pass ownership were all
 * dropped and rebuilt with no dissolve, which reads as a jump or resize while the
 * same line sings. Unknown ordinals keep the full window comparison so co-timed
 * rows that never reported an ordinal stay distinct.
 */
internal data class DuetSectionId(
    val trackGeneration: Long,
    val lineStartMs: Long,
    val lineEndMs: Long,
    val sourceRowOrdinal: Int = -1
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is DuetSectionId) return false
        if (trackGeneration != other.trackGeneration ||
            lineStartMs != other.lineStartMs ||
            sourceRowOrdinal != other.sourceRowOrdinal
        ) return false
        // The timing window is only an identity while no ordinal identifies the row.
        return sourceRowOrdinal >= 0 || lineEndMs == other.lineEndMs
    }

    override fun hashCode(): Int {
        var result = trackGeneration.hashCode()
        result = 31 * result + lineStartMs.hashCode()
        result = 31 * result + sourceRowOrdinal
        if (sourceRowOrdinal < 0) result = 31 * result + lineEndMs.hashCode()
        return result
    }
}

/**
 * Frozen line breaks for one lyric line: the text length they were laid out
 * for plus the wrapped ranges. Timing lanes settle across publications for
 * the same timings, which would otherwise re-wrap (and rebalance) the
 * sentence on every refinement. The first layout wins; later builds reuse
 * its breaks with freshly measured widths and current words, so karaoke
 * fill stays accurate while the sentence shape never moves. Length-keyed
 * rather than text-keyed, so same-length refinements (punctuation, spacing,
 * spelling) hold their shape; a width check at apply time still lets
 * genuinely wider text re-lay out instead of clipping.
 */
internal data class FrozenLineWrap(val textLength: Int, val ranges: List<IntRange>)

/**
 * Transition pass split for a duet-safe crossfade: sections present in both
 * layouts continue (drawn once from the incoming layout at full opacity, so
 * the survivor never crossfades against itself); outgoing-only sections
 * fade out with the exit pass; incoming-only sections fade in with the
 * enter pass. Returns per-pass block-index filters in visual order.
 */
internal data class DuetTransitionPasses(
    val continuingEnterBlocks: Set<Int>,
    val departingExitBlocks: Set<Int>,
    val arrivingEnterBlocks: Set<Int>
)
