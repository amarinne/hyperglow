package com.eza.hyperglow.root.xiaomi.model

import com.eza.hyperglow.root.capability.XiaomiSymbolSnapshot
import com.eza.hyperglow.root.platform.HostCapabilityProbeProvider
import com.eza.hyperglow.root.platform.HookLogger
import com.eza.hyperglow.root.platform.PlatformVersion
import com.eza.hyperglow.root.symbols.SymbolProbeHelpers.hasAnyMethod
import com.eza.hyperglow.root.symbols.SymbolProbeHelpers.hasClass
import com.eza.hyperglow.root.symbols.SymbolProbeHelpers.hasField
import com.eza.hyperglow.root.symbols.SymbolProbeHelpers.hasMethod
import com.eza.hyperglow.root.symbols.SymbolProbeHelpers.hasNoArgMethod
import com.eza.hyperglow.root.symbols.SymbolRequest
import com.eza.hyperglow.root.symbols.SymbolResolver
import java.util.Collections
import java.util.WeakHashMap

/**
 * Xiaomi HyperOS / MIUI capability probe provider across SystemUI's default loader and the
 * dynamically loaded `com.miui.aod` plugin loader.
 */
internal object XiaomiCapabilityProbes : HostCapabilityProbeProvider {
    override val id: String = "xiaomi"
    override val aodPackageName: String = AOD_PACKAGE

    private var defaultSymbols = XiaomiSymbolSnapshot()
    private var aodSymbols = XiaomiSymbolSnapshot()
    private val os4AodCensusedLoaders =
        Collections.newSetFromMap(WeakHashMap<ClassLoader, Boolean>())
    private var os4AodCensusCount = 0

    @Synchronized
    override fun observeDefaultLoader(classLoader: ClassLoader) {
        defaultSymbols = XiaomiSymbolSnapshot(
            lockscreenHost = hasMethod(
                classLoader,
                KEYGUARD_PANEL_SECTION,
                "bindData",
                "androidx.constraintlayout.widget.ConstraintLayout"
            ) && hasMethod(
                classLoader,
                KEYGUARD_PANEL_SECTION,
                "removeViews",
                "androidx.constraintlayout.widget.ConstraintLayout"
            ),
            lockscreenGeometry = hasField(
                classLoader,
                KEYGUARD_PANEL_CONTROLLER,
                "keyguardClockInjector",
                KEYGUARD_CLOCK_INJECTOR
            ) && hasAnyMethod(
                classLoader,
                SymbolRequest.method(KEYGUARD_CLOCK_INJECTOR, "getClockBottom"),
                SymbolRequest.method(KEYGUARD_CLOCK_CONTAINER, "getClockBottom")
            ),
            lockscreenController = hasField(
                classLoader,
                KEYGUARD_PANEL_SECTION,
                "keyguardViewController",
                KEYGUARD_PANEL_CONTROLLER
            ) && hasClass(classLoader, KEYGUARD_PANEL_CONTROLLER),
            lockscreenHostContainer = hasField(
                classLoader,
                KEYGUARD_PANEL_CONTROLLER,
                "keyguardTranslationInfo",
                "android.view.ViewGroup"
            ),
            linkageDirection = hasAnyMethod(
                classLoader,
                SymbolRequest.method(
                    KEYGUARD_PANEL_CONTROLLER,
                    "linkageViewAnim\$default",
                    KEYGUARD_PANEL_CONTROLLER,
                    "boolean",
                    "java.lang.String",
                    "int"
                ),
                SymbolRequest.method(
                    ANIMATION_HELPER,
                    "doAnimationToAod",
                    "boolean",
                    "boolean",
                    "boolean",
                    "boolean",
                    ANIMATION_TRACKER
                ),
                SymbolRequest.method(
                    ANIMATION_HELPER,
                    "doAnimationToAod",
                    "boolean",
                    "boolean",
                    "boolean"
                )
            ),
            linkageGeometry = hasNoArgMethod(
                classLoader,
                KEYGUARD_CLOCK_CONTAINER,
                "getAodClockTranslation"
            ),
            raiseToAod = hasClass(classLoader, KEYGUARD_SENSOR_INJECTOR) && hasMethod(
                classLoader,
                POWER_MANAGER,
                "wakeUp",
                "long",
                "java.lang.String"
            ),
            lockscreenEditorGesture = hasMethod(
                classLoader,
                KEYGUARD_EDITOR_HELPER,
                "onTouchEvent",
                "android.view.MotionEvent"
            ) && hasNoArgMethod(classLoader, KEYGUARD_EDITOR_HELPER, "tryStartEditActivity") &&
                hasNoArgMethod(
                    classLoader,
                    LOCKSCREEN_MAGAZINE_CONTROLLER,
                    "handleSingleClickEvent"
                ),
            fullAod = hasClass(classLoader, FULL_AOD_MANAGER),
            videoDepth = hasClass(classLoader, VIDEO_DEPTH_SURFACE_HOLDER)
        )
    }

