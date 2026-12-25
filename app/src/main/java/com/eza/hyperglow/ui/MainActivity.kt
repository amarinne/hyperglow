package com.eza.hyperglow.ui

import android.Manifest
import android.content.Intent
import android.app.LocaleManager
import android.content.Context
import android.content.res.Configuration
import android.database.ContentObserver
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.LocaleList
import android.os.Looper
import android.provider.Settings
import android.widget.Toast
import androidx.annotation.StringRes
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color as ComposeColor
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.eza.hyperglow.BuildConfig
import com.eza.hyperglow.R
import com.eza.hyperglow.logging.AppLog
import com.eza.hyperglow.logging.DiagnosticLoggingPreferences
import com.eza.hyperglow.root.utils.ShellUtils
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.eza.hyperglow.aod.AOD_ROTATION_MODE_AUTO
import com.eza.hyperglow.aod.AOD_ROTATION_MODE_LANDSCAPE
import com.eza.hyperglow.aod.AOD_ROTATION_MODE_LANDSCAPE_REVERSE
import com.eza.hyperglow.aod.AOD_ROTATION_MODE_PORTRAIT
import com.eza.hyperglow.aod.AodLyricBridgeService
import com.eza.hyperglow.aod.AodRenderPreferences
import com.eza.hyperglow.aod.NO_LYRICS_BEHAVIOR_KEEP
import com.eza.hyperglow.aod.NO_LYRICS_BEHAVIOR_MUSIC_INFO
import com.eza.hyperglow.aod.NO_LYRICS_BEHAVIOR_RESTORE_DEFAULT
import com.eza.hyperglow.aod.XiaomiCapabilityStore
import com.eza.hyperglow.aod.XiaomiRuntimeSupportState
import com.eza.hyperglow.aod.normalizeAodCanvasAnchor
import com.eza.hyperglow.aod.normalizeKeepAwakeDurationMs
import com.eza.hyperglow.aod.normalizeAodCanvasPaddingPercent
import com.eza.hyperglow.aod.normalizeAodLandscapeTextScale
import com.eza.hyperglow.aod.normalizeAodRotationMode
import com.eza.hyperglow.bridge.SpotifyBridgeAccess
import com.eza.hyperglow.customization.AodBrightnessMode
import com.eza.hyperglow.customization.CustomizationDocument
import com.eza.hyperglow.customization.CustomizationEditorState
import com.eza.hyperglow.aod.CustomizationRepository
import com.eza.hyperglow.customization.SceneCompiler
import com.eza.hyperglow.customization.SurfaceProfile
import com.eza.hyperglow.customization.MAX_LYRIC_TEXT_SIZE_PERCENT
import com.eza.hyperglow.customization.MIN_SONG_INFO_ARTIST_SIZE_PERCENT
import com.eza.hyperglow.customization.MAX_SONG_INFO_ARTIST_SIZE_PERCENT
import com.eza.hyperglow.root.render.metadataWidgetHeightDp
import com.eza.hyperglow.root.projection.LyricRuby
import com.eza.hyperglow.root.projection.LyricSnapshot
import com.eza.hyperglow.root.surface.PlacementEngine
import com.eza.hyperglow.update.UpdateAvailability
import com.eza.hyperglow.update.UpdateChecker
import com.eza.hyperglow.root.surface.PlacementEnvironment
import com.eza.hyperglow.root.surface.PlacementRect
import com.eza.hyperglow.root.surface.ResolvedPlacement
import com.eza.hyperglow.root.surface.WidgetMeasurement
import kotlin.math.roundToInt
import java.util.Locale
import kotlinx.serialization.encodeToString
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Slider
import top.yukonga.miuix.kmp.basic.FloatingNavigationBar
import top.yukonga.miuix.kmp.basic.FloatingNavigationBarItem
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
import top.yukonga.miuix.kmp.theme.ColorSchemeMode
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.ThemeController
import top.yukonga.miuix.kmp.window.WindowDialog

class MainActivity : ComponentActivity() {
    private lateinit var session: SettingsSession

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setBackgroundDrawable(ColorDrawable(Color.BLACK))
        enableEdgeToEdge()
        window.isNavigationBarContrastEnforced = false
        // Foreground retry for the bridge-service promotion: the application-level attempt usually
        // runs without a background-start window, while an activity in the foreground has one.
        runCatching {
            startForegroundService(Intent(this, AodLyricBridgeService::class.java))
        }.onFailure { error ->
            AppLog.w("MainActivity", "startForegroundService denied", error)
        }
        // One activity-owned state holder feeds both screens; it survives AnimatedContent swaps,
        // so no screen reads disk or capability stores during a transition.
        session = SettingsSession(
            initialConfig = AodRenderPreferences.read(this),
            initialDocument = CustomizationRepository.loadDocument(this),
            initialDiagnosticLogging = DiagnosticLoggingPreferences.read(this),
            initialCapabilityReport = XiaomiCapabilityStore.read(this),
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Default.limitedParallelism(1)),
            store = PreferenceSettingsStore(applicationContext),
            nowMs = { android.os.SystemClock.elapsedRealtime() }
        )
        setContent {
            val controller = remember { ThemeController(colorSchemeMode = ColorSchemeMode.System) }
            MiuixTheme(controller = controller) {
                // Startup component-enable and app-task reapplies land after the first frame,
                // off the UI thread; they are idempotent one-shots.
                LaunchedEffect(session) {
                    val config = session.config.value
                    withContext(Dispatchers.Default) {
                        applyHideLauncherIcon(applicationContext, config.hideLauncherIcon)
                        applyExcludeFromRecents(applicationContext, config.hideFromRecents)
                    }
                }
                // One collector above AnimatedContent: both screens exist briefly during a
                // transition and must not double-report the same failed flush.
                LaunchedEffect(session) {
                    session.persistFailures.collect { failure ->
                        Toast.makeText(
                            applicationContext,
                            getString(
                                when (failure) {
                                    SettingsPersistFailure.DOCUMENT ->
                                        R.string.toast_appearance_save_failed
                                    SettingsPersistFailure.CONFIG,
                                    SettingsPersistFailure.DIAGNOSTIC ->
                                        R.string.toast_setting_save_failed
                                }
                            ),
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }
                var selectedTabName by rememberSaveable {
                    mutableStateOf(SettingsTab.OVERVIEW.name)
                }
                var showReport by rememberSaveable { mutableStateOf(false) }
                if (showReport) {
                    DiagnosticsScreen(onBack = { showReport = false })
                } else {
                    HomeScreen(
                        session = session,
                        showRestartResult = ::showRestartResult,
                        selectedTabName = selectedTabName,
                        onSelectTab = { selectedTabName = it },
                        onOpenDiagnostics = { showReport = true }
                    )
                }
            }
        }
        installLongScreenshotProxy()
    }

    override fun onStart() {
        super.onStart()
        // Opening HyperGlow restores Spotify's implicit visibility grant if a package update
        // cleared it while the background process stayed alive.
        SpotifyBridgeAccess.registerPackageReceiver(this)
        SpotifyBridgeAccess.grant(this, reason = "activity_start")
    }

    override fun onDestroy() {
        // Pending debounced work must not publish after screen disposal.
        if (::session.isInitialized) session.dispose()
        super.onDestroy()
    }

    private fun showRestartResult(succeeded: Boolean) {
        Toast.makeText(
            this,
            getString(
                if (succeeded) R.string.toast_systemui_restarted
                else R.string.toast_systemui_restart_failed
            ),
            Toast.LENGTH_LONG
        ).show()
    }
}

