package com.eza.hyperglow.root.xiaomi.aod

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import com.eza.hyperglow.customization.CompiledSurfaceProfile
import com.eza.hyperglow.root.aod.AodDrawWakePulseResult
import com.eza.hyperglow.root.aod.AodDrawWakeReleaseMode
import com.eza.hyperglow.root.aod.AodHostAdapter
import com.eza.hyperglow.root.aod.AodHostCallbacks
import com.eza.hyperglow.root.aod.AodHostDrawWakeContext
import com.eza.hyperglow.root.aod.AodHostStockLayout
import com.eza.hyperglow.root.aod.AodRenderedClockBounds
import com.eza.hyperglow.root.aod.HiddenStockContent
import com.eza.hyperglow.root.aod.RenderedBoundsCollector
import com.eza.hyperglow.root.aod.SystemDrawWakeLease
import com.eza.hyperglow.root.aod.applyAodSurfaceWakeVisuals
import com.eza.hyperglow.root.aod.didLayoutBoundsChange
import com.eza.hyperglow.root.aod.resolveDrawWakeReleaseMode
import com.eza.hyperglow.root.aod.shouldLogDrawWakePulseResult
import com.eza.hyperglow.root.aod.smoothAodRevealProgress
import com.eza.hyperglow.root.aod.stockBottomInRoot
import com.eza.hyperglow.root.aod.usableAodClockBounds
import com.eza.hyperglow.root.capability.XiaomiCapability
import com.eza.hyperglow.root.platform.HostCapabilityRegistry
import com.eza.hyperglow.root.platform.HookLogger
import com.eza.hyperglow.root.platform.SurfaceEvidence
import com.eza.hyperglow.root.platform.preDrawRegistration
import com.eza.hyperglow.root.platform.readHierarchyField
import com.eza.hyperglow.root.platform.unregisterFrom
import com.eza.hyperglow.root.projection.LyricSnapshot
import com.eza.hyperglow.root.projection.shouldRequestAodWake
import com.eza.hyperglow.root.render.CanvasCadenceDriver
import com.eza.hyperglow.root.surface.LyricSurfaceKind
import com.eza.hyperglow.root.surface.PlacementEnvironment
import com.eza.hyperglow.root.xiaomi.model.AodSceneZone
import com.eza.hyperglow.root.xiaomi.model.LinkageSceneRole
import com.eza.hyperglow.root.xiaomi.model.TransitionRect
import com.eza.hyperglow.root.xiaomi.model.XIAOMI_FALLBACK_REVEAL_DELAY_MS
import com.eza.hyperglow.root.xiaomi.model.aodPlacementMaxHeightFraction
import com.eza.hyperglow.root.xiaomi.model.aodSceneSafeCanvas
import com.eza.hyperglow.root.xiaomi.model.aodStockClockReserve
import com.eza.hyperglow.root.xiaomi.model.brightLinkageClockBounds
import com.eza.hyperglow.root.xiaomi.model.createXiaomiCadenceDriver
import com.eza.hyperglow.root.xiaomi.model.isAodRootPresentable
import com.eza.hyperglow.root.xiaomi.model.managedAodPatternRepeats
import com.eza.hyperglow.root.xiaomi.model.pulseHostDrawWakeLock
import com.eza.hyperglow.root.xiaomi.model.resolveRenderedAodSceneZone
import com.eza.hyperglow.root.xiaomi.model.resolvedAodClockBounds
import com.eza.hyperglow.root.xiaomi.model.selectPhysicalAodClockBounds
import com.eza.hyperglow.root.xiaomi.model.shouldActivateXiaomiDrawWakeRenewal
import com.eza.hyperglow.root.xiaomi.model.shouldAttemptManagedPosition
import com.eza.hyperglow.root.xiaomi.model.shouldRetryManagedAodPosition
import com.eza.hyperglow.root.xiaomi.model.shouldSuppressXiaomiContainer
import com.eza.hyperglow.root.xiaomi.model.shouldUseBrightClockMorphGeometry
import com.eza.hyperglow.root.xiaomi.model.shouldUseXiaomiDozeHandlerCadence
import com.eza.hyperglow.root.xiaomi.power.AodPowerCoordinator
import com.eza.hyperglow.root.xiaomi.transition.LinkageSurface
import com.eza.hyperglow.root.xiaomi.transition.LinkageTransitionCoordinator
import com.eza.hyperglow.root.xiaomi.transition.SystemUiClockMorphHook
import com.eza.hyperglow.root.xiaomi.transition.animateLinkageView
import com.eza.hyperglow.root.xiaomi.transition.fadeOutLinkageView
import com.eza.hyperglow.root.xiaomi.transition.presentationRectInWindow
import com.eza.hyperglow.root.xiaomi.transition.resetLinkageView
import com.eza.hyperglow.root.xiaomi.transition.transitionRectInWindow
import java.lang.ref.WeakReference
import kotlin.math.roundToInt

/**
 * Xiaomi HyperOS / MIUI AOD host adapter.
 *
 * Encapsulates Xiaomi's `AODView` / `mTableModeContainer` architecture: managed burn-in clock
 * positioning via [AodPositionHook], bright linkage morph transitions via
 * [LinkageTransitionCoordinator] and [SystemUiClockMorphHook], `View.setVisibility` plus pre-draw
 * stock suppression enforcement, `AODView.mWakeLock` pulses with bounded Android `DRAW_WAKE_LOCK`
 * fallback on partial builds, and 16 ms Handler cadence (with paced-VSync fallback when neither
 * `mWakeLock` nor `AOD_LIFETIME_GUARD` is present).
 */
internal object XiaomiAodHostAdapter : AodHostAdapter, LinkageSurface {
    private const val TAG = "XiaomiAodHost"
    private const val TABLE_MODE_CONTAINER_FIELD = "mTableModeContainer"
    private const val HOST_WAKE_LOCK_FIELD = "mWakeLock"

    private val mainHandler: Handler by lazy { Handler(Looper.getMainLooper()) }
    private val positionUpdates = AodPositionUpdateCoalescer()
    private val renderedBoundsCollector = RenderedBoundsCollector(MIN_RENDERED_CLOCK_ALPHA)
    private val fallbackDrawWakeLease = SystemDrawWakeLease(
        logTag = TAG,
        mainHandlerProvider = { mainHandler },
        rootProvider = { rootRef.get() },
        isSceneActiveProvider = ::isSceneActive
    )

