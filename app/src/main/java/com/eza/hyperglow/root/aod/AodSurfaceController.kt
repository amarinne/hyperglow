package com.eza.hyperglow.root.aod

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.content.Context
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Display
import android.view.Gravity
import android.view.Surface
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import com.eza.hyperglow.customization.CompiledCustomization
import com.eza.hyperglow.customization.CompiledSurfaceProfile
import com.eza.hyperglow.customization.SceneCompiler
import com.eza.hyperglow.root.platform.HostCapabilityRegistry
import com.eza.hyperglow.root.platform.HookLogger
import com.eza.hyperglow.root.platform.SurfaceEvidence
import com.eza.hyperglow.root.projection.LyricKeepAliveSignal
import com.eza.hyperglow.root.projection.LyricRenderContent
import com.eza.hyperglow.root.projection.LyricRetentionAnchor
import com.eza.hyperglow.root.projection.LyricSnapshot
import com.eza.hyperglow.root.projection.PAUSED_AOD_KEEP_ALIVE_MS
import com.eza.hyperglow.root.projection.SystemUiLyricProjectionRuntime
import com.eza.hyperglow.root.projection.SystemUiLyricSubscriber
import com.eza.hyperglow.root.projection.isAuthorizedForPresentation
import com.eza.hyperglow.root.projection.nextLyricRetentionAnchor
import com.eza.hyperglow.root.projection.pauseLingerRemainingMs
import com.eza.hyperglow.root.render.AodLyricCanvasView
import com.eza.hyperglow.root.render.AodOrientationMonitor
import com.eza.hyperglow.root.render.AodSpicyAnimationView
import com.eza.hyperglow.root.render.EFFECTIVE_ALPHA_THRESHOLD
import com.eza.hyperglow.root.render.frameworkRotationStepApplies
import com.eza.hyperglow.root.render.metadataWidgetHeightDp
import com.eza.hyperglow.root.render.toAodCanvasContent
import com.eza.hyperglow.root.surface.LyricSurfaceKind
import com.eza.hyperglow.root.surface.PlacementEngine
import com.eza.hyperglow.root.surface.SurfaceEnvironment
import com.eza.hyperglow.root.surface.WidgetMeasurement
import java.lang.ref.WeakReference
import kotlin.math.roundToInt

/**
 * Host-neutral AOD overlay controller.
 *
 * Owns projection subscription, snapshot retention/pause linger, orientation rotation,
 * logical canvas presentation, and overlay layout orchestration. All OEM-specific mechanics
 * live behind the attached [AodHostAdapter].
 */
internal object AodSurfaceController : SystemUiLyricSubscriber {
    private const val TAG = "AodSurfaceController"
    private const val SURFACE_TAG = "hyper_aod_lyrics_surface"

    private val mainHandler = Handler(Looper.getMainLooper())
    private var attachmentGeneration = 0L
    private var environment = SurfaceEnvironment(LyricSurfaceKind.AOD, 0L)
    private var rootRef = WeakReference<ViewGroup>(null)
    private var activeHost: AodHostAdapter? = null
    private var surface: LinearLayout? = null
    private var lyricCanvas: AodLyricCanvasView? = null
    private var spicyAnimationView: AodSpicyAnimationView? = null

    private var latestSnapshot: LyricSnapshot? = null
    private var lastVisibleSnapshot: LyricSnapshot? = null
    private var retainedMediaSnapshot: LyricSnapshot? = null
    private var retentionAnchor: LyricRetentionAnchor? = null
    private var stockMediaPlayerPresent = false
    private var customization: CompiledCustomization? = null
    private var runtimeProfile: CompiledSurfaceProfile? = null
    private var lastRenderContent: LyricRenderContent? = null
    private var lastWakeSignal = Long.MIN_VALUE

    private var lastLayoutBlockTrace: String? = null
    private var lastSnapshotTrace: String? = null
    private var lastLayoutTrace: String? = null

    /** Stock AOD reservations the fullscreen canvas must respect in portrait. */
    private var clockReserveTopPx = 0
    private var clockReserveBottomPx = 0

    private var suppressStockAodContent = false
    private var rotateWithDevice = false
    private var rotationMode = "portrait"
    private var rotationSettleMs = 1_000L
    private var portraitAnchor = 0.5f
    private var landscapeAnchor = 0.5f
    private var landscapeTextScale = 1f
    private var canvasPaddingPortraitXPercent = 2f
    private var canvasPaddingPortraitYPercent = 2f
    private var canvasPaddingLandscapeXPercent = 2f
    private var canvasPaddingLandscapeYPercent = 2f
    private val orientationTransition = AodOrientationTransition()
    private val lastOrientationStep: Int get() = orientationTransition.targetStep
    private var lastLogicalPadX = 0
    private var lastLogicalPadY = 0
    private var fullscreenBurnInActive = false
    private var fullscreenBurnInStep = 0
    private var fullscreenBurnInIntervalMs = FULLSCREEN_BURN_IN_DEFAULT_INTERVAL_MS
    private var fullscreenBurnInOffset = FullscreenBurnInOffset.ZERO

    private var displayManager: DisplayManager? = null
    private var observedDisplay = AodObservedDisplay()

    private var initialRevealPending = true
    private var initialRevealActive = false
    private var initialRevealStartedAt = 0L
    private var initialRevealDurationMs = 0L

    private var layoutRequestPending = false

    private val layoutRequest = Runnable {
        layoutRequestPending = false
        val root = rootRef.get() ?: return@Runnable
        val directSurface = surface ?: return@Runnable
        val host = activeHost ?: return@Runnable
        layoutSurface(root, directSurface, host)
    }

    private val fullscreenBurnInTick = object : Runnable {
        override fun run() {
            if (!fullscreenBurnInActive) return
            val root = rootRef.get()
            val directSurface = surface
            val host = activeHost
            val renderable = latestSnapshot?.let(::canRenderAod) == true
            if (root == null || directSurface == null || host == null ||
                !shouldRunFullscreenBurnIn(
                    suppressStockAodContent = suppressStockAodContent,
                    stockContentHidden = host.isStockContentHidden(),
                    surfaceAttached = true,
                    renderable = renderable
                )
            ) {
                resetFullscreenBurnIn()
                return
            }
            // A dark panel cannot burn in, and a redraw would only take a wake lock for it.
            if (observedDisplay.state != Display.STATE_OFF) {
                fullscreenBurnInStep = (fullscreenBurnInStep + 1) % fullscreenBurnInStepCount()
                if (applyFullscreenBurnInOffset(root, directSurface, invalidate = true)) {
                    host.presentStaticFrame(root)
                }
            }
            mainHandler.postDelayed(this, fullscreenBurnInIntervalMs)
        }
    }

    private val layoutChangeListener = View.OnLayoutChangeListener {
        _, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
        if (didLayoutBoundsChange(left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom)) {
            scheduleLayoutUpdate()
        }
    }

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = Unit

        override fun onDisplayRemoved(displayId: Int) = Unit

