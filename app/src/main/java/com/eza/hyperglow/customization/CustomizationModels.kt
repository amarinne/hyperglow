package com.eza.hyperglow.customization

import kotlinx.serialization.Serializable

internal val lyricFrameRates = listOf(0, 10, 15, 30, 60)

internal fun normalizeLyricFps(value: Int): Int = value.takeIf { it in lyricFrameRates } ?: 0

@Serializable
data class CustomizationDocument(
    val version: Int = CURRENT_CUSTOMIZATION_VERSION,
    val id: String = "default_continuity",
    val name: String = "Seamless Default",
    val linkSurfaces: Boolean = false,
    val profiles: Map<String, SurfaceProfile> = emptyMap()
)

@Serializable
data class SurfaceProfile(
    val enabled: Boolean = true,
    val anchor: String = "below_stock_clock",
    val widthFraction: Float = 0.88f,
    val maxHeightFraction: Float = 0.46f,
    val verticalBias: Float = 0.5f,
    val collisionPolicy: String = "avoid",
    val widgets: List<WidgetSpec> = listOf(WidgetSpec("lyrics")),
    val transition: TransitionPreset = TransitionPreset(),
    val alignment: String = "auto",
    val secondaryMode: String = "Main only",
    val secondaryTextBright: Boolean = true,
    val lyricLineLimit: Int = DEFAULT_LYRIC_LINE_LIMIT,
    val metadataVisible: Boolean = false,
    val metadataAnchor: String = "top",
    val metadataLayout: String = "stacked",
    val metadataSizePercent: Int = 100,
    val metadataArtistSizePercent: Int = DEFAULT_SONG_INFO_ARTIST_SIZE_PERCENT,
    val rubyVisible: Boolean = true,
    val weight: String = "Medium",
    val textSize: String = "normal",
    val textSizeCustom: Int = 100,
    val fontFamily: String = "spotify",
    val animation: String = "Gradient",
    val glow: String = "Off",
    val lyricFps: Int = 0,
    val lineSyncFillMode: String = "Left to right (main only)",
    val overflow: String = "Wrap",
    val adaptiveSectioning: Boolean = true,
    val duetEnabled: Boolean = true,
    val palette: Map<String, String> = emptyMap(),
    val backgroundStyle: String = "auto",
    val cardColor: String = DEFAULT_CARD_COLOR,
    val cardAlpha: Float = DEFAULT_CARD_ALPHA
)

@Serializable
data class WidgetSpec(
    val type: String,
    val style: String = "primary",
    val optional: Boolean = false,
    val visible: Boolean = true
)

@Serializable
data class TransitionPreset(
    val id: String = "continuity",
    val durationMs: Int = 320,
    val easing: String = "fast_out_slow_in"
)

@Serializable
data class CompiledCustomization(
    val version: Int,
    val revision: Long,
    val hash: String,
    val sourceId: String,
    val linkSurfaces: Boolean,
    val profiles: Map<String, CompiledSurfaceProfile>,
    val pauseLingerMs: Long = 5_000L,
    val diagnosticLogging: Boolean = false,
    val lockscreenKeepAwake: Boolean = false,
    val raiseToAod: Boolean = false,
    val suppressLockscreenEditorLongPress: Boolean = false,
    val aodBrightnessMode: String = AodBrightnessMode.DEFAULT.prefValue
)

@Serializable
data class CompiledSurfaceProfile(
    val surface: String,
    val enabled: Boolean,
    val anchor: String,
    val widthFraction: Float,
    val maxHeightFraction: Float,
    val verticalBias: Float,
    val collisionPolicy: String,
    val widgets: List<WidgetSpec>,
    val transition: TransitionPreset,
    val alignment: String,
    val secondaryMode: String,
    val metadataVisible: Boolean,
    val metadataAnchor: String,
    val metadataLayout: String = "stacked",
    val weight: String,
    val textSize: String,
    val textSizeCustom: Int,
    val fontFamily: String,
    val animation: String,
    val glow: String,
    val lyricFps: Int = 0,
    val lineSyncFillMode: String,
    val overflow: String,
    val adaptiveSectioning: Boolean,
    val duetEnabled: Boolean = true,
    val palette: Map<String, String>,
    val backgroundStyle: String = "none",
    val metadataSizePercent: Int = 100,
    val metadataArtistSizePercent: Int = DEFAULT_SONG_INFO_ARTIST_SIZE_PERCENT,
    val rubyVisible: Boolean = true,
    val secondaryTextBright: Boolean = true,
    val lyricLineLimit: Int = DEFAULT_LYRIC_LINE_LIMIT,
    val cardColor: String = DEFAULT_CARD_COLOR,
    val cardAlpha: Float = DEFAULT_CARD_ALPHA
)

/** Canvas height before the setting existed: an implicit default, not a choice. */
const val LEGACY_AOD_MAX_HEIGHT_FRACTION = 0.42f

/** Advised AOD canvas height default: portrait duets fit near full size. */
const val DEFAULT_AOD_MAX_HEIGHT_FRACTION = 0.75f

