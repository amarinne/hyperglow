package com.eza.hyperglow.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.eza.hyperglow.R
import com.eza.hyperglow.aod.AOD_ROTATION_MODE_AUTO
import com.eza.hyperglow.aod.AOD_ROTATION_MODE_LANDSCAPE
import com.eza.hyperglow.aod.AOD_ROTATION_MODE_LANDSCAPE_REVERSE
import com.eza.hyperglow.aod.AOD_ROTATION_MODE_PORTRAIT
import com.eza.hyperglow.aod.normalizeAodCanvasAnchor
import com.eza.hyperglow.aod.normalizeAodCanvasPaddingPercent
import com.eza.hyperglow.aod.normalizeAodLandscapeTextScale
import com.eza.hyperglow.aod.normalizeAodRotationMode
import com.eza.hyperglow.customization.SceneCompiler
import kotlin.math.roundToInt
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.TopAppBar
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.preference.RadioButtonPreference
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.window.WindowDialog

@Composable
internal fun AodCanvasInlineSettings(session: SettingsSession) {
    val context = LocalContext.current
    val config by session.config.collectAsState()
    var activeChoice by remember { mutableStateOf<AodChoice?>(null) }
    SmallTitle(text = stringResource(R.string.setting_aod_canvas))
    SettingsCard {
        AodChoiceRow(AodChoiceKind.CANVAS_ORIENTATION, config.aodRotationMode) {
            activeChoice = AodChoice(
                AodChoiceKind.CANVAS_ORIENTATION,
                AOD_ROTATION_MODES,
                config.aodRotationMode
            ) { value -> session.updateConfig { it.copy(aodRotationMode = normalizeAodRotationMode(value), aodRotateWithDevice = value == AOD_ROTATION_MODE_AUTO) } }
        }
        if (config.aodRotationMode == AOD_ROTATION_MODE_AUTO) {
            AodChoiceRow(AodChoiceKind.ROTATION_SETTLE, config.aodRotationSettleMs.toString()) {
                activeChoice = AodChoice(AodChoiceKind.ROTATION_SETTLE, ROTATION_SETTLE_OPTIONS.map(Long::toString), config.aodRotationSettleMs.toString()) { value -> session.updateConfig { it.copy(aodRotationSettleMs = value.toLong()) } }
            }
        }
        if (config.aodRotationMode != AOD_ROTATION_MODE_PORTRAIT) {
            PercentSliderPreference(title = stringResource(R.string.setting_landscape_text_size), percent = (config.aodLandscapeTextScale * 100).roundToInt(), range = 50..200, step = 5, onPercentChange = { value -> session.updateConfig { it.copy(aodLandscapeTextScale = normalizeAodLandscapeTextScale(value / 100f)) } })
        }
        val document by session.document.collectAsState()
        val aodProfile = document.profiles[SceneCompiler.SURFACE_AOD] ?: SceneCompiler.safeAodProfile()
        SmallTitle(text = stringResource(R.string.section_canvas_size))
        PercentSliderPreference(title = stringResource(R.string.choice_width), percent = (aodProfile.widthFraction * 100).roundToInt(), range = 40..100, step = 1,
            onPercentChange = { value -> session.updateSelectedProfile(SceneCompiler.SURFACE_AOD) { it.copy(widthFraction = value / 100f) } })
        PercentSliderPreference(title = stringResource(R.string.choice_height), percent = (aodProfile.maxHeightFraction * 100).roundToInt(), range = 15..90, step = 1,
            onPercentChange = { value -> session.updateSelectedProfile(SceneCompiler.SURFACE_AOD) { it.copy(maxHeightFraction = value / 100f) } })
        SmallTitle(text = stringResource(R.string.section_canvas_position))
        CanvasAnchorPreference(stringResource(R.string.setting_canvas_anchor), config.aodCanvasAnchor) { value -> session.updateConfig { it.copy(aodCanvasAnchor = normalizeAodCanvasAnchor(value)) } }
        CanvasAnchorPreference(stringResource(R.string.setting_canvas_anchor_landscape), config.aodCanvasAnchorLandscape) { value -> session.updateConfig { it.copy(aodCanvasAnchorLandscape = normalizeAodCanvasAnchor(value)) } }
        SmallTitle(text = stringResource(R.string.section_canvas_padding))
        PercentSliderPreference(title = stringResource(R.string.setting_canvas_padding_portrait_x), percent = config.aodCanvasPaddingPortraitXPercent.roundToInt(), range = 0..20, step = 1, onPercentChange = { value -> session.updateConfig { it.copy(aodCanvasPaddingPortraitXPercent = normalizeAodCanvasPaddingPercent(value.toFloat())) } })
        PercentSliderPreference(title = stringResource(R.string.setting_canvas_padding_portrait_y), percent = config.aodCanvasPaddingPortraitYPercent.roundToInt(), range = 0..20, step = 1, onPercentChange = { value -> session.updateConfig { it.copy(aodCanvasPaddingPortraitYPercent = normalizeAodCanvasPaddingPercent(value.toFloat())) } })
        PercentSliderPreference(title = stringResource(R.string.setting_canvas_padding_landscape_x), percent = config.aodCanvasPaddingLandscapeXPercent.roundToInt(), range = 0..20, step = 1, onPercentChange = { value -> session.updateConfig { it.copy(aodCanvasPaddingLandscapeXPercent = normalizeAodCanvasPaddingPercent(value.toFloat())) } })
        PercentSliderPreference(title = stringResource(R.string.setting_canvas_padding_landscape_y), percent = config.aodCanvasPaddingLandscapeYPercent.roundToInt(), range = 0..20, step = 1, onPercentChange = { value -> session.updateConfig { it.copy(aodCanvasPaddingLandscapeYPercent = normalizeAodCanvasPaddingPercent(value.toFloat())) } })
    }
    activeChoice?.let { selected ->
        WindowDialog(title = stringResource(selected.kind.titleRes), show = true, onDismissRequest = { activeChoice = null }) {
            Column { selected.values.forEach { value -> RadioButtonPreference(aodCanvasChoiceLabel(context, selected.kind, value), selected.current == value, { selected.onSelect(value); activeChoice = null }) } }
        }
    }
}


