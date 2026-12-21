package com.eza.hyperglow.ui

import android.graphics.Color
import androidx.annotation.StringRes
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color as ComposeColor
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.eza.hyperglow.R
import com.eza.hyperglow.aod.normalizeAodCanvasAnchor
import com.eza.hyperglow.customization.MAX_LYRIC_TEXT_SIZE_PERCENT
import com.eza.hyperglow.customization.SurfaceProfile
import java.util.Locale
import kotlin.math.roundToInt
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.Slider
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
internal fun itemTitle(text: String) {
    SmallTitle(text = text)
}


@Composable
internal fun SettingsCard(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    Card(
        modifier = modifier
            .padding(horizontal = 12.dp)
            .fillMaxWidth()
    ) {
        // animateContentSize gives conditional rows inside the card a placement transition
        // instead of jumping the rest of the list under the finger.
        Column(modifier = Modifier.animateContentSize()) { content() }
    }
}


private const val SONG_INTRO_MIN_SECONDS = 2
private const val SONG_INTRO_MAX_SECONDS = 30

/** Slider stop past the maximum that keeps the intro up for the whole interlude. */
private const val SONG_INTRO_NO_LIMIT_SECONDS = SONG_INTRO_MAX_SECONDS + 1

private fun songIntroSliderSeconds(durationMs: Long): Int =
    if (durationMs < 0L) SONG_INTRO_NO_LIMIT_SECONDS
    else (durationMs / 1_000L).toInt().coerceIn(SONG_INTRO_MIN_SECONDS, SONG_INTRO_MAX_SECONDS)

private fun songIntroSliderToMs(seconds: Int): Long =
    if (seconds >= SONG_INTRO_NO_LIMIT_SECONDS) -1L
    else seconds.coerceIn(SONG_INTRO_MIN_SECONDS, SONG_INTRO_MAX_SECONDS) * 1_000L

@Composable
internal fun SongIntroDurationSlider(
    durationMs: Long,
    onDurationChange: (Long) -> Unit
) {
    val summary = if (durationMs < 0L) {
        stringResource(R.string.duration_keep_indefinitely)
    } else {
        stringResource(R.string.duration_n_seconds, songIntroSliderSeconds(durationMs))
    }
    BasicComponent(
        title = stringResource(R.string.choice_song_info_duration),
        summary = summary,
        endActions = {
            Slider(
                value = songIntroSliderSeconds(durationMs).toFloat(),
                onValueChange = { onDurationChange(songIntroSliderToMs(it.roundToInt())) },
                modifier = Modifier.width(150.dp),
                valueRange = SONG_INTRO_MIN_SECONDS.toFloat()..SONG_INTRO_NO_LIMIT_SECONDS.toFloat(),
                steps = SONG_INTRO_NO_LIMIT_SECONDS - SONG_INTRO_MIN_SECONDS - 1
            )
        }
    )
}


private fun resolveColorSample(value: String): ComposeColor? = when (value) {
    "white" -> ComposeColor.White
    "lavender" -> ComposeColor(0xFFB9A7FF)
    "mint" -> ComposeColor(0xFF9DE7C2)
    "black" -> ComposeColor.Black
    "charcoal" -> ComposeColor(0xFF303035)
    "deep_purple" -> ComposeColor(0xFF4A315E)
    else -> value.toComposeColorOrNull()
}

@Composable
internal fun ColorChoiceRow(
    value: String,
    current: String,
    kind: AodChoiceKind,
    context: android.content.Context,
    onClick: () -> Unit
) {
    val sample = if (value == "custom") resolveColorSample(current) else resolveColorSample(value)
    BasicComponent(
        title = choiceDisplayLabel(context, kind, value),
        summary = if (current == value) context.getString(R.string.option_selected) else null,
        endActions = {
            Box(Modifier.padding(end = 20.dp).size(24.dp).clip(CircleShape).background(sample ?: MiuixTheme.colorScheme.onSurface.copy(alpha = 0.45f)))
        },
        modifier = Modifier.clickable(onClick = onClick)
    )
}