    private var rootRef = WeakReference<ViewGroup>(null)
    private var burnInContainerRef = WeakReference<ViewGroup>(null)
    private var callbacks: AodHostCallbacks? = null
    private var attachmentGeneration = 0L

    private var useDozeHandlerCadence = true
    private var sceneRole = LinkageSceneRole.INACTIVE
    private var handoffActive = false
    private var transitionFailedHidden = false
    private var lastObservedDisplayState = -1
    private var lastBrightClockMorphPhase: Boolean? = null
    private var lastClockGeometryAuthority: String? = null
    private var lastDrawWakePulseResult: AodDrawWakePulseResult? = null
    private var lastDrawWakeRuntimeClass = ""

    private var postHandoffDiagnosticGeneration = 0L
    private var postHandoffEarlyGeneration = -1L
    private var postHandoffLateGeneration = -1L

    // Preserved across dark-panel re-attaches of the same root height.
    private var rememberedPhysicalClockBounds: AodRenderedClockBounds? = null
    private var rememberedPhysicalClockRootHeight = 0
    private var rememberedPhysicalClockTranslationY = 0f

    @Volatile
    private var stockWidgetControlActive = false
    @Volatile
    private var burnInPattern = "static_bottom"
    private var burnInIntervalMs = 60_000L

    @Volatile
    private var stockContentHiddenByModule = false
    private var hiddenStockContainer: HiddenStockContent? = null

    private var sceneZone = AodSceneZone.STOCK
    private var controlledClockTop: Int? = null
    private var controlledClockBottom: Int? = null
    private var controlledLyricTopSafe: Int? = null
    private var systemUiClockBounds: AodRenderedClockBounds? = null
    private var aodControllerClockBounds: AodRenderedClockBounds? = null
    private var renderedClockBounds: AodRenderedClockBounds? = null

    private val layoutRootLocation = IntArray(2)
    private val layoutChildLocation = IntArray(2)

    private var pendingStockMotionUpdate: AodPositionUpdate? = null
    private var stockMotionRevealPending = false
    private var stockMotionTransitionActive = false
    private var stockMotionAlphaAnimationActive = false
    private var stockMotionAlphaCompletesTransition = false
    private var stockMotionAlphaStartedAt = 0L
    private var stockMotionAlphaDurationMs = 0L
    private var stockMotionAlphaFrom = 1f
    private var stockMotionAlphaTo = 1f

    private var drawWakeRenewalActive = false
    /** The host lock is there but unusable on this AOD build, so the bounded system lease serves. */
    private var hostWakeLockRejected = false
    private var managedPositionRetryCount = 0
    private var managedPositionUnavailable = false

    private val stockSuppressionHold = ViewTreeObserver.OnPreDrawListener {
        reassertStockSuppression()
        true
    }
    private val stockSuppressionHoldRegistration = preDrawRegistration(stockSuppressionHold)

    private val containerLayoutListener = View.OnLayoutChangeListener {
        _, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
        if (didLayoutBoundsChange(left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom)) {
            callbacks?.requestLayout()
        }
    }

    private val clockGeometryPreDrawListener = ViewTreeObserver.OnPreDrawListener {
        val root = rootRef.get()
        val burnInContainer = burnInContainerRef.get()
        val state = root?.display?.state
        if (state != null && state != lastObservedDisplayState) {
            lastObservedDisplayState = state
            LinkageTransitionCoordinator.onAodDisplayState(state)
            AodPowerCoordinator.onAodDisplayState(state)
        }
        LinkageTransitionCoordinator.onAodPresentabilityChanged()
        // Every lockscreen lyric frame lands here in full-screen AOD; none of the geometry below is
        // used while this surface cannot present.
        if (!canPresent()) return@OnPreDrawListener true
        val hasContainerChildren = burnInContainer != null && burnInContainer.childCount > 0
        if (!hasContainerChildren &&
            !HostCapabilityRegistry.hasCapability(XiaomiCapability.LINKAGE_GEOMETRY) &&
            !HostCapabilityRegistry.hasCapability(XiaomiCapability.AOD_POSITION_UPDATES)
        ) {
            return@OnPreDrawListener true
        }
        val brightClockMorph = root?.let(::isBrightClockMorphPhase) == true
        val exactSystemUiBounds = root?.let(SystemUiClockMorphHook::renderedBoundsInRoot)
        val exactAodControllerBounds = root?.let(AodPositionHook::renderedTargetBoundsInRoot)
        val exactBoundsChanged = exactSystemUiBounds != systemUiClockBounds ||
            exactAodControllerBounds != aodControllerClockBounds
        if (exactBoundsChanged) {
            systemUiClockBounds = exactSystemUiBounds
            aodControllerClockBounds = exactAodControllerBounds
            callbacks?.requestLayout()
        } else if (!brightClockMorph &&
            !stockWidgetControlActive && root != null && hasContainerChildren &&
            callbacks?.currentSnapshotRenderable() == true
        ) {
            val nextBounds = renderedBoundsCollector.measure(
                root,
                burnInContainer,
                renderedClockBounds
            )
            if (nextBounds != null && nextBounds != renderedClockBounds) {
                renderedClockBounds = nextBounds
                callbacks?.requestLayout()
            }
        }
        true
    }

    // Registered on the root, not the stock container: full-screen AOD detaches the container, and
    // a listener added through a detached view never runs.
    private val clockGeometryRegistration = preDrawRegistration(clockGeometryPreDrawListener)

    private val geometryUpdate = Runnable {
        val update = positionUpdates.drain(attachmentGeneration) ?: return@Runnable
        callbacks?.updateEnvironment { current ->
            current.copy(
                burnInTranslationX = update.translationX,
                burnInTranslationY = update.translationY,
                safeBottom = update.safeBottom
            )
        }
        sceneZone = update.zone
        controlledClockTop = update.clockTop
        controlledClockBottom = update.clockBottom
        controlledLyricTopSafe = update.lyricTopSafe
        if (update.startStockMotionReveal) {
            stockMotionRevealPending = true
        }
        // Run synchronously in this already-posted callback so stock-motion reveal and settled
        // geometry commit atomically without an earlier queued layout consuming the reveal early.
        callbacks?.layoutNow()
    }

    private val stockMotionSettleTimeout = Runnable {
        settleStockMotion("timeout")
    }