@Composable
internal fun AodCanvasScreen(
    session: SettingsSession,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    var showRotationModeDialog by remember { mutableStateOf(false) }
    var showRotationSettleDialog by remember { mutableStateOf(false) }
    val config by session.config.collectAsState()
    val aodRotationMode = config.aodRotationMode
    val aodCanvasAnchor = config.aodCanvasAnchor
    val aodRotationSettleMs = config.aodRotationSettleMs
    val aodCanvasAnchorLandscape = config.aodCanvasAnchorLandscape
    val aodLandscapeTextScale = config.aodLandscapeTextScale
    val aodCanvasPaddingPortraitXPercent = config.aodCanvasPaddingPortraitXPercent
    val aodCanvasPaddingPortraitYPercent = config.aodCanvasPaddingPortraitYPercent
    val aodCanvasPaddingLandscapeXPercent = config.aodCanvasPaddingLandscapeXPercent
    val aodCanvasPaddingLandscapeYPercent = config.aodCanvasPaddingLandscapeYPercent

    BackHandler(
        enabled = !showRotationModeDialog && !showRotationSettleDialog,
        onBack = onBack
    )
    Scaffold(
        topBar = {
            TopAppBar(
                title = stringResource(R.string.setting_aod_canvas),
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            LucideIcons.ChevronLeft,
                            contentDescription = stringResource(R.string.action_back)
                        )
                    }
                }
            )
        }
    ) { innerPadding ->
        LazyColumn(
            contentPadding = PaddingValues(
                top = innerPadding.calculateTopPadding() + 12.dp,
                bottom = innerPadding.calculateBottomPadding() + 20.dp
            )
        ) {
            item { SmallTitle(text = stringResource(R.string.section_canvas_orientation)) }
            item {
                SettingsCard {
                    ArrowPreference(
                        title = stringResource(R.string.setting_aod_rotation_mode),
                        summary = aodRotationModeLabel(context, aodRotationMode),
                        onClick = { showRotationModeDialog = true }
                    )
                    if (aodRotationMode == AOD_ROTATION_MODE_AUTO) {
                        ArrowPreference(
                            title = stringResource(R.string.setting_rotation_settle),
                            summary = rotationSettleLabel(context, aodRotationSettleMs),
                            onClick = { showRotationSettleDialog = true }
                        )
                        PercentSliderPreference(
                            title = stringResource(
                                R.string.setting_landscape_text_size
                            ),
                            percent = (aodLandscapeTextScale * 100).roundToInt(),
                            range = 50..200,
                            onPercentChange = { percent ->
                                session.updateConfig {
                                    it.copy(
                                        aodLandscapeTextScale =
                                            normalizeAodLandscapeTextScale(
                                                percent / 100f
                                            )
                                    )
                                }
                            }
                        )
                    }
                }
            }
            item { SmallTitle(text = stringResource(R.string.section_canvas_position)) }
            item {
                SettingsCard {
                    CanvasAnchorPreference(
                        title = stringResource(R.string.setting_canvas_anchor),
                        anchor = aodCanvasAnchor,
                        onAnchorChange = { value ->
                            session.updateConfig {
                                it.copy(
                                    aodCanvasAnchor =
                                        normalizeAodCanvasAnchor(value)
                                )
                            }
                        }
                    )
                    CanvasAnchorPreference(
                        title = stringResource(
                            R.string.setting_canvas_anchor_landscape
                        ),
                        anchor = aodCanvasAnchorLandscape,
                        onAnchorChange = { value ->
                            session.updateConfig {
                                it.copy(
                                    aodCanvasAnchorLandscape =
                                        normalizeAodCanvasAnchor(value)
                                )
                            }
                        }
                    )
                }
            }
            item { SmallTitle(text = stringResource(R.string.section_canvas_padding)) }
            item {
                SettingsCard {
                    PercentSliderPreference(
                        title = stringResource(
                            R.string.setting_canvas_padding_portrait_x
                        ),
                        percent = aodCanvasPaddingPortraitXPercent.roundToInt(),
                        range = 0..20,
                        step = 1,
                        onPercentChange = { percent ->
                            session.updateConfig {
                                it.copy(
                                    aodCanvasPaddingPortraitXPercent =
                                        normalizeAodCanvasPaddingPercent(
                                            percent.toFloat()
                                        )
                                )
                            }
                        }
                    )
                    PercentSliderPreference(
                        title = stringResource(
                            R.string.setting_canvas_padding_portrait_y
                        ),
                        percent = aodCanvasPaddingPortraitYPercent.roundToInt(),
                        range = 0..20,
                        step = 1,
                        onPercentChange = { percent ->
                            session.updateConfig {
                                it.copy(
                                    aodCanvasPaddingPortraitYPercent =
                                        normalizeAodCanvasPaddingPercent(
                                            percent.toFloat()
                                        )
                                )
                            }
                        }
                    )
                    PercentSliderPreference(
                        title = stringResource(
                            R.string.setting_canvas_padding_landscape_x
                        ),
                        percent = aodCanvasPaddingLandscapeXPercent.roundToInt(),
                        range = 0..20,
                        step = 1,
                        onPercentChange = { percent ->
                            session.updateConfig {
                                it.copy(
                                    aodCanvasPaddingLandscapeXPercent =
                                        normalizeAodCanvasPaddingPercent(
                                            percent.toFloat()
                                        )
                                )
                            }
                        }
                    )
                    PercentSliderPreference(
                        title = stringResource(
                            R.string.setting_canvas_padding_landscape_y
                        ),
                        percent = aodCanvasPaddingLandscapeYPercent.roundToInt(),
                        range = 0..20,
                        step = 1,
                        onPercentChange = { percent ->
                            session.updateConfig {
                                it.copy(
                                    aodCanvasPaddingLandscapeYPercent =
                                        normalizeAodCanvasPaddingPercent(
                                            percent.toFloat()
                                        )
                                )
                            }
                        }
                    )
                }
            }
        }
    }

    if (showRotationModeDialog) {
        WindowDialog(
            title = stringResource(R.string.setting_aod_rotation_mode),
            summary = stringResource(R.string.summary_aod_rotation_mode),
            show = true,
            onDismissRequest = { showRotationModeDialog = false }
        ) {
            Column {
                AOD_ROTATION_MODES.forEach { value ->
                    RadioButtonPreference(
                        aodRotationModeLabel(context, value),
                        aodRotationMode == value,
                        {
                            session.updateConfig {
                                it.copy(
                                    aodRotationMode = normalizeAodRotationMode(value),
                                    aodRotateWithDevice = value == AOD_ROTATION_MODE_AUTO
                                )
                            }
                            showRotationModeDialog = false
                        }
                    )
                }
            }
        }
    }

    if (showRotationSettleDialog) {
        WindowDialog(
            title = stringResource(R.string.setting_rotation_settle),
            show = true,
            onDismissRequest = { showRotationSettleDialog = false }
        ) {
            Column {
                ROTATION_SETTLE_OPTIONS.forEach { value ->
                    RadioButtonPreference(
                        rotationSettleLabel(context, value),
                        aodRotationSettleMs == value,
                        {
                            session.updateConfig { it.copy(aodRotationSettleMs = value) }
                            showRotationSettleDialog = false
                        }
                    )
                }
            }
        }
    }
}