        override fun onDisplayChanged(displayId: Int) {
            val display = rootRef.get()?.display ?: return
            val outcome = resolveAodDisplayChange(
                observedDisplay,
                eventDisplayId = displayId,
                rootDisplayId = display.displayId,
                rootDisplayState = display.state
            )
            observedDisplay = outcome.observed
            if (!outcome.matched) return
            if (outcome.stateChanged) {
                HookLogger.i(TAG, "AOD root display state=${outcome.observed.state} displayId=$displayId")
            }
            activeHost?.onDisplayStateChanged(outcome.observed.state)
            handleDisplayRotation(display.rotation)
            if (outcome.syncCadence) lyricCanvas?.syncCadenceIfNeeded()
            if (outcome.stateChanged) scheduleLayoutUpdate()
        }
    }

    private val pausedKeepAliveExpiry = Runnable {
        val retained = retainedMediaSnapshot ?: return@Runnable
        if (!retained.playbackActive || retained.pauseRetentionEligible) return@Runnable
        if (!hasTransportRetentionExpired(retained, SystemClock.elapsedRealtime())) return@Runnable
        retainedMediaSnapshot = null
        latestSnapshot = latestSnapshot?.takeUnless { it.revision == retained.revision }
        lastVisibleSnapshot = null
        retentionAnchor = null
        HookLogger.i(TAG, "AOD transport retention expired")
        hideSurfaceOnly(pulse = false)
    }

    private val pauseLingerExpiry = object : Runnable {
        override fun run() {
            val retained = retainedMediaSnapshot?.takeIf { it.pauseRetentionEligible } ?: return
            val remaining = pauseLingerRemainingMs(
                retained.sampledAtElapsedMs,
                customization?.pauseLingerMs ?: 5_000L,
                SystemClock.elapsedRealtime()
            )
            if (remaining != null) {
                if (remaining != Long.MAX_VALUE) mainHandler.postDelayed(this, remaining)
                return
            }
            retainedMediaSnapshot = null
            lastVisibleSnapshot = null
            latestSnapshot = latestSnapshot?.takeUnless { it === retained }
            hideSurfaceOnly(pulse = false)
        }
    }

    private val initialRevealFrame = object : Runnable {
        override fun run() {
            if (!initialRevealActive) return
            val directSurface = surface ?: return finishInitialReveal()
            val host = activeHost ?: return finishInitialReveal()
            val elapsed = (SystemClock.elapsedRealtime() - initialRevealStartedAt).coerceAtLeast(0L)
            val linear = (elapsed / initialRevealDurationMs.coerceAtLeast(1L).toFloat())
                .coerceIn(0f, 1f)
            directSurface.alpha = smoothAodRevealProgress(linear)
            directSurface.invalidate()
            rootRef.get()?.invalidate()
            if (linear < 1f) {
                host.scheduleRevealFrame(directSurface, this, immediate = false)
            } else {
                finishInitialReveal()
            }
        }
    }

    private val hostCallbacks = object : AodHostCallbacks {
        override fun requestLayout() {
            if (Looper.myLooper() == Looper.getMainLooper()) {
                scheduleLayoutUpdate()
            } else {
                mainHandler.post { scheduleLayoutUpdate() }
            }
        }

        override fun layoutNow() {
            if (Looper.myLooper() == Looper.getMainLooper()) {
                runLayoutNow()
            } else {
                mainHandler.post { runLayoutNow() }
            }
        }

        override fun onSceneActiveChanged(active: Boolean) {
            lyricCanvas?.setSceneActive(active)
            if (!active) {
                hideSurfaceOnly(pulse = false)
            }
            updateDrawWake()
        }

        override fun onHandoffStateChanged(active: Boolean) {
            if (active) {
                initialRevealPending = false
                finishInitialReveal()
                cancelOrientationFadeAndCommit()
            }
            lyricCanvas?.setHandoffActive(active)
        }

        override fun onTransitionFailedHiddenChanged(hidden: Boolean) {
            if (hidden) hideSurfaceOnly()
        }

        override fun onExternalSnapshot(snapshot: LyricSnapshot) {
            onLyricSnapshot(snapshot)
        }

        override fun hideSurface(pulse: Boolean) {
            hideSurfaceOnly(pulse = pulse)
        }

        override fun currentSurface(): View? = surface

        override fun currentCanvasVisibility(): Int? = lyricCanvas?.visibility

        override fun currentRoot(): ViewGroup? = rootRef.get()

        override fun currentSnapshot(): LyricSnapshot? = latestSnapshot

        override fun currentSnapshotRenderable(): Boolean =
            latestSnapshot?.let(::canRenderAod) == true

        override fun isInitialRevealActive(): Boolean = initialRevealActive

        override fun currentEnvironment(): SurfaceEnvironment = environment

        override fun updateEnvironment(transform: (SurfaceEnvironment) -> SurfaceEnvironment) {
            environment = transform(environment)
        }

        override fun attachmentGeneration(): Long = attachmentGeneration

        override fun effectiveSurfaceAlpha(view: View): Float =
            this@AodSurfaceController.effectiveSurfaceAlpha(view)

        override fun surfaceAlphaChain(view: View): String =
            this@AodSurfaceController.surfaceAlphaChain(view)
    }

    override val surfaceKind = LyricSurfaceKind.AOD

    fun attach(root: ViewGroup, hostAdapter: AodHostAdapter) {
        mainHandler.post {
            try {
                HostCapabilityRegistry.observeContext(root.context)
                SystemUiLyricProjectionRuntime.projection.reportCapabilities()
                if (!hostAdapter.isSurfaceCapabilityAvailable()) {
                    if (rootRef.get() != null || surface != null) detachCurrent()
                    HookLogger.w(TAG, "AOD surface capability unavailable; surface disabled")
                    SurfaceEvidence.once("aod_surface_disabled_capability")
                    return@post
                }
                if (!hostAdapter.canAttach(root)) {
                    return@post
                }
                if (rootRef.get() === root && surface != null && activeHost === hostAdapter) {
                    return@post
                }
                detachCurrent()
                attachmentGeneration++
                activeHost = hostAdapter
                environment = SurfaceEnvironment(
                    LyricSurfaceKind.AOD,
                    attachmentGeneration,
                    fullAodSupported = hostAdapter.supportsFullAod(),
                    videoDepthSupported = hostAdapter.supportsVideoDepth()
                )
                rootRef = WeakReference(root)
                observeDisplayState(root)
                val directSurface = buildSurface(root, hostAdapter)
                surface = directSurface
                root.overlay.add(directSurface)
                root.addOnLayoutChangeListener(layoutChangeListener)
                hostAdapter.onAttach(root, directSurface, attachmentGeneration, hostCallbacks)
                lyricCanvas?.setSceneActive(hostAdapter.isSceneActive())
                val generation = attachmentGeneration
                root.post {
                    if (generation == attachmentGeneration && rootRef.get() === root) {
                        refreshObservedDisplay(root)
                        hostAdapter.onPostAttachReplay(root)
                        val laidOut = layoutSurface(root, directSurface, hostAdapter)
                        HookLogger.i(
                            TAG,
                            "Attach layout replay result=$laidOut root=${root.width}x${root.height} " +
                                "snapshot=${latestSnapshot?.revision}"
                        )
                    }
                }
                SystemUiLyricProjectionRuntime.projection.attach(this, root.context)
                HookLogger.i(TAG, "Surface attached host=${hostAdapter.hostId}")
                SurfaceEvidence.once("aod_surface_attached")
            } catch (error: Exception) {
                try {
                    detachCurrent()
                } catch (cleanupError: Exception) {
                    HookLogger.w(TAG, "Attach cleanup failed", cleanupError)
                }
                SurfaceEvidence.once("aod_surface_attach_failed")
                HookLogger.e(TAG, "Attach failed", error)
            }
        }
    }

    fun detach(root: ViewGroup) {
        mainHandler.post {
            if (rootRef.get() !== root) return@post
            try {
                detachCurrent()
            } catch (error: Exception) {
                HookLogger.e(TAG, "Detach failed", error)
            }
        }
    }

    fun onStockMediaPlayerPresenceChanged(present: Boolean) {
        val update = update@{
            val wasPresent = stockMediaPlayerPresent
            if (wasPresent == present) return@update
            stockMediaPlayerPresent = present
            if (present) {
                latestSnapshot?.takeUnless { it.visible }?.let(::onLyricSnapshot)
                return@update
            }
            if (!shouldClearAodForMediaPlayerRemoval(wasPresent, present)) return@update
            cancelPausedKeepAliveExpiry()
            cancelPauseLingerExpiry()
            retainedMediaSnapshot = null
            lastVisibleSnapshot = null
            latestSnapshot = null
            hideSurfaceOnly(pulse = false)
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            update()
        } else {
            mainHandler.post(update)
        }
    }

    override fun onLyricSnapshot(snapshot: LyricSnapshot) {
        val host = activeHost
        val incomingSnapshot = host?.resolveIncomingSnapshot(snapshot) ?: snapshot
        if (incomingSnapshot.visible) lastVisibleSnapshot = incomingSnapshot
        else if (lastVisibleSnapshot == null) {
            lastVisibleSnapshot = SystemUiLyricProjectionRuntime.projection.cachedVisibleSnapshot()
        }
        val nowElapsedMs = SystemClock.elapsedRealtime()
        retentionAnchor = nextLyricRetentionAnchor(
            incomingSnapshot,
            retentionAnchor,
            nowElapsedMs
        )
        retainedMediaSnapshot = retainedAodSnapshotAfterUpdate(
            incomingSnapshot,
            lastVisibleSnapshot,
            retainedMediaSnapshot,
            retentionAnchor,
            stockMediaPlayerPresent,
            nowElapsedMs,
            customization?.pauseLingerMs ?: 5_000L
        )
        schedulePausedKeepAliveExpiry(retainedMediaSnapshot)
        schedulePauseLingerExpiry(retainedMediaSnapshot)
        val resolvedSnapshot = if (incomingSnapshot.visible) {
            incomingSnapshot
        } else {
            retainedMediaSnapshot ?: incomingSnapshot
        }
        val wasFollowingPosition = latestSnapshot?.positionFollowingEnabled == true
        latestSnapshot = resolvedSnapshot
        if (!incomingSnapshot.visible && retainedMediaSnapshot == null &&
            !incomingSnapshot.playbackActive
        ) {
            lastVisibleSnapshot = null
        }
        val renderable = canRenderAod(resolvedSnapshot)
        if (HookLogger.traceEnabled) {
            val snapshotTrace =
                "Snapshot revision=${resolvedSnapshot.revision} visible=${resolvedSnapshot.visible} " +
                    "retained=${retainedMediaSnapshot != null && !incomingSnapshot.visible} " +
                    "lineLevel=${resolvedSnapshot.lineLevelSync} " +
                    "keepAlive=${resolvedSnapshot.keepAlive} " +
                    "suppress=${resolvedSnapshot.suppressStockAodContent} " +
                    "textLen=${resolvedSnapshot.original.length} " +
                    "render=$renderable " +
                    "surface=${surface != null}/${surface?.visibility} " +
                    "root=${rootRef.get()?.width}x${rootRef.get()?.height} " +
                    "failed=${host?.isTransitionFailedHidden() == true}"
            if (snapshotTrace != lastSnapshotTrace) {
                lastSnapshotTrace = snapshotTrace
                HookLogger.i(TAG, snapshotTrace)
            }
        }
        suppressStockAodContent = resolvedSnapshot.suppressStockAodContent
        rotateWithDevice = resolvedSnapshot.aodRotateWithDevice
        rotationMode = resolvedSnapshot.aodRotationMode
        rotationSettleMs = resolvedSnapshot.aodRotationSettleMs
        // Presentation knobs only update from a renderable snapshot so hidden teardown snapshots
        // carrying defaults cannot flash canvas sizing.
        if (renderable) {
            portraitAnchor = resolvedSnapshot.aodCanvasAnchor
            landscapeAnchor = resolvedSnapshot.aodCanvasAnchorLandscape
            landscapeTextScale = resolvedSnapshot.aodLandscapeTextScale
            canvasPaddingPortraitXPercent = resolvedSnapshot.aodCanvasPaddingPortraitXPercent
            canvasPaddingPortraitYPercent = resolvedSnapshot.aodCanvasPaddingPortraitYPercent
            canvasPaddingLandscapeXPercent = resolvedSnapshot.aodCanvasPaddingLandscapeXPercent
            canvasPaddingLandscapeYPercent = resolvedSnapshot.aodCanvasPaddingLandscapeYPercent
        }
        applyCanvasPresentation()
        val wasStockHidden = host?.isStockContentHidden() == true
        host?.onSnapshotUpdated(resolvedSnapshot, renderable, wasFollowingPosition)
        updateOrientationMonitor()
        syncFullscreenBurnIn(renderable, resolvedSnapshot.burnInIntervalMs)
        if (!renderable) {
            hideSurfaceOnly()
            return
        }
        val demo = resolvedSnapshot.metadata.startsWith("AOD DEMO")
        val renderContent = resolvedSnapshot.renderContent()
        val directSurface = surface ?: return
        val root = rootRef.get() ?: return
        val attachedHost = host ?: return
        val wakeRequired = isNewAodWakeSignal(lastWakeSignal, resolvedSnapshot.wakeSignal)
        lastWakeSignal = resolvedSnapshot.wakeSignal
        if (renderContent == lastRenderContent && directSurface.visibility == View.VISIBLE) {
            updateDrawWake()
            requestWakeIfAllowed(attachedHost, root, directSurface, wakeRequired)
            return
        }
        val canReuseLayout = runtimeProfile != null &&
            wasStockHidden == attachedHost.isStockContentHidden() &&
            shouldReuseAodSurfaceLayout(
                surfaceVisible = directSurface.visibility == View.VISIBLE,
                surfaceLeft = directSurface.left,
                surfaceTop = directSurface.top,
                surfaceRight = directSurface.right,
                surfaceBottom = directSurface.bottom,
                rootWidth = root.width,
                rootHeight = root.height,
                canvasWidth = lyricCanvas?.width ?: 0,
                canvasHeight = lyricCanvas?.height ?: 0,
                expectedCanvasWidth = (root.width - directSurface.paddingLeft - directSurface.paddingRight)
                    .coerceAtLeast(0),
                layoutRequested = directSurface.isLayoutRequested
            )
        if (!canReuseLayout && !layoutSurface(root, directSurface, attachedHost)) return
        lyricCanvas?.setContent(resolvedSnapshot.toAodCanvasContent(effectiveAodProfile()))
        lastRenderContent = renderContent
        lyricCanvas?.visibility = if (demo) View.GONE else View.VISIBLE
        spicyAnimationView?.visibility = if (demo) View.VISIBLE else View.GONE
        if (demo) spicyAnimationView?.start() else spicyAnimationView?.stop()
        directSurface.visibility = View.VISIBLE
        updateDrawWake()
        attachedHost.onSurfaceRendered(canReuseLayout)
        requestWakeIfAllowed(attachedHost, root, directSurface, wakeRequired)
    }

    override fun onLyricKeepAlive(signal: LyricKeepAliveSignal) {
        val nowElapsedMs = SystemClock.elapsedRealtime()
        val expiredTransport = retainedMediaSnapshot?.takeIf {
            it.playbackActive && !it.pauseRetentionEligible &&
                hasTransportRetentionExpired(it, nowElapsedMs)
        }
        if (expiredTransport != null) {
            retainedMediaSnapshot = null
            latestSnapshot = latestSnapshot?.takeUnless { it.revision == expiredTransport.revision }
            lastVisibleSnapshot = null
            retentionAnchor = null
            HookLogger.i(TAG, "Ignored keepalive for expired AOD transport retention")
            hideSurfaceOnly(pulse = false)
            return
        }
        val retained = retainedMediaSnapshot
        schedulePausedKeepAliveExpiry(retained)
        val effectiveKeepAlive = retainedKeepAliveFromSignal(retained, signal.keepAlive)
        latestSnapshot = latestSnapshot?.copy(
            updatedAtElapsedMs = signal.updatedAtElapsedMs,
            keepAlive = effectiveKeepAlive,
            wakeSignal = signal.wakeSignal,
            playbackActive = signal.playbackActive,
            pauseRetentionEligible = signal.pauseRetentionEligible
        )
        updateDrawWake()
        val wakeRequired = isNewAodWakeSignal(lastWakeSignal, signal.wakeSignal)
        lastWakeSignal = signal.wakeSignal
        if (!effectiveKeepAlive && !wakeRequired) return
        val directSurface = surface ?: return
        val root = rootRef.get() ?: return
        val host = activeHost ?: return
        requestWakeIfAllowed(host, root, directSurface, wakeRequired)
    }

    override fun onLyricProjectionDisconnected() {
        cancelPausedKeepAliveExpiry()
        cancelPauseLingerExpiry()
        latestSnapshot = null
        lastVisibleSnapshot = null
        retainedMediaSnapshot = null
        retentionAnchor = null
        customization = null
        runtimeProfile = null
        hideSurfaceOnly(pulse = false)
    }

    override fun onLyricProjectionStale() {
        cancelPausedKeepAliveExpiry()
        cancelPauseLingerExpiry()
        latestSnapshot = null
        lastVisibleSnapshot = null
        retainedMediaSnapshot = null
        retentionAnchor = null
        hideSurfaceOnly(pulse = false)
    }

    override fun onCustomization(configuration: CompiledCustomization) {
        customization = configuration
        val retained = retainedMediaSnapshot?.takeIf { snapshot ->
            !snapshot.pauseRetentionEligible || pauseLingerRemainingMs(
                snapshot.sampledAtElapsedMs,
                configuration.pauseLingerMs,
                SystemClock.elapsedRealtime()
            ) != null
        }
        if (retainedMediaSnapshot != null && retained == null) {
            retainedMediaSnapshot = null
            lastVisibleSnapshot = null
            latestSnapshot = null
            cancelPauseLingerExpiry()
            hideSurfaceOnly(pulse = false)
            return
        }
        runtimeProfile = null
        lastRenderContent = null
        SystemUiLyricProjectionRuntime.projection.cachedSnapshot()?.let(::onLyricSnapshot)
    }

    private fun schedulePausedKeepAliveExpiry(retained: LyricSnapshot?) {
        mainHandler.removeCallbacks(pausedKeepAliveExpiry)
        if (retained?.playbackActive != true || retained.pauseRetentionEligible) return
        val pausedForMs = (SystemClock.elapsedRealtime() - retained.sampledAtElapsedMs)
            .coerceAtLeast(0L)
        val delayMs = (PAUSED_AOD_KEEP_ALIVE_MS - pausedForMs).coerceAtLeast(0L)
        mainHandler.postDelayed(pausedKeepAliveExpiry, delayMs)
    }

    private fun cancelPausedKeepAliveExpiry() {
        mainHandler.removeCallbacks(pausedKeepAliveExpiry)
    }

    private fun schedulePauseLingerExpiry(retained: LyricSnapshot?) {
        cancelPauseLingerExpiry()
        retained?.takeIf { it.pauseRetentionEligible } ?: return
        val remaining = pauseLingerRemainingMs(
            retained.sampledAtElapsedMs,
            customization?.pauseLingerMs ?: 5_000L,
            SystemClock.elapsedRealtime()
        ) ?: run {
            retainedMediaSnapshot = null
            lastVisibleSnapshot = null
            latestSnapshot = latestSnapshot?.takeUnless { it === retained }
            hideSurfaceOnly(pulse = false)
            return
        }
        if (remaining != Long.MAX_VALUE) mainHandler.postDelayed(pauseLingerExpiry, remaining)
    }

    private fun cancelPauseLingerExpiry() {
        mainHandler.removeCallbacks(pauseLingerExpiry)
    }

    private fun hideSurfaceOnly(pulse: Boolean = true) {
        val renderable = latestSnapshot?.let(::canRenderAod) == true
        val host = activeHost
        host?.onSurfaceHidden(renderable = renderable)
        resetFullscreenBurnIn()
        finishInitialReveal(updateGuard = false)
        val wasVisible = surface?.visibility == View.VISIBLE
        surface?.visibility = View.GONE
        updateOrientationMonitor()
        cancelOrientationFadeAndCommit()
        surface?.animate()?.cancel()
        surface?.alpha = 1f
        lyricCanvas?.stop()
        lyricCanvas?.visibility = View.GONE
        spicyAnimationView?.stop()
        spicyAnimationView?.visibility = View.GONE
        lastRenderContent = null
        updateDrawWake(surfaceWasVisible = wasVisible)
        host?.onHideCompleted(rootRef.get(), wasVisible, pulse)
    }

    private fun detachCurrent() {
        attachmentGeneration++
        AodOrientationMonitor.stop()
        suppressStockAodContent = false
        rotateWithDevice = false
        rotationMode = "portrait"
        rotationSettleMs = 1_000L
        portraitAnchor = 0.5f
        landscapeAnchor = 0.5f
        landscapeTextScale = 1f
        canvasPaddingPortraitXPercent = 2f
        canvasPaddingPortraitYPercent = 2f
        canvasPaddingLandscapeXPercent = 2f
        canvasPaddingLandscapeYPercent = 2f
        surface?.animate()?.setListener(null)
        surface?.animate()?.cancel()
        orientationTransition.reset()
        lastLogicalPadX = 0
        lastLogicalPadY = 0
        resetFullscreenBurnIn()
        clockReserveTopPx = 0
        clockReserveBottomPx = 0
        layoutRequestPending = false
        mainHandler.removeCallbacks(layoutRequest)
        cancelPausedKeepAliveExpiry()
        cancelPauseLingerExpiry()
        finishInitialReveal(updateGuard = false)
        val previousRoot = rootRef.get()
        val previousHost = activeHost
        previousHost?.onDetach(previousRoot)
        SystemUiLyricProjectionRuntime.projection.detach(this)
        previousRoot?.removeOnLayoutChangeListener(layoutChangeListener)
        displayManager?.unregisterDisplayListener(displayListener)
        displayManager = null
        observedDisplay = AodObservedDisplay()
        surface?.let { directSurface ->
            previousRoot?.overlay?.remove(directSurface)
            (directSurface.parent as? ViewGroup)?.removeView(directSurface)
        }
        activeHost = null
        surface = null
        lyricCanvas = null
        spicyAnimationView = null
        rootRef.clear()
        latestSnapshot = null
        lastVisibleSnapshot = null
        retainedMediaSnapshot = null
        retentionAnchor = null
        stockMediaPlayerPresent = false
        customization = null
        runtimeProfile = null
        lastRenderContent = null
        lastWakeSignal = Long.MIN_VALUE
        initialRevealPending = true
        initialRevealActive = false
        initialRevealStartedAt = 0L
        initialRevealDurationMs = 0L
        lastLayoutBlockTrace = null
        lastSnapshotTrace = null
        lastLayoutTrace = null
        environment = SurfaceEnvironment(LyricSurfaceKind.AOD, attachmentGeneration)
    }

    private fun effectiveRotateActive(): Boolean =
        rotationMode == "auto" && suppressStockAodContent &&
            activeHost?.isStockContentHidden() == true &&
            activeHost?.isSurfaceCapabilityAvailable() == true

    private fun effectiveFixedOrientationStep(): Int = when (rotationMode) {
        "landscape" -> 90
        "landscape_reverse" -> 270
        else -> 0
    }

    private fun updateOrientationMonitor() {
        val stockHidden = activeHost?.isStockContentHidden() == true
        if (effectiveRotateActive()) {
            val context = rootRef.get()?.context ?: return
            if (AodOrientationMonitor.activeSettleMs() != rotationSettleMs) {
                AodOrientationMonitor.stop()
            }
            if (!AodOrientationMonitor.isActive()) {
                AodOrientationMonitor.start(context, rotationSettleMs, ::onOrientationStep)
                AodOrientationMonitor.rebase(lastOrientationStep)
            }
        } else {
            AodOrientationMonitor.stop()
            val step = if (suppressStockAodContent && stockHidden) {
                effectiveFixedOrientationStep()
            } else {
                0
            }
            if (orientationTransition.needsUpdate(step)) applyCanvasOrientation(step)
        }
    }

    private fun onOrientationStep(step: Int) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            applyCanvasOrientation(step)
        } else {
            mainHandler.post { applyCanvasOrientation(step) }
        }
    }

    /** Framework display rotation is already settled, so it commits without sensor debounce. */
    private fun handleDisplayRotation(rotation: Int) {
        if (rotationMode != "auto" || activeHost?.isStockContentHidden() != true) return
        val step = when (rotation) {
            Surface.ROTATION_90 -> 90
            Surface.ROTATION_180 -> 180
            Surface.ROTATION_270 -> 270
            else -> 0
        }
        if (!frameworkRotationStepApplies(step, AodOrientationMonitor.committedStep())) return
        AodOrientationMonitor.rebase(step)
        if (Looper.myLooper() == Looper.getMainLooper()) {
            applyCanvasOrientation(step)
        } else {
            mainHandler.post { applyCanvasOrientation(step) }
        }
    }

    private fun applyCanvasOrientation(step: Int) {
        val directSurface = surface ?: return
        val root = rootRef.get() ?: return
        val host = activeHost ?: return
        val canvas = lyricCanvas ?: return
        val allowFade = directSurface.visibility == View.VISIBLE &&
            !initialRevealPending && !initialRevealActive &&
            !host.isHandoffActive() && !host.holdsSurfaceAlpha()
        val hadOrientationFade = orientationTransition.fadeActive
        when (val action = orientationTransition.request(step, allowFade = allowFade)) {
            AodOrientationAction.None -> return
            is AodOrientationAction.ApplyImmediately -> {
                HookLogger.i(TAG, "AOD canvas orientation step=${action.step} immediate=true")
                if (hadOrientationFade) {
                    directSurface.animate().setListener(null)
                    directSurface.animate().cancel()
                }
                commitCanvasOrientation(
                    root = root,
                    directSurface = directSurface,
                    host = host,
                    canvas = canvas,
                    step = action.step,
                    relayout = directSurface.visibility == View.VISIBLE
                )
            }
            is AodOrientationAction.Fade -> {
                HookLogger.i(TAG, "AOD canvas orientation step=${action.step}")
                directSurface.animate().setListener(null)
                directSurface.animate().cancel()
                directSurface.animate().alpha(0f).setDuration(ORIENTATION_FADE_OUT_MS)
                    .setListener(object : AnimatorListenerAdapter() {
                        private var cancelled = false

                        override fun onAnimationCancel(animation: Animator) {
                            cancelled = true
                            directSurface.animate().setListener(null)
                            handleExternalOrientationCancel(
                                token = action.token,
                                root = root,
                                directSurface = directSurface,
                                host = host,
                                canvas = canvas
                            )
                        }

                        override fun onAnimationEnd(animation: Animator) {
                            directSurface.animate().setListener(null)
                            if (cancelled) return
                            if (surface !== directSurface || rootRef.get() !== root ||
                                activeHost !== host || lyricCanvas !== canvas ||
                                !orientationTransition.commitFadeOut(action.token)
                            ) return
                            commitCanvasOrientation(
                                root = root,
                                directSurface = directSurface,
                                host = host,
                                canvas = canvas,
                                step = action.step,
                                relayout = true
                            )
                            val surfaceAttached = surface === directSurface &&
                                rootRef.get() === root &&
                                activeHost === host &&
                                lyricCanvas === canvas
                            when (
                                orientationTransition.resolvePostFadeOut(
                                    expectedToken = action.token,
                                    surfaceAttached = surfaceAttached,
                                    surfaceVisible = directSurface.visibility == View.VISIBLE,
                                    handoffActive = host.isHandoffActive(),
                                    initialRevealActive = initialRevealActive,
                                    hostHoldsAlpha = host.holdsSurfaceAlpha()
                                )
                            ) {
                                AodFadeOutEndOutcome.ABORT_RESTORE_ALPHA -> {
                                    directSurface.alpha = 1f
                                    return
                                }
                                AodFadeOutEndOutcome.ABORT_KEEP_ALPHA -> return
                                AodFadeOutEndOutcome.START_FADE_IN -> Unit
                            }
                            directSurface.alpha = 0f
                            directSurface.animate().cancel()
                            directSurface.animate().alpha(1f).setDuration(ORIENTATION_FADE_IN_MS)
                                .setListener(object : AnimatorListenerAdapter() {
                                    private var fadeInCancelled = false

                                    override fun onAnimationCancel(animation: Animator) {
                                        fadeInCancelled = true
                                        directSurface.animate().setListener(null)
                                        orientationTransition.cancelIfToken(action.token)
                                    }

                                    override fun onAnimationEnd(animation: Animator) {
                                        directSurface.animate().setListener(null)
                                        if (!fadeInCancelled) {
                                            orientationTransition.finishFadeIn(action.token)
                                        }
                                    }
                                }).start()
                        }
                    }).start()
            }
        }
    }

    private fun handleExternalOrientationCancel(
        token: Long,
        root: ViewGroup,
        directSurface: View,
        host: AodHostAdapter,
        canvas: AodLyricCanvasView
    ) {
        val pendingStep = orientationTransition.cancelIfToken(token) ?: return
        if (surface !== directSurface || rootRef.get() !== root ||
            activeHost !== host || lyricCanvas !== canvas
        ) return
        commitCanvasOrientation(
            root = root,
            directSurface = directSurface,
            host = host,
            canvas = canvas,
            step = pendingStep,
            relayout = false
        )
    }

    /**
     * Stops an in-flight orientation fade and commits its pending step without a relayout. Other
     * animations on the surface are left alone. Returns whether a fade was active.
     */
    private fun cancelOrientationFadeAndCommit(): Boolean {
        val hadFade = orientationTransition.fadeActive
        val pendingStep = orientationTransition.cancelAndCommitPending()
        val directSurface = surface ?: return hadFade
        if (hadFade) {
            directSurface.animate().setListener(null)
            directSurface.animate().cancel()
        }
        pendingStep ?: return hadFade
        val root = rootRef.get() ?: return hadFade
        val host = activeHost ?: return hadFade
        val canvas = lyricCanvas ?: return hadFade
        commitCanvasOrientation(
            root = root,
            directSurface = directSurface,
            host = host,
            canvas = canvas,
            step = pendingStep,
            relayout = false
        )
        return hadFade
    }

    private fun commitCanvasOrientation(
        root: ViewGroup,
        directSurface: View,
        host: AodHostAdapter,
        canvas: AodLyricCanvasView,
        step: Int,
        relayout: Boolean
    ) {
        applyCanvasBounds(canvas, step)
        if (relayout) layoutSurface(root, directSurface, host)
        applyCanvasPresentation()
        centerLandscapeCanvas()
    }

    private fun applyCanvasBounds(canvas: AodLyricCanvasView, step: Int) {
        if (canvas.layoutParams?.width != ViewGroup.LayoutParams.MATCH_PARENT ||
            canvas.layoutParams?.height != ViewGroup.LayoutParams.MATCH_PARENT
        ) {
            canvas.layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        canvas.setOrientationStep(step)
    }

    private fun applyCanvasPresentation() {
        val canvas = lyricCanvas ?: return
        val side = lastOrientationStep == 90 || lastOrientationStep == 270
        canvas.setVerticalBias(if (side) landscapeAnchor else portraitAnchor)
        canvas.setLandscapeTextScale(landscapeTextScale)
        val frameWidth = if (side) {
            maxOf(canvas.width, canvas.height).takeIf { it > 0 }
                ?: maxOf(rootRef.get()?.width ?: 0, rootRef.get()?.height ?: 0)
        } else {
            canvas.width.takeIf { it > 0 } ?: (rootRef.get()?.width ?: 0)
        }
        val frameHeight = if (side) {
            minOf(canvas.width, canvas.height).takeIf { it > 0 }
                ?: minOf(rootRef.get()?.width ?: 0, rootRef.get()?.height ?: 0)
        } else {
            canvas.height.takeIf { it > 0 } ?: (rootRef.get()?.height ?: 0)
        }
        if (frameWidth <= 0 || frameHeight <= 0) return
        val padXPercent = if (side) canvasPaddingLandscapeXPercent
        else canvasPaddingPortraitXPercent
        val padYPercent = if (side) canvasPaddingLandscapeYPercent
        else canvasPaddingPortraitYPercent
        val padX = (frameWidth * padXPercent / 100f).roundToInt()
        val padY = (frameHeight * padYPercent / 100f).roundToInt()
        lastLogicalPadX = padX
        lastLogicalPadY = padY
        val padTop: Int
        val padBottom: Int
        if (side) {
            padTop = padY
            padBottom = padY
        } else {
            padTop = maxOf(padY, clockReserveTopPx)
            padBottom = maxOf(padY, clockReserveBottomPx)
        }
        canvas.setLogicalPadding(padX, padTop, padX, padBottom)
        if (fullscreenBurnInActive) {
            val root = rootRef.get()
            val directSurface = surface
            if (root != null && directSurface != null) {
                applyFullscreenBurnInOffset(root, directSurface, invalidate = false)
            }
        }
    }

    private fun centerLandscapeCanvas() {
        val canvas = lyricCanvas ?: return
        val targetX = fullscreenBurnInOffset.dxPx.toFloat()
        val targetY = fullscreenBurnInOffset.dyPx.toFloat()
        if (canvas.translationX != targetX) canvas.translationX = targetX
        if (canvas.translationY != targetY) canvas.translationY = targetY
    }

    private fun syncFullscreenBurnIn(renderable: Boolean, configuredIntervalMs: Long) {
        val root = rootRef.get()
        val directSurface = surface
        val host = activeHost
        val active = root != null && directSurface != null && host != null &&
            shouldRunFullscreenBurnIn(
                suppressStockAodContent = suppressStockAodContent,
                stockContentHidden = host.isStockContentHidden(),
                surfaceAttached = true,
                renderable = renderable
            )
        if (!active) {
            resetFullscreenBurnIn()
            return
        }
        val nextIntervalMs = resolveFullscreenBurnInIntervalMs(configuredIntervalMs)
        if (!fullscreenBurnInActive) {
            fullscreenBurnInActive = true
            // Every new scene starts one step on. The timer restarts with it, so a pattern that also
            // restarted would never move for anyone whose scenes are shorter than the interval.
            fullscreenBurnInStep = (fullscreenBurnInStep + 1) % fullscreenBurnInStepCount()
            fullscreenBurnInIntervalMs = nextIntervalMs
            applyFullscreenBurnInOffset(root, directSurface, invalidate = false)
            mainHandler.removeCallbacks(fullscreenBurnInTick)
            mainHandler.postDelayed(fullscreenBurnInTick, fullscreenBurnInIntervalMs)
        } else {
            if (fullscreenBurnInIntervalMs != nextIntervalMs) {
                fullscreenBurnInIntervalMs = nextIntervalMs
                mainHandler.removeCallbacks(fullscreenBurnInTick)
                mainHandler.postDelayed(fullscreenBurnInTick, fullscreenBurnInIntervalMs)
            }
            applyFullscreenBurnInOffset(root, directSurface, invalidate = false)
        }
    }

    private fun applyFullscreenBurnInOffset(
        root: ViewGroup,
        directSurface: View,
        invalidate: Boolean
    ): Boolean {
        val side = lastOrientationStep == 90 || lastOrientationStep == 270
        val bounds = computeFullscreenBurnInBounds(
            overlayWidth = root.width,
            overlayHeight = root.height,
            surfacePadLeftPx = directSurface.paddingLeft,
            surfacePadRightPx = directSurface.paddingRight,
            logicalPadXPx = lastLogicalPadX,
            logicalPadYPx = lastLogicalPadY,
            isSideOrientation = side
        )
        val next = fullscreenBurnInOffsetForStep(fullscreenBurnInStep, bounds)
        val changed = next != fullscreenBurnInOffset
        fullscreenBurnInOffset = next
        centerLandscapeCanvas()
        if (changed) {
            HookLogger.i(
                TAG,
                "Fullscreen AOD burn-in shift step=$fullscreenBurnInStep offset=(${next.dxPx},${next.dyPx})"
            )
        }
        if (invalidate && changed) {
            lyricCanvas?.invalidate()
            directSurface.invalidate()
            root.invalidate()
        }
        return changed
    }

    private fun resetFullscreenBurnIn() {
        mainHandler.removeCallbacks(fullscreenBurnInTick)
        val wasShifted = fullscreenBurnInOffset != FullscreenBurnInOffset.ZERO
        fullscreenBurnInActive = false
        fullscreenBurnInIntervalMs = FULLSCREEN_BURN_IN_DEFAULT_INTERVAL_MS
        fullscreenBurnInOffset = FullscreenBurnInOffset.ZERO
        centerLandscapeCanvas()
        if (wasShifted) {
            lyricCanvas?.invalidate()
            surface?.invalidate()
            rootRef.get()?.invalidate()
        }
    }

    private fun updateDrawWake(surfaceWasVisible: Boolean = surface?.visibility == View.VISIBLE) {
        val host = activeHost ?: return
        val snapshot = latestSnapshot
        val root = rootRef.get()
        val attached = root != null
        val sceneActive = host.isSceneActive()
        val effectivelyVisible = isSurfaceRenderActive(host) &&
            snapshot != null && canRenderAod(snapshot)
        val animationActive = lyricCanvas?.isCadenceActive() == true ||
            spicyAnimationView?.visibility == View.VISIBLE ||
            initialRevealActive
        host.updateDrawWake(
            AodHostDrawWakeContext(
                root = root,
                attached = attached,
                sceneActive = sceneActive,
                effectivelyVisible = effectivelyVisible,
                surfaceWasVisible = surfaceWasVisible,
                keepAlive = snapshot?.keepAlive == true,
                playbackActive = snapshot?.playbackActive == true,
                animationActive = animationActive
            )
        )
    }

    private fun startInitialReveal(host: AodHostAdapter, directSurface: View, durationMs: Long) {
        initialRevealPending = false
        initialRevealActive = true
        initialRevealStartedAt = SystemClock.elapsedRealtime()
        initialRevealDurationMs = durationMs.coerceIn(150L, 600L)
        cancelOrientationFadeAndCommit()
        directSurface.animate().cancel()
        directSurface.alpha = 0f
        host.cancelRevealFrame(directSurface, initialRevealFrame)
        host.scheduleRevealFrame(directSurface, initialRevealFrame, immediate = true)
    }

    private fun finishInitialReveal(updateGuard: Boolean = true) {
        val wasActive = initialRevealActive
        activeHost?.cancelRevealFrame(surface, initialRevealFrame)
        mainHandler.removeCallbacks(initialRevealFrame)
        surface?.removeCallbacks(initialRevealFrame)
        initialRevealActive = false
        initialRevealStartedAt = 0L
        initialRevealDurationMs = 0L
        surface?.alpha = 1f
        if (wasActive && updateGuard) updateDrawWake()
    }

    private fun buildSurface(root: ViewGroup, host: AodHostAdapter): LinearLayout {
        val density = root.resources.displayMetrics.density
        val cadenceDriver = host.createCadenceDriver(root)
        return LinearLayout(root.context).apply {
            tag = SURFACE_TAG
            orientation = LinearLayout.VERTICAL
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            isClickable = false
            isFocusable = false
            visibility = View.GONE
            setPadding((8f * density).roundToInt(), 0, (8f * density).roundToInt(), 0)
            clipChildren = false
            clipToPadding = false
            val lyricContent = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                clipChildren = false
                clipToPadding = false
                addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> centerLandscapeCanvas() }
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
                lyricCanvas = AodLyricCanvasView(
                    context = context,
                    surfaceKind = LyricSurfaceKind.AOD,
                    verifiedDozeHost = true,
                    cadenceDriver = cadenceDriver
                ).also {
                    it.setCadenceStateChangedListener { updateDrawWake() }
                    it.layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT
                    )
                    addView(it)
                }
                spicyAnimationView = AodSpicyAnimationView(context).apply {
                    visibility = View.GONE
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    )
                    addView(this)
                }
            }
            addView(lyricContent)
        }
    }

    private fun layoutSurface(
        root: ViewGroup,
        directSurface: View,
        host: AodHostAdapter
    ): Boolean {
        refreshObservedDisplay(root)
        if (!hasUsableAodRootSize(root.width, root.height)) {
            failClosedLayout(directSurface, "root=${root.width}x${root.height}")
            return false
        }
        host.reassertStockSuppression()
        val density = root.resources.displayMetrics.density
        val margin = (SURFACE_MARGIN_DP * density).roundToInt()
        val minLyricHeight = MIN_LYRIC_HEIGHT_DP * density
        val profile = currentAodProfile()
        val stockHidden = host.isStockContentHidden()
        val hostLayout = host.resolveStockLayout(
            root = root,
            profile = profile,
            marginPx = margin,
            minLyricHeightPx = minLyricHeight,
            stockContentHidden = stockHidden
        )
        val metadataHeight = if (profile.metadataVisible &&
            profile.widgets.any { it.type == "metadata" }
        ) {
            metadataWidgetHeightDp(profile.metadataSizePercent) * density
        } else {
            0f
        }
        val desiredHeight = root.height * profile.maxHeightFraction
        val measurements = profile.widgets.mapNotNull { widget ->
            when (widget.type) {
                "lyrics" -> WidgetMeasurement(
                    widget,
                    (desiredHeight - metadataHeight).coerceAtLeast(minLyricHeight)
                )
                "metadata" -> WidgetMeasurement(widget, metadataHeight)
                else -> null
            }
        }
        val placement = PlacementEngine.resolve(
            profile.copy(maxHeightFraction = hostLayout.maxHeightFraction),
            hostLayout.placementEnvironment,
            measurements,
            minimumLyricHeight = hostLayout.minimumLyricHeight
        )
        val placed = placement.contentRect
        val rect = AodSurfaceRect(0, 0, root.width, root.height)
        if (rect.width <= 0 || rect.height <= 0) {
            failClosedLayout(
                directSurface,
                "invalid-rect=$rect ${hostLayout.diagnosticSummary} placed=$placed"
            )
            return false
        }
        if (lastLayoutBlockTrace != null) {
            HookLogger.i(
                TAG,
                "Layout ready after=$lastLayoutBlockTrace rect=$rect ${hostLayout.diagnosticSummary}"
            )
            lastLayoutBlockTrace = null
        }
        val expectedCanvasWidth = (rect.width - directSurface.paddingLeft - directSurface.paddingRight)
            .coerceAtLeast(0)
        val alreadyLaidOut = directSurface.left == rect.left &&
            directSurface.top == rect.top &&
            directSurface.right == rect.right &&
            directSurface.bottom == rect.bottom &&
            lyricCanvas?.width == expectedCanvasWidth &&
            lyricCanvas?.height == rect.height &&
            !directSurface.isLayoutRequested
        if (!alreadyLaidOut) {
            directSurface.measure(
                View.MeasureSpec.makeMeasureSpec(rect.width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(rect.height, View.MeasureSpec.EXACTLY)
            )
            directSurface.layout(rect.left, rect.top, rect.right, rect.bottom)
        }
        val reserve = hostLayout.stockReserve
        if (clockReserveTopPx != reserve.topPx || clockReserveBottomPx != reserve.bottomPx) {
            clockReserveTopPx = reserve.topPx
            clockReserveBottomPx = reserve.bottomPx
            applyCanvasPresentation()
        }
        if (HookLogger.traceEnabled) {
            val layoutTrace = "layout ${hostLayout.diagnosticSummary} " +
                "reserve=${reserve.topPx}/${reserve.bottomPx} " +
                "hidden=$stockHidden placed=$placed " +
                "canvas=${lyricCanvas?.width}x${lyricCanvas?.height}/" +
                "${lyricCanvas?.visibility} alpha=${directSurface.alpha} " +
                "content=${lyricCanvas?.contentDiagnostic()}"
            if (layoutTrace != lastLayoutTrace) {
                lastLayoutTrace = layoutTrace
                HookLogger.i(TAG, layoutTrace)
            }
        }
        if (placed != null) {
            val visibleTypes = placement.visibleWidgets.mapTo(HashSet()) { it.type }
            val nextRuntimeProfile = profile.copy(
                widgets = profile.widgets.filter { it.type in visibleTypes },
                metadataVisible = profile.metadataVisible && "metadata" in visibleTypes
            )
            if (runtimeProfile != nextRuntimeProfile) {
                runtimeProfile = nextRuntimeProfile
                lastRenderContent = null
                latestSnapshot?.takeIf {
                    !it.metadata.startsWith("AOD DEMO")
                }?.let {
                    lyricCanvas?.setContent(it.toAodCanvasContent(nextRuntimeProfile))
                    lastRenderContent = it.renderContent()
                }
            }
        }
        host.onBeforeVisibilitySync(directSurface)
        if (!host.isHandoffActive() && !initialRevealActive && !host.holdsSurfaceAlpha() &&
            !orientationTransition.fadeActive
        ) {
            directSurface.alpha = 1f
        }
        val snapshot = latestSnapshot
        val visible = snapshot != null && canRenderAod(snapshot)
        val wasVisible = directSurface.visibility == View.VISIBLE
        directSurface.visibility = if (visible) View.VISIBLE else View.GONE
        if (visible && !snapshot.metadata.startsWith("AOD DEMO") &&
            lyricCanvas?.visibility != View.VISIBLE
        ) {
            lyricCanvas?.setContent(snapshot.toAodCanvasContent(effectiveAodProfile()))
            lyricCanvas?.visibility = View.VISIBLE
        }
        if (visible && initialRevealPending && !host.isHandoffActive()) {
            startInitialReveal(
                host,
                directSurface,
                effectiveAodProfile().transition.durationMs.toLong()
            )
        }
        environment = environment.copy(
            rootWidth = root.width,
            rootHeight = root.height,
            stockBottom = hostLayout.stockBottom
        )
        if (visible && snapshot != null) {
            syncFullscreenBurnIn(renderable = true, configuredIntervalMs = snapshot.burnInIntervalMs)
        }
        updateDrawWake()
        host.onSurfaceLayoutCompleted(directSurface, visible, wasVisible)
        return true
    }

    private fun scheduleLayoutUpdate() {
        if (surface == null || rootRef.get() == null) return
        if (layoutRequestPending) return
        layoutRequestPending = true
        mainHandler.post(layoutRequest)
    }

    private fun runLayoutNow() {
        layoutRequestPending = false
        mainHandler.removeCallbacks(layoutRequest)
        val root = rootRef.get() ?: return
        val directSurface = surface ?: return
        val host = activeHost ?: return
        layoutSurface(root, directSurface, host)
    }

    private fun observeDisplayState(root: ViewGroup) {
        displayManager?.unregisterDisplayListener(displayListener)
        displayManager = root.context.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
        observedDisplay = AodObservedDisplay(
            displayId = root.display?.displayId ?: -1,
            state = root.display?.state ?: -1
        )
        displayManager?.registerDisplayListener(displayListener, mainHandler)
        HookLogger.i(
            TAG,
            "AOD root display observer registered displayId=${observedDisplay.displayId} " +
                "state=${observedDisplay.state}"
        )
        activeHost?.onDisplayStateChanged(observedDisplay.state)
    }

    private fun refreshObservedDisplay(root: ViewGroup) {
        if (observedDisplay.displayId >= 0) return
        val display = root.display ?: return
        observedDisplay = AodObservedDisplay(display.displayId, display.state)
        HookLogger.i(
            TAG,
            "AOD root display observer resolved displayId=${observedDisplay.displayId} " +
                "state=${observedDisplay.state}"
        )
        activeHost?.onDisplayStateChanged(observedDisplay.state)
        lyricCanvas?.syncCadenceIfNeeded()
    }

    private fun traceLayoutBlock(reason: String) {
        if (!HookLogger.traceEnabled) return
        if (lastLayoutBlockTrace == reason) return
        lastLayoutBlockTrace = reason
        HookLogger.i(TAG, "Layout blocked reason=$reason snapshot=${latestSnapshot?.revision}")
    }

    private fun failClosedLayout(directSurface: View, reason: String) {
        traceLayoutBlock(reason)
        directSurface.visibility = View.GONE
        // Only an orientation fade is ours to cancel here. Cancelling a linkage handoff animation
        // would drop its completion and strand the transition until the failed-target timeout.
        if (cancelOrientationFadeAndCommit()) directSurface.alpha = 1f
        lyricCanvas?.stop()
        lyricCanvas?.visibility = View.GONE
        spicyAnimationView?.stop()
        spicyAnimationView?.visibility = View.GONE
        lastRenderContent = null
        resetFullscreenBurnIn()
        updateDrawWake()
    }

    private fun aodProfile() = customization?.profiles?.get(SceneCompiler.SURFACE_AOD)

    private fun currentAodProfile(): CompiledSurfaceProfile =
        aodProfile() ?: DEFAULT_AOD_PROFILE

    private fun effectiveAodProfile(): CompiledSurfaceProfile =
        runtimeProfile ?: currentAodProfile()

    private fun canRenderAod(snapshot: LyricSnapshot): Boolean {
        val host = activeHost ?: return false
        return host.isSurfaceCapabilityAvailable() &&
            shouldRenderAodSnapshot(
                sceneActive = host.isSceneActive(),
                snapshotVisible = snapshot.visible,
                spotifyAuthorized = snapshot.isAuthorizedForPresentation(),
                featureEnabled = snapshot.aodEnabled,
                profileEnabled = aodProfile()?.enabled != false,
                transitionFailed = host.isTransitionFailedHidden()
            )
    }

    private fun isSurfaceRenderActive(host: AodHostAdapter): Boolean {
        val directSurface = surface ?: return false
        if (!directSurface.isAttachedToWindow || directSurface.visibility != View.VISIBLE) return false
        if (lyricCanvas?.visibility != View.VISIBLE && spicyAnimationView?.visibility != View.VISIBLE) {
            return false
        }
        // The orientation fade passes through zero alpha; releasing the draw wake there would let the
        // panel suspend before the fade-in is presented.
        return host.isHandoffActive() || initialRevealActive || orientationTransition.fadeActive ||
            effectiveSurfaceAlpha(directSurface) > EFFECTIVE_ALPHA_THRESHOLD
    }

    private fun effectiveSurfaceAlpha(view: View): Float {
        var value = view.alpha * view.transitionAlpha
        var ancestor = view.parent as? View
        var depth = 0
        while (ancestor != null && depth++ < MAX_ALPHA_CHAIN_DEPTH) {
            value *= ancestor.alpha * ancestor.transitionAlpha
            if (value <= EFFECTIVE_ALPHA_THRESHOLD) return value
            ancestor = ancestor.parent as? View
        }
        return value
    }

    private fun surfaceAlphaChain(view: View): String {
        val parts = ArrayList<String>(MAX_ALPHA_CHAIN_DEPTH + 1)
        var current: View? = view
        var depth = 0
        while (current != null && depth++ < MAX_ALPHA_CHAIN_DEPTH) {
            parts += "${current.javaClass.simpleName}:${current.visibility}:${current.alpha}/${current.transitionAlpha}"
            current = current.parent as? View
        }
        if (current != null) parts += "…"
        return parts.joinToString(">")
    }

    private fun requestWakeIfAllowed(
        host: AodHostAdapter,
        root: ViewGroup,
        directSurface: View,
        wakeRequired: Boolean
    ) {
        host.requestWakeIfAllowed(
            root = root,
            directSurface = directSurface,
            wakeRequired = wakeRequired,
            attached = rootRef.get() === root,
            effectivelyVisible = isSurfaceRenderActive(host),
            initialRevealActive = initialRevealActive
        )
    }

    private const val SURFACE_MARGIN_DP = 12f
    private const val MIN_LYRIC_HEIGHT_DP = 96f
    private const val ORIENTATION_FADE_OUT_MS = 150L
    private const val ORIENTATION_FADE_IN_MS = 180L
    private const val MAX_ALPHA_CHAIN_DEPTH = 6
    private val DEFAULT_AOD_PROFILE = SceneCompiler.compile(SceneCompiler.safeDefaultDocument())
        .profiles.getValue(SceneCompiler.SURFACE_AOD)
}