const val CURRENT_CUSTOMIZATION_VERSION = 2
const val DEFAULT_LYRIC_LINE_LIMIT = 3
const val NO_LYRIC_LINE_LIMIT = 0
/** Upper bound exposed by the appearance editor for custom lyric text size. */
const val MAX_LYRIC_TEXT_SIZE_PERCENT = 300
/**
 * Stacked song-info artist size, as a percentage of the title line. Default 80
 * reproduces the shipped smaller artist line; the editor bounds it at 40..100 so
 * the artist credit never grows past the title it sits under.
 */
const val DEFAULT_SONG_INFO_ARTIST_SIZE_PERCENT = 80
const val MIN_SONG_INFO_ARTIST_SIZE_PERCENT = 40
const val MAX_SONG_INFO_ARTIST_SIZE_PERCENT = 100

/**
 * Hardware AOD brightness policy applied on Xiaomi's doze adapter during active AOD lyrics.
 *
 * - [AUTO]: leave stock sensor requests unchanged.
 * - [LOW]: send `1`, matching Xiaomi's stock dark-room request (5 nits on 14-bit panels).
 * - [HIGH]: enforce `CommonUtils.BRIGHTNESS_ON` (60 nits on 14-bit panels, preserving the 10 s hold).
 */
enum class AodBrightnessMode(val prefValue: String) {
    AUTO("auto"),
    LOW("low"),
    HIGH("high");

    companion object {
        val DEFAULT: AodBrightnessMode = HIGH

        fun fromPrefValue(value: String?): AodBrightnessMode = when (value) {
            AUTO.prefValue -> AUTO
            LOW.prefValue -> LOW
            HIGH.prefValue -> HIGH
            else -> DEFAULT
        }

        /**
         * Migrates retired vC279-vC281 keys (`override_brightness`, `aod_brightness`) to the
         * actual hardware tiers on Xiaomi 14-bit panels (`1..15` -> Low, `16..255` -> High,
         * disabled override -> High).
         */
        fun migrateLegacy(
            overrideEnabled: Boolean?,
            legacyLevel: Int?
        ): AodBrightnessMode = when {
            overrideEnabled != true -> HIGH
            legacyLevel != null && legacyLevel <= LEGACY_LOW_AOD_BRIGHTNESS_MAX -> LOW
            else -> HIGH
        }
    }
}

/** Upper raw integer bound that resolved to the 5-nit low tier on Xiaomi 14-bit panels. */
internal const val LEGACY_LOW_AOD_BRIGHTNESS_MAX = 15

/** Existing lockscreen scrim: charcoal at 217/255 opacity. */
const val DEFAULT_CARD_COLOR = "charcoal"
const val DEFAULT_CARD_ALPHA = 0.8509804f

/** Values accepted by the declarative appearance configuration. */
internal val PALETTE_VALUES = setOf(
    "default",
    "clock",
    "wallpaper",
    "white",
    "dimmed",
    "lavender",
    "mint"
)

/** Card presets stay deliberately small; custom colors use a validated RGB token. */
internal val CARD_COLOR_VALUES = setOf("black", "charcoal", "deep_purple")

internal fun normalizeHexColor(value: String): String? {
    val trimmed = value.trim()
    if (!trimmed.matches(Regex("#[0-9a-fA-F]{6}"))) return null
    return trimmed.uppercase()
}

internal fun normalizePaletteValue(value: String): String? =
    value.trim().lowercase().let { token ->
        token.takeIf { it in PALETTE_VALUES } ?: normalizeHexColor(token)
    }

internal fun normalizeCardColor(value: String): String =
    value.trim().lowercase().let { token ->
        when {
            token in CARD_COLOR_VALUES -> token
            token == "deep purple" -> "deep_purple"
            else -> normalizeHexColor(token) ?: DEFAULT_CARD_COLOR
        }
    }

internal fun normalizeCardAlpha(value: Float): Float =
    value.takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: DEFAULT_CARD_ALPHA

internal fun normalizeLyricLineLimit(value: Int): Int = when (value) {
    NO_LYRIC_LINE_LIMIT,
    in 1..5 -> value
    else -> DEFAULT_LYRIC_LINE_LIMIT
}

/**
 * Stacked artist-line size as a percentage of the title line. Out-of-range and
 * zero values fall back to the shipped default rather than clamping, so a
 * corrupt document renders the default hierarchy instead of a zero-height line.
 */
internal fun normalizeSongInfoArtistSizePercent(value: Int): Int =
    if (value in MIN_SONG_INFO_ARTIST_SIZE_PERCENT..MAX_SONG_INFO_ARTIST_SIZE_PERCENT) {
        value
    } else {
        DEFAULT_SONG_INFO_ARTIST_SIZE_PERCENT
    }

internal fun normalizePauseLingerMs(value: Long): Long = when (value) {
    -1L, 0L, 5_000L, 10_000L, 30_000L -> value
    else -> 5_000L
}