    private val stockMotionAlphaFrame = object : Runnable {
        override fun run() {
            if (!stockMotionAlphaAnimationActive) return
            val directSurface = callbacks?.currentSurface()
                ?: return cancelStockMotionTransition(resetAlpha = false)
            val elapsed = (SystemClock.elapsedRealtime() - stockMotionAlphaStartedAt)
                .coerceAtLeast(0L)
            val linear = (elapsed / stockMotionAlphaDurationMs.coerceAtLeast(1L).toFloat())
                .coerceIn(0f, 1f)
            val progress = smoothAodRevealProgress(linear)
            directSurface.alpha = stockMotionAlphaFrom +
                (stockMotionAlphaTo - stockMotionAlphaFrom) * progress
            directSurface.invalidate()
            rootRef.get()?.invalidate()
            if (linear < 1f) {
                mainHandler.postDelayed(this, AOD_ANIMATION_FRAME_MS)
            } else {
                stockMotionAlphaAnimationActive = false
                directSurface.alpha = stockMotionAlphaTo
                if (stockMotionAlphaCompletesTransition) {
                    stockMotionTransitionActive = false
                    stockMotionAlphaCompletesTransition = false
                }
            }
        }
    }

    private val drawWakeRenewal = object : Runnable {
        override fun run() {
            if (!drawWakeRenewalActive) return
            val root = rootRef.get()
            if (root == null || !isSceneActive()) {
                setDrawWakeRenewalActive(active = false, settle = false)
                return
            }
            pulseDrawWakeLock(root, DRAW_WAKE_LOCK_MS)
            mainHandler.postDelayed(this, DRAW_WAKE_RENEW_INTERVAL_MS)
        }
    }

    private val postHandoffDiagnosticEarly = Runnable {
        logPostHandoffSurfaceState("+1s", postHandoffEarlyGeneration)
    }

    private val postHandoffDiagnosticLate = Runnable {
        logPostHandoffSurfaceState("+7s", postHandoffLateGeneration)
    }

    private val managedBurnInStart = object : Runnable {
        override fun run() {
            if (!stockWidgetControlActive) return
            if (AodPositionHook.hasManagedPosition() ||
                AodPositionHook.advanceManagedPosition(burnInPattern, animated = false)
            ) {
                managedPositionRetryCount = 0
                if (managedAodPatternRepeats(burnInPattern)) {
                    mainHandler.postDelayed(managedBurnInAdvance, burnInIntervalMs)
                }
            } else {
                managedPositionRetryCount++
                if (shouldRetryManagedAodPosition(
                        managedPositionRetryCount,
                        MAX_MANAGED_POSITION_RETRIES
                    )
                ) {
                    mainHandler.postDelayed(this, MANAGED_BURN_IN_RETRY_MS)
                } else {
                    managedPositionUnavailable = true
                    setStockWidgetControlActive(false)
                    HookLogger.i(TAG, "Managed AOD position unavailable; using stock geometry")
                }
            }
        }
    }

    private val managedBurnInAdvance = object : Runnable {
        override fun run() {
            if (!stockWidgetControlActive) return
            if (!managedAodPatternRepeats(burnInPattern)) return
            val moved = AodPositionHook.advanceManagedPosition(burnInPattern)
            mainHandler.postDelayed(
                this,
                if (moved) burnInIntervalMs else MANAGED_BURN_IN_RETRY_MS
            )
        }
    }

    override val hostId: String = "xiaomi-hyperos"
    override val linkageSurfaceKind: LyricSurfaceKind = LyricSurfaceKind.AOD

    override fun isSurfaceCapabilityAvailable(): Boolean =
        HostCapabilityRegistry.hasCapability(XiaomiCapability.AOD_SURFACE)

    override fun supportsFullAod(): Boolean =
        HostCapabilityRegistry.hasCapability(XiaomiCapability.FULL_AOD)

    override fun supportsVideoDepth(): Boolean =
        HostCapabilityRegistry.hasCapability(XiaomiCapability.VIDEO_DEPTH)

    override fun canAttach(root: ViewGroup): Boolean {
        val container = readHierarchyField(root, TABLE_MODE_CONTAINER_FIELD) as? ViewGroup
        if (container == null) {
            HookLogger.w(TAG, "$TABLE_MODE_CONTAINER_FIELD unavailable; surface disabled")
            SurfaceEvidence.once("aod_surface_disabled_container")
            return false
        }
        return true
    }

    override fun createCadenceDriver(root: ViewGroup): CanvasCadenceDriver {
        val hasHostWakeLock = readHierarchyField(root, HOST_WAKE_LOCK_FIELD) != null
        val hasLifetimeGuard = HostCapabilityRegistry.hasCapability(
            XiaomiCapability.AOD_LIFETIME_GUARD
        )
        useDozeHandlerCadence = shouldUseXiaomiDozeHandlerCadence(
            hasHostWakeLock = hasHostWakeLock,
            hasLifetimeGuard = hasLifetimeGuard
        )
        return createXiaomiCadenceDriver(
            hasHostWakeLock = hasHostWakeLock,
            hasLifetimeGuard = hasLifetimeGuard
        )
    }

    override fun scheduleRevealFrame(directSurface: View, frame: Runnable, immediate: Boolean) {
        if (useDozeHandlerCadence) {
            if (immediate) mainHandler.post(frame)
            else mainHandler.postDelayed(frame, AOD_ANIMATION_FRAME_MS)
        } else {
            if (immediate) directSurface.postOnAnimation(frame)
            else directSurface.postOnAnimationDelayed(frame, XIAOMI_FALLBACK_REVEAL_DELAY_MS)
        }
    }

    override fun cancelRevealFrame(directSurface: View?, frame: Runnable) {
        mainHandler.removeCallbacks(frame)
        directSurface?.removeCallbacks(frame)
    }

    override fun onAttach(
        root: ViewGroup,
        directSurface: View,
        generation: Long,
        callbacks: AodHostCallbacks
    ) {
        val burnInContainer = readHierarchyField(root, TABLE_MODE_CONTAINER_FIELD) as? ViewGroup
        this.attachmentGeneration = generation
        this.rootRef = WeakReference(root)
        this.burnInContainerRef = WeakReference(burnInContainer)
        this.callbacks = callbacks
        this.lastObservedDisplayState = root.display?.state ?: -1
        AodPositionHook.observeAodRoot(root)
        burnInContainer?.addOnLayoutChangeListener(containerLayoutListener)
        clockGeometryRegistration.register(root.viewTreeObserver)
        LinkageTransitionCoordinator.registerSurface(this)
        AodPowerCoordinator.onSurfaceAttached()
        LinkageTransitionCoordinator.onAodSurfaceMode(AodPositionHook.isLinkageMode())
    }

