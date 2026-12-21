package com.eza.hyperglow.ui

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.eza.hyperglow.R
import com.eza.hyperglow.aod.CustomizationRepository
import com.eza.hyperglow.customization.CustomizationDocument
import com.eza.hyperglow.customization.CustomizationEditorState
import com.eza.hyperglow.customization.MAX_LYRIC_TEXT_SIZE_PERCENT
import com.eza.hyperglow.customization.MAX_SONG_INFO_ARTIST_SIZE_PERCENT
import com.eza.hyperglow.customization.MIN_SONG_INFO_ARTIST_SIZE_PERCENT
import com.eza.hyperglow.customization.SceneCompiler
import com.eza.hyperglow.customization.SurfaceProfile
import com.eza.hyperglow.root.projection.LyricRuby
import com.eza.hyperglow.root.projection.LyricSnapshot
import com.eza.hyperglow.root.render.metadataWidgetHeightDp
import com.eza.hyperglow.root.surface.PlacementEngine
import com.eza.hyperglow.root.surface.PlacementEnvironment
import com.eza.hyperglow.root.surface.PlacementRect
import com.eza.hyperglow.root.surface.ResolvedPlacement
import com.eza.hyperglow.root.surface.WidgetMeasurement
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.TopAppBar
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.preference.RadioButtonPreference
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.window.WindowDialog