@Composable
internal fun ColorPicker(initialHex: String, onColorChanged: (String) -> Unit) {
    val initial = initialHex.toComposeColorOrNull() ?: ComposeColor.White
    val hsv = remember(initialHex) { FloatArray(3).also { android.graphics.Color.colorToHSV(initial.toArgb(), it) } }
    var hue by remember(initialHex) { mutableStateOf(hsv[0]) }
    var saturation by remember(initialHex) { mutableStateOf(hsv[1]) }
    var value by remember(initialHex) { mutableStateOf(hsv[2]) }
    fun publish() {
        onColorChanged(String.format(Locale.ROOT, "#%06X", android.graphics.Color.HSVToColor(floatArrayOf(hue, saturation, value)) and 0xFFFFFF))
    }
    Column {
        Canvas(Modifier.fillMaxWidth().height(180.dp).pointerInput(Unit) {
            detectDragGestures(
                onDragStart = { point -> saturation = (point.x / size.width).coerceIn(0f, 1f); value = (1f - point.y / size.height).coerceIn(0f, 1f); publish() },
                onDrag = { change, _ -> change.consume(); saturation = (change.position.x / size.width).coerceIn(0f, 1f); value = (1f - change.position.y / size.height).coerceIn(0f, 1f); publish() }
            )
        }) {
            drawRect(Brush.horizontalGradient(listOf(ComposeColor.White, ComposeColor(android.graphics.Color.HSVToColor(floatArrayOf(hue, 1f, 1f))))))
            drawRect(Brush.verticalGradient(listOf(ComposeColor.Transparent, ComposeColor.Black)))
            val cursor = androidx.compose.ui.geometry.Offset(saturation * size.width, (1f - value) * size.height)
            drawCircle(ComposeColor(android.graphics.Color.HSVToColor(floatArrayOf(hue, saturation, value))), radius = 14.dp.toPx(), center = cursor)
            drawCircle(ComposeColor.White, radius = 14.dp.toPx(), center = cursor, style = androidx.compose.ui.graphics.drawscope.Stroke(width = 3.dp.toPx()))
            drawCircle(ComposeColor.Black, radius = 17.dp.toPx(), center = cursor, style = androidx.compose.ui.graphics.drawscope.Stroke(width = 1.dp.toPx()))
        }
        Canvas(Modifier.fillMaxWidth().height(28.dp).padding(vertical = 6.dp).pointerInput(Unit) {
            detectDragGestures(
                onDragStart = { point -> hue = (point.x / size.width).coerceIn(0f, 1f) * 360f; publish() },
                onDrag = { change, _ -> change.consume(); hue = (change.position.x / size.width).coerceIn(0f, 1f) * 360f; publish() }
            )
        }) {
            drawRect(Brush.horizontalGradient((0..6).map { ComposeColor(android.graphics.Color.HSVToColor(floatArrayOf(it * 60f, 1f, 1f))) }))
            val x = (hue / 360f).coerceIn(0f, 1f) * size.width
            drawLine(ComposeColor.Black, androidx.compose.ui.geometry.Offset(x, 0f), androidx.compose.ui.geometry.Offset(x, size.height), strokeWidth = 2.dp.toPx())
            drawCircle(ComposeColor.White, radius = 7.dp.toPx(), center = androidx.compose.ui.geometry.Offset(x, size.height / 2f))
            drawCircle(ComposeColor.Black, radius = 7.dp.toPx(), center = androidx.compose.ui.geometry.Offset(x, size.height / 2f), style = androidx.compose.ui.graphics.drawscope.Stroke(width = 1.dp.toPx()))
        }
    }
}

internal fun String.toComposeColorOrNull(): ComposeColor? = runCatching {
    if (!matches(Regex("#[0-9a-fA-F]{6}"))) return null
    ComposeColor(android.graphics.Color.parseColor(this))
}.getOrNull()

@Composable
internal fun LyricFrameRateRow(
    fps: Int,
    choose: (AodChoiceKind, List<String>, String, (String) -> Unit) -> Unit,
    onSelect: (Int) -> Unit
) {
    val kind = AodChoiceKind.LYRIC_FPS
    AodChoiceRow(kind, fps.toString()) {
        choose(kind, com.eza.hyperglow.customization.lyricFrameRates.map { it.toString() }, fps.toString()) {
            onSelect(it.toInt())
        }
    }
}

@Composable
internal fun AodChoiceRow(kind: AodChoiceKind, value: String, onClick: () -> Unit) {
    val context = LocalContext.current
    val colorSample = if (kind == AodChoiceKind.LYRIC_COLOR || kind == AodChoiceKind.METADATA_COLOR || kind == AodChoiceKind.CARD_COLOR) {
        resolveColorSample(value)
    } else null
    ArrowPreference(
        title = stringResource(kind.titleRes),
        summary = choiceDisplayLabel(context, kind, value),
        endActions = {
            if (colorSample != null) {
                Box(
                    Modifier
                        .padding(end = 8.dp)
                        .size(20.dp)
                        .clip(CircleShape)
                        .background(colorSample)
                )
            }
        },
        onClick = onClick
    )
}