    override fun onPostAttachReplay(root: ViewGroup) {
        root.display?.state?.let(LinkageTransitionCoordinator::onAodDisplayState)
    }

    override fun onDetach(root: ViewGroup?) {
        attachmentGeneration++
        restoreStockContent()
        AodPositionHook.setSuppressActive(false)
        mainHandler.removeCallbacks(geometryUpdate)
        mainHandler.removeCallbacks(stockMotionSettleTimeout)
        mainHandler.removeCallbacks(managedBurnInStart)
        mainHandler.removeCallbacks(managedBurnInAdvance)
        cancelPostHandoffDiagnostics()
        pendingStockMotionUpdate = null
        stockMotionRevealPending = false
        cancelStockMotionTransition(resetAlpha = false)
        positionUpdates.clear()
        stockWidgetControlActive = false
        managedPositionUnavailable = false
        managedPositionRetryCount = 0
        AodPositionHook.restoreStockTranslation()
        AodPositionHook.abandonManagedSession()
        setDrawWakeRenewalActive(active = false, settle = false)
        fallbackDrawWakeLease.detach()
        AodPowerCoordinator.onSurfaceDetached()
        LinkageTransitionCoordinator.unregisterSurface(this)
        burnInContainerRef.get()?.removeOnLayoutChangeListener(containerLayoutListener)
        clockGeometryRegistration.unregisterFrom(root)
        rootRef.clear()
        burnInContainerRef.clear()
        callbacks = null
        useDozeHandlerCadence = true
        sceneRole = LinkageSceneRole.INACTIVE
        handoffActive = false
        transitionFailedHidden = false
        lastObservedDisplayState = -1
        lastBrightClockMorphPhase = null
        lastClockGeometryAuthority = null
        lastDrawWakePulseResult = null
        lastDrawWakeRuntimeClass = ""
        hostWakeLockRejected = false
        sceneZone = AodSceneZone.STOCK
        controlledClockTop = null
        controlledClockBottom = null
        controlledLyricTopSafe = null
        systemUiClockBounds = null
        aodControllerClockBounds = null
        renderedClockBounds = null
    }

    override fun resolveIncomingSnapshot(snapshot: LyricSnapshot): LyricSnapshot =
        LinkageTransitionCoordinator.resolveSnapshot(snapshot)

    override fun onSnapshotUpdated(
        snapshot: LyricSnapshot,
        renderable: Boolean,
        wasFollowingPosition: Boolean
    ) {
        val burnInScheduleChanged = burnInPattern != snapshot.burnInPattern ||
            managedAodPatternRepeats(snapshot.burnInPattern) &&
            burnInIntervalMs != snapshot.burnInIntervalMs
        burnInPattern = snapshot.burnInPattern
        burnInIntervalMs = snapshot.burnInIntervalMs
        val suppress = snapshot.suppressStockAodContent
        AodPositionHook.setSuppressActive(suppress)
        if (burnInScheduleChanged) managedPositionUnavailable = false
        setStockWidgetControlActive(
            !suppress &&
                snapshot.positionFollowingEnabled &&
                renderable &&
                HostCapabilityRegistry.hasCapability(XiaomiCapability.AOD_POSITION_UPDATES) &&
                shouldAttemptManagedPosition(managedPositionUnavailable, burnInScheduleChanged),
            restartSchedule = burnInScheduleChanged
        )
        updateStockContentSuppression(suppressRequested = suppress, renderable = renderable)
        if (!snapshot.positionFollowingEnabled && wasFollowingPosition) {
            positionUpdates.clear()
            callbacks?.updateEnvironment { current ->
                current.copy(burnInTranslationX = 0f, burnInTranslationY = 0f, safeBottom = null)
            }
            callbacks?.requestLayout()
        } else if (snapshot.positionFollowingEnabled && !wasFollowingPosition &&
            HostCapabilityRegistry.hasCapability(XiaomiCapability.AOD_POSITION_UPDATES)
        ) {
            val container = burnInContainerRef.get()
            enqueueGeometryUpdate(
                container?.translationX ?: 0f,
                container?.translationY ?: 0f,
                null
            )
        }
    }

    override fun onSurfaceHidden(renderable: Boolean) {
        if (!renderable) {
            cancelStockMotionTransition(resetAlpha = false)
            setStockWidgetControlActive(false)
        }
        restoreStockContent()
    }

    override fun onHideCompleted(root: ViewGroup?, wasVisible: Boolean, pulse: Boolean) {
        if (!wasVisible || !isSceneActive() || root == null) return
        val hasHostWakeLock = hostWakeLock(root) != null
        if (pulse) {
            pulseDrawWakeLock(root, if (hasHostWakeLock) DRAW_WAKE_LOCK_MS else DRAW_WAKE_SETTLE_MS)
        } else if (!hasHostWakeLock) {
            fallbackDrawWakeLease.pulseSettle(root)
        }
    }

    override fun presentStaticFrame(root: ViewGroup) {
        // Xiaomi's own one-shot AOD redraws hold the panel for a second. The host lock is not used
        // because this adapter always gives it the full renewal timeout.
        if (!drawWakeRenewalActive) fallbackDrawWakeLease.pulse(root, STATIC_FRAME_WAKE_MS)
    }

    override fun isStockContentHidden(): Boolean = stockContentHiddenByModule

    override fun reassertStockSuppression() {
        if (!stockContentHiddenByModule) return
        val view = hiddenStockContainer?.view?.get() ?: return
        if (view.visibility != View.GONE) view.visibility = View.GONE
    }

    /** Enforcement read for `AodSurfaceHook.StockVisibilityHooker`: hidden container stays GONE. */
    fun isStockSuppressEnforced(view: Any?): Boolean =
        stockContentHiddenByModule && burnInContainerRef.get() === view

    fun isStockWidgetControlActive(): Boolean = stockWidgetControlActive

    fun managedBurnInPattern(): String = burnInPattern