internal data class AodObservedDisplay(
    val displayId: Int = -1,
    val state: Int = -1
)

internal data class AodDisplayChangeOutcome(
    val observed: AodObservedDisplay,
    val matched: Boolean,
    val stateChanged: Boolean,
    val syncCadence: Boolean
)

/**
 * Resolves a display-change callback against the AOD root's current display.
 *
 * When the root attaches before its window has a display, the initial display ID is -1; once the
 * root exposes a display, that ID becomes the observed target so later display events are not
 * dropped. Every matching event requests a cadence sync even when the sampled state equals the last
 * observed one, because a quick panel off/on flicker can stop the canvas loop before the callback
 * reads the restored state.
 */
internal fun resolveAodDisplayChange(
    current: AodObservedDisplay,
    eventDisplayId: Int,
    rootDisplayId: Int?,
    rootDisplayState: Int?
): AodDisplayChangeOutcome {
    val resolvedId = rootDisplayId?.takeIf { it >= 0 } ?: current.displayId
    if (resolvedId < 0) {
        return AodDisplayChangeOutcome(
            observed = current,
            matched = false,
            stateChanged = false,
            syncCadence = false
        )
    }
    if (eventDisplayId != resolvedId) {
        return AodDisplayChangeOutcome(
            observed = if (resolvedId != current.displayId) {
                current.copy(displayId = resolvedId)
            } else {
                current
            },
            matched = false,
            stateChanged = false,
            syncCadence = false
        )
    }
    val nextState = rootDisplayState ?: current.state
    val stateChanged = nextState != current.state
    return AodDisplayChangeOutcome(
        observed = AodObservedDisplay(displayId = resolvedId, state = nextState),
        matched = true,
        stateChanged = stateChanged,
        syncCadence = true
    )
}