@Composable
internal fun TextSizePreference(
    title: String,
    percent: Int,
    maxPercent: Int = MAX_LYRIC_TEXT_SIZE_PERCENT,
    onDecrease: () -> Unit,
    onIncrease: () -> Unit
) {
    BasicComponent(
        title = title,
        endActions = {
            IconButton(
                onClick = onDecrease,
                enabled = percent > 50,
                backgroundColor = MiuixTheme.colorScheme.surfaceContainerHighest,
                cornerRadius = 24.dp,
                minHeight = 48.dp,
                minWidth = 48.dp
            ) {
                Icon(
                    LucideIcons.Minus,
                    contentDescription = stringResource(R.string.action_decrease)
                )
            }
            Spacer(Modifier.width(12.dp))
            Text(
                text = "$percent%",
                modifier = Modifier
                    .width(64.dp)
                    .align(Alignment.CenterVertically),
                color = MiuixTheme.colorScheme.primary,
                textAlign = TextAlign.Center
            )
            Spacer(Modifier.width(12.dp))
            IconButton(
                onClick = onIncrease,
                enabled = percent < maxPercent,
                backgroundColor = MiuixTheme.colorScheme.surfaceContainerHighest,
                cornerRadius = 24.dp,
                minHeight = 48.dp,
                minWidth = 48.dp
            ) {
                Icon(
                    LucideIcons.Plus,
                    contentDescription = stringResource(R.string.action_increase)
                )
            }
        }
    )
}

@Composable
internal fun SegmentedPreference(
    title: String,
    options: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    summary: String? = null,
    enabled: Boolean = true
) {
    BasicComponent(
        title = title,
        summary = summary,
        enabled = enabled,
        bottomAction = {
            val contentAlpha = if (enabled) 1f else 0.38f
            Row(
                modifier = Modifier
                    .padding(top = 10.dp)
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(MiuixTheme.colorScheme.surfaceContainerHighest.copy(alpha = contentAlpha))
                    .padding(4.dp)
                    .selectableGroup(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                options.forEachIndexed { index, label ->
                    val selected = index == selectedIndex
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(9.dp))
                            .background(
                                if (selected) {
                                    MiuixTheme.colorScheme.primary.copy(alpha = contentAlpha)
                                } else {
                                    ComposeColor.Transparent
                                }
                            )
                            .selectable(
                                selected = selected,
                                enabled = enabled,
                                role = Role.RadioButton,
                                onClick = { onSelect(index) }
                            )
                            .padding(vertical = 8.dp, horizontal = 6.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = label,
                            color = if (selected) {
                                MiuixTheme.colorScheme.onPrimary.copy(alpha = contentAlpha)
                            } else {
                                MiuixTheme.colorScheme.onSurfaceVariantSummary.copy(alpha = contentAlpha)
                            },
                            fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            textAlign = TextAlign.Center
                        )
                    }
                }
            }
        }
    )
}

@Composable
internal fun IntSliderPreference(
    title: String,
    value: Int,
    range: IntRange,
    step: Int,
    suffix: String = "",
    onValueChange: (Int) -> Unit
) {
    BasicComponent(
        title = title,
        summary = "${value.coerceIn(range)}$suffix",
        endActions = {
            Slider(
                value = value.coerceIn(range).toFloat(),
                onValueChange = { onValueChange(it.roundToInt().coerceIn(range)) },
                modifier = Modifier.width(150.dp),
                valueRange = range.first.toFloat()..range.last.toFloat(),
                steps = ((range.last - range.first) / step - 1).coerceAtLeast(0)
            )
        }
    )
}

@Composable
internal fun CanvasAnchorPreference(
    title: String,
    anchor: Float,
    onAnchorChange: (Float) -> Unit
) {
    BasicComponent(
        title = title,
        summary = "${(anchor * 100).roundToInt()}%",
        endActions = {
            Slider(
                value = anchor,
                onValueChange = onAnchorChange,
                modifier = Modifier.width(150.dp),
                valueRange = 0f..1f,
                steps = 19
            )
        }
    )
}

@Composable
internal fun PercentSliderPreference(
    title: String,
    percent: Int,
    range: IntRange,
    onPercentChange: (Int) -> Unit,
    step: Int = 5
) {
    BasicComponent(
        title = title,
        summary = "$percent%",
        endActions = {
            Slider(
                value = percent.toFloat(),
                onValueChange = { onPercentChange(it.roundToInt()) },
                modifier = Modifier.width(150.dp),
                valueRange = range.first.toFloat()..range.last.toFloat(),
                steps = (range.last - range.first) / step - 1
            )
        }
    )
}