/** Inline surface appearance controls. They stay under the surface gate. */
@Composable
private fun SurfaceAppearanceSettings(session: SettingsSession, surface: String) {
    val context = LocalContext.current
    var activeChoice by remember { mutableStateOf<AodChoice?>(null) }
    var customColorKey by remember { mutableStateOf<String?>(null) }
    var customColorText by remember { mutableStateOf("#FFFFFF") }
    val document by session.document.collectAsState()
    val profile = document.profiles[surface] ?: SurfaceProfile()
    val renderConfig by session.config.collectAsState()
    val isAod = surface == SceneCompiler.SURFACE_AOD

    fun update(update: (SurfaceProfile) -> SurfaceProfile) {
        session.updateSelectedProfile(surface, update)
    }
    fun choose(kind: AodChoiceKind, values: List<String>, current: String, onSelect: (String) -> Unit) {
        activeChoice = AodChoice(kind, values, current, onSelect)
    }
    fun chooseColor(kind: AodChoiceKind, key: String, current: String) {
        choose(kind, if (key == "cardColor") CARD_COLOR_CHOICES else COLOR_CHOICES, current) { value ->
            if (value == "custom") {
                activeChoice = null
                customColorKey = key
                customColorText = if (key == "cardColor") {
                    profile.cardColor.takeIf { it.startsWith("#") } ?: "#151519"
                } else {
                    profile.palette[key]?.takeIf { it.startsWith("#") } ?: "#FFFFFF"
                }
            } else {
                update { currentProfile ->
                    if (key == "cardColor") currentProfile.copy(cardColor = value)
                    else currentProfile.withPaletteColor(key, value)
                }
            }
        }
    }

    SmallTitle(text = stringResource(R.string.section_appearance))
    if (!isAod || !renderConfig.suppressStockAodContent) {
    SettingsCard {
        AodChoiceRow(AodChoiceKind.POSITION, profile.anchor) {
            val options = if (isAod) {
                listOf("below_stock_clock", "screen_center", "screen_top_safe", "screen_bottom_safe", "custom_vertical_bias")
            } else {
                listOf("below_stock_clock", "above_media", "below_media", "screen_center", "screen_top_safe", "screen_bottom_safe", "custom_vertical_bias")
            }
            choose(AodChoiceKind.POSITION, options, profile.anchor) { value -> update { it.copy(anchor = value) } }
        }
        PercentSliderPreference(title = stringResource(R.string.choice_width), percent = (profile.widthFraction * 100).roundToInt(), range = 40..100, step = 1, onPercentChange = { value -> update { it.copy(widthFraction = value / 100f) } })
        if (profile.anchor == "custom_vertical_bias") {
            CanvasAnchorPreference(stringResource(R.string.choice_vertical_position), profile.verticalBias) { value -> update { it.copy(verticalBias = value) } }
        }
        PercentSliderPreference(title = stringResource(R.string.choice_height), percent = (profile.maxHeightFraction * 100).roundToInt(), range = 15..(if (isAod) 90 else 80), step = 1, onPercentChange = { value -> update { it.copy(maxHeightFraction = value / 100f) } })
        if (!isAod) AodChoiceRow(AodChoiceKind.OVERLAP, profile.collisionPolicy) {
            choose(AodChoiceKind.OVERLAP, listOf("avoid", "hide_scene"), profile.collisionPolicy) { value -> update { it.copy(collisionPolicy = value) } }
        }
    }
    }
    SmallTitle(text = stringResource(R.string.section_text_language))
    SettingsCard {
        AodChoiceRow(AodChoiceKind.TEXT_WEIGHT, profile.weight) {
            choose(AodChoiceKind.TEXT_WEIGHT, listOf("Regular", "Medium", "Bold"), profile.weight) { value -> update { it.copy(weight = value) } }
        }
        TextSizePreference(
            title = stringResource(R.string.setting_lyric_size),
            percent = effectiveTextSizePercent(profile),
            maxPercent = MAX_LYRIC_TEXT_SIZE_PERCENT,
            onDecrease = { update { it.copy(textSize = "custom", textSizeCustom = (effectiveTextSizePercent(it) - 5).coerceIn(50, MAX_LYRIC_TEXT_SIZE_PERCENT)) } },
            onIncrease = { update { it.copy(textSize = "custom", textSizeCustom = (effectiveTextSizePercent(it) + 5).coerceIn(50, MAX_LYRIC_TEXT_SIZE_PERCENT)) } }
        )
        AodChoiceRow(AodChoiceKind.FONT, profile.fontFamily) {
            choose(AodChoiceKind.FONT, listOf("noto", "spotify", "apple"), profile.fontFamily) { value -> update { it.copy(fontFamily = value) } }
        }
        AodChoiceRow(AodChoiceKind.ALIGNMENT, profile.alignment) {
            choose(AodChoiceKind.ALIGNMENT, listOf("auto", "start", "center", "end"), profile.alignment) { value -> update { it.copy(alignment = value) } }
        }
        AodChoiceRow(AodChoiceKind.SECONDARY_TEXT, profile.secondaryMode) {
            choose(AodChoiceKind.SECONDARY_TEXT, listOf("Main only", "Transliteration", "Translation", "Both"), profile.secondaryMode) { value -> update { it.copy(secondaryMode = value) } }
        }
        if (profile.secondaryMode != "Main only") {
            SwitchPreference(profile.secondaryTextBright, { value -> update { it.copy(secondaryTextBright = value) } }, stringResource(R.string.setting_bright_secondary_text))
        }
        if (isAod) SwitchPreference(profile.duetEnabled, { value -> update { it.copy(duetEnabled = value) } }, stringResource(R.string.setting_duet_display))
        SwitchPreference(profile.rubyVisible, { value -> update { it.copy(rubyVisible = value) } }, stringResource(R.string.setting_show_furigana))
        AodChoiceRow(AodChoiceKind.LONG_LINES, profile.overflow) {
            choose(AodChoiceKind.LONG_LINES, listOf("Wrap", "Clip"), profile.overflow) { value -> update { it.copy(overflow = value) } }
        }
        if (profile.overflow == "Wrap") {
            AodChoiceRow(AodChoiceKind.LYRIC_LINES, profile.lyricLineLimit.toString()) {
                choose(AodChoiceKind.LYRIC_LINES, listOf("1", "2", "3", "4", "5", "0"), profile.lyricLineLimit.toString()) { value -> update { it.copy(lyricLineLimit = value.toInt()) } }
            }
            SwitchPreference(profile.adaptiveSectioning, { value -> update { it.copy(adaptiveSectioning = value) } }, stringResource(R.string.setting_keep_phrases_together))
        }
    }
    SmallTitle(text = stringResource(R.string.section_song_information))
    SettingsCard {
        if (isAod) SwitchPreference(renderConfig.songChangeInfoEnabled, { value -> session.updateConfig { it.copy(songChangeInfoEnabled = value) } }, stringResource(R.string.setting_song_change_info))
        if (isAod && renderConfig.songChangeInfoEnabled) {
            SongIntroDurationSlider(renderConfig.songIntroDurationMs) { value ->
                session.updateConfig { it.copy(songIntroDurationMs = value) }
            }
        }
        SwitchPreference(profile.metadataVisible, { value -> update { withMetadataVisible(it, value) } }, stringResource(R.string.setting_show_song_info))
        // Song-info layout also shapes the song-change intro, so it stays
        // visible even when persistent song info is off.
        AodChoiceRow(AodChoiceKind.SONG_INFO_LAYOUT, profile.metadataLayout) {
            choose(AodChoiceKind.SONG_INFO_LAYOUT, listOf("stacked", "single"), profile.metadataLayout) { value -> update { it.copy(metadataLayout = value) } }
        }
        // Artist size only shapes the stacked layout; single mode joins both pieces
        // into one title-sized line, so there is nothing for it to scale.
        if (profile.metadataLayout != "single") {
            IntSliderPreference(
                title = stringResource(R.string.setting_song_info_artist_size),
                value = profile.metadataArtistSizePercent,
                range = MIN_SONG_INFO_ARTIST_SIZE_PERCENT..MAX_SONG_INFO_ARTIST_SIZE_PERCENT,
                step = 5,
                suffix = "%",
                onValueChange = { value -> update { it.copy(metadataArtistSizePercent = value) } }
            )
        }
        if (profile.metadataVisible) {
            AodChoiceRow(AodChoiceKind.SONG_INFO_POSITION, profile.metadataAnchor) {
                choose(AodChoiceKind.SONG_INFO_POSITION, listOf("top", "bottom"), profile.metadataAnchor) { value -> update { it.copy(metadataAnchor = value) } }
            }
            TextSizePreference(
                title = stringResource(R.string.setting_song_info_size),
                percent = profile.metadataSizePercent.coerceIn(50, 200),
                maxPercent = 200,
                onDecrease = { update { it.copy(metadataSizePercent = (it.metadataSizePercent - 5).coerceIn(50, 200)) } },
                onIncrease = { update { it.copy(metadataSizePercent = (it.metadataSizePercent + 5).coerceIn(50, 200)) } }
            )
        }

    }
    SmallTitle(text = stringResource(R.string.section_effects))
    SettingsCard {
        LyricFrameRateRow(profile.lyricFps, ::choose) { fps ->
            update { it.copy(lyricFps = fps) }
        }
        AodChoiceRow(AodChoiceKind.WORD_ANIMATION, profile.animation) {
            choose(AodChoiceKind.WORD_ANIMATION, listOf("Minimal", "Gradient"), profile.animation) { value -> update { it.copy(animation = value) } }
        }
        SwitchPreference(
            profile.glow == "On",
            { value -> update { it.copy(glow = if (value) "On" else "Off") } },
            stringResource(R.string.choice_glow)
        )
        AodChoiceRow(AodChoiceKind.LINE_PROGRESS, profile.lineSyncFillMode) {
            choose(AodChoiceKind.LINE_PROGRESS, listOf("None", "Top to bottom", "Left to right (main only)", "Left to right (whole block)"), profile.lineSyncFillMode) { value -> update { it.copy(lineSyncFillMode = value) } }
        }
        if (!isAod) IntSliderPreference(title = stringResource(R.string.choice_scene_transition_speed), value = profile.transition.durationMs, range = 150..600, step = 50, suffix = " ms", onValueChange = session::updateHandoffDuration)
    }
    SmallTitle(text = stringResource(R.string.section_colors))
    SettingsCard {
        AodChoiceRow(AodChoiceKind.LYRIC_COLOR, paletteChoice(profile.palette, "primaryText")) {
            chooseColor(AodChoiceKind.LYRIC_COLOR, "primaryText", paletteChoice(profile.palette, "primaryText"))
        }
        if (profile.metadataVisible) {
            AodChoiceRow(AodChoiceKind.METADATA_COLOR, paletteChoice(profile.palette, "metadataText")) {
                chooseColor(AodChoiceKind.METADATA_COLOR, "metadataText", paletteChoice(profile.palette, "metadataText"))
            }
        }
    }
    if (surface == SceneCompiler.SURFACE_LOCKSCREEN) {
        SmallTitle(text = stringResource(R.string.section_lockscreen_card))
        SettingsCard {
            val cardVisible = profile.backgroundStyle != "none"
            SwitchPreference(cardVisible, { value -> update { it.copy(backgroundStyle = if (value) "card" else "none") } }, stringResource(R.string.setting_show_lyric_card))
            if (cardVisible) {
                AodChoiceRow(AodChoiceKind.CARD_COLOR, profile.cardColor) {
                    chooseColor(AodChoiceKind.CARD_COLOR, "cardColor", profile.cardColor)
                }
                PercentSliderPreference(title = stringResource(R.string.setting_card_transparency), percent = ((1f - profile.cardAlpha) * 100).roundToInt().coerceIn(0, 100), range = 0..100, step = 5, onPercentChange = { value -> update { it.copy(cardAlpha = 1f - value / 100f) } })
            }
            val progressEnabled = profile.widgets.any { it.type == "media_progress" }
            SwitchPreference(progressEnabled, { value -> update { current ->
                val widgets = current.widgets.filterNot { it.type == "media_progress" }.toMutableList()
                if (value) widgets += com.eza.hyperglow.customization.WidgetSpec("media_progress", optional = true)
                current.copy(widgets = widgets)
            } }, stringResource(R.string.setting_show_playback_progress))
        }
    }
    customColorKey?.let { key ->
        WindowDialog(
            title = stringResource(R.string.setting_custom_color),
            show = true,
            onDismissRequest = { customColorKey = null }
        ) {
            Column(modifier = Modifier.padding(horizontal = 16.dp)) {
                ColorPicker(
                    initialHex = customColorText,
                    onColorChanged = { customColorText = it }
                )
                Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(32.dp).clip(CircleShape).background(customColorText.toComposeColorOrNull() ?: ComposeColor.Gray))
                    Spacer(Modifier.width(12.dp))
                    BasicTextField(
                        value = customColorText,
                        onValueChange = { customColorText = it.take(7) },
                        singleLine = true,
                        textStyle = androidx.compose.ui.text.TextStyle(color = MiuixTheme.colorScheme.onSurface),
                        cursorBrush = SolidColor(MiuixTheme.colorScheme.primary),
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(
                        text = stringResource(R.string.action_apply),
                        colors = ButtonDefaults.textButtonColorsPrimary(),
                        enabled = customColorText.matches(Regex("#[0-9a-fA-F]{6}")),
                        onClick = {
                            update { currentProfile ->
                                if (key == "cardColor") currentProfile.copy(cardColor = customColorText.uppercase(Locale.ROOT))
                                else currentProfile.withPaletteColor(key, customColorText.uppercase(Locale.ROOT))
                            }
                            customColorKey = null
                        }
                    )
                }
            }
        }
    }
    activeChoice?.let { selected ->
        WindowDialog(title = stringResource(selected.kind.titleRes), show = true, onDismissRequest = { activeChoice = null }) {
            Column {
                selected.values.forEach { value ->
                    if (selected.kind == AodChoiceKind.LYRIC_COLOR || selected.kind == AodChoiceKind.METADATA_COLOR || selected.kind == AodChoiceKind.CARD_COLOR) {
                        ColorChoiceRow(value, selected.current, selected.kind, context) { selected.onSelect(value); activeChoice = null }
                    } else RadioButtonPreference(choiceDisplayLabel(context, selected.kind, value), selected.current == value, { selected.onSelect(value); activeChoice = null })
                }
            }
        }
    }
}