internal fun String.isStaticClockPlacement(): Boolean =
    this == "static_top" || this == "static_bottom"


internal fun burnInPatternLabel(context: android.content.Context, value: String): String =
    context.getString(
        when (value) {
            "static_top" -> R.string.pattern_keep_top
            "six_zone" -> R.string.pattern_six_positions
            "four_corner" -> R.string.pattern_four_corners
            "vertical_swap" -> R.string.pattern_top_bottom
            else -> R.string.pattern_keep_bottom
        }
    )

internal fun aodMovementLabel(
    context: android.content.Context,
    positionFollowing: Boolean,
    pattern: String
): String = if (positionFollowing) {
    burnInPatternLabel(context, pattern)
} else {
    context.getString(R.string.option_follow_xiaomi)
}

internal fun burnInIntervalLabel(context: android.content.Context, value: Long): String =
    context.getString(
        when (value) {
            30_000L -> R.string.duration_30_seconds
            120_000L -> R.string.duration_2_minutes
            300_000L -> R.string.duration_5_minutes
            else -> R.string.duration_1_minute
        }
    )

internal fun rotationSettleLabel(context: android.content.Context, value: Long): String =
    context.getString(
        when (value) {
            0L -> R.string.rotation_settle_instant
            500L -> R.string.rotation_settle_half_second
            2_000L -> R.string.rotation_settle_2_seconds
            5_000L -> R.string.duration_5_seconds
            10_000L -> R.string.duration_10_seconds
            else -> R.string.rotation_settle_1_second
        }
    )

internal val ROTATION_SETTLE_OPTIONS = listOf(0L, 500L, 1_000L, 2_000L, 5_000L, 10_000L)


internal fun aodRotationModeLabel(context: android.content.Context, value: String): String =
    context.getString(
        when (normalizeAodRotationMode(value)) {
            AOD_ROTATION_MODE_LANDSCAPE -> R.string.rotation_mode_landscape
            AOD_ROTATION_MODE_LANDSCAPE_REVERSE -> R.string.rotation_mode_landscape_reverse
            AOD_ROTATION_MODE_AUTO -> R.string.rotation_mode_auto
            else -> R.string.rotation_mode_portrait
        }
    )

internal val AOD_ROTATION_MODES = listOf(
    AOD_ROTATION_MODE_PORTRAIT,
    AOD_ROTATION_MODE_LANDSCAPE,
    AOD_ROTATION_MODE_LANDSCAPE_REVERSE,
    AOD_ROTATION_MODE_AUTO
)


internal val BURN_IN_PATTERNS = listOf(
    "static_top",
    "static_bottom",
    "six_zone",
    "four_corner",
    "vertical_swap"
)


internal val BURN_IN_INTERVALS = listOf(30_000L, 60_000L, 120_000L, 300_000L)