internal fun effectiveTextSizePercent(profile: SurfaceProfile): Int = when (profile.textSize) {
    "small" -> 90
    "large" -> 120
    "xlarge" -> 150
    "custom" -> profile.textSizeCustom.coerceIn(50, MAX_LYRIC_TEXT_SIZE_PERCENT)
    else -> 100
}

internal fun choiceDisplayLabel(
    context: android.content.Context,
    kind: AodChoiceKind,
    value: String
): String = when (kind) {
    AodChoiceKind.POSITION -> context.getString(when (value) {
        "below_stock_clock" -> R.string.option_below_clock
        "above_media" -> R.string.option_above_media
        "below_media" -> R.string.option_below_media
        "screen_center" -> R.string.option_screen_center
        "screen_top_safe" -> R.string.option_top_safe_area
        "screen_bottom_safe" -> R.string.option_bottom_safe_area
        "custom_vertical_bias" -> R.string.option_custom_vertical_position
        else -> R.string.option_below_clock
    })
    AodChoiceKind.WIDTH ->
        value.toFloatOrNull()?.let { "${(it * 100).roundToInt()}%" } ?: value
    AodChoiceKind.VERTICAL_POSITION -> context.getString(when (value) {
        "0.25" -> R.string.option_upper
        "0.5", "0.50" -> R.string.option_center
        "0.75" -> R.string.option_lower
        else -> R.string.option_center
    })
    AodChoiceKind.OVERLAP -> context.getString(when (value) {
        "avoid" -> R.string.option_avoid_system_content
        "behind_system" -> R.string.option_allow_overlap
        "hide_optional" -> R.string.option_hide_extra_text
        "hide_scene" -> R.string.option_hide_lyrics_blocked
        else -> R.string.option_avoid_system_content
    })
    AodChoiceKind.ALIGNMENT -> context.getString(when (value) {
        "auto" -> R.string.option_automatic
        "start" -> R.string.option_start
        "center" -> R.string.option_center
        "end" -> R.string.option_end
        else -> R.string.option_automatic
    })
    AodChoiceKind.SONG_INFO_POSITION -> context.getString(
        if (value == "bottom") R.string.option_bottom else R.string.option_top
    )
    AodChoiceKind.SONG_INFO_LAYOUT -> context.getString(
        if (value == "single") R.string.option_song_info_single else R.string.option_song_info_stacked
    )
    AodChoiceKind.LYRIC_LINES -> if (value == "0") {
        context.getString(R.string.option_no_limit)
    } else {
        value
    }
    AodChoiceKind.FONT -> context.getString(when (value) {
        "noto" -> R.string.option_noto_sans
        "spotify" -> R.string.option_spotify_mix
        "apple" -> R.string.option_sf_pro_display
        else -> R.string.option_noto_sans
    })
    AodChoiceKind.TEXT_BRIGHTNESS -> context.getString(
        if (value == "dimmed") R.string.option_dimmed else R.string.option_default
    )
    AodChoiceKind.LINE_PROGRESS -> context.getString(when (value) {
        "None" -> R.string.option_none
        "Top to bottom" -> R.string.option_top_to_bottom
        "Left to right (main only)" -> R.string.option_left_to_right
        "Left to right (whole block)" -> R.string.option_left_to_right_all
        else -> R.string.option_none
    })
    AodChoiceKind.TRANSITION_SPEED -> context.getString(when (value) {
        "200" -> R.string.option_fast
        "500" -> R.string.option_slow
        else -> R.string.option_normal
    })
    AodChoiceKind.SECONDARY_TEXT -> context.getString(when (value) {
        "Transliteration" -> R.string.option_transliteration
        "Translation" -> R.string.option_translation
        "Both" -> R.string.option_both
        else -> R.string.option_main_only
    })
    AodChoiceKind.LONG_LINES -> context.getString(
        if (value == "Clip") R.string.option_clip else R.string.option_wrap
    )
    AodChoiceKind.TEXT_WEIGHT -> context.getString(when (value) {
        "Regular" -> R.string.option_regular
        "Bold" -> R.string.option_bold
        else -> R.string.option_medium
    })
    AodChoiceKind.LYRIC_FPS -> if (value == "0") context.getString(R.string.option_default)
        else context.getString(R.string.lyric_fps_value, value.toInt())
    AodChoiceKind.WORD_ANIMATION -> context.getString(
        if (value == "Minimal") R.string.option_minimal else R.string.option_gradient
    )
    AodChoiceKind.GLOW -> context.getString(
        if (value == "On") R.string.option_on else R.string.option_off
    )
    AodChoiceKind.CANVAS_ORIENTATION,
    AodChoiceKind.ROTATION_SETTLE -> aodCanvasChoiceLabel(context, kind, value)
    AodChoiceKind.LYRIC_COLOR,
    AodChoiceKind.METADATA_COLOR,
    AodChoiceKind.CARD_COLOR -> if (value.startsWith("#")) value else context.getString(when (value) {
        "dimmed" -> R.string.option_dimmed
        "white" -> R.string.option_white
        "lavender" -> R.string.option_lavender
        "mint" -> R.string.option_mint
        "custom" -> R.string.option_custom
        "charcoal" -> R.string.option_charcoal
        "deep_purple" -> R.string.option_deep_purple
        "black" -> R.string.option_black
        else -> if (value.startsWith("#")) R.string.option_custom else R.string.option_default
    })
}