@Composable
private fun HomeScreen(
    session: SettingsSession,
    showRestartResult: (Boolean) -> Unit,
    selectedTabName: String,
    onSelectTab: (String) -> Unit,
    onOpenDiagnostics: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var showRestartDialog by remember { mutableStateOf(false) }
    var showBurnInPatternDialog by remember { mutableStateOf(false) }
    var showBurnInIntervalDialog by remember { mutableStateOf(false) }
    var showPauseLingerDialog by remember { mutableStateOf(false) }
    var showNoLyricsDialog by remember { mutableStateOf(false) }
    var showKeepAwakeDurationDialog by remember { mutableStateOf(false) }
    var showCustomKeepAwakeDialog by remember { mutableStateOf(false) }
    var customKeepAwakeInput by remember { mutableStateOf("") }
    var showLanguageDialog by remember { mutableStateOf(false) }
    val selectedTab = SettingsTab.entries.firstOrNull { it.name == selectedTabName }
        ?: SettingsTab.OVERVIEW
    val selectedTabIndex = SettingsTab.entries.indexOf(selectedTab)
    val pagerState = rememberPagerState(initialPage = selectedTabIndex) {
        SettingsTab.entries.size
    }
    LaunchedEffect(pagerState.currentPage) {
        onSelectTab(SettingsTab.entries[pagerState.currentPage].name)
    }
    LaunchedEffect(selectedTabIndex) {
        if (!pagerState.isScrollInProgress && pagerState.currentPage != selectedTabIndex) {
            pagerState.animateScrollToPage(selectedTabIndex)
        }
    }
    var updateAvailability by remember {
        mutableStateOf<UpdateAvailability>(UpdateAvailability.Unknown)
    }
    LaunchedEffect(Unit) {
        updateAvailability = UpdateChecker().refresh(context)
    }
    val config by session.config.collectAsState()
    val document by session.document.collectAsState()
    val capabilityReport by session.capabilityReport.collectAsState()
    val diagnosticLogging by session.diagnosticLogging.collectAsState()
    DisposableEffect(session) {
        val capabilityPrefs = context.getSharedPreferences(XiaomiCapabilityStore.PREFS, 0)
        val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
            session.updateCapabilityReport(XiaomiCapabilityStore.read(context))
        }
        capabilityPrefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { capabilityPrefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    val aodEnabled = document.profiles[SceneCompiler.SURFACE_AOD]?.enabled
        ?: config.aodEnabled
    val lockscreenEnabled = document.profiles[SceneCompiler.SURFACE_LOCKSCREEN]?.enabled
        ?: config.lockscreenEnabled
    val keepAwake = config.keepAwake
    val keepAwakeUnsynced = config.keepAwakeUnsynced
    val keepAwakeDurationMs = config.keepAwakeDurationMs
    val lockscreenKeepAwake = config.lockscreenKeepAwake
    val raiseToAod = config.raiseToAod
    val suppressLockscreenEditorLongPress = config.suppressLockscreenEditorLongPress
    val positionFollowing = config.experimentalPositionFollowing
    val burnInPattern = config.burnInPattern
    val burnInIntervalMs = config.burnInIntervalMs
    val suppressStockAodContent = config.suppressStockAodContent
    val pauseLingerMs = config.pauseLingerMs
    val noLyricsBehavior = config.noLyricsBehavior
    val hideLauncherIcon = config.hideLauncherIcon
    val hideFromRecents = config.hideFromRecents
    val supportState = capabilityReport.supportState()
    val fullScreenAodActive = rememberFullScreenAodActive(context)
    val capabilityGates = resolveSurfaceCapabilityGates(capabilityReport, fullScreenAodActive)
    val aodSupported = capabilityGates.aodSurface
    val lockscreenSupported = capabilityGates.lockscreenHost
    val runtimeProfileAvailable = supportState == XiaomiRuntimeSupportState.AVAILABLE ||
        supportState == XiaomiRuntimeSupportState.VERIFIED_PROFILE ||
        supportState == XiaomiRuntimeSupportState.VERIFIED_PROFILE_MISSING_SYMBOLS ||
        supportState == XiaomiRuntimeSupportState.EXPERIMENTAL_ACTIVE
    val positionFollowingSupported = capabilityGates.aodPositionFollowing
    val raiseToAodSupported = capabilityGates.raiseToAod
    val lockscreenEditorGestureSupported = capabilityGates.lockscreenEditorGesture
    val aodLifetimeSupported = capabilityGates.aodLifetime
    val aodBrightnessEnabled = capabilityGates.aodBrightness
    val aodBrightnessBlockedByFullAod = capabilityGates.aodBrightnessBlockedByFullAod

    val configExportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        // File I/O stays off the UI thread; the toast reports after the write settles.
        scope.launch {
            val written = withContext(Dispatchers.IO) {
                runCatching {
                    context.contentResolver.openOutputStream(uri)?.bufferedWriter()?.use {
                        it.write(
                            ConfigBackupCodec.encode(
                                session.config.value,
                                session.document.value
                            )
                        )
                    } ?: error("Backup stream unavailable")
                }.isSuccess
            }
            Toast.makeText(
                context,
                context.getString(
                    if (written) R.string.toast_config_backup_exported
                    else R.string.toast_config_backup_write_failed
                ),
                Toast.LENGTH_LONG
            ).show()
        }
    }
    val configImportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val bytes = withContext(Dispatchers.IO) {
                runCatching {
                    context.contentResolver.openInputStream(uri)?.use { input ->
                        input.readNBytes(ConfigBackupCodec.MAX_BYTES + 1)
                    }
                }.getOrNull()
            }
            val result = bytes?.let(ConfigBackupCodec::decode)
                ?: ConfigBackupDecodeResult.Rejected(ConfigBackupRejection.MALFORMED)
            when (result) {
                is ConfigBackupDecodeResult.Success -> {
                    // Adopt optimistically in memory, persist synchronously, and let the failure
                    // event roll memory back if the stores reject the write; its collector owns
                    // the failure toast, and the store applies component/task state from the
                    // persisted snapshot, so only success is reported here.
                    session.restore(result.preferences, result.customizationDocument)
                    val persisted = session.flushNow()
                    if (persisted) {
                        Toast.makeText(
                            context,
                            context.getString(R.string.toast_config_backup_imported),
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }
                is ConfigBackupDecodeResult.Rejected -> showInvalidBackupToast(context)
            }
        }
    }

    Scaffold(
        topBar = { TopAppBar(title = stringResource(R.string.app_name)) },
        bottomBar = {
            FloatingNavigationBar {
                FloatingNavigationBarItem(
                    selected = pagerState.currentPage == SettingsTab.OVERVIEW.ordinal,
                    onClick = {
                        scope.launch { pagerState.animateScrollToPage(SettingsTab.OVERVIEW.ordinal) }
                    },
                    icon = LucideIcons.House,
                    label = stringResource(R.string.nav_overview)
                )
                FloatingNavigationBarItem(
                    selected = pagerState.currentPage == SettingsTab.LOCKSCREEN.ordinal,
                    onClick = {
                        scope.launch { pagerState.animateScrollToPage(SettingsTab.LOCKSCREEN.ordinal) }
                    },
                    icon = LucideIcons.Lock,
                    label = stringResource(R.string.nav_lockscreen)
                )
                FloatingNavigationBarItem(
                    selected = pagerState.currentPage == SettingsTab.AOD.ordinal,
                    onClick = {
                        scope.launch { pagerState.animateScrollToPage(SettingsTab.AOD.ordinal) }
                    },
                    icon = LucideIcons.MoonStar,
                    label = stringResource(R.string.nav_aod)
                )
                FloatingNavigationBarItem(
                    selected = pagerState.currentPage == SettingsTab.DIAGNOSTICS.ordinal,
                    onClick = {
                        scope.launch { pagerState.animateScrollToPage(SettingsTab.DIAGNOSTICS.ordinal) }
                    },
                    icon = LucideIcons.Info,
                    label = stringResource(R.string.nav_diagnostics)
                )
            }
        }
    ) { innerPadding ->
        HorizontalPager(
            state = pagerState,
            modifier = Modifier.fillMaxSize(),
            beyondViewportPageCount = 1,
            verticalAlignment = Alignment.Top
        ) { page ->
            LazyColumn(
                contentPadding = PaddingValues(
                    top = innerPadding.calculateTopPadding() + 12.dp,
                    bottom = innerPadding.calculateBottomPadding() + 20.dp
                )
            ) {
                when (SettingsTab.entries[page]) {
                SettingsTab.OVERVIEW -> {
                    item { SmallTitle(text = stringResource(R.string.section_runtime_status)) }
                    item { SettingsCard {
                        val source by com.eza.hyperglow.bridge.SpicyBridgeStore.state.collectAsState()
                        BasicComponent(title = stringResource(R.string.setting_source_connection),
                            summary = stringResource(if (source != null) R.string.status_source_connected else R.string.status_source_waiting))
                        BasicComponent(title = stringResource(R.string.setting_active_track),
                            summary = source?.let { "${it.title} · ${it.artist}" } ?: stringResource(R.string.status_no_track))
                        BasicComponent(title = stringResource(R.string.label_compatibility),
                            summary = supportStateLabel(context, supportState, capabilityReport.availableCapabilityCount, capabilityReport.totalCapabilityCount))
                    } }
                }

                SettingsTab.LOCKSCREEN -> {
                    item {
                        SurfaceSettingsPage(
                            session = session,
                            surface = SceneCompiler.SURFACE_LOCKSCREEN,
                            enabled = lockscreenEnabled,
                            supported = lockscreenSupported,
                            onEnabledChange = { enabled ->
                                if (lockscreenSupported) {
                                    session.updateSurfaceEnabled(SceneCompiler.SURFACE_LOCKSCREEN, enabled)
                                }
                            },
                            onRestoreDefaults = {
                                session.resetSurface(SceneCompiler.SURFACE_LOCKSCREEN)
                            },
                            behavior = {
                                SwitchPreference(
                                    lockscreenKeepAwake,
                                    { enabled ->
                                        session.updatePublishedConfig {
                                            it.copy(lockscreenKeepAwake = enabled)
                                        }
                                    },
                                    stringResource(R.string.setting_keep_lockscreen_awake),
                                    summary = stringResource(R.string.summary_keep_lockscreen_awake),
                                    enabled = lockscreenSupported
                                )
                                SwitchPreference(
                                    suppressLockscreenEditorLongPress,
                                    { enabled ->
                                        session.updatePublishedConfig {
                                            it.copy(suppressLockscreenEditorLongPress = enabled)
                                        }
                                    },
                                    stringResource(R.string.setting_block_lockscreen_customization),
                                    summary = if (lockscreenEditorGestureSupported) {
                                        stringResource(R.string.summary_block_lockscreen_customization)
                                    } else {
                                        stringResource(R.string.summary_unavailable_systemui_version)
                                    },
                                    enabled = lockscreenEditorGestureSupported
                                )

                            }
                        )
                    }
                }

                SettingsTab.AOD -> {
                    item {
                        SurfaceSettingsPage(
                            session = session,
                            surface = SceneCompiler.SURFACE_AOD,
                            enabled = aodEnabled,
                            supported = aodSupported,
                            onEnabledChange = { enabled ->
                                if (aodSupported) {
                                    session.updateSurfaceEnabled(SceneCompiler.SURFACE_AOD, enabled)
                                }
                            },
                            onRestoreDefaults = {
                                session.resetSurface(SceneCompiler.SURFACE_AOD)
                            },
                            behavior = {
                                SwitchPreference(
                                    keepAwake,
                                    { enabled -> session.updateConfig { it.copy(keepAwake = enabled) } },
                                    stringResource(R.string.setting_keep_aod_active),
                                    summary = if (aodLifetimeSupported) {
                                        stringResource(R.string.summary_keep_aod_active)
                                    } else {
                                        stringResource(R.string.summary_unavailable_systemui_profile)
                                    },
                                    enabled = aodLifetimeSupported
                                )
                                ArrowPreference(
                                    title = stringResource(R.string.setting_keep_aod_active_for),
                                    summary = keepAwakeDurationLabel(context, keepAwakeDurationMs),
                                    onClick = { showKeepAwakeDurationDialog = true },
                                    enabled = aodLifetimeSupported && keepAwake
                                )
                                SwitchPreference(
                                    keepAwakeUnsynced,
                                    { enabled -> session.updateConfig { it.copy(keepAwakeUnsynced = enabled) } },
                                    stringResource(R.string.setting_keep_aod_unsynced),
                                    enabled = aodLifetimeSupported && keepAwake
                                )
                                val brightnessModes = listOf(
                                    AodBrightnessMode.AUTO,
                                    AodBrightnessMode.LOW,
                                    AodBrightnessMode.HIGH
                                )
                                SegmentedPreference(
                                    title = stringResource(R.string.setting_aod_brightness),
                                    options = listOf(
                                        stringResource(R.string.option_default),
                                        stringResource(R.string.option_aod_brightness_low),
                                        stringResource(R.string.option_aod_brightness_high)
                                    ),
                                    selectedIndex = brightnessModes.indexOf(config.aodBrightnessMode)
                                        .coerceAtLeast(0),
                                    onSelect = { index ->
                                        val selected = brightnessModes[index]
                                        session.updatePublishedConfig {
                                            it.copy(aodBrightnessMode = selected)
                                        }
                                    },
                                    summary = when {
                                        aodBrightnessBlockedByFullAod ->
                                            stringResource(R.string.summary_aod_brightness_full_aod)
                                        !aodBrightnessEnabled ->
                                            stringResource(R.string.summary_unavailable_systemui_profile)
                                        else -> null
                                    },
                                    enabled = aodBrightnessEnabled
                                )
                                SwitchPreference(
                                    raiseToAod,
                                    { enabled ->
                                        session.updatePublishedConfig { it.copy(raiseToAod = enabled) }
                                    },
                                    stringResource(R.string.setting_raise_to_aod),
                                    enabled = raiseToAodSupported
                                )
                                SwitchPreference(
                                    suppressStockAodContent,
                                    { enabled -> session.updateConfig { it.copy(suppressStockAodContent = enabled) } },
                                    stringResource(R.string.setting_hide_stock_aod_content),
                                    enabled = aodSupported
                                )
                                if (!suppressStockAodContent) {
                                    ArrowPreference(
                                        title = stringResource(R.string.setting_aod_clock_image),
                                        summary = if (positionFollowingSupported) {
                                            aodMovementLabel(context, positionFollowing, burnInPattern)
                                        } else {
                                            stringResource(R.string.summary_aod_placement_unsupported)
                                        },
                                        onClick = { if (positionFollowingSupported) showBurnInPatternDialog = true },
                                        enabled = aodSupported && positionFollowingSupported
                                    )
                                }
                                if (capabilityGates.usesMovementInterval(
                                        suppressStockAodContent,
                                        positionFollowing,
                                        burnInPattern
                                    )
                                ) {
                                    ArrowPreference(
                                        title = stringResource(R.string.setting_movement_interval),
                                        summary = burnInIntervalLabel(context, burnInIntervalMs),
                                        onClick = { showBurnInIntervalDialog = true }
                                    )
                                }
                            }
                        )
                    }
                }

                SettingsTab.DIAGNOSTICS -> {
                    (updateAvailability as? UpdateAvailability.UpdateAvailable)?.let { available ->
                        item { SettingsCard { ArrowPreference(
                            title = stringResource(R.string.update_available_title),
                            summary = stringResource(R.string.update_available_summary, available.latest.versionName, BuildConfig.VERSION_NAME),
                            onClick = { openExternalUrl(context, GITHUB_RELEASES_URL) }
                        ) } }
                    }

                    item { SmallTitle(text = stringResource(R.string.section_language)) }
                    item { SettingsCard {
                        ArrowPreference(
                            title = englishInterfaceLanguageLabel(context),
                            summary = uiLanguageLabel(context, currentUiLanguage(context)),
                            onClick = { showLanguageDialog = true },
                            startAction = { Icon(LucideIcons.Globe, contentDescription = null) }
                        )
                    } }
                    item { SmallTitle(text = stringResource(R.string.section_runtime_status)) }
                    item { SettingsCard {
                        SwitchPreference(
                            diagnosticLogging,
                            { enabled -> session.setDiagnosticLogging(enabled) },
                            stringResource(R.string.label_diagnostic_logging),
                            summary = if (BuildConfig.TRACE_LOGGING_AVAILABLE) stringResource(R.string.summary_diagnostic_logging_available) else stringResource(R.string.summary_diagnostic_logging_unavailable),
                            enabled = BuildConfig.TRACE_LOGGING_AVAILABLE
                        )
                        ArrowPreference(
                            title = stringResource(R.string.action_restart_systemui),
                            onClick = { showRestartDialog = true },
                            startAction = { Icon(LucideIcons.RefreshCw, contentDescription = null) }
                        )
                    } }
                    item { Spacer(Modifier.height(12.dp)) }
                    item { SettingsCard {
                        ArrowPreference(title = stringResource(R.string.action_report_problem), onClick = onOpenDiagnostics)
                        BasicComponent(
                            title = stringResource(R.string.label_systemui_aod),
                            summary = "${capabilityReport.systemUiVersion} / ${capabilityReport.aodVersion}",
                            startAction = { Icon(LucideIcons.Info, contentDescription = null) }
                        )
                    } }
                    item { SmallTitle(text = stringResource(R.string.section_playback_behavior)) }
                    item { SettingsCard {
                        ArrowPreference(
                            title = stringResource(R.string.setting_after_spotify_pauses),
                            summary = pauseLingerLabel(context, pauseLingerMs) + " · " + stringResource(R.string.summary_shared_surfaces),
                            onClick = { showPauseLingerDialog = true },
                            enabled = runtimeProfileAvailable && (aodSupported || lockscreenSupported),
                            startAction = { Icon(LucideIcons.Pause, contentDescription = null) }
                        )
                        ArrowPreference(
                            title = stringResource(R.string.setting_no_lyrics_behavior),
                            summary = noLyricsBehaviorLabel(context, noLyricsBehavior) + " · " + stringResource(R.string.summary_shared_surfaces),
                            onClick = { showNoLyricsDialog = true },
                            enabled = runtimeProfileAvailable && (aodSupported || lockscreenSupported)
                        )
                    } }
                    item { SmallTitle(text = stringResource(R.string.section_system_integration)) }
                    item { SettingsCard {
                        SwitchPreference(hideLauncherIcon, { value -> session.updateConfig { it.copy(hideLauncherIcon = value) } }, stringResource(R.string.setting_hide_launcher_icon))
                        SwitchPreference(hideFromRecents, { value -> session.updateConfig { it.copy(hideFromRecents = value) } }, stringResource(R.string.setting_hide_from_recents))
                        ArrowPreference(title = stringResource(R.string.action_open_root_manager), onClick = {
                            if (!openRootManager(context)) {
                                Toast.makeText(
                                    context,
                                    context.getString(R.string.toast_root_manager_not_found),
                                    Toast.LENGTH_LONG
                                ).show()
                            }
                        })
                        ArrowPreference(title = stringResource(R.string.action_export_config), onClick = { configExportLauncher.launch(CONFIG_BACKUP_FILE_NAME) })
                        ArrowPreference(title = stringResource(R.string.action_import_config), onClick = { configImportLauncher.launch(arrayOf("application/json")) })
                    } }
                    item { SmallTitle(text = stringResource(R.string.section_spotify_integration)) }
                    item { SettingsCard {
                        ArrowPreference(title = stringResource(R.string.action_download_spicy_ex), onClick = { openExternalUrl(context, SPICY_EX_GITHUB_URL) }, startAction = { Icon(LucideIcons.Download, contentDescription = null) })
                        ArrowPreference(title = stringResource(R.string.action_open_spotify), onClick = {
                            context.packageManager.getLaunchIntentForPackage("com.spotify.music")?.let(context::startActivity)
                                ?: Toast.makeText(context, context.getString(R.string.toast_spotify_not_installed), Toast.LENGTH_LONG).show()
                        })
                    } }
                    item { SmallTitle(text = stringResource(R.string.section_project)) }
                    item { SettingsCard {
                        BasicComponent(title = "HyperGlow", summary = "${BuildConfig.VERSION_NAME} · vC${BuildConfig.VERSION_CODE}")
                        ArrowPreference(title = stringResource(R.string.action_hyperglow_github), onClick = { openExternalUrl(context, GITHUB_URL) }, startAction = { Icon(LucideIcons.ExternalLink, contentDescription = null) })
                    } }
                }

                }
            }
        }
    }

    if (showLanguageDialog) {
        val currentLanguage = currentUiLanguage(context)
        WindowDialog(
            title = englishInterfaceLanguageLabel(context),
            summary = stringResource(R.string.dialog_language_summary),
            show = true,
            onDismissRequest = { showLanguageDialog = false }
        ) {
            Column {
                UiLanguage.entries.forEach { language ->
                    RadioButtonPreference(
                        uiLanguageLabel(context, language),
                        currentLanguage == language,
                        {
                            showLanguageDialog = false
                            setUiLanguage(context, language)
                        }
                    )
                }
            }
        }
    }

    if (showRestartDialog) {
        WindowDialog(
            title = stringResource(R.string.dialog_restart_systemui_title),
            summary =
                stringResource(R.string.dialog_restart_systemui_summary),
            show = true,
            onDismissRequest = { showRestartDialog = false }
        ) {
            androidx.compose.foundation.layout.Row(modifier = Modifier.fillMaxWidth()) {
                TextButton(
                    text = stringResource(R.string.action_cancel),
                    modifier = Modifier.weight(1f),
                    onClick = { showRestartDialog = false }
                )
                Spacer(Modifier.width(20.dp))
                TextButton(
                    text = stringResource(R.string.action_restart),
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.textButtonColorsPrimary(),
                    onClick = {
                        showRestartDialog = false
                        scope.launch { showRestartResult(ShellUtils.restartSystemUI()) }
                    }
                )
            }
        }
    }

    if (showBurnInPatternDialog) {
        WindowDialog(
            title = stringResource(R.string.setting_aod_clock_image),
            show = true,
            onDismissRequest = { showBurnInPatternDialog = false }
        ) {
            Column {
                RadioButtonPreference(
                    stringResource(R.string.option_follow_xiaomi),
                    !positionFollowing,
                    {
                        session.updateConfig {
                            it.copy(experimentalPositionFollowing = false)
                        }
                        showBurnInPatternDialog = false
                    }
                )
                BURN_IN_PATTERNS.forEach { value ->
                    RadioButtonPreference(
                        burnInPatternLabel(context, value),
                        positionFollowing && burnInPattern == value,
                        {
                            session.updateConfig {
                                it.copy(
                                    experimentalPositionFollowing = true,
                                    burnInPattern = value
                                )
                            }
                            showBurnInPatternDialog = false
                        }
                    )
                }
            }
        }
    }

    if (showPauseLingerDialog) {
        WindowDialog(
            title = stringResource(R.string.setting_after_spotify_pauses),
            summary = stringResource(R.string.dialog_pause_summary),
            show = true,
            onDismissRequest = { showPauseLingerDialog = false }
        ) {
            Column {
                PAUSE_LINGER_OPTIONS.forEach { value ->
                    RadioButtonPreference(
                        pauseLingerLabel(context, value),
                        pauseLingerMs == value,
                        {
                            session.updatePublishedConfig { it.copy(pauseLingerMs = value) }
                            showPauseLingerDialog = false
                        }
                    )
                }
            }
        }
    }

    if (showNoLyricsDialog) {
        WindowDialog(
            title = stringResource(R.string.setting_no_lyrics_behavior),
            show = true,
            onDismissRequest = { showNoLyricsDialog = false }
        ) {
            Column {
                NO_LYRICS_BEHAVIOR_OPTIONS.forEach { value ->
                    RadioButtonPreference(
                        noLyricsBehaviorLabel(context, value),
                        noLyricsBehavior == value,
                        {
                            session.updateConfig { it.copy(noLyricsBehavior = value) }
                            showNoLyricsDialog = false
                        }
                    )
                }
            }
        }
    }

    if (showKeepAwakeDurationDialog) {
        WindowDialog(
            title = stringResource(R.string.setting_keep_aod_active_for),
            summary = stringResource(R.string.dialog_keep_aod_duration_summary),
            show = true,
            onDismissRequest = { showKeepAwakeDurationDialog = false }
        ) {
            Column {
                KEEP_AWAKE_DURATIONS.forEach { value ->
                    RadioButtonPreference(
                        keepAwakeDurationLabel(context, value),
                        keepAwakeDurationMs == value,
                        {
                            session.updatePublishedConfig {
                                it.copy(keepAwakeDurationMs = value)
                            }
                            showKeepAwakeDurationDialog = false
                        }
                    )
                }
                val isCustomDuration = keepAwakeDurationMs > 0L && keepAwakeDurationMs !in KEEP_AWAKE_DURATIONS
                RadioButtonPreference(
                    title = if (isCustomDuration) {
                        stringResource(R.string.option_custom) + " · " + keepAwakeDurationLabel(context, keepAwakeDurationMs)
                    } else {
                        stringResource(R.string.option_custom)
                    },
                    selected = isCustomDuration,
                    onClick = {
                        customKeepAwakeInput = if (keepAwakeDurationMs > 0L) {
                            (keepAwakeDurationMs / 60_000L).toString()
                        } else {
                            ""
                        }
                        showKeepAwakeDurationDialog = false
                        showCustomKeepAwakeDialog = true
                    }
                )
            }
        }
    }

    if (showCustomKeepAwakeDialog) {
        val parsedMinutes = customKeepAwakeInput.trim().toLongOrNull()
        val validMinutes = parsedMinutes != null && parsedMinutes in 1L..1_440L
        WindowDialog(
            title = stringResource(R.string.dialog_custom_keep_aod_title),
            summary = stringResource(R.string.dialog_custom_keep_aod_summary),
            show = true,
            onDismissRequest = { showCustomKeepAwakeDialog = false }
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                BasicTextField(
                    value = customKeepAwakeInput,
                    onValueChange = { raw ->
                        customKeepAwakeInput = raw.filter(Char::isDigit).take(4)
                    },
                    singleLine = true,
                    textStyle = androidx.compose.ui.text.TextStyle(
                        color = MiuixTheme.colorScheme.onSurface,
                        fontSize = 15.sp
                    ),
                    cursorBrush = SolidColor(MiuixTheme.colorScheme.primary),
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(
                            MiuixTheme.colorScheme.secondaryContainer,
                            RoundedCornerShape(10.dp)
                        )
                        .padding(horizontal = 12.dp, vertical = 10.dp)
                )
                androidx.compose.foundation.layout.Row(modifier = Modifier.fillMaxWidth()) {
                    TextButton(
                        text = stringResource(R.string.action_cancel),
                        modifier = Modifier.weight(1f),
                        onClick = { showCustomKeepAwakeDialog = false }
                    )
                    Spacer(Modifier.width(12.dp))
                    TextButton(
                        text = stringResource(R.string.action_apply),
                        modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.textButtonColorsPrimary(),
                        enabled = validMinutes,
                        onClick = {
                            val minutes = parsedMinutes ?: return@TextButton
                            val normalized = normalizeKeepAwakeDurationMs(minutes * 60_000L)
                            session.updatePublishedConfig {
                                it.copy(keepAwakeDurationMs = normalized)
                            }
                            showCustomKeepAwakeDialog = false
                        }
                    )
                }
            }
        }
    }

    if (showBurnInIntervalDialog) {
        WindowDialog(
            title = stringResource(R.string.setting_movement_interval),
            show = true,
            onDismissRequest = { showBurnInIntervalDialog = false }
        ) {
            Column {
                BURN_IN_INTERVALS.forEach { value ->
                    RadioButtonPreference(
                        burnInIntervalLabel(context, value),
                        burnInIntervalMs == value,
                        {
                            session.updateConfig { it.copy(burnInIntervalMs = value) }
                            showBurnInIntervalDialog = false
                        }
                    )
                }
            }
        }
    }

}