@Composable
internal fun LyricLayoutScreen(
    session: SettingsSession,
    initialSurface: String,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var activeChoice by remember { mutableStateOf<AodChoice?>(null) }
    var showResetDialog by remember { mutableStateOf(false) }
    val document by session.document.collectAsState()
    val config by session.config.collectAsState()
    // The in-memory document is the source of truth; the editor derives its state from it and
    // mutates it directly. Persistence is the session's debounced background flush.
    val editorState = CustomizationEditorState(document, initialSurface)
    val songChangeInfo = config.songChangeInfoEnabled
    val songIntroDurationMs = config.songIntroDurationMs

    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val raw = withContext(Dispatchers.IO) {
                runCatching {
                    context.contentResolver.openInputStream(uri)?.use { input ->
                        val bytes = input.readNBytes(SceneCompiler.MAX_CONFIG_BYTES + 1)
                        if (bytes.size > SceneCompiler.MAX_CONFIG_BYTES) {
                            error("Appearance file too large")
                        }
                        bytes.toString(Charsets.UTF_8)
                    } ?: error("Appearance file unavailable")
                }.getOrNull()
            }
            val canonicalized = raw?.let { text ->
                withContext(Dispatchers.Default) {
                    SceneCompiler.decodeDocument(text)?.let(
                        CustomizationRepository::canonicalizeDocument
                    )
                }
            }
            if (canonicalized == null) {
                Toast.makeText(
                    context,
                    context.getString(R.string.toast_appearance_invalid),
                    Toast.LENGTH_LONG
                ).show()
                return@launch
            }
            session.restore(session.config.value, canonicalized)
            // The persistFailures collector owns the failure toast; only success reports here.
            val persisted = session.flushNow()
            if (persisted) {
                Toast.makeText(
                    context,
                    context.getString(R.string.toast_appearance_imported),
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }
    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val written = withContext(Dispatchers.IO) {
                runCatching {
                    context.contentResolver.openOutputStream(uri)?.bufferedWriter()?.use {
                        it.write(SceneCompiler.json.encodeToString(session.document.value))
                    } ?: error("Appearance file unavailable")
                }.isSuccess
            }
            Toast.makeText(
                context,
                context.getString(
                    if (written) R.string.toast_appearance_exported
                    else R.string.toast_appearance_export_failed
                ),
                Toast.LENGTH_LONG
            ).show()
        }
    }

    BackHandler(enabled = activeChoice == null && !showResetDialog, onBack = onBack)

    fun updateSelected(updateProfile: (SurfaceProfile) -> SurfaceProfile) {
        // Memory-only; the debounced background flush persists and publishes.
        session.updateSelectedProfile(initialSurface, updateProfile)
    }

    LaunchedEffect(Unit) {
        session.disableLinkSurfaces()
    }

    fun openChoice(
        kind: AodChoiceKind,
        values: List<String>,
        current: String,
        onSelect: (String) -> Unit
    ) {
        activeChoice = AodChoice(kind, values, current, onSelect)
    }

    val selectedProfile = editorState.document.profiles[editorState.selectedSurface] ?: SurfaceProfile()

    Scaffold(
        topBar = {
            TopAppBar(
                title = if (editorState.selectedSurface == SceneCompiler.SURFACE_AOD) {
                    stringResource(R.string.title_aod_appearance)
                } else {
                    stringResource(R.string.title_lockscreen_appearance)
                },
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
            item { SmallTitle(text = stringResource(R.string.section_placement)) }
            item {
                SettingsCard {
                    AodChoiceRow(AodChoiceKind.POSITION, selectedProfile.anchor) {
                        val options = if (editorState.selectedSurface == SceneCompiler.SURFACE_AOD) {
                            listOf(
                                "below_stock_clock",
                                "screen_center",
                                "screen_top_safe",
                                "screen_bottom_safe",
                                "custom_vertical_bias"
                            )
                        } else {
                            listOf(
                                "below_stock_clock",
                                "above_media",
                                "below_media",
                                "screen_center",
                                "screen_top_safe",
                                "screen_bottom_safe",
                                "custom_vertical_bias"
                            )
                        }
                        openChoice(
                            AodChoiceKind.POSITION,
                            options,
                            selectedProfile.anchor
                        ) { value -> updateSelected { it.copy(anchor = value) } }
                    }
                    PercentSliderPreference(
                        title = stringResource(R.string.choice_width),
                        percent = (selectedProfile.widthFraction * 100).roundToInt(),
                        range = 40..100,
                        step = 1,
                        onPercentChange = { percent ->
                            updateSelected { it.copy(widthFraction = percent / 100f) }
                        }
                    )
                    if (selectedProfile.anchor == "custom_vertical_bias") {
                        CanvasAnchorPreference(
                            title = stringResource(R.string.choice_vertical_position),
                            anchor = selectedProfile.verticalBias,
                            onAnchorChange = { value -> updateSelected { it.copy(verticalBias = value) } }
                        )
                    }
                    AodChoiceRow(AodChoiceKind.OVERLAP, selectedProfile.collisionPolicy) {
                        openChoice(
                            AodChoiceKind.OVERLAP,
                            listOf("avoid", "behind_system", "hide_optional", "hide_scene"),
                            selectedProfile.collisionPolicy
                        ) { value -> updateSelected { it.copy(collisionPolicy = value) } }
                    }
                }
            }
            item { SmallTitle(text = stringResource(R.string.section_text_language)) }
            item {
                SettingsCard {
                    AodChoiceRow(AodChoiceKind.ALIGNMENT, selectedProfile.alignment) {
                        openChoice(
                            AodChoiceKind.ALIGNMENT,
                            listOf("auto", "start", "center", "end"),
                            selectedProfile.alignment
                        ) { value -> updateSelected { it.copy(alignment = value) } }
                    }
                    AodChoiceRow(AodChoiceKind.SECONDARY_TEXT, selectedProfile.secondaryMode) {
                        openChoice(
                            AodChoiceKind.SECONDARY_TEXT,
                            listOf("Main only", "Transliteration", "Translation", "Both"),
                            selectedProfile.secondaryMode
                        ) { value -> updateSelected { it.copy(secondaryMode = value) } }
                    }
                    if (selectedProfile.secondaryMode != "Main only") {
                        SwitchPreference(
                            selectedProfile.secondaryTextBright,
                            { bright -> updateSelected { it.copy(secondaryTextBright = bright) } },
                            stringResource(R.string.setting_bright_secondary_text)
                        )
                    }
                    SwitchPreference(
                        selectedProfile.duetEnabled,
                        { enabled -> updateSelected { it.copy(duetEnabled = enabled) } },
                        stringResource(R.string.setting_duet_display)
                    )
                    SwitchPreference(
                        selectedProfile.rubyVisible,
                        { visible -> updateSelected { it.copy(rubyVisible = visible) } },
                        stringResource(R.string.setting_show_furigana)
                    )
                    AodChoiceRow(AodChoiceKind.LONG_LINES, selectedProfile.overflow) {
                        openChoice(
                            AodChoiceKind.LONG_LINES,
                            listOf("Wrap", "Clip"),
                            selectedProfile.overflow
                        ) { value -> updateSelected { it.copy(overflow = value) } }
                    }
                    if (selectedProfile.overflow == "Wrap") {
                        AodChoiceRow(AodChoiceKind.LYRIC_LINES, selectedProfile.lyricLineLimit.toString()) {
                            openChoice(
                                AodChoiceKind.LYRIC_LINES,
                                listOf("1", "2", "3", "4", "5", "0"),
                                selectedProfile.lyricLineLimit.toString()
                            ) { value ->
                                updateSelected { it.copy(lyricLineLimit = value.toInt()) }
                            }
                        }
                    }
                    SwitchPreference(
                        selectedProfile.adaptiveSectioning,
                        { enabled -> updateSelected { it.copy(adaptiveSectioning = enabled) } },
                        stringResource(R.string.setting_keep_phrases_together)
                    )
                    SwitchPreference(
                        selectedProfile.metadataVisible,
                        { visible -> updateSelected { withMetadataVisible(it, visible) } },
                        stringResource(R.string.setting_show_song_info)
                    )
                    // Song-info layout also shapes the song-change intro, so
                    // it stays visible even when persistent song info is off.
                    AodChoiceRow(AodChoiceKind.SONG_INFO_LAYOUT, selectedProfile.metadataLayout) {
                        openChoice(
                            AodChoiceKind.SONG_INFO_LAYOUT,
                            listOf("stacked", "single"),
                            selectedProfile.metadataLayout
                        ) { value -> updateSelected { it.copy(metadataLayout = value) } }
                    }
                    // Artist size only shapes the stacked layout; single mode joins
                    // both pieces into one title-sized line.
                    if (selectedProfile.metadataLayout != "single") {
                        IntSliderPreference(
                            title = stringResource(R.string.setting_song_info_artist_size),
                            value = selectedProfile.metadataArtistSizePercent,
                            range = MIN_SONG_INFO_ARTIST_SIZE_PERCENT..MAX_SONG_INFO_ARTIST_SIZE_PERCENT,
                            step = 5,
                            suffix = "%",
                            onValueChange = { value ->
                                updateSelected { it.copy(metadataArtistSizePercent = value) }
                            }
                        )
                    }
                    SwitchPreference(
                        songChangeInfo,
                        { enabled ->
                            session.updateConfig {
                                it.copy(songChangeInfoEnabled = enabled)
                            }
                        },
                        stringResource(R.string.setting_song_change_info)
                    )
                    if (songChangeInfo) {
                        SongIntroDurationSlider(songIntroDurationMs) { value ->
                            session.updateConfig {
                                it.copy(songIntroDurationMs = value)
                            }
                        }
                    }
                    if (selectedProfile.metadataVisible) {
                        AodChoiceRow(AodChoiceKind.SONG_INFO_POSITION, selectedProfile.metadataAnchor) {
                            openChoice(
                                AodChoiceKind.SONG_INFO_POSITION,
                                listOf("top", "bottom"),
                                selectedProfile.metadataAnchor
                            ) { value -> updateSelected { it.copy(metadataAnchor = value) } }
                        }
                        TextSizePreference(
                            title = stringResource(R.string.setting_song_info_size),
                            percent = selectedProfile.metadataSizePercent.coerceIn(50, 200),
                            maxPercent = 200,
                            onDecrease = {
                                updateSelected {
                                    it.copy(
                                        metadataSizePercent =
                                            (it.metadataSizePercent - 5).coerceIn(50, 200)
                                    )
                                }
                            },
                            onIncrease = {
                                updateSelected {
                                    it.copy(
                                        metadataSizePercent =
                                            (it.metadataSizePercent + 5).coerceIn(50, 200)
                                    )
                                }
                            }
                        )
                    }
                    AodChoiceRow(AodChoiceKind.TEXT_WEIGHT, selectedProfile.weight) {
                        openChoice(
                            AodChoiceKind.TEXT_WEIGHT,
                            listOf("Regular", "Medium", "Bold"),
                            selectedProfile.weight
                        ) { value -> updateSelected { it.copy(weight = value) } }
                    }
                        TextSizePreference(
                            title = stringResource(R.string.setting_lyric_size),
                            percent = effectiveTextSizePercent(selectedProfile),
                            maxPercent = MAX_LYRIC_TEXT_SIZE_PERCENT,
                        onDecrease = {
                            updateSelected {
                                it.copy(
                                    textSize = "custom",
                                        textSizeCustom = (effectiveTextSizePercent(it) - 5).coerceIn(50, MAX_LYRIC_TEXT_SIZE_PERCENT)
                                )
                            }
                        },
                        onIncrease = {
                            updateSelected {
                                it.copy(
                                    textSize = "custom",
                                        textSizeCustom = (effectiveTextSizePercent(it) + 5).coerceIn(50, MAX_LYRIC_TEXT_SIZE_PERCENT)
                                )
                            }
                        }
                    )
                    AodChoiceRow(AodChoiceKind.FONT, selectedProfile.fontFamily) {
                        openChoice(
                            AodChoiceKind.FONT,
                            listOf("noto", "spotify", "apple"),
                            selectedProfile.fontFamily
                        ) { value -> updateSelected { it.copy(fontFamily = value) } }
                    }
                }
            }
            item { SmallTitle(text = stringResource(R.string.section_effects)) }
            item {
                SettingsCard {
                    LyricFrameRateRow(selectedProfile.lyricFps, ::openChoice) { fps ->
                        updateSelected { it.copy(lyricFps = fps) }
                    }
                    AodChoiceRow(AodChoiceKind.WORD_ANIMATION, selectedProfile.animation) {
                        openChoice(
                            AodChoiceKind.WORD_ANIMATION,
                            listOf("Minimal", "Gradient"),
                            selectedProfile.animation
                        ) { value -> updateSelected { it.copy(animation = value) } }
                    }
                    SwitchPreference(
                        selectedProfile.glow == "On",
                        { enabled ->
                            updateSelected { it.copy(glow = if (enabled) "On" else "Off") }
                        },
                        stringResource(R.string.choice_glow)
                    )
                    AodChoiceRow(AodChoiceKind.LINE_PROGRESS, selectedProfile.lineSyncFillMode) {
                        openChoice(
                            AodChoiceKind.LINE_PROGRESS,
                            listOf(
                                "None",
                                "Top to bottom",
                                "Left to right (main only)",
                                "Left to right (whole block)"
                            ),
                            selectedProfile.lineSyncFillMode
                        ) { value -> updateSelected { it.copy(lineSyncFillMode = value) } }
                    }
                    AodChoiceRow(AodChoiceKind.TEXT_BRIGHTNESS, palettePresetName(selectedProfile.palette)) {
                        openChoice(
                            AodChoiceKind.TEXT_BRIGHTNESS,
                            listOf("default", "dimmed"),
                            palettePresetName(selectedProfile.palette)
                        ) { value -> updateSelected { it.copy(palette = palettePreset(value)) } }
                    }
                    IntSliderPreference(
                        title = stringResource(R.string.choice_scene_transition_speed),
                        value = selectedProfile.transition.durationMs,
                        range = 150..600,
                        step = 10,
                        suffix = " ms",
                        onValueChange = { value ->
                            updateSelected {
                                it.copy(transition = it.transition.copy(durationMs = value))
                            }
                        }
                    )
                }
            }
            if (editorState.selectedSurface == SceneCompiler.SURFACE_LOCKSCREEN) {
                item { SmallTitle(text = stringResource(R.string.section_lockscreen_card)) }
                item {
                    SettingsCard {
                        SwitchPreference(
                            selectedProfile.backgroundStyle != "none",
                            { enabled ->
                                updateSelected {
                                    it.copy(backgroundStyle = if (enabled) "card" else "none")
                                }
                            },
                            stringResource(R.string.setting_show_lyric_card)
                        )
                        val progressEnabled = selectedProfile.widgets.any { it.type == "media_progress" }
                        SwitchPreference(
                            progressEnabled,
                            { enabled ->
                                updateSelected { profile ->
                                    val widgets = profile.widgets.filterNot {
                                        it.type == "media_progress"
                                    }.toMutableList()
                                    if (enabled) {
                                        widgets += com.eza.hyperglow.customization.WidgetSpec(
                                            "media_progress",
                                            optional = true
                                        )
                                    }
                                    profile.copy(widgets = widgets)
                                }
                            },
                            stringResource(R.string.setting_show_playback_progress)
                        )
                    }
                }
            }
            item { SmallTitle(text = stringResource(R.string.section_both_surfaces)) }
            item {
                Card(modifier = Modifier.padding(12.dp).fillMaxWidth()) {
                    Column {
                        ArrowPreference(
                            title = stringResource(R.string.action_import_appearance),
                            onClick = { importLauncher.launch(arrayOf("application/json", "text/plain")) }
                        )
                        ArrowPreference(
                            title = stringResource(R.string.action_export_appearance),
                            onClick = { exportLauncher.launch("hyperglow-profile.json") }
                        )
                        ArrowPreference(
                            title = stringResource(R.string.action_restore_surface_default),
                            onClick = { showResetDialog = true }
                        )
                    }
                }
            }
        }
    }

    activeChoice?.let { selected ->
        WindowDialog(
            title = stringResource(selected.kind.titleRes),
            show = true,
            onDismissRequest = { activeChoice = null }
        ) {
            Column {
                selected.values.forEach { value ->
                    RadioButtonPreference(
                        choiceDisplayLabel(context, selected.kind, value),
                        selected.current == value,
                        {
                            selected.onSelect(value)
                            activeChoice = null
                        }
                    )
                }
            }
        }
    }

    if (showResetDialog) {
        WindowDialog(
            title = stringResource(
                if (initialSurface == SceneCompiler.SURFACE_AOD) {
                    R.string.dialog_restore_aod_title
                } else {
                    R.string.dialog_restore_lockscreen_title
                }
            ),
            summary =
                stringResource(R.string.dialog_restore_surface_summary),
            show = true,
            onDismissRequest = { showResetDialog = false }
        ) {
            androidx.compose.foundation.layout.Row(modifier = Modifier.fillMaxWidth()) {
                TextButton(
                    text = stringResource(R.string.action_cancel),
                    modifier = Modifier.weight(1f),
                    onClick = { showResetDialog = false }
                )
                Spacer(Modifier.width(20.dp))
                TextButton(
                    text = stringResource(R.string.action_restore),
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.textButtonColorsPrimary(),
                    onClick = {
                        showResetDialog = false
                        // Optimistic in-memory reset; the failure event reports a rejected write
                        // and rolls the editor back to the persisted document.
                        session.resetSurface(initialSurface)
                        Toast.makeText(
                            context,
                            context.getString(R.string.toast_settings_restored),
                            Toast.LENGTH_LONG
                        ).show()
                    }
                )
            }
        }
    }
}