internal enum class AodChoiceKind(@param:StringRes val titleRes: Int) {
    POSITION(R.string.choice_position),
    WIDTH(R.string.choice_width),
    VERTICAL_POSITION(R.string.choice_vertical_position),
    OVERLAP(R.string.choice_overlap_handling),
    ALIGNMENT(R.string.choice_alignment),
    SECONDARY_TEXT(R.string.choice_secondary_text),
    LONG_LINES(R.string.choice_long_lines),
    LYRIC_LINES(R.string.choice_lyric_lines),
    SONG_INFO_POSITION(R.string.choice_song_info_position),
    SONG_INFO_LAYOUT(R.string.choice_song_info_layout),
    TEXT_WEIGHT(R.string.choice_text_weight),
    FONT(R.string.choice_font),
    LYRIC_FPS(R.string.choice_lyric_fps),
    WORD_ANIMATION(R.string.choice_word_animation),
    GLOW(R.string.choice_glow),
    LINE_PROGRESS(R.string.choice_line_progress_effect),
    TEXT_BRIGHTNESS(R.string.choice_text_brightness),
    LYRIC_COLOR(R.string.choice_lyric_color),
    METADATA_COLOR(R.string.choice_metadata_color),
    CARD_COLOR(R.string.choice_card_color),
    CANVAS_ORIENTATION(R.string.setting_aod_rotation_mode),
    ROTATION_SETTLE(R.string.setting_rotation_settle),
    TRANSITION_SPEED(R.string.choice_scene_transition_speed)
}

internal fun aodCanvasChoiceLabel(context: android.content.Context, kind: AodChoiceKind, value: String): String = when (kind) {
    AodChoiceKind.CANVAS_ORIENTATION -> aodRotationModeLabel(context, value)
    AodChoiceKind.ROTATION_SETTLE -> rotationSettleLabel(context, value.toLongOrNull() ?: 1_000L)
    else -> value
}

internal data class AodChoice(
    val kind: AodChoiceKind,
    val values: List<String>,
    val current: String,
    val onSelect: (String) -> Unit
)

internal fun withMetadataVisible(profile: SurfaceProfile, visible: Boolean): SurfaceProfile {
    val widgets = profile.widgets.filterNot { it.type == "metadata" }.toMutableList()
    if (visible) {
        widgets += com.eza.hyperglow.customization.WidgetSpec(
            "metadata",
            optional = true
        )
    }
    return profile.copy(metadataVisible = visible, widgets = widgets)
}

internal val SEMANTIC_PALETTE_KEYS = setOf(
    "primaryText",
    "secondaryText",
    "metadataText",
    "sungText",
    "unsungText",
    "glow",
    "accent",
    "surfaceScrim"
)

internal val COLOR_CHOICES = listOf("default", "white", "lavender", "mint", "custom")
internal val CARD_COLOR_CHOICES = listOf("black", "charcoal", "deep_purple", "custom")

internal fun paletteChoice(palette: Map<String, String>, key: String): String =
    palette[key]?.takeIf { it.startsWith("#") || it == "dimmed" || it in COLOR_CHOICES } ?: "default"

internal fun SurfaceProfile.withPaletteColor(key: String, value: String): SurfaceProfile {
    val next = palette.toMutableMap()
    val keys = if (key == "primaryText") listOf("primaryText", "secondaryText", "sungText", "unsungText", "glow") else listOf(key)
    keys.forEach { if (value == "default") next.remove(it) else next[it] = value }
    return copy(palette = next)
}

internal fun palettePreset(name: String): Map<String, String> =
    if (name == "dimmed") SEMANTIC_PALETTE_KEYS.associateWith { "dimmed" } else emptyMap()

internal fun palettePresetName(palette: Map<String, String>): String =
    if (palette.isNotEmpty() && palette.values.all { it == "dimmed" }) "dimmed" else "default"