@Composable
private fun SurfaceSettingsPage(
    session: SettingsSession,
    surface: String,
    enabled: Boolean,
    supported: Boolean,
    onEnabledChange: (Boolean) -> Unit,
    onRestoreDefaults: () -> Unit,
    behavior: @Composable () -> Unit
) {
    val isAod = surface == SceneCompiler.SURFACE_AOD
    var confirmRestore by remember { mutableStateOf(false) }
    if (confirmRestore) {
        WindowDialog(title = stringResource(if (isAod) R.string.dialog_restore_aod_title else R.string.dialog_restore_lockscreen_title),
            show = true, onDismissRequest = { confirmRestore = false }) {
            Row(modifier = Modifier.fillMaxWidth()) {
                TextButton(text = stringResource(R.string.action_cancel), modifier = Modifier.weight(1f), onClick = { confirmRestore = false })
                Spacer(Modifier.width(12.dp))
                TextButton(text = stringResource(R.string.action_restore_surface_defaults), modifier = Modifier.weight(1f), colors = ButtonDefaults.textButtonColorsPrimary(), onClick = { onRestoreDefaults(); confirmRestore = false })
            }
        }
    }
    Column(modifier = Modifier.fillMaxWidth()) {
        itemTitle(
            if (isAod) stringResource(R.string.surface_aod)
            else stringResource(R.string.surface_lockscreen)
        )
        SettingsCard {
            SwitchPreference(
                checked = enabled,
                onCheckedChange = onEnabledChange,
                title = if (isAod) {
                    stringResource(R.string.setting_show_aod)
                } else {
                    stringResource(R.string.setting_show_lockscreen)
                },
                summary = if (!supported) stringResource(if (isAod) R.string.summary_show_aod_unsupported else R.string.summary_show_lockscreen_unsupported) else null,
                enabled = supported,
                startAction = {
                    Icon(
                        if (isAod) LucideIcons.MoonStar else LucideIcons.Lock,
                        contentDescription = null
                    )
                }
            )
        }

        if (enabled) {
            SmallTitle(text = stringResource(if (isAod) R.string.section_aod_behavior else R.string.section_lockscreen_behavior))
            SettingsCard { behavior() }
            val surfaceConfig by session.config.collectAsState()
            if (isAod && surfaceConfig.suppressStockAodContent) AodCanvasInlineSettings(session)
            SurfaceAppearanceSettings(session = session, surface = surface)
            Spacer(Modifier.height(12.dp))
            SettingsCard {
                TextButton(
                    text = stringResource(R.string.action_restore_surface_defaults),
                    modifier = Modifier.fillMaxWidth(),
                    onClick = { confirmRestore = true }
                )
            }
        }
    }
}