internal fun resolvePreviewPlacement(
    profile: com.eza.hyperglow.customization.CompiledSurfaceProfile,
    scenario: String,
    width: Float,
    height: Float
): ResolvedPlacement {
    val environment = previewEnvironment(scenario, width, height)
    val metadataHeight = if (profile.metadataVisible &&
        profile.widgets.any { it.type == "metadata" }
    ) {
        height * 0.10f *
            (metadataWidgetHeightDp(profile.metadataSizePercent) / metadataWidgetHeightDp(100))
    } else 0f
    val progressHeight = if (profile.widgets.any { it.type == "media_progress" }) {
        height * 0.05f
    } else {
        0f
    }
    val desiredHeight = height * profile.maxHeightFraction
    val minimumLyricHeight = height * 0.22f
    val measurements = profile.widgets.mapNotNull { widget ->
        when (widget.type) {
            "lyrics" -> WidgetMeasurement(
                widget,
                (desiredHeight - metadataHeight - progressHeight)
                    .coerceAtLeast(minimumLyricHeight)
            )
            "metadata" -> WidgetMeasurement(widget, metadataHeight)
            "media_progress" -> WidgetMeasurement(widget, progressHeight)
            else -> null
        }
    }
    return PlacementEngine.resolve(profile, environment, measurements, minimumLyricHeight)
}