    @Synchronized
    override fun observeDynamicLoader(classLoader: ClassLoader) {
        val aodHostClass = XiaomiAodHostResolver.resolve(classLoader)
        if (aodHostClass == null) {
            scheduleOs4AodCensus(classLoader)
            return
        }
        val aodHostName = aodHostClass.name
        aodSymbols = XiaomiSymbolSnapshot(
            aodSurface = hasNoArgMethod(classLoader, aodHostName, "onAttachedToWindow") &&
                hasNoArgMethod(classLoader, aodHostName, "onDetachedFromWindow"),
            aodHostContainer = hasField(
                classLoader,
                aodHostName,
                "mTableModeContainer",
                "android.view.View"
            ),
            aodPositionUpdates = hasMethod(
                classLoader,
                AOD_POSITION_CONTROLLER,
                "updateTranslation",
                "boolean",
                "int",
                "float"
            ) && hasNoArgMethod(classLoader, AOD_DOZE_HOST, "updatePosition"),
            aodPositionTarget = hasField(
                classLoader,
                AOD_POSITION_CONTROLLER,
                "mTargetView",
                "android.view.View"
            ),
            aodLifetimeGuard = hasNoArgMethod(classLoader, AOD_LIFETIME_CONTROLLER, "smartHide") &&
                hasNoArgMethod(classLoader, AOD_LIFETIME_CONTROLLER, "hideDoze"),
            aodBrightness = hasMethod(
                classLoader,
                AOD_BRIGHTNESS_ADAPTER,
                "setDozeScreenBrightness",
                "int"
            ) && hasMethod(
                classLoader,
                AOD_BRIGHTNESS_CONTROLLER,
                "transitionTo",
                AOD_DOZE_STATE,
                AOD_DOZE_STATE
            ),
            aodWakeBroker = hasField(
                classLoader,
                AOD_DOZE_TRIGGERS,
                "mHost",
                AOD_DOZE_HOST
            ) && hasField(
                classLoader,
                AOD_DOZE_TRIGGERS,
                "mContext",
                "android.content.Context"
            ) && hasMethod(
                classLoader,
                AOD_DOZE_HOST,
                "fireAodState",
                "boolean",
                "java.lang.String"
            ),
            fullAod = hasNoArgMethod(classLoader, AOD_SETTINGS, "needFullAod")
        )
    }

    @Synchronized
    override fun currentSnapshot(): XiaomiSymbolSnapshot = XiaomiSymbolSnapshot(
        aodSurface = aodSymbols.aodSurface,
        aodHostContainer = aodSymbols.aodHostContainer,
        aodPositionUpdates = aodSymbols.aodPositionUpdates,
        aodPositionTarget = aodSymbols.aodPositionTarget,
        aodLifetimeGuard = aodSymbols.aodLifetimeGuard,
        aodBrightness = aodSymbols.aodBrightness,
        aodWakeBroker = aodSymbols.aodWakeBroker,
        lockscreenHost = defaultSymbols.lockscreenHost,
        lockscreenController = defaultSymbols.lockscreenController,
        lockscreenHostContainer = defaultSymbols.lockscreenHostContainer,
        lockscreenGeometry = defaultSymbols.lockscreenGeometry,
        linkageDirection = defaultSymbols.linkageDirection,
        linkageGeometry = defaultSymbols.linkageGeometry,
        raiseToAod = defaultSymbols.raiseToAod,
        lockscreenEditorGesture = defaultSymbols.lockscreenEditorGesture,
        fullAod = defaultSymbols.fullAod && aodSymbols.fullAod,
        videoDepth = defaultSymbols.videoDepth
    )