private enum class SettingsTab {
    OVERVIEW,
    LOCKSCREEN,
    AOD,
    DIAGNOSTICS
}

private const val DIAGNOSTICS_DESTINATION = "__diagnostics__"
private const val AOD_CANVAS_DESTINATION = "__aod_canvas__"
private const val GITHUB_URL = "https://github.com/amarinne/hyperglow"
private const val CONFIG_BACKUP_FILE_NAME = "hyperglow-config-backup.json"
private const val GITHUB_RELEASES_URL = "https://github.com/amarinne/hyperglow/releases/latest"
private const val SPICY_EX_GITHUB_URL = "https://github.com/amarinne/spicy-ex/releases"

private fun currentUiLanguage(context: android.content.Context): UiLanguage {
    val tags = context.getSystemService(LocaleManager::class.java)
        ?.applicationLocales
        ?.toLanguageTags()
        .orEmpty()
    return resolveUiLanguage(tags)
}

private fun setUiLanguage(context: android.content.Context, language: UiLanguage) {
    context.getSystemService(LocaleManager::class.java)?.applicationLocales = when (language) {
        UiLanguage.SYSTEM -> LocaleList.getEmptyLocaleList()
        UiLanguage.ENGLISH -> LocaleList.forLanguageTags("en")
        UiLanguage.SIMPLIFIED_CHINESE -> LocaleList.forLanguageTags("zh-CN")
    }
}