    fun onStockPositionUpdated(
        translationX: Float,
        translationY: Float,
        safeBottom: Int?,
        clockTop: Int?,
        clockBottom: Int?,
        lyricTopSafe: Int?,
        zone: AodSceneZone,
        zoneChanged: Boolean,
        animated: Boolean
    ) {
        val dispatch = dispatch@{
            val positionEnabled = callbacks?.currentSnapshot()?.positionFollowingEnabled == true &&
                HostCapabilityRegistry.hasCapability(XiaomiCapability.AOD_POSITION_UPDATES)
            if (!positionEnabled && sceneZone == AodSceneZone.STOCK &&
                zone == AodSceneZone.STOCK && !zoneChanged &&
                pendingStockMotionUpdate == null
            ) return@dispatch
            val update = AodPositionUpdate(
                attachmentGeneration,
                translationX,
                translationY,
                safeBottom,
                clockTop,
                clockBottom,
                lyricTopSafe,
                zone
            )
            if (zoneChanged) {
                HookLogger.i(
                    TAG,
                    "Stock scene zone=$zone translation=($translationX,$translationY) " +
                        "clock=${clockTop ?: "?"}..${clockBottom ?: "?"}"
                )
            }
            if (zoneChanged && animated) {
                stockMotionRevealPending = false
                positionUpdates.clearPendingReveal()
                pendingStockMotionUpdate = update
                mainHandler.removeCallbacks(stockMotionSettleTimeout)
                fadeForStockMotion()
                mainHandler.postDelayed(stockMotionSettleTimeout, STOCK_MOTION_SETTLE_TIMEOUT_MS)
            } else if (pendingStockMotionUpdate != null && animated) {
                pendingStockMotionUpdate = update
            } else {
                if (!animated) {
                    pendingStockMotionUpdate = null
                    mainHandler.removeCallbacks(stockMotionSettleTimeout)
                    cancelStockMotionTransition(resetAlpha = true)
                }
                enqueueGeometryUpdate(update)
            }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            dispatch()
        } else {
            mainHandler.post { dispatch() }
        }
    }