    @Synchronized
    override fun reset() {
        defaultSymbols = XiaomiSymbolSnapshot()
        aodSymbols = XiaomiSymbolSnapshot()
    }

    private fun scheduleOs4AodCensus(classLoader: ClassLoader) {
        if (!PlatformVersion.isHyperOs4OrNewer) return
        if (os4AodCensusCount >= OS4_AOD_CENSUS_MAX_LOADERS) return
        if (!os4AodCensusedLoaders.add(classLoader)) return
        os4AodCensusCount++
        Thread({
            try {
                Thread.sleep(OS4_AOD_CENSUS_DELAY_MS)
                val aod = SymbolResolver.classNamesContaining(classLoader, "aod", OS4_AOD_CENSUS_LIMIT)
                val doze = SymbolResolver.classNamesContaining(classLoader, "doze", OS4_AOD_CENSUS_LIMIT)
                HookLogger.i(
                    CENSUS_TAG,
                    "OS4 AOD census loader=${classLoader.javaClass.simpleName} " +
                        "aod=${aod.size} doze=${doze.size} " +
                        "aodClasses=[${aod.joinToString(",")}] dozeClasses=[${doze.joinToString(",")}]"
                )
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            } catch (error: Exception) {
                HookLogger.w(CENSUS_TAG, "OS4 AOD census failed", error)
            }
        }, "hyperglow-os4-aod-census").apply { isDaemon = true }.start()
    }

    private const val CENSUS_TAG = "XiaomiCapabilities"
    private const val OS4_AOD_CENSUS_DELAY_MS = 3_000L
    private const val OS4_AOD_CENSUS_LIMIT = 40
    private const val OS4_AOD_CENSUS_MAX_LOADERS = 3
    private const val AOD_PACKAGE = "com.miui.aod"
    private const val AOD_POSITION_CONTROLLER = "com.miui.aod.AODUpdatePositionController"
    private const val AOD_LIFETIME_CONTROLLER = "com.miui.aod.doze.MiuiShowStyleController"
    private const val AOD_BRIGHTNESS_ADAPTER = "com.miui.aod.doze.MiuiDozeBrightnessTimeoutAdapter"
    private const val AOD_BRIGHTNESS_CONTROLLER =
        "com.miui.aod.doze.MiuiDozeScreenBrightnessController"
    private const val AOD_DOZE_STATE = "com.miui.aod.doze.DozeMachine\$State"
    private const val AOD_DOZE_TRIGGERS = "com.miui.aod.doze.DozeTriggers"
    private const val AOD_DOZE_HOST = "com.miui.aod.DozeHost"
    private const val AOD_SETTINGS = "com.miui.aod.widget.AODSettings"
    private const val KEYGUARD_PANEL_SECTION =
        "com.android.keyguard.blueprint.KeyguardPanelViewSection"
    private const val KEYGUARD_PANEL_CONTROLLER =
        "com.android.keyguard.panel.KeyguardPanelViewController"
    private const val KEYGUARD_CLOCK_INJECTOR =
        "com.android.keyguard.injector.KeyguardClockInjector"
    private const val KEYGUARD_CLOCK_CONTAINER =
        "com.android.keyguard.clock.KeyguardClockContainer"
    private const val ANIMATION_HELPER = "com.android.keyguard.clock.animation.AnimationHelper"
    private const val ANIMATION_TRACKER = "com.android.keyguard.clock.animation.AnimationTracker"
    private const val KEYGUARD_SENSOR_INJECTOR =
        "com.android.keyguard.injector.KeyguardSensorInjector"
    private const val KEYGUARD_EDITOR_HELPER =
        "com.android.keyguard.editor.KeyguardEditorHelper"
    private const val LOCKSCREEN_MAGAZINE_CONTROLLER =
        "com.android.keyguard.magazine.LockScreenMagazineController"
    private const val POWER_MANAGER = "android.os.PowerManager"
    private const val FULL_AOD_MANAGER = "com.miui.interfaces.keyguard.IMiuiFullAodManager"
    private const val VIDEO_DEPTH_SURFACE_HOLDER = "com.miui.keyguard.VideoDepthSurfaceHolder"
}