private fun uiLanguageLabel(context: android.content.Context, language: UiLanguage): String =
    context.getString(
        when (language) {
            UiLanguage.SYSTEM -> R.string.language_system_default
            UiLanguage.ENGLISH -> R.string.language_english
            UiLanguage.SIMPLIFIED_CHINESE -> R.string.language_simplified_chinese
        }
    )

private fun englishInterfaceLanguageLabel(context: android.content.Context): String = runCatching {
    val configuration = Configuration(context.resources.configuration)
    configuration.setLocales(LocaleList(Locale.ENGLISH))
    context.createConfigurationContext(configuration)
        .getString(R.string.setting_interface_language)
}.getOrElse {
    context.getString(R.string.setting_interface_language)
}

private fun openExternalUrl(context: android.content.Context, url: String) {
    val opened = runCatching {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
    }.isSuccess
    if (!opened) {
        Toast.makeText(context, context.getString(R.string.toast_no_link_handler), Toast.LENGTH_LONG).show()
    }
}

private fun runtimeSurfaceSummary(
    context: android.content.Context,
    configured: Boolean,
    supported: Boolean,
    surfaceName: String
): String = when (resolveRuntimeSurfaceState(configured, supported)) {
    RuntimeSurfaceState.ENABLED -> context.getString(R.string.runtime_enabled)
    RuntimeSurfaceState.DISABLED -> context.getString(R.string.runtime_disabled)
    RuntimeSurfaceState.CONFIGURED_UNAVAILABLE ->
        context.getString(R.string.runtime_configured_unavailable, surfaceName)
    RuntimeSurfaceState.UNAVAILABLE -> context.getString(R.string.runtime_unavailable)
}