internal fun previewEnvironment(
    scenario: String,
    width: Float,
    height: Float
): PlacementEnvironment = PlacementEnvironment(
    safeCanvas = PlacementRect(0f, 0f, width, height),
    stockClockBottom = when (scenario) {
        "Full AOD" -> height * 0.18f
        "Normal AOD", "FOD safe region" -> height * 0.34f
        else -> height * 0.26f
    },
    bottomReserveTop = when (scenario) {
        "FOD safe region" -> height * 0.70f
        else -> height * 0.90f
    },
    notificationTop = if (scenario == "Lockscreen · notifications") height * 0.62f else null
)

private fun previewSnapshot(scenario: String): LyricSnapshot = LyricSnapshot(
    revision = 1,
    trackGeneration = 1,
    updatedAtElapsedMs = android.os.SystemClock.elapsedRealtime(),
    visible = true,
    original = if (scenario == "Long/ruby/translated") {
        "これは長いレイアウト検証用の歌詞テキスト"
    } else {
        "今夜も眠れない"
    },
    romanized = "kon'ya mo nemurenai",
    translated = "I cannot sleep tonight",
    metadata = "Preview track · HyperGlow",
    lineLevelSync = true,
    lineStartMs = 0,
    lineEndMs = 4_000,
    durationMs = 180_000,
    positionMs = 1_800,
    sampledAtElapsedMs = android.os.SystemClock.elapsedRealtime(),
    words = emptyList(),
    ruby = if (scenario == "Long/ruby/translated") {
        listOf(LyricRuby(0, 3, "kore wa"))
    } else {
        emptyList()
    }
)