    fun onStockPositionSettled() {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            mainHandler.removeCallbacks(stockMotionSettleTimeout)
            settleStockMotion("callback")
        } else {
            mainHandler.post {
                mainHandler.removeCallbacks(stockMotionSettleTimeout)
                settleStockMotion("callback")
            }
        }
    }

    override fun resolveStockLayout(
        root: ViewGroup,
        profile: CompiledSurfaceProfile,
        marginPx: Int,
        minLyricHeightPx: Float,
        stockContentHidden: Boolean
    ): AodHostStockLayout {
        val burnInContainer = burnInContainerRef.get()
        root.getLocationInWindow(layoutRootLocation)
        var stockTop = root.height
        var stockBottom = 0
        var foundStockContent = false
        if (burnInContainer != null) {
            for (index in 0 until burnInContainer.childCount) {
                val child = burnInContainer.getChildAt(index)
                if (child.visibility == View.GONE) continue
                child.getLocationInWindow(layoutChildLocation)
                foundStockContent = true
                stockTop = minOf(stockTop, layoutChildLocation[1] - layoutRootLocation[1])
                stockBottom = maxOf(
                    stockBottom,
                    stockBottomInRoot(layoutRootLocation[1], layoutChildLocation[1], child.height)
                )
            }
        }
        if (!foundStockContent) stockTop = 0

        val environment = callbacks?.currentEnvironment()
        val burnInTranslationY = environment?.burnInTranslationY ?: 0f
        val safeBottom = environment?.safeBottom

        val brightLinkage = isBrightClockMorphPhase(root)
        val physicalClockBounds = selectPhysicalAodClockBounds(
            systemUiClockBounds,
            aodControllerClockBounds
        )
        if (physicalClockBounds != null && root.height > 0) {
            rememberedPhysicalClockBounds = physicalClockBounds
            rememberedPhysicalClockRootHeight = root.height
            rememberedPhysicalClockTranslationY = burnInTranslationY
        }
        val rememberedBounds = rememberedPhysicalClockBounds
            ?.takeIf { rememberedPhysicalClockRootHeight == root.height }
        val measuredClockBounds = if (brightLinkage && physicalClockBounds == null) {
            brightLinkageClockBounds(root.height)
        } else {
            resolvedAodClockBounds(
                renderedClockBounds,
                controlledClockTop,
                controlledClockBottom,
                stockTop,
                stockBottom,
                physicalClockBounds,
                rememberedBounds
            )
        }
        val effectiveClockBounds = usableAodClockBounds(measuredClockBounds, root.height)
        val effectiveClockTop = effectiveClockBounds.top
        val effectiveClockBottom = effectiveClockBounds.bottom
        val clockGeometryAuthority = when {
            effectiveClockBounds != measuredClockBounds -> "unmeasured-fallback"
            systemUiClockBounds != null -> "physical-systemui"
            aodControllerClockBounds != null -> "physical-aod"
            brightLinkage -> "bright-fallback"
            rememberedBounds != null -> "physical-remembered"
            controlledClockTop != null && controlledClockBottom != null -> "managed"
            renderedClockBounds != null -> "rendered-fallback"
            else -> "measured-fallback"
        }
        if (clockGeometryAuthority != lastClockGeometryAuthority) {
            lastClockGeometryAuthority = clockGeometryAuthority
            HookLogger.i(
                TAG,
                "Clock geometry authority=$clockGeometryAuthority bounds=" +
                    "$effectiveClockTop..$effectiveClockBottom managed=" +
                    "${controlledClockTop ?: "?"}..${controlledClockBottom ?: "?"} burnInY=" +
                    "${burnInTranslationY.roundToInt()} rememberedAtY=" +
                    "${rememberedPhysicalClockTranslationY.roundToInt()}"
            )
        }
        val layoutZone = if (brightLinkage || physicalClockBounds != null) {
            resolveRenderedAodSceneZone(
                AodSceneZone.CLOCK_TOP,
                effectiveClockBounds,
                root.height,
                marginPx
            )
        } else if (controlledClockTop != null && controlledClockBottom != null &&
            sceneZone != AodSceneZone.STOCK
        ) {
            sceneZone
        } else {
            resolveRenderedAodSceneZone(
                sceneZone,
                effectiveClockBounds,
                root.height,
                marginPx
            )
        }
        val safeCanvas = aodSceneSafeCanvas(
            root.width,
            root.height,
            effectiveClockTop,
            minOf(controlledLyricTopSafe ?: marginPx, effectiveClockTop).coerceAtLeast(0),
            marginPx,
            layoutZone
        )
        val placementEnvironment = PlacementEnvironment(
            safeCanvas = safeCanvas,
            stockClockBottom = if (layoutZone == AodSceneZone.CLOCK_BOTTOM) {
                safeCanvas.top
            } else {
                (effectiveClockBottom + marginPx).toFloat()
            },
            bottomReserveTop = if (layoutZone == AodSceneZone.CLOCK_BOTTOM) {
                safeCanvas.bottom
            } else {
                ((safeBottom ?: root.height) - marginPx).coerceAtLeast(0).toFloat()
            }
        )
        val reserve = aodStockClockReserve(
            zone = layoutZone,
            rootHeight = root.height,
            clockTop = effectiveClockTop,
            clockBottom = effectiveClockBottom,
            stockContentHidden = stockContentHidden
        )
        val diagnostic = "host=xiaomi zone=$layoutZone clock=$effectiveClockTop..$effectiveClockBottom " +
            "authority=$lastClockGeometryAuthority stock=$stockTop..$stockBottom found=$foundStockContent"
        return AodHostStockLayout(
            placementEnvironment = placementEnvironment,
            maxHeightFraction = aodPlacementMaxHeightFraction(profile.maxHeightFraction, layoutZone),
            minimumLyricHeight = minLyricHeightPx,
            stockReserve = reserve,
            stockBottom = effectiveClockBottom,
            diagnosticSummary = diagnostic
        )
    }

    override fun onBeforeVisibilitySync(directSurface: View) {
        if (stockMotionRevealPending) {
            stockMotionRevealPending = false
            directSurface.alpha = 0f
            startStockMotionAlphaAnimation(
                targetAlpha = 1f,
                durationMs = STOCK_MOTION_FADE_IN_MS,
                completesTransition = true
            )
        }
    }

    override fun onSurfaceLayoutCompleted(
        directSurface: View,
        visible: Boolean,
        wasVisible: Boolean
    ) {
        if (visible && (!wasVisible || handoffActive)) {
            LinkageTransitionCoordinator.onSurfaceReady(LyricSurfaceKind.AOD)
        }
    }

    override fun onSurfaceRendered(canReuseLayout: Boolean) {
        if (!canReuseLayout || handoffActive) {
            LinkageTransitionCoordinator.onSurfaceReady(LyricSurfaceKind.AOD)
        }
    }

    override fun isSceneActive(): Boolean = sceneRole != LinkageSceneRole.INACTIVE

    override fun isHandoffActive(): Boolean = handoffActive

    override fun isTransitionFailedHidden(): Boolean = transitionFailedHidden

    override fun holdsSurfaceAlpha(): Boolean = stockMotionTransitionActive

    override fun onDisplayStateChanged(displayState: Int) {
        lastObservedDisplayState = displayState
        LinkageTransitionCoordinator.onAodDisplayState(displayState)
        AodPowerCoordinator.onAodDisplayState(displayState)
    }

    override fun updateDrawWake(context: AodHostDrawWakeContext) {
        val active = shouldActivateXiaomiDrawWakeRenewal(
            surfaceKind = LyricSurfaceKind.AOD,
            hasAodSurface = isSurfaceCapabilityAvailable(),
            hasLifetimeGuard = HostCapabilityRegistry.hasCapability(
                XiaomiCapability.AOD_LIFETIME_GUARD
            ),
            attached = context.attached,
            sceneActive = context.sceneActive,
            effectivelyVisible = context.effectivelyVisible,
            pendingStockMotion = pendingStockMotionUpdate != null,
            keepAlive = context.keepAlive,
            playbackActive = context.playbackActive,
            animationActive = context.animationActive
        )
        val releaseMode = resolveDrawWakeReleaseMode(
            attached = context.attached,
            sceneActive = context.sceneActive,
            surfaceWasVisible = context.surfaceWasVisible
        )
        setDrawWakeRenewalActive(
            active = active,
            settle = releaseMode == AodDrawWakeReleaseMode.SETTLE_PULSE
        )
    }

    override fun requestWakeIfAllowed(
        root: ViewGroup,
        directSurface: View,
        wakeRequired: Boolean,
        attached: Boolean,
        effectivelyVisible: Boolean,
        initialRevealActive: Boolean
    ) {
        if (!shouldRequestAodWake(
                attached = attached,
                sceneActive = isSceneActive(),
                effectivelyVisible = effectivelyVisible
            )
        ) return
        val hasHostWakeLock = hostWakeLock(root) != null
        if (!hasHostWakeLock &&
            fallbackDrawWakeLease.shouldSkipRedundantPulse(
                wakeRequired = wakeRequired,
                renewalActive = drawWakeRenewalActive
            )
        ) {
            return
        }
        val timeoutMs = if (drawWakeRenewalActive) DRAW_WAKE_LOCK_MS else DRAW_WAKE_SETTLE_MS
        if (wakeRequired) {
            applyAodSurfaceWakeVisuals(
                root = root,
                directSurface = directSurface,
                handoffActive = handoffActive,
                initialRevealActive = initialRevealActive
            )
            pulseDrawWakeLock(root, timeoutMs)
            HookLogger.i(TAG, "AOD wake signal applied")
        } else {
            pulseDrawWakeLock(root, timeoutMs)
        }
    }

    // ---- LinkageSurface ----

    override fun canPresent(): Boolean {
        val root = rootRef.get() ?: return true
        // Teardown detaches the root before the posted cleanup runs; that is not full-screen AOD.
        if (!root.isAttachedToWindow) return true
        return isAodRootPresentable(
            rootAlpha = root.alpha,
            stockContainerAttached = burnInContainerRef.get()?.isAttachedToWindow == true
        )
    }

    override fun transitionRectInWindow(): TransitionRect? =
        if (awaitingInitialManagedLinkageGeometry()) null
        else transitionRectInWindow(callbacks?.currentSurface())

    override fun presentationRectInWindow(): TransitionRect? =
        presentationRectInWindow(callbacks?.currentSurface())

    override fun setSceneRole(role: LinkageSceneRole) {
        if (sceneRole == role) return
        sceneRole = role
        val active = isSceneActive()
        if (!active) {
            pendingStockMotionUpdate = null
            stockMotionRevealPending = false
            positionUpdates.clearPendingReveal()
            mainHandler.removeCallbacks(stockMotionSettleTimeout)
            cancelStockMotionTransition(resetAlpha = false)
            setStockWidgetControlActive(false)
            resetLinkageView(callbacks?.currentSurface())
        }
        callbacks?.onSceneActiveChanged(active)
    }

    override fun setHandoffActive(active: Boolean) {
        val wasActive = handoffActive
        handoffActive = active
        callbacks?.onHandoffStateChanged(active)
        if (wasActive && !active && isSceneActive()) schedulePostHandoffDiagnostics()
    }

    override fun animateFrom(
        source: TransitionRect?,
        fadeIn: Boolean,
        preserveAlpha: Boolean,
        durationMs: Long,
        token: Long,
        onComplete: (Long) -> Unit
    ) {
        val preserveStockLinkageAlpha = AodPositionHook.isLinkageMode()
        animateLinkageView(
            callbacks?.currentSurface(),
            source,
            fadeIn,
            preserveAlpha || preserveStockLinkageAlpha,
            durationMs,
            token,
            onComplete
        )
    }

    override fun fadeOut(durationMs: Long) {
        fadeOutLinkageView(callbacks?.currentSurface(), durationMs)
    }

    override fun resetTransition() {
        transitionFailedHidden = false
        resetLinkageView(callbacks?.currentSurface())
    }

    override fun hideForFailedTransition() {
        transitionFailedHidden = true
        callbacks?.onTransitionFailedHiddenChanged(true)
    }

    override fun applyTransitionSnapshot(snapshot: LyricSnapshot) {
        callbacks?.onExternalSnapshot(snapshot)
    }

    // ---- Internal Xiaomi helpers ----

    private fun setStockWidgetControlActive(active: Boolean, restartSchedule: Boolean = false) {
        if (stockWidgetControlActive == active) {
            if (active && restartSchedule) startManagedBurnInSchedule()
            return
        }
        stockWidgetControlActive = active
        if (active) {
            startManagedBurnInSchedule()
        } else {
            pendingStockMotionUpdate = null
            stockMotionRevealPending = false
            positionUpdates.clearPendingReveal()
            mainHandler.removeCallbacks(stockMotionSettleTimeout)
            cancelStockMotionTransition(resetAlpha = true)
            managedPositionRetryCount = 0
            mainHandler.removeCallbacks(managedBurnInStart)
            mainHandler.removeCallbacks(managedBurnInAdvance)
            AodPositionHook.restoreStockTranslation()
        }
    }

    private fun startManagedBurnInSchedule() {
        mainHandler.removeCallbacks(managedBurnInStart)
        mainHandler.removeCallbacks(managedBurnInAdvance)
        AodPositionHook.restartManagedPattern()
        managedPositionRetryCount = 0
        mainHandler.post(managedBurnInStart)
    }

    private fun updateStockContentSuppression(suppressRequested: Boolean, renderable: Boolean) {
        val container = burnInContainerRef.get()
        if (!suppressRequested || !renderable || container == null) {
            restoreStockContent()
            return
        }
        if (stockContentHiddenByModule) return
        if (!shouldSuppressXiaomiContainer(container.childCount)) return
        hiddenStockContainer = HiddenStockContent(WeakReference(container), container.visibility)
        container.visibility = View.GONE
        stockContentHiddenByModule = true
        setStockSuppressionHold(active = true)
        HookLogger.i(
            TAG,
            "Stock AOD content suppressed for full-screen canvas targets=${container.javaClass.simpleName}"
        )
    }

    private fun setStockSuppressionHold(active: Boolean) {
        if (active == stockSuppressionHoldRegistration.isRegistered) return
        val root = rootRef.get()
        if (active) {
            stockSuppressionHoldRegistration.register(root?.viewTreeObserver)
        } else {
            stockSuppressionHoldRegistration.unregisterFrom(root)
        }
    }

    private fun restoreStockContent() {
        if (!stockContentHiddenByModule) return
        stockContentHiddenByModule = false
        setStockSuppressionHold(active = false)
        hiddenStockContainer?.let { hidden ->
            hidden.view.get()?.let { view ->
                if (view.visibility == View.GONE) view.visibility = hidden.priorVisibility
            }
        }
        hiddenStockContainer = null
        HookLogger.i(TAG, "Stock AOD content restored")
    }

    private fun settleStockMotion(source: String) {
        val update = pendingStockMotionUpdate ?: return
        pendingStockMotionUpdate = null
        if (update.generation != attachmentGeneration) return
        HookLogger.i(TAG, "Stock scene motion settled source=$source zone=${update.zone}")
        enqueueGeometryUpdate(update.copy(startStockMotionReveal = true))
    }

    private fun fadeForStockMotion() {
        if (callbacks?.currentSurface() == null) return
        stockMotionTransitionActive = true
        startStockMotionAlphaAnimation(
            targetAlpha = 0f,
            durationMs = STOCK_MOTION_FADE_OUT_MS,
            completesTransition = false
        )
    }

    private fun startStockMotionAlphaAnimation(
        targetAlpha: Float,
        durationMs: Long,
        completesTransition: Boolean
    ) {
        val directSurface = callbacks?.currentSurface() ?: return
        mainHandler.removeCallbacks(stockMotionAlphaFrame)
        stockMotionAlphaFrom = directSurface.alpha
        stockMotionAlphaTo = targetAlpha.coerceIn(0f, 1f)
        stockMotionAlphaStartedAt = SystemClock.elapsedRealtime()
        stockMotionAlphaDurationMs = durationMs.coerceAtLeast(1L)
        stockMotionAlphaCompletesTransition = completesTransition
        stockMotionAlphaAnimationActive = true
        mainHandler.post(stockMotionAlphaFrame)
    }

    private fun cancelStockMotionTransition(resetAlpha: Boolean) {
        mainHandler.removeCallbacks(stockMotionAlphaFrame)
        stockMotionRevealPending = false
        positionUpdates.clearPendingReveal()
        stockMotionTransitionActive = false
        stockMotionAlphaAnimationActive = false
        stockMotionAlphaCompletesTransition = false
        stockMotionAlphaStartedAt = 0L
        stockMotionAlphaDurationMs = 0L
        if (resetAlpha) callbacks?.currentSurface()?.alpha = 1f
    }

    private fun enqueueGeometryUpdate(
        translationX: Float,
        translationY: Float,
        safeBottom: Int?
    ) = enqueueGeometryUpdate(
        AodPositionUpdate(
            attachmentGeneration,
            translationX,
            translationY,
            safeBottom,
            controlledClockTop,
            controlledClockBottom,
            controlledLyricTopSafe,
            sceneZone
        )
    )

    private fun enqueueGeometryUpdate(update: AodPositionUpdate) {
        if (callbacks?.currentSurface() == null || rootRef.get() == null) return
        if (positionUpdates.offer(update)) mainHandler.post(geometryUpdate)
    }

    private fun isBrightClockMorphPhase(root: ViewGroup): Boolean {
        val active = shouldUseBrightClockMorphGeometry(
            linkageMode = AodPositionHook.isLinkageMode(),
            morphingToAod = SystemUiClockMorphHook.isMorphingToAod(),
            linkageAwaitingDim = LinkageTransitionCoordinator.isAwaitingAodDimOwnership(),
            displayState = root.display?.state ?: -1
        )
        if (active != lastBrightClockMorphPhase) {
            lastBrightClockMorphPhase = active
            HookLogger.i(
                TAG,
                "Bright clock morph phase active=$active display=${root.display?.state ?: -1} " +
                    "physical=${SystemUiClockMorphHook.isMorphingToAod()} " +
                    "linkage=${LinkageTransitionCoordinator.isAwaitingAodDimOwnership()}"
            )
        }
        return active
    }

    private fun awaitingInitialManagedLinkageGeometry(): Boolean =
        stockWidgetControlActive &&
            AodPositionHook.isLinkageMode() &&
            (sceneZone == AodSceneZone.STOCK ||
                controlledClockTop == null || controlledClockBottom == null)

    private fun setDrawWakeRenewalActive(active: Boolean, settle: Boolean = false) {
        if (drawWakeRenewalActive == active) return
        drawWakeRenewalActive = active
        mainHandler.removeCallbacks(drawWakeRenewal)
        HookLogger.i(TAG, "Draw wake renewal active=$active")
        if (!active) {
            if (settle) fallbackDrawWakeLease.settle()
            else fallbackDrawWakeLease.release(clearReference = false)
            return
        }
        rootRef.get()?.let { pulseDrawWakeLock(it, DRAW_WAKE_LOCK_MS) }
        mainHandler.postDelayed(drawWakeRenewal, DRAW_WAKE_RENEW_INTERVAL_MS)
    }

    private fun hostWakeLock(root: ViewGroup): Any? =
        if (hostWakeLockRejected) null else readHierarchyField(root, HOST_WAKE_LOCK_FIELD)

    private fun pulseDrawWakeLock(root: ViewGroup, timeoutMs: Long = DRAW_WAKE_LOCK_MS) {
        val wakeLock = hostWakeLock(root)
        if (wakeLock != null) {
            val attempt = pulseHostDrawWakeLock(wakeLock, DRAW_WAKE_LOCK_MS)
            reportDrawWakePulse(attempt.result, wakeLock.javaClass.name, attempt.error)
            if (attempt.result == AodDrawWakePulseResult.SUCCESS) return
            // Without a draw lock the panel stays in DOZE_SUSPEND and shows none of our frames.
            hostWakeLockRejected = true
        }
        fallbackDrawWakeLease.pulse(root, timeoutMs)
    }

    private fun reportDrawWakePulse(
        result: AodDrawWakePulseResult,
        runtimeClass: String,
        error: Exception? = null
    ) {
        if (!shouldLogDrawWakePulseResult(lastDrawWakePulseResult, result) &&
            runtimeClass == lastDrawWakeRuntimeClass
        ) return
        lastDrawWakePulseResult = result
        lastDrawWakeRuntimeClass = runtimeClass
        val message = "Draw wake pulse result=${result.name.lowercase()} " +
            "class=${runtimeClass.ifEmpty { "none" }}"
        if (result == AodDrawWakePulseResult.SUCCESS) HookLogger.i(TAG, message)
        else HookLogger.w(TAG, message, error)
    }

    private fun schedulePostHandoffDiagnostics() {
        if (!HookLogger.traceEnabled) return
        cancelPostHandoffDiagnostics()
        val generation = ++postHandoffDiagnosticGeneration
        postHandoffEarlyGeneration = generation
        postHandoffLateGeneration = generation
        mainHandler.postDelayed(postHandoffDiagnosticEarly, POST_HANDOFF_EARLY_MS)
        mainHandler.postDelayed(postHandoffDiagnosticLate, POST_HANDOFF_LATE_MS)
    }

    private fun cancelPostHandoffDiagnostics() {
        postHandoffDiagnosticGeneration++
        postHandoffEarlyGeneration = -1L
        postHandoffLateGeneration = -1L
        mainHandler.removeCallbacks(postHandoffDiagnosticEarly)
        mainHandler.removeCallbacks(postHandoffDiagnosticLate)
    }

    private fun logPostHandoffSurfaceState(label: String, generation: Long) {
        if (!HookLogger.traceEnabled || generation != postHandoffDiagnosticGeneration) return
        val cb = callbacks ?: return
        val root = rootRef.get()
        val directSurface = cb.currentSurface()
        HookLogger.i(
            TAG,
            "Post-handoff $label role=$sceneRole handoff=$handoffActive " +
                "display=${root?.display?.state ?: -1} " +
                "root=${root?.width}x${root?.height} attached=${directSurface?.isAttachedToWindow} " +
                "surface=${directSurface?.visibility} alpha=${directSurface?.alpha}/" +
                "${directSurface?.transitionAlpha} rect=${directSurface?.left},${directSurface?.top}.." +
                "${directSurface?.right},${directSurface?.bottom} scale=${directSurface?.scaleX}/" +
                "${directSurface?.scaleY} translation=${directSurface?.translationX}/" +
                "${directSurface?.translationY} canvas=${cb.currentCanvasVisibility()} " +
                "effAlpha=${directSurface?.let(cb::effectiveSurfaceAlpha)} " +
                "alphaChain=${directSurface?.let(cb::surfaceAlphaChain)} " +
                "render=${cb.currentSnapshotRenderable()} wake=${lastDrawWakePulseResult ?: fallbackDrawWakeLease.lastPulseResult}"
        )
    }

    private const val DRAW_WAKE_LOCK_MS = SystemDrawWakeLease.DRAW_WAKE_LOCK_MS
    private const val DRAW_WAKE_RENEW_INTERVAL_MS = SystemDrawWakeLease.DRAW_WAKE_RENEW_INTERVAL_MS
    private const val DRAW_WAKE_SETTLE_MS = SystemDrawWakeLease.DRAW_WAKE_SETTLE_MS
    private const val STATIC_FRAME_WAKE_MS = 1_000L
    private const val POST_HANDOFF_EARLY_MS = 1_000L
    private const val POST_HANDOFF_LATE_MS = 7_000L
    private const val AOD_ANIMATION_FRAME_MS = 16L
    private const val STOCK_MOTION_SETTLE_TIMEOUT_MS = 1_500L
    private const val STOCK_MOTION_FADE_OUT_MS = 150L
    private const val STOCK_MOTION_FADE_IN_MS = 180L
    private const val MIN_RENDERED_CLOCK_ALPHA = 0.02f
    private const val MANAGED_BURN_IN_RETRY_MS = 1_000L
    private const val MAX_MANAGED_POSITION_RETRIES = 5
}