private fun supportStateLabel(
    context: android.content.Context,
    state: XiaomiRuntimeSupportState,
    availableCapabilities: Int,
    totalCapabilities: Int
): String = when (state) {
    // A build that runs is described by how much of it resolved, not by a confidence word.
    XiaomiRuntimeSupportState.AVAILABLE ->
        context.getString(R.string.status_available, availableCapabilities, totalCapabilities)
    else -> context.getString(
        when (state) {
            XiaomiRuntimeSupportState.NO_SYSTEM_UI_REPORT -> R.string.status_no_systemui_report
            XiaomiRuntimeSupportState.VERIFIED_PROFILE -> R.string.status_verified_profile
            XiaomiRuntimeSupportState.VERIFIED_PROFILE_MISSING_SYMBOLS ->
                R.string.status_verified_profile_missing_symbols
            XiaomiRuntimeSupportState.UNSUPPORTED_PROFILE -> R.string.status_unsupported_profile
            XiaomiRuntimeSupportState.EXPERIMENTAL_ELIGIBLE -> R.string.status_experimental_eligible
            else -> R.string.status_experimental_active
        }
    )
}


private fun pauseLingerLabel(context: android.content.Context, value: Long): String =
    context.getString(
        when (value) {
            0L -> R.string.duration_clear_immediately
            10_000L -> R.string.duration_10_seconds
            30_000L -> R.string.duration_30_seconds
            -1L -> R.string.duration_keep_indefinitely
            else -> R.string.duration_5_seconds
        }
    )


private fun keepAwakeDurationLabel(context: android.content.Context, value: Long): String =
    when (value) {
        300_000L -> context.getString(R.string.duration_5_minutes)
        600_000L -> context.getString(R.string.duration_10_minutes)
        1_800_000L -> context.getString(R.string.duration_30_minutes)
        3_600_000L -> context.getString(R.string.duration_1_hour)
        7_200_000L -> context.getString(R.string.duration_2_hours)
        else -> {
            val normalized = normalizeKeepAwakeDurationMs(value)
            if (normalized <= 0L) {
                context.getString(R.string.duration_indefinitely)
            } else {
                val totalMinutes = (normalized / 60_000L).toInt()
                val hours = totalMinutes / 60
                val minutes = totalMinutes % 60
                when {
                    hours == 0 -> context.getString(R.string.duration_n_minutes, minutes)
                    minutes == 0 -> context.getString(R.string.duration_n_hours, hours)
                    else -> context.getString(R.string.duration_n_hours_m_minutes, hours, minutes)
                }
            }
        }
    }

private fun noLyricsBehaviorLabel(context: android.content.Context, value: String): String =
    context.getString(
        when (value) {
            NO_LYRICS_BEHAVIOR_MUSIC_INFO -> R.string.option_no_lyrics_music_info
            NO_LYRICS_BEHAVIOR_RESTORE_DEFAULT -> R.string.option_no_lyrics_restore_default
            else -> R.string.option_no_lyrics_keep
        }
    )

private val NO_LYRICS_BEHAVIOR_OPTIONS = listOf(
    NO_LYRICS_BEHAVIOR_KEEP,
    NO_LYRICS_BEHAVIOR_MUSIC_INFO,
    NO_LYRICS_BEHAVIOR_RESTORE_DEFAULT
)

private val KEEP_AWAKE_DURATIONS = listOf(
    300_000L,
    600_000L,
    1_800_000L,
    3_600_000L,
    7_200_000L,
    -1L
)

private val PAUSE_LINGER_OPTIONS = listOf(0L, 5_000L, 10_000L, 30_000L, -1L)


private fun showInvalidBackupToast(context: android.content.Context) {
    Toast.makeText(
        context,
        context.getString(R.string.toast_config_backup_invalid),
        Toast.LENGTH_LONG
    ).show()
}

private const val FULL_SCREEN_AOD_SETTING = "full_screen_aod_on"

private fun readFullScreenAodActive(context: Context): Boolean = runCatching {
    Settings.Secure.getInt(context.contentResolver, FULL_SCREEN_AOD_SETTING, 0) == 1
}.getOrDefault(false)

@Composable
private fun rememberFullScreenAodActive(context: Context): Boolean {
    var active by remember(context) { mutableStateOf(readFullScreenAodActive(context)) }
    DisposableEffect(context) {
        val resolver = context.contentResolver
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                active = readFullScreenAodActive(context)
            }
        }
        val registered = runCatching {
            resolver.registerContentObserver(
                Settings.Secure.getUriFor(FULL_SCREEN_AOD_SETTING),
                false,
                observer
            )
            true
        }.getOrDefault(false)
        active = readFullScreenAodActive(context)
        onDispose {
            if (registered) {
                runCatching { resolver.unregisterContentObserver(observer) }
            }
        }
    }
    return active
}
