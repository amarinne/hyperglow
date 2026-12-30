package com.eza.hyperglow.root.xiaomi.lockscreen

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Display
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import com.eza.hyperglow.customization.CompiledCustomization
import com.eza.hyperglow.customization.CompiledSurfaceProfile
import com.eza.hyperglow.customization.DEFAULT_CARD_ALPHA
import com.eza.hyperglow.customization.DEFAULT_CARD_COLOR
import com.eza.hyperglow.customization.SceneCompiler
import com.eza.hyperglow.customization.normalizeCardColor
import com.eza.hyperglow.root.aod.AodSurfaceController
import com.eza.hyperglow.root.aod.SystemDrawWakeLease
import com.eza.hyperglow.root.capability.FULL_SCREEN_AOD_FIRST_FRAME
import com.eza.hyperglow.root.capability.XiaomiCapability
import com.eza.hyperglow.root.platform.HookLogger
import com.eza.hyperglow.root.platform.HostCapabilityRegistry
import com.eza.hyperglow.root.platform.SurfaceEvidence
import com.eza.hyperglow.root.platform.preDrawRegistration
import com.eza.hyperglow.root.platform.readHierarchyField
import com.eza.hyperglow.root.platform.unregisterFrom
import com.eza.hyperglow.root.projection.LYRIC_SNAPSHOT_FRESH_MS
import com.eza.hyperglow.root.projection.LyricKeepAliveSignal
import com.eza.hyperglow.root.projection.LyricRenderContent
import com.eza.hyperglow.root.projection.LyricRetentionAnchor
import com.eza.hyperglow.root.projection.LyricSnapshot
import com.eza.hyperglow.root.projection.PAUSED_AOD_KEEP_ALIVE_MS
import com.eza.hyperglow.root.projection.SystemUiLyricProjectionRuntime
import com.eza.hyperglow.root.projection.SystemUiLyricSubscriber
import com.eza.hyperglow.root.projection.edgeFor
import com.eza.hyperglow.root.projection.freezeAt
import com.eza.hyperglow.root.projection.isAuthorizedForPresentation
import com.eza.hyperglow.root.projection.nextLyricRetentionAnchor
import com.eza.hyperglow.root.projection.pauseLingerRemainingMs
import com.eza.hyperglow.root.render.AodCanvasVerticalAlignment
import com.eza.hyperglow.root.render.AodLyricCanvasView
import com.eza.hyperglow.root.render.isSongChangeMetadataPlaceholder
import com.eza.hyperglow.root.render.metadataWidgetHeightDp
import com.eza.hyperglow.root.render.textSizeModeMultiplier
import com.eza.hyperglow.root.render.toAodCanvasContent
import com.eza.hyperglow.root.surface.LyricSurfaceKind
import com.eza.hyperglow.root.surface.PlacementEngine
import com.eza.hyperglow.root.surface.PlacementEnvironment
import com.eza.hyperglow.root.surface.PlacementRect
import com.eza.hyperglow.root.surface.ResolvedPlacement
import com.eza.hyperglow.root.surface.WidgetMeasurement
import com.eza.hyperglow.root.xiaomi.model.DozeSwitchingCadence
import com.eza.hyperglow.root.xiaomi.model.LinkageSceneRole
import com.eza.hyperglow.root.xiaomi.model.TransitionRect
import com.eza.hyperglow.root.xiaomi.transition.LinkageSurface
import com.eza.hyperglow.root.xiaomi.transition.LinkageTransitionCoordinator
import com.eza.hyperglow.root.xiaomi.transition.animateLinkageView
import com.eza.hyperglow.root.xiaomi.transition.fadeOutLinkageView
import com.eza.hyperglow.root.xiaomi.transition.presentationRectInWindow
import com.eza.hyperglow.root.xiaomi.transition.resetLinkageView
import com.eza.hyperglow.root.xiaomi.transition.transitionRectInWindow
import java.lang.ref.WeakReference
import java.lang.reflect.Method
import kotlin.math.abs
import kotlin.math.roundToInt

private class AdaptiveLyricCardBackgroundView(context: android.content.Context) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = lockscreenCardPaintColor(DEFAULT_CARD_COLOR, DEFAULT_CARD_ALPHA)
    }
    private val rect = RectF()
    private val density = resources.displayMetrics.density
    private val nativeBlur = NativeBlurSurface(this)
    private var lyricCanvas: AodLyricCanvasView? = null
    private var progress: View? = null
    private var cardEnabled = false

    fun bind(canvas: AodLyricCanvasView, progressView: View) {
        lyricCanvas = canvas
        progress = progressView
        canvas.setContentBoundsChangedListener(::invalidate)
        invalidate()
    }

    fun setCardEnabled(enabled: Boolean) {
        if (cardEnabled == enabled) return
        cardEnabled = enabled
        visibility = if (enabled) VISIBLE else GONE
        if (!enabled) nativeBlur.hide()
        invalidate()
    }

    fun setAppearance(color: String, alpha: Float) {
        val next = lockscreenCardPaintColor(color, alpha)
        if (paint.color == next) return
        paint.color = next
        invalidate()
    }

    fun hideBlur() {
        nativeBlur.hide()
    }

    fun releaseBlur() {
        nativeBlur.release()
    }

    override fun onDetachedFromWindow() {
        nativeBlur.release()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (!cardEnabled) {
            nativeBlur.hide()
            return
        }
        val lyric = lyricCanvas ?: run {
            nativeBlur.hide()
            return
        }
        val content = lyric.visibleContentVerticalBounds() ?: run {
            nativeBlur.hide()
            return
        }
        val padding = CARD_VERTICAL_PADDING_DP * density
        val top = (lyric.top + content.top - padding).coerceAtLeast(0f)
        var bottom = lyric.top + content.bottom + padding
        progress?.takeIf { it.visibility == VISIBLE && it.height > 0 }?.let {
            bottom = maxOf(bottom, it.bottom + padding)
        }
        bottom = bottom.coerceAtMost(height.toFloat())
        if (bottom <= top) {
            nativeBlur.hide()
            return
        }
        rect.set(0f, top, width.toFloat(), bottom)
        val radius = CARD_CORNER_RADIUS_DP * density
        nativeBlur.update(rect, radius, NATIVE_BLUR_RADIUS_DP * density)
        canvas.drawRoundRect(rect, radius, radius, paint)
    }
}


private data class NotificationMotionMethods(
    val contentClassName: String?,
    val actualHeight: Method?,
    val clipTopAmount: Method?,
    val clipBottomAmount: Method?
)

internal const val LOCKSCREEN_INSERTION_INDEX = 0

internal object LockscreenSurfaceController : SystemUiLyricSubscriber, LinkageSurface {
    private const val TAG = "LockscreenSurface"
    private const val SURFACE_TAG = "hyper_aod_lyrics_lockscreen_surface"
    private val mainHandler = Handler(Looper.getMainLooper())
    private var attachmentGeneration = 0L
    private var controllerRef = WeakReference<Any>(null)
    private var rootRef = WeakReference<ViewGroup>(null)
    private var hostRef = WeakReference<FrameLayout>(null)
    private var surface: FrameLayout? = null
    private var sceneCard: FrameLayout? = null
    private var cardBackgroundView: AdaptiveLyricCardBackgroundView? = null
    private var lyricCanvas: AodLyricCanvasView? = null
    private var progressView: MediaProgressView? = null
    private var latestSnapshot: LyricSnapshot? = null
    private var lastVisibleSnapshot: LyricSnapshot? = null
    private var retainedMediaSnapshot: LyricSnapshot? = null
    private var retentionAnchor: LyricRetentionAnchor? = null
    private val pauseLingerExpiry = object : Runnable {
        override fun run() {
            retainedMediaSnapshot?.let(::refreshPauseLingerExpiry)
        }
    }
    private var stockMediaPlayerObserved = false
    private var customization: CompiledCustomization? = null
    private var runtimeProfile: CompiledSurfaceProfile? = null
    private var lastRenderedProfile: CompiledSurfaceProfile? = null
    private var lastRenderContent: LyricRenderContent? = null
    private var layoutDiagnostic = "not-computed"
    private var lastVisibilityDiagnostic: String? = null
    private var lastVisibilityStateKey: String? = null
    private var lastVisibilityDiagnosticAt = 0L
    private var lastNotificationBounds: LockscreenNotificationBounds? = null
    private var lastNotificationTrace: String? = null
    private var lastNotificationTraceAt = 0L
    private var lastCardBackgroundStyle: String? = null
    private var sceneRole = LinkageSceneRole.INACTIVE
    private var handoffActive = false
    private var transitionFailedHidden = false
    /** Full-screen AOD: the dozing keyguard is the AOD and this surface renders it. */
    private var dozeDelegated = false
    private val dozeDrawLease = SystemDrawWakeLease(
        logTag = TAG,
        mainHandlerProvider = { mainHandler },
        rootProvider = { hostRef.get() },
        isSceneActiveProvider = ::isSceneActive
    )
    private val reverseAnchorGate = LockscreenAnchorStabilityGate(
        REVERSE_ANCHOR_MINIMUM_DELAY_MS,
        REVERSE_ANCHOR_QUIET_PERIOD_MS,
        REVERSE_ANCHOR_FALLBACK_DEADLINE_MS
    )
    private val settledRectTracker = LockscreenSettledRectTracker(REVERSE_ANCHOR_QUIET_PERIOD_MS)
    private var reverseAnchorGateActive = false
    private var reverseExpectedRect: LockscreenSceneRect? = null
    private var freshnessGeneration = -1L
    private val observedViews = ArrayList<View>(4)
    private val refreshScheduler = LockscreenRefreshScheduler(
        postFrame = ::postRefreshFrame,
        postHandler = { mainHandler.post(it) },
        cancelPosted = ::cancelPostedRefresh,
        refresh = ::refreshCurrent
    )
    private var refreshPostOwner = WeakReference<View>(null)
    private var notificationMotionView = WeakReference<ViewGroup>(null)
    private val notificationMotionTracker = LockscreenMotionChangeTracker()
    private val motionClipRect = Rect()
    private val notificationMotionMethods = object : ClassValue<NotificationMotionMethods>() {
        override fun computeValue(type: Class<*>): NotificationMotionMethods =
            NotificationMotionMethods(
                findNotificationContentClassName(type),
                publicNoArgMethod(type, "getActualHeight"),
                publicNoArgMethod(type, "getClipTopAmount"),
                publicNoArgMethod(type, "getClipBottomAmount")
            )
    }
    private val layoutChangeListener = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
        requestRefresh()
    }
    private val freshnessExpiry = Runnable {
        if (freshnessGeneration == attachmentGeneration) requestRefresh()
    }
    private val notificationPreDrawListener = ViewTreeObserver.OnPreDrawListener {
        val notification = notificationMotionView.get()
        if (notification != null && shouldSampleNotificationMotion()) {
            val fingerprint = notificationMotionFingerprint(notification)
            if (notificationMotionTracker.update(fingerprint)) requestRefresh()
        }
        true
    }
    private val notificationPreDrawRegistration = preDrawRegistration(notificationPreDrawListener)
    private val reverseAnchorProbe = object : Runnable {
        override fun run() {
            if (!reverseAnchorGateActive) return
            refreshCurrent()
            if (reverseAnchorGateActive) {
                mainHandler.postDelayed(this, REVERSE_ANCHOR_PROBE_MS)
            }
        }
    }

    override val surfaceKind = LyricSurfaceKind.LOCKSCREEN
    override val linkageSurfaceKind = LyricSurfaceKind.LOCKSCREEN

    fun attach(controller: Any, root: ViewGroup?) {
        mainHandler.post {
            val candidateRoot = root ?: readHierarchyField(controller, "keyguardRootView") as? ViewGroup
                ?: run {
                    SurfaceEvidence.once("lockscreen_surface_disabled_root")
                    return@post
                }
            HostCapabilityRegistry.observeContext(candidateRoot.context)
            val supported = HostCapabilityRegistry.hasCapability(XiaomiCapability.LOCKSCREEN_HOST) &&
                HostCapabilityRegistry.hasCapability(XiaomiCapability.LOCKSCREEN_GEOMETRY)
            if (!supported) {
                SurfaceEvidence.once("lockscreen_surface_disabled_capability")
                if (controllerRef.get() === controller) detachCurrent()
                return@post
            }
            val candidateHost = findHost(controller, candidateRoot) ?: run {
                SurfaceEvidence.once("lockscreen_surface_disabled_host")
                return@post
            }
            if (shouldReuseLockscreenHost(hostRef.get(), candidateHost, surface != null)) {
                controllerRef = WeakReference(controller)
                rootRef = WeakReference(candidateRoot)
                requestRefresh()
                return@post
            }
            detachCurrent()
            attachmentGeneration++
            controllerRef = WeakReference(controller)
            rootRef = WeakReference(candidateRoot)
            hostRef = WeakReference(candidateHost)
            candidateHost.findViewWithTag<View>(SURFACE_TAG)?.let(candidateHost::removeView)
            val directSurface = buildSurface(candidateHost)
            surface = directSurface
            candidateHost.addView(
                directSurface,
                LOCKSCREEN_INSERTION_INDEX,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            )
            LinkageTransitionCoordinator.registerSurface(this)
            observeLayouts(controller, candidateRoot, candidateHost)
            val generation = attachmentGeneration
            candidateHost.post {
                if (generation == attachmentGeneration && hostRef.get() === candidateHost) {
                    refreshCurrent()
                }
            }
            SystemUiLyricProjectionRuntime.projection.attach(this, candidateRoot.context)
            SystemUiLyricProjectionRuntime.projection.reportCapabilities()
            HookLogger.i(TAG, "Lockscreen surface attached")
            SurfaceEvidence.once("lockscreen_surface_attached")
        }
    }

    fun detach(controller: Any?, root: ViewGroup? = null) {
        mainHandler.post {
            if (controller != null && controllerRef.get() !== controller) return@post
            if (root != null && rootRef.get() !== root) return@post
            detachCurrent()
        }
    }

    fun refresh(controller: Any?) {
        mainHandler.post {
            if (controller != null && controllerRef.get() !== controller) return@post
            requestRefresh()
        }
    }

    fun refreshNotificationState(controller: Any?) {
        mainHandler.post {
            if (controller != null && controllerRef.get() !== controller) return@post
            val present = hasStockMediaPlayer(controllerRef.get())
            if (present) {
                stockMediaPlayerObserved = true
            } else if (stockMediaPlayerObserved) {
                stockMediaPlayerObserved = false
                lastVisibleSnapshot = null
                retainedMediaSnapshot = null
                cancelPauseLingerExpiry()
            }
            AodSurfaceController.onStockMediaPlayerPresenceChanged(present)
            requestRefresh()
        }
    }

    override fun onLyricSnapshot(snapshot: LyricSnapshot) {
        val resolvedSnapshot = LinkageTransitionCoordinator.resolveSnapshot(snapshot)
        latestSnapshot = resolvedSnapshot
        retentionAnchor = nextLyricRetentionAnchor(
            resolvedSnapshot,
            retentionAnchor,
            SystemClock.elapsedRealtime()
        )
        if (resolvedSnapshot.visible) {
            lastVisibleSnapshot = resolvedSnapshot
            retainedMediaSnapshot = null
            scheduleFreshnessExpiry(resolvedSnapshot)
        } else {
            cancelFreshnessExpiry()
            if (lastVisibleSnapshot == null) {
                lastVisibleSnapshot = SystemUiLyricProjectionRuntime.projection
                    .cachedVisibleSnapshot()
            }
            retainedMediaSnapshot = retainedLockscreenSnapshotAfterUpdate(
                resolvedSnapshot,
                lastVisibleSnapshot,
                retainedMediaSnapshot,
                retentionAnchor,
                SystemClock.elapsedRealtime(),
                customization?.pauseLingerMs ?: 5_000L
            )
            if (retainedMediaSnapshot == null && !resolvedSnapshot.playbackActive) {
                lastVisibleSnapshot = null
            }
        }
        schedulePauseLingerExpiry(retainedMediaSnapshot)
        requestRefresh()
    }

    override fun onLyricKeepAlive(signal: LyricKeepAliveSignal) {
        latestSnapshot = latestSnapshot?.copy(
            updatedAtElapsedMs = signal.updatedAtElapsedMs,
            keepAlive = signal.keepAlive,
            playbackActive = signal.playbackActive,
            pauseRetentionEligible = signal.pauseRetentionEligible
        )
        latestSnapshot?.let(::scheduleFreshnessExpiry)
        requestRefresh()
    }

    override fun onLyricProjectionDisconnected() {
        latestSnapshot = null
        lastVisibleSnapshot = null
        retainedMediaSnapshot = null
        retentionAnchor = null
        cancelPauseLingerExpiry()
        customization = null
        runtimeProfile = null
        lastRenderedProfile = null
        cancelFreshnessExpiry()
        hideSurface()
    }

    override fun onLyricProjectionStale() {
        latestSnapshot = null
        lastVisibleSnapshot = null
        retainedMediaSnapshot = null
        retentionAnchor = null
        cancelPauseLingerExpiry()
        cancelFreshnessExpiry()
        hideSurface()
    }

    override fun onCustomization(configuration: CompiledCustomization) {
        customization = configuration
        runtimeProfile = null
        lastRenderedProfile = null
        lastRenderContent = null
        latestSnapshot?.let(::onLyricSnapshot)
        schedulePauseLingerExpiry(retainedMediaSnapshot)
    }

    private fun requestRefresh() = refreshScheduler.request(dozing = dozeDelegated)

    private fun postRefreshFrame(pass: Runnable): Boolean {
        val owner = (surface ?: hostRef.get())?.takeIf { it.isAttachedToWindow } ?: return false
        refreshPostOwner = WeakReference(owner)
        owner.postOnAnimation(pass)
        return true
    }

    private fun cancelPostedRefresh(pass: Runnable) {
        refreshPostOwner.get()?.removeCallbacks(pass)
        refreshPostOwner.clear()
        mainHandler.removeCallbacks(pass)
    }

    private fun schedulePauseLingerExpiry(retained: LyricSnapshot?) {
        cancelPauseLingerExpiry()
        retained?.let(::refreshPauseLingerExpiry)
    }

    /**
     * Re-derives the `After Spotify pauses` window for the retained card and either arms the next
     * check or retires the card. Only a pause retention is on this clock: a still-playing
     * transport-gap card belongs to the gap's own bound, so it is left untouched here.
     */
    private fun refreshPauseLingerExpiry(retained: LyricSnapshot) {
        val remaining = lockscreenPauseLingerRemainingMs(
            retained,
            customization?.pauseLingerMs ?: 5_000L,
            SystemClock.elapsedRealtime()
        )
        if (remaining == null) {
            if (retained.pauseRetentionEligible) discardRetainedSnapshot()
            return
        }
        if (remaining != Long.MAX_VALUE) mainHandler.postDelayed(pauseLingerExpiry, remaining)
    }

    private fun discardRetainedSnapshot() {
        retainedMediaSnapshot = null
        lastVisibleSnapshot = null
        requestRefresh()
    }

    private fun cancelPauseLingerExpiry() {
        mainHandler.removeCallbacks(pauseLingerExpiry)
    }

    private fun refreshCurrent() {
        val controller = controllerRef.get() ?: return
        val host = hostRef.get() ?: return
        val directSurface = surface ?: return
        val canvas = lyricCanvas ?: return
        val mediaPlayerPresent = isStockMediaPlayerVisible(controller)
        if (hasStockMediaPlayer(controller)) {
            stockMediaPlayerObserved = true
            AodSurfaceController.onStockMediaPlayerPresenceChanged(true)
        }
        val snapshot = resolveLockscreenMediaSnapshot(
            latestSnapshot,
            retainedMediaSnapshot,
            mediaPlayerPresent,
            // The dozing keyguard may hide its media card; AOD lyrics never depended on one.
            transitionSourceActive = dozeDelegated || handoffActive &&
                sceneRole == LinkageSceneRole.TRANSITION_SOURCE
        )
        val eligibleSnapshot = snapshot?.takeIf {
            canRenderLockscreen(it, allowExpired = it === retainedMediaSnapshot)
        }
        if (!needsLockscreenSceneRefresh(
                snapshotEligible = eligibleSnapshot != null,
                surfaceHidden = directSurface.visibility == View.GONE,
                reverseAnchorPending = reverseAnchorGateActive,
                traceEnabled = HookLogger.traceEnabled
            )
        ) {
            // Bounds measured before the pause in refreshes say nothing about the next scene.
            lastNotificationBounds = null
            return
        }
        val wasVisible = directSurface.visibility == View.VISIBLE && canvas.visibility == View.VISIBLE
        val layoutResult = layoutCanvas(controller, host, canvas, snapshot)
        val rect = layoutResult?.rect
        val supported = HostCapabilityRegistry.hasCapability(XiaomiCapability.LOCKSCREEN_HOST) &&
            HostCapabilityRegistry.hasCapability(XiaomiCapability.LOCKSCREEN_GEOMETRY)
        val visibilityInputs = LockscreenVisibilityInputs(
            featureEnabled = true,
            supported = supported,
            defaultTheme = readBoolean(controller, "isDefaultTheme", true),
            primaryDisplay = host.display?.displayId == Display.DEFAULT_DISPLAY,
            keyguardShowing = readBoolean(controller, "keyguardVisibility", false),
            bouncerShowing = isSecurityOrEditorObscured(controller),
            freshSnapshot = eligibleSnapshot != null,
            usableArea = rect != null && rect.width >= minWidth(host) &&
                rect.height >= minHeight(host)
        )
        val baseVisible = eligibleSnapshot != null && shouldShowLockscreen(visibilityInputs)
        val anchorReady = !reverseAnchorGateActive ||
            (rect != null && reverseAnchorGate.observe(rect, SystemClock.elapsedRealtime()))
        val anchorPending = reverseAnchorGateActive && eligibleSnapshot != null && !anchorReady
        if (reverseAnchorGateActive && anchorReady) {
            val anchorMode = if (reverseExpectedRect != null) "expected" else "quiet-fallback"
            reverseAnchorGateActive = false
            mainHandler.removeCallbacks(reverseAnchorProbe)
            reverseAnchorGate.clear()
            reverseExpectedRect = null
            HookLogger.i(TAG, "Reverse anchor stable mode=$anchorMode rect=$rect")
        }
        val visible = baseVisible && anchorReady
        directSurface.keepScreenOn = shouldKeepLockscreenAwake(
            enabled = customization?.lockscreenKeepAwake == true && !dozeDelegated,
            visible = visible,
            bouncerShowing = visibilityInputs.bouncerShowing,
            mediaPlayerPresent = mediaPlayerPresent,
            playbackSpeed = eligibleSnapshot?.speed ?: 0f
        )
        if (visible && rect != null && sceneRole == LinkageSceneRole.AUTHORITATIVE) {
            settledRectTracker.observe(rect, SystemClock.elapsedRealtime())
        }
        logVisibilityDiagnostic(visible, visibilityInputs)
        directSurface.visibility = when {
            visible -> View.VISIBLE
            anchorPending -> View.INVISIBLE
            else -> View.GONE
        }
        sceneCard?.visibility = when {
            visible -> View.VISIBLE
            anchorPending -> View.INVISIBLE
            else -> View.GONE
        }
        canvas.visibility = when {
            visible -> View.VISIBLE
            anchorPending -> View.INVISIBLE
            else -> View.GONE
        }
        val progressEnabled = layoutResult?.progressVisible == true
        val showProgress = visible && progressEnabled && eligibleSnapshot.durationMs > 0L
        progressView?.visibility = if (showProgress) View.VISIBLE else View.GONE
        cardBackgroundView?.invalidate()
        if (showProgress) {
            progressView?.setPlayback(
                eligibleSnapshot.durationMs,
                eligibleSnapshot.positionMs,
                eligibleSnapshot.sampledAtElapsedMs,
                eligibleSnapshot.speed
            )
        } else {
            progressView?.stop()
        }
        if (!visible) {
            LyricReserveState.clear()
            cardBackgroundView?.hideBlur()
            canvas.stop()
            progressView?.stop()
        } else {
            val mediaOffsets = layoutResult?.takeIf {
                it.mediaHeaderOffsetPx != 0 || it.notificationOffsetPx != 0
            }
            if (mediaOffsets != null) {
                val pair = findMediaHeaderAndStack(controller)
                LyricReserveState.update(
                    stack = pair?.first,
                    header = pair?.second,
                    headerOffsetPx = mediaOffsets.mediaHeaderOffsetPx,
                    childOffsetPx = mediaOffsets.notificationOffsetPx
                )
            } else {
                LyricReserveState.clear()
            }
            // Before setContent, which starts the cadence and reads the card's alpha.
            if (dozeDelegated && !wasVisible) resetLinkageView(sceneCard)
            val renderContent = eligibleSnapshot.renderContent()
            val renderProfile = layoutResult!!.profile
            if (!wasVisible || renderContent != lastRenderContent ||
                renderProfile != lastRenderedProfile
            ) {
                canvas.setContent(
                    eligibleSnapshot.toAodCanvasContent(renderProfile, includeSecondLine = false)
                )
                lastRenderContent = renderContent
                lastRenderedProfile = renderProfile
            }
            if (shouldAnimateLockscreenReveal(wasVisible, handoffActive, dozeDelegated)) {
                animateFrom(
                    source = null,
                    fadeIn = false,
                    preserveAlpha = true,
                    durationMs = renderProfile.transition.durationMs.toLong(),
                    token = -attachmentGeneration,
                    onComplete = {}
                )
                HookLogger.i(TAG, "Fallback lockscreen reveal animation started")
            }
        }
        updateDozeDrawLease(visible, wasVisible)
        if (visible) LinkageTransitionCoordinator.onSurfaceReady(LyricSurfaceKind.LOCKSCREEN)
    }

    override fun onDozeDelegationChanged(active: Boolean) {
        if (dozeDelegated == active) return
        dozeDelegated = active
        HookLogger.i(TAG, "Full-screen AOD delegation active=$active")
        if (active) {
            // A reveal still running at the dim edge would stall below full alpha.
            resetLinkageView(sceneCard)
        } else {
            dozeDrawLease.setRenewalActive(active = false, settle = false)
            dozeDrawLease.release(clearReference = false)
        }
        lyricCanvas?.setFirstFrameEvidenceKey(FULL_SCREEN_AOD_FIRST_FRAME.takeIf { active })
        lyricCanvas?.restartCadence()
        progressView?.syncCadenceIfNeeded()
        refreshScheduler.refreshNow()
    }

    private fun updateDozeDrawLease(visible: Boolean, wasVisible: Boolean) {
        val snapshot = latestSnapshot
        dozeDrawLease.setRenewalActive(
            active = shouldHoldDozeDrawLease(
                dozeDelegated = dozeDelegated,
                visible = visible,
                keepAlive = snapshot?.keepAlive == true,
                playbackActive = snapshot?.playbackActive == true
            ),
            settle = dozeDelegated
        )
        // A cleared frame also has to reach the panel, or the last lyric stays lit on it.
        if (dozeDelegated && wasVisible && !visible) hostRef.get()?.let(dozeDrawLease::pulseSettle)
    }

    private fun layoutCanvas(
        controller: Any,
        host: FrameLayout,
        canvas: AodLyricCanvasView,
        snapshot: LyricSnapshot?
    ): LockscreenLayoutResult? {
        if (host.width <= 0 || host.height <= 0) {
            layoutDiagnostic = "host=${host.width}x${host.height}"
            return null
        }
        val density = host.resources.displayMetrics.density
        val margin = (TOP_MARGIN_DP * density).roundToInt()
        val mediaCardGap = (MEDIA_CARD_GAP_DP * density).roundToInt()
        val notificationGap = (NOTIFICATION_GAP_DP * density).roundToInt()
        val bottomReserve = (BOTTOM_RESERVE_DP * density).roundToInt()
        val clockBottom = resolveClockBottom(controller, host)
        val notificationBounds = resolveNotificationBounds(controller, host)
        val profile = currentLockscreenProfile()
        if (profile.collisionPolicy == "hide_scene" && notificationBounds != null) {
            layoutDiagnostic = "notification-hide-scene bounds=$notificationBounds"
            return null
        }
        val avoidsNotifications = profile.collisionPolicy == "avoid"
        val aboveMedia = profile.anchor == "above_media"
        val belowMedia = profile.anchor == "below_media"
        val mediaBounds = if (aboveMedia || belowMedia) {
            findMediaHeaderAndStack(controller)?.let { (stack, header) ->
                resolveMediaHeaderBounds(host, stack, header)
            }
        } else {
            null
        }
        val fontScale = host.resources.displayMetrics.scaledDensity / density.coerceAtLeast(0.1f)
        val mediaCardShiftPx = if (mediaBounds == null) 0 else lockscreenMediaCardShift(
            profile = profile,
            hostHeight = host.height,
            density = density,
            fontScale = fontScale,
            mediaCardTop = mediaBounds.top,
            lyricTop = clockBottom + margin,
            mediaCardGap = mediaCardGap
        )
        val abovePlan = if (aboveMedia && mediaBounds != null) {
            planAboveMediaRegions(
                rootWidth = host.width,
                clockBottom = clockBottom,
                topMargin = margin,
                mediaCardTop = mediaBounds.top,
                mediaCardGap = mediaCardGap,
                notificationGap = notificationGap,
                notificationBounds = notificationBounds.takeIf { avoidsNotifications }
            )
        } else {
            null
        }
        val minimumSceneHeightPx = minHeight(host).toFloat()
        val notificationAdjusted = abovePlan?.notificationAdjusted == true
        val notificationAdjustedRegion = if (notificationAdjusted) {
            abovePlan?.regions
                ?.filter { it.height >= minimumSceneHeightPx }
                ?.maxByOrNull { it.height }
        } else {
            null
        }
        val clockAnchorValid = mediaBounds == null || clockBottom in 1 until mediaBounds.top
        val aboveShiftPx = if (clockAnchorValid && !notificationAdjusted && aboveMedia &&
            mediaBounds != null
        ) {
            mediaCardShiftPx
        } else {
            0
        }
        val pinnedBelowMedia = belowMedia && mediaBounds != null
        val belowShiftPx = if (pinnedBelowMedia) mediaCardShiftPx else 0
        val shiftedMediaTop = if (!notificationAdjusted && aboveMedia && mediaBounds != null) {
            (mediaBounds.top - aboveShiftPx).coerceAtLeast(clockBottom + margin)
        } else {
            null
        }
        val aboveRegion = notificationAdjustedRegion ?: shiftedMediaTop?.let { mediaTop ->
            PlacementRect(
                0f,
                (clockBottom + margin).toFloat(),
                host.width.toFloat(),
                (mediaTop - mediaCardGap).coerceAtLeast(clockBottom + margin).toFloat()
            )
        }?.takeIf { it.height >= minimumSceneHeightPx }
        val belowFallbackRegion = if (aboveMedia && aboveRegion == null && mediaBounds != null) {
            belowMediaFallbackRegion(
                rootWidth = host.width,
                rootHeight = host.height,
                mediaCardTop = mediaBounds.top,
                mediaCardBottom = mediaBounds.bottom,
                notificationGap = notificationGap,
                bottomReserve = bottomReserve,
                notificationBounds = notificationBounds.takeIf { avoidsNotifications }
            )?.takeIf { it.height >= minimumSceneHeightPx }
        } else {
            null
        }
        if (aboveMedia && mediaBounds != null && aboveRegion == null && belowFallbackRegion == null) {
            layoutDiagnostic =
                "above-media-squeezed host=${host.width}x${host.height} clock=$clockBottom " +
                "media=$mediaBounds notification=${notificationBounds ?: "none"}"
            return null
        }
        val freeRegion = when {
            aboveRegion != null -> aboveRegion
            belowFallbackRegion != null -> belowFallbackRegion
            pinnedBelowMedia && mediaBounds != null -> {
                val top = (mediaBounds.bottom - belowShiftPx + mediaCardGap)
                    .coerceIn(0, host.height)
                PlacementRect(
                    0f,
                    top.toFloat(),
                    host.width.toFloat(),
                    (host.height - bottomReserve).coerceAtLeast(top).toFloat()
                )
            }
            avoidsNotifications -> lockscreenCardRegionAfterNotifications(
                host.width,
                host.height,
                clockBottom,
                margin,
                notificationGap,
                bottomReserve,
                notificationBounds
            )
            else -> largestLockscreenFreeRegion(
                host.width,
                host.height,
                clockBottom,
                margin,
                bottomReserve,
                notificationBounds
            )
        }
        val usesAboveMediaAnchor = aboveMedia && aboveRegion != null
        val usesBelowMediaFallback = aboveRegion == null && belowFallbackRegion != null
        val effectiveProfile = when {
            usesAboveMediaAnchor -> profile.copy(
                anchor = "screen_bottom_safe",
                collisionPolicy = "overlap"
            )
            usesBelowMediaFallback || pinnedBelowMedia -> profile.copy(
                anchor = "below_stock_clock",
                collisionPolicy = "avoid"
            )
            else -> profile
        }
        val placement = resolveLockscreenScenePlacement(
            effectiveProfile, freeRegion, host.height, density, fontScale, snapshot,
            // Notifications below the scene move by its height, so an intro must not change it.
            introKeepsLyricHeight = pinnedBelowMedia
        )
        val placed = placement.contentRect ?: run {
            layoutDiagnostic =
                "no-placement host=${host.width}x${host.height} clock=$clockBottom " +
                "notification=${notificationBounds ?: "none"} free=$freeRegion"
            return null
        }
        val visibleTypes = placement.visibleWidgets.mapTo(HashSet()) { it.type }
        val renderProfile = profile.copy(
            widgets = profile.widgets.filter { it.type in visibleTypes },
            metadataVisible = profile.metadataVisible && "metadata" in visibleTypes
        )
        runtimeProfile = renderProfile
        progressView?.setPalette(renderProfile.palette)
        val notificationLeft = notificationBounds?.left ?: 0
        val notificationRight = notificationBounds?.right ?: 0
        val matchesNotificationWidth = renderProfile.backgroundStyle == "card" &&
            notificationRight - notificationLeft >= minWidth(host)
        val rect = LockscreenSceneRect(
            if (matchesNotificationWidth) notificationLeft else placed.left.roundToInt(),
            placed.top.roundToInt(),
            if (matchesNotificationWidth) notificationRight else placed.right.roundToInt(),
            placed.bottom.roundToInt()
        )
        if (rect.width <= 0 || rect.height <= 0) {
            layoutDiagnostic = "invalid-rect=$rect"
            return null
        }
        val mediaHeaderOffsetPx = when {
            usesAboveMediaAnchor -> -aboveShiftPx
            pinnedBelowMedia -> -belowShiftPx
            else -> 0
        }
        val notificationOffsetPx = when {
            usesAboveMediaAnchor -> -aboveShiftPx
            pinnedBelowMedia -> -belowShiftPx + mediaCardGap + rect.height + notificationGap
            else -> 0
        }
        layoutDiagnostic =
            "rect=$rect clock=$clockBottom media=${mediaBounds ?: "none"} " +
            "anchor=${profile.anchor} headerOffset=$mediaHeaderOffsetPx " +
            "childOffset=$notificationOffsetPx notification=${notificationBounds ?: "none"} " +
            "free=$freeRegion"
        val progressEnabled = "media_progress" in visibleTypes
        val progressHeight = if (progressEnabled) (PROGRESS_HEIGHT_DP * density).roundToInt() else 0
        val progressGap = if (progressEnabled) (PROGRESS_GAP_DP * density).roundToInt() else 0
        val cardEnabled = renderProfile.backgroundStyle == "card"
        val horizontalInset = if (cardEnabled) (CARD_HORIZONTAL_PADDING_DP * density).roundToInt() else 0
        val verticalInset = if (cardEnabled) (CARD_VERTICAL_PADDING_DP * density).roundToInt() else 0
        val contentWidth = (rect.width - horizontalInset * 2).coerceAtLeast(0)
        val lyricHeight = (rect.height - progressHeight - progressGap - verticalInset * 2)
            .coerceAtLeast(0)
        val card = sceneCard ?: return null
        applyCardBackground(renderProfile)
        applyFrameLayoutGeometry(card, rect.width, rect.height, rect.left, rect.top)
        applyFrameLayoutGeometry(canvas, contentWidth, lyricHeight, horizontalInset, verticalInset)
        progressView?.let { progress ->
            applyFrameLayoutGeometry(
                progress,
                contentWidth,
                progressHeight,
                horizontalInset,
                verticalInset + lyricHeight + progressGap
            )
        }
        return LockscreenLayoutResult(
            rect = rect,
            profile = renderProfile,
            progressVisible = progressEnabled,
            mediaHeaderOffsetPx = mediaHeaderOffsetPx,
            notificationOffsetPx = notificationOffsetPx
        )
    }

    private fun applyFrameLayoutGeometry(
        view: View,
        width: Int,
        height: Int,
        left: Int,
        top: Int
    ) {
        val current = view.layoutParams as? FrameLayout.LayoutParams
        if (current != null && !frameLayoutGeometryChanged(
                current.width,
                current.height,
                current.leftMargin,
                current.topMargin,
                width,
                height,
                left,
                top
            )
        ) return
        view.layoutParams = FrameLayout.LayoutParams(width, height).apply {
            leftMargin = left
            topMargin = top
        }
    }

    private fun resolveClockBottom(controller: Any, host: ViewGroup): Int {
        val injector = readHierarchyField(controller, "keyguardClockInjector")
        val preferred = validLockscreenClockBottomCandidate(
            invokeNoArgInt(injector, "getClockBottom"),
            host.height
        )
        val clockView = readHierarchyField(injector, "keyguardClockView") as? View
        val direct = validLockscreenClockBottomCandidate(
            invokeNoArgInt(clockView, "getClockBottom"),
            host.height
        )
        val root = rootRef.get() ?: host
        val clockContainer = root.findViewById<View>(
            root.resources.getIdentifier(
                "miui_keyguard_clock_container",
                "id",
                "com.android.systemui"
            )
        )
        val foregroundClockContainer = root.findViewById<View>(
            root.resources.getIdentifier(
                "miui_keyguard_foreground_clock_container",
                "id",
                "com.android.systemui"
            )
        )
        return preferredLockscreenClockBottom(
            host.height,
            preferred,
            listOf(
                direct,
                validLockscreenClockBottomCandidate(visibleBottomInHost(host, clockView), host.height),
                validLockscreenClockBottomCandidate(visibleBottomInHost(host, clockContainer), host.height),
                validLockscreenClockBottomCandidate(
                    visibleBottomInHost(host, foregroundClockContainer),
                    host.height
                )
            )
        )
    }

    private fun resolveNotificationBounds(
        controller: Any,
        host: ViewGroup
    ): LockscreenNotificationBounds? {
        val hasNotification = readBoolean(controller, "hasNotification", false)
        val notification = if (hasNotification) {
            readHierarchyField(controller, "notificationStackScrollLayout") as? ViewGroup
        } else {
            null
        }
        val effectiveHasNotification = shouldUseLockscreenNotificationGeometry(
            hasNotification = hasNotification,
            stackShown = notification?.isShown ?: true
        )
        val traceDue = HookLogger.traceEnabled &&
            SystemClock.elapsedRealtime() - lastNotificationTraceAt >=
            NOTIFICATION_TRACE_INTERVAL_MS
        val childTraces = if (traceDue) ArrayList<String>(4) else null
        val current = if (effectiveHasNotification && notification != null &&
            notification.visibility != View.GONE
        ) {
            val stackPosition = stableLayoutPositionInHost(host, notification)
            val linkageActive = sceneRole == LinkageSceneRole.TRANSITION_SOURCE ||
                sceneRole == LinkageSceneRole.TRANSITION_TARGET
            val candidates = if (stackPosition == null) emptyList() else buildList {
                for (index in 0 until notification.childCount) {
                    val child = notification.getChildAt(index)
                    val className = notificationContentClassName(child) ?: continue
                    if (childTraces != null && childTraces.size < MAX_NOTIFICATION_TRACE_CHILDREN) {
                        childTraces += describeNotificationChild(child, className, host)
                    }
                    if (!shouldIncludeLockscreenNotificationChild(
                            child.visibility,
                            child.alpha,
                            linkageActive
                        )
                    ) continue
                    val clip = child.clipBounds?.let {
                        LockscreenNotificationClipBounds(it.left, it.top, it.right, it.bottom)
                    }
                    lockscreenNotificationCandidateFromLayout(
                        className = className,
                        stackLeft = stackPosition.first - notification.scrollX,
                        stackTop = stackPosition.second - notification.scrollY,
                        childX = child.x,
                        childY = child.y,
                        layoutWidth = child.width,
                        layoutHeight = child.height,
                        actualHeight = invokePublicNoArgInt(child, "getActualHeight"),
                        clipTopAmount = invokePublicNoArgInt(child, "getClipTopAmount"),
                        clipBottomAmount = invokePublicNoArgInt(child, "getClipBottomAmount"),
                        clipBounds = clip
                    )?.let(::add)
                }
            }
            lockscreenNotificationBounds(candidates, host.height)
        } else {
            null
        }
        val deadBandPx = (NOTIFICATION_GEOMETRY_DEAD_BAND_DP * host.resources.displayMetrics.density)
            .toInt()
            .coerceAtLeast(1)
        val stabilizedCurrent = stabilizeNotificationBounds(
            current,
            lastNotificationBounds,
            deadBandPx
        )
        val geometry = resolveLockscreenNotificationGeometry(
            effectiveHasNotification,
            stabilizedCurrent,
            lastNotificationBounds,
            host.height
        )
        lastNotificationBounds = geometry.cachedBounds
        if (traceDue) {
            traceNotificationGeometry(
                controller,
                host,
                notification,
                hasNotification,
                current,
                geometry,
                childTraces.orEmpty()
            )
        }
        return geometry.effectiveBounds
    }

    private fun describeNotificationChild(
        child: View,
        className: String,
        host: ViewGroup
    ): String {
        val hostLocation = IntArray(2)
        host.getLocationInWindow(hostLocation)
        val visible = Rect()
        val hasGlobalRect = child.getGlobalVisibleRect(visible)
        val actualHeight = invokePublicNoArgInt(child, "getActualHeight")
        val intrinsicHeight = invokePublicNoArgInt(child, "getIntrinsicHeight")
        val clipTop = invokePublicNoArgInt(child, "getClipTopAmount")
        val clipBottom = invokePublicNoArgInt(child, "getClipBottomAmount")
        val animateHeight = (readHierarchyField(child, "mAnimateHeight") as? Number)?.toInt()
        val lockscreenHeight = (readHierarchyField(child, "mediaLockScreenHeight") as? Number)?.toInt()
        val global = if (hasGlobalRect) {
            "${visible.left - hostLocation[0]},${visible.top - hostLocation[1]}.." +
                "${visible.right - hostLocation[0]},${visible.bottom - hostLocation[1]}"
        } else {
            "none"
        }
        return "${className.substringAfterLast('.')} vis=${child.visibility}/${child.isShown} " +
            "alpha=${child.alpha}/${child.transitionAlpha} layout=${child.left},${child.top}.." +
            "${child.right},${child.bottom} y=${child.y} ty=${child.translationY} " +
            "height=${child.height}/${child.measuredHeight} actual=$actualHeight " +
            "intrinsic=$intrinsicHeight clip=$clipTop/$clipBottom animate=$animateHeight " +
            "lockHeight=$lockscreenHeight global=$global clipBounds=${child.clipBounds}"
    }

    private fun stableLayoutPositionInHost(host: View, target: View): Pair<Int, Int>? {
        fun positionFromRoot(view: View): Triple<View, Int, Int> {
            var current = view
            var x = 0
            var y = 0
            while (true) {
                x += current.left
                y += current.top
                val parent = current.parent as? View ?: return Triple(current, x, y)
                x -= parent.scrollX
                y -= parent.scrollY
                current = parent
            }
        }
        val hostPosition = positionFromRoot(host)
        val targetPosition = positionFromRoot(target)
        if (hostPosition.first !== targetPosition.first) return null
        return (targetPosition.second - hostPosition.second) to
            (targetPosition.third - hostPosition.third)
    }

    private fun traceNotificationGeometry(
        controller: Any,
        host: ViewGroup,
        notification: ViewGroup?,
        hasNotification: Boolean,
        current: LockscreenNotificationBounds?,
        geometry: LockscreenNotificationGeometry,
        childTraces: List<String>
    ) {
        val injector = readHierarchyField(controller, "notificationStackScrollLayoutControllerInjector")
        val visibleCount = invokePublicNoArgInt(injector, "getVisibleNotificationCount")
        val stackTrace = notification?.let { stack ->
            val hostLocation = IntArray(2)
            val stackLocation = IntArray(2)
            host.getLocationInWindow(hostLocation)
            stack.getLocationInWindow(stackLocation)
            "stack=${stackLocation[0] - hostLocation[0]},${stackLocation[1] - hostLocation[1]} " +
                "size=${stack.width}x${stack.height} shown=${stack.isShown} " +
                "alpha=${stack.alpha}/${stack.transitionAlpha} ty=${stack.translationY} " +
                "padding=${readHierarchyField(stack, "mTopPadding")}/" +
                "${readHierarchyField(stack, "mIntrinsicPadding")} " +
                "scroll=${readHierarchyField(stack, "mOwnScrollY")} clip=${stack.clipBounds}"
        } ?: "stack=none"
        val trace = "Notification system has=$hasNotification visibleCount=$visibleCount $stackTrace " +
            "current=$current cached=${geometry.cachedBounds} effective=${geometry.effectiveBounds} " +
            "children=[${childTraces.joinToString("; ")}]"
        lastNotificationTraceAt = SystemClock.elapsedRealtime()
        if (trace == lastNotificationTrace) return
        lastNotificationTrace = trace
        HookLogger.i(TAG, trace)
    }

    private fun notificationContentClassName(view: View): String? =
        findNotificationContentClassName(view.javaClass)

    private fun findNotificationContentClassName(startType: Class<*>): String? {
        var type: Class<*>? = startType
        while (type != null) {
            if (isLockscreenNotificationContentClass(type.name)) return type.name
            type = type.superclass
        }
        return null
    }

    private fun logVisibilityDiagnostic(
        visible: Boolean,
        inputs: LockscreenVisibilityInputs
    ) {
        if (!HookLogger.traceEnabled) return
        val diagnostic =
            "visible=$visible eligible=${inputs.freshSnapshot} supported=${inputs.supported} " +
            "theme=${inputs.defaultTheme} display=${inputs.primaryDisplay} " +
            "keyguard=${inputs.keyguardShowing} bouncer=${inputs.bouncerShowing} " +
            "area=${inputs.usableArea} $layoutDiagnostic"
        if (diagnostic == lastVisibilityDiagnostic) return
        val stateKey = "$visible/${inputs.freshSnapshot}/${inputs.keyguardShowing}/" +
            "${inputs.bouncerShowing}/${inputs.usableArea}"
        val now = SystemClock.elapsedRealtime()
        if (stateKey == lastVisibilityStateKey &&
            now - lastVisibilityDiagnosticAt < VISIBILITY_DIAGNOSTIC_INTERVAL_MS
        ) return
        lastVisibilityDiagnostic = diagnostic
        lastVisibilityStateKey = stateKey
        lastVisibilityDiagnosticAt = now
        HookLogger.i(TAG, "Visibility $diagnostic")
    }

    private fun visibleBottomInHost(host: ViewGroup, view: View?): Int {
        if (view == null || view.visibility == View.GONE) return 0
        if (view is ViewGroup) {
            var bottom = 0
            for (index in 0 until view.childCount) {
                bottom = maxOf(bottom, visibleBottomInHost(host, view.getChildAt(index)))
            }
            if (bottom > 0) return bottom
        }
        val visible = Rect()
        if (!view.getGlobalVisibleRect(visible)) return 0
        val hostLocation = IntArray(2)
        host.getLocationInWindow(hostLocation)
        return (visible.bottom - hostLocation[1]).coerceIn(0, host.height)
    }

    private fun buildSurface(host: FrameLayout): FrameLayout {
        val density = host.resources.displayMetrics.density
        return FrameLayout(host.context).apply {
            tag = SURFACE_TAG
            visibility = View.GONE
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            isClickable = false
            isLongClickable = false
            isFocusable = false
            isFocusableInTouchMode = false
            sceneCard = FrameLayout(context).also { card ->
                card.visibility = View.GONE
                card.isClickable = false
                card.isLongClickable = false
                card.isFocusable = false
                card.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                cardBackgroundView = AdaptiveLyricCardBackgroundView(context).also { background ->
                    background.visibility = View.GONE
                    background.isClickable = false
                    background.isFocusable = false
                    background.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    card.addView(
                        background,
                        FrameLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT
                        )
                    )
                }
                lyricCanvas = AodLyricCanvasView(
                    context,
                    surfaceKind = LyricSurfaceKind.LOCKSCREEN,
                    cadenceDriver = DozeSwitchingCadence(isDozing = { dozeDelegated })
                ).also { canvas ->
                    canvas.visibility = View.GONE
                    canvas.isClickable = false
                    canvas.isLongClickable = false
                    canvas.isFocusable = false
                    canvas.isFocusableInTouchMode = false
                    canvas.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    canvas.setVerticalAlignment(AodCanvasVerticalAlignment.TOP)
                    canvas.setPadding((8f * density).roundToInt(), 0, (8f * density).roundToInt(), 0)
                    card.addView(canvas, FrameLayout.LayoutParams(0, 0))
                }
                progressView = MediaProgressView(context).also { progress ->
                    progress.visibility = View.GONE
                    progress.isClickable = false
                    progress.isFocusable = false
                    progress.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    card.addView(progress, FrameLayout.LayoutParams(0, 0))
                }
                cardBackgroundView?.bind(lyricCanvas!!, progressView!!)
                addView(card, FrameLayout.LayoutParams(0, 0))
            }
        }
    }

    private fun applyCardBackground(profile: CompiledSurfaceProfile) {
        if (lastCardBackgroundStyle != profile.backgroundStyle) {
            lastCardBackgroundStyle = profile.backgroundStyle
            sceneCard?.background = null
        }
        cardBackgroundView?.setAppearance(profile.cardColor, profile.cardAlpha)
        cardBackgroundView?.setCardEnabled(profile.backgroundStyle == "card")
    }

    private fun observeLayouts(controller: Any, root: ViewGroup, host: FrameLayout) {
        setNotificationMotionView(null)
        observedViews.clear()
        observedViews += root
        observedViews += host
        val injector = readHierarchyField(controller, "keyguardClockInjector")
        (readHierarchyField(injector, "keyguardClockView") as? View)?.let(observedViews::add)
        (readHierarchyField(controller, "notificationStackScrollLayout") as? ViewGroup)?.let {
            observedViews += it
            setNotificationMotionView(it)
        }
        observedViews.distinct().forEach { it.addOnLayoutChangeListener(layoutChangeListener) }
    }

    private fun setNotificationMotionView(view: ViewGroup?) {
        notificationPreDrawRegistration.unregisterFrom(notificationMotionView.get())
        notificationMotionView = WeakReference(view)
        notificationMotionTracker.clear()
        notificationPreDrawRegistration.register(view?.viewTreeObserver)
    }

    private fun shouldSampleNotificationMotion(): Boolean {
        val snapshot = latestSnapshot ?: return false
        val notification = notificationMotionView.get() ?: return false
        // The sampler reflects on every child for every lyric frame. A dozing stack barely moves, and
        // the keepalive heartbeat re-reads its geometry anyway.
        return !dozeDelegated && isSceneActive() && canRenderLockscreen(snapshot) &&
            (notification.childCount > 0 || lastNotificationBounds != null) &&
            notification.isAttachedToWindow && notification.windowVisibility == View.VISIBLE
    }

    private fun notificationMotionFingerprint(notification: ViewGroup): Long {
        var hash = 0xcbf29ce484222325uL.toLong()
        hash = mixMotionFingerprint(hash, notification.visibility)
        hash = mixMotionFingerprint(hash, if (notification.isShown) 1 else 0)
        hash = mixMotionFingerprint(hash, notification.alpha.toBits())
        hash = mixMotionFingerprint(hash, notification.transitionAlpha.toBits())
        hash = mixMotionFingerprint(hash, notification.translationX.toBits())
        hash = mixMotionFingerprint(hash, notification.translationY.toBits())
        hash = mixMotionFingerprint(hash, notification.scrollX)
        hash = mixMotionFingerprint(hash, notification.scrollY)
        hash = mixMotionFingerprint(hash, notification.width)
        hash = mixMotionFingerprint(hash, notification.height)
        hash = mixClipBounds(hash, notification)
        hash = mixMotionFingerprint(hash, notification.childCount)
        for (index in 0 until notification.childCount) {
            val child = notification.getChildAt(index)
            val methods = notificationMotionMethods.get(child.javaClass)
            if (methods.contentClassName == null) continue
            hash = mixMotionFingerprint(hash, System.identityHashCode(child))
            hash = mixMotionFingerprint(hash, child.visibility)
            hash = mixMotionFingerprint(hash, if (child.isShown) 1 else 0)
            hash = mixMotionFingerprint(hash, child.alpha.toBits())
            hash = mixMotionFingerprint(hash, child.transitionAlpha.toBits())
            hash = mixMotionFingerprint(hash, child.x.toBits())
            hash = mixMotionFingerprint(hash, child.y.toBits())
            hash = mixMotionFingerprint(hash, child.width)
            hash = mixMotionFingerprint(hash, child.height)
            hash = mixClipBounds(hash, child)
            hash = mixMotionFingerprint(hash, invokeMotionInt(methods.actualHeight, child))
            hash = mixMotionFingerprint(hash, invokeMotionInt(methods.clipTopAmount, child))
            hash = mixMotionFingerprint(hash, invokeMotionInt(methods.clipBottomAmount, child))
        }
        return hash
    }

    private fun mixClipBounds(initial: Long, view: View): Long {
        var hash = initial
        val clipped = view.getClipBounds(motionClipRect)
        hash = mixMotionFingerprint(hash, if (clipped) 1 else 0)
        if (clipped) {
            hash = mixMotionFingerprint(hash, motionClipRect.left)
            hash = mixMotionFingerprint(hash, motionClipRect.top)
            hash = mixMotionFingerprint(hash, motionClipRect.right)
            hash = mixMotionFingerprint(hash, motionClipRect.bottom)
        }
        return hash
    }

    private fun mixMotionFingerprint(hash: Long, value: Int): Long =
        (hash xor value.toLong()) * 0x100000001b3L

    private fun publicNoArgMethod(type: Class<*>, name: String): Method? = runCatching {
        type.getMethod(name).apply { isAccessible = true }
    }.getOrNull()

    private fun invokeMotionInt(method: Method?, owner: Any): Int = try {
        (method?.invoke(owner) as? Number)?.toInt() ?: -1
    } catch (_: Exception) {
        -1
    }

    private fun hideSurface() {
        updateDozeDrawLease(visible = false, wasVisible = surface?.visibility == View.VISIBLE)
        LyricReserveState.clear()
        cardBackgroundView?.hideBlur()
        surface?.keepScreenOn = false
        surface?.visibility = View.GONE
        sceneCard?.visibility = View.GONE
        lyricCanvas?.stop()
        progressView?.stop()
        progressView?.visibility = View.GONE
        lyricCanvas?.visibility = View.GONE
        lastRenderContent = null
    }

    private fun detachCurrent() {
        attachmentGeneration++
        LyricReserveState.clear()
        cardBackgroundView?.releaseBlur()
        refreshScheduler.cancel()
        setNotificationMotionView(null)
        clearReverseAnchorGate()
        cancelFreshnessExpiry()
        LinkageTransitionCoordinator.unregisterSurface(this)
        SystemUiLyricProjectionRuntime.projection.detach(this)
        observedViews.distinct().forEach { it.removeOnLayoutChangeListener(layoutChangeListener) }
        observedViews.clear()
        lyricCanvas?.setContentBoundsChangedListener(null)
        lyricCanvas?.stop()
        progressView?.stop()
        surface?.keepScreenOn = false
        surface?.let { directSurface ->
            (directSurface.parent as? ViewGroup)?.removeView(directSurface)
        }
        surface = null
        sceneCard = null
        cardBackgroundView = null
        lyricCanvas = null
        progressView = null
        latestSnapshot = null
        lastVisibleSnapshot = null
        retainedMediaSnapshot = null
        retentionAnchor = null
        stockMediaPlayerObserved = false
        cancelPauseLingerExpiry()
        customization = null
        runtimeProfile = null
        lastRenderedProfile = null
        lastRenderContent = null
        layoutDiagnostic = "not-computed"
        lastVisibilityDiagnostic = null
        lastVisibilityStateKey = null
        lastVisibilityDiagnosticAt = 0L
        lastNotificationBounds = null
        lastNotificationTrace = null
        lastNotificationTraceAt = 0L
        lastCardBackgroundStyle = null
        sceneRole = LinkageSceneRole.INACTIVE
        handoffActive = false
        dozeDelegated = false
        dozeDrawLease.detach()
        transitionFailedHidden = false
        settledRectTracker.clear()
        reverseExpectedRect = null
        controllerRef.clear()
        rootRef.clear()
        hostRef.clear()
    }

    override fun transitionRectInWindow(): TransitionRect? =
        if (reverseAnchorGateActive) null else transitionRectInWindow(sceneCard)

    override fun presentationRectInWindow(): TransitionRect? =
        presentationRectInWindow(sceneCard)

    override fun setSceneRole(role: LinkageSceneRole) {
        if (sceneRole == role) return
        sceneRole = role
        val active = isSceneActive()
        lyricCanvas?.setSceneActive(active)
        progressView?.setSceneActive(active)
        if (!active) hideSurface()
    }

    override fun setHandoffActive(active: Boolean) {
        handoffActive = active
        lyricCanvas?.setHandoffActive(active)
        val reverse = active && sceneRole == LinkageSceneRole.TRANSITION_TARGET
        if (reverse) {
            reverseExpectedRect = settledRectTracker.settledRect(SystemClock.elapsedRealtime())
            reverseAnchorGateActive = true
            reverseAnchorGate.start(SystemClock.elapsedRealtime(), reverseExpectedRect)
            surface?.visibility = View.INVISIBLE
            sceneCard?.visibility = View.INVISIBLE
            lyricCanvas?.visibility = View.INVISIBLE
            mainHandler.removeCallbacks(reverseAnchorProbe)
            mainHandler.post(reverseAnchorProbe)
        } else {
            if (active && sceneRole == LinkageSceneRole.TRANSITION_SOURCE) {
                settledRectTracker.settledRect(SystemClock.elapsedRealtime())
            }
            clearReverseAnchorGate()
        }
    }

    override fun animateFrom(
        source: TransitionRect?,
        fadeIn: Boolean,
        preserveAlpha: Boolean,
        durationMs: Long,
        token: Long,
        onComplete: (Long) -> Unit
    ) {
        animateLinkageView(
            view = sceneCard,
            source = source,
            fadeIn = true,
            preserveAlpha = preserveAlpha,
            durationMs = durationMs,
            token = token,
            onComplete = { completedToken ->
                syncSurfaceCadence()
                onComplete(completedToken)
            },
            additionalStartTranslationY = if (preserveAlpha) {
                LOCKSCREEN_ENTRY_SLIDE_DP * (sceneCard?.resources?.displayMetrics?.density ?: 1f)
            } else {
                0f
            },
            initialAlpha = 0f
        )
    }

    override fun fadeOut(durationMs: Long) {
        fadeOutLinkageView(sceneCard, durationMs)
    }

    override fun resetTransition() {
        clearReverseAnchorGate()
        transitionFailedHidden = false
        resetLinkageView(sceneCard)
        resetLinkageView(lyricCanvas)
        resetLinkageView(cardBackgroundView)
        resetLinkageView(progressView)
        syncSurfaceCadence()
    }

    private fun syncSurfaceCadence() {
        lyricCanvas?.syncCadenceIfNeeded()
        progressView?.syncCadenceIfNeeded()
    }

    override fun hideForFailedTransition() {
        transitionFailedHidden = true
        hideSurface()
    }

    override fun applyTransitionSnapshot(snapshot: LyricSnapshot) {
        onLyricSnapshot(snapshot)
    }

    private fun lockscreenProfile() =
        customization?.profiles?.get(SceneCompiler.SURFACE_LOCKSCREEN)

    private fun aodProfile() = customization?.profiles?.get(SceneCompiler.SURFACE_AOD)

    private fun currentLockscreenProfile(): CompiledSurfaceProfile =
        lockscreenProfile() ?: DEFAULT_LOCKSCREEN_PROFILE

    private fun isSceneActive(): Boolean = sceneRole != LinkageSceneRole.INACTIVE

    private fun canRenderLockscreen(
        snapshot: LyricSnapshot,
        allowExpired: Boolean = false
    ): Boolean =
        isSceneActive() && shouldRenderLockscreenSnapshot(
            if (allowExpired) snapshot.copy(updatedAtElapsedMs = SystemClock.elapsedRealtime()) else snapshot,
            profileEnabled = (if (dozeDelegated) aodProfile() else lockscreenProfile())
                ?.enabled != false,
            transitionFailed = transitionFailedHidden,
            nowElapsedMs = SystemClock.elapsedRealtime(),
            dozeDelegated = dozeDelegated
        )

    private fun hasStockMediaPlayer(controller: Any?): Boolean {
        controller ?: return false
        if (!readBoolean(controller, "hasNotification", false)) return false
        val notification = readHierarchyField(controller, "notificationStackScrollLayout") as? ViewGroup
            ?: return false
        for (index in 0 until notification.childCount) {
            val child = notification.getChildAt(index)
            if (notificationContentClassName(child)?.substringAfterLast('.') ==
                "MiuiMediaHeaderView" && child.visibility != View.GONE
            ) return true
        }
        return false
    }

    private fun findMediaHeaderAndStack(controller: Any?): Pair<ViewGroup, View>? {
        controller ?: return null
        val stack = readHierarchyField(controller, "notificationStackScrollLayout") as? ViewGroup
            ?: return null
        for (index in 0 until stack.childCount) {
            val child = stack.getChildAt(index)
            if (notificationContentClassName(child)?.substringAfterLast('.') ==
                "MiuiMediaHeaderView" && child.visibility == View.VISIBLE &&
                child.alpha > MIN_VISIBLE_ALPHA
            ) return stack to child
        }
        return null
    }

    private fun resolveMediaHeaderBounds(
        host: ViewGroup,
        stack: ViewGroup,
        header: View
    ): LockscreenNotificationBounds? {
        val stackPosition = stableLayoutPositionInHost(host, stack) ?: return null
        val clip = header.clipBounds?.let {
            LockscreenNotificationClipBounds(it.left, it.top, it.right, it.bottom)
        }
        val candidate = lockscreenNotificationCandidateFromLayout(
            className = "MiuiMediaHeaderView",
            stackLeft = stackPosition.first - stack.scrollX,
            stackTop = stackPosition.second - stack.scrollY,
            childX = header.x,
            childY = header.y,
            layoutWidth = header.width,
            layoutHeight = header.height,
            actualHeight = invokePublicNoArgInt(header, "getActualHeight"),
            clipTopAmount = invokePublicNoArgInt(header, "getClipTopAmount"),
            clipBottomAmount = invokePublicNoArgInt(header, "getClipBottomAmount"),
            clipBounds = clip
        ) ?: return null
        val appliedOffset = LyricReserveState.currentHeaderOffsetPx()
        val top = (candidate.top - appliedOffset).coerceIn(0, host.height)
        val bottom = (candidate.bottom - appliedOffset).coerceIn(top, host.height)
        if (bottom <= top) return null
        return LockscreenNotificationBounds(top, bottom, candidate.left, candidate.right)
    }

    private fun isStockMediaPlayerVisible(controller: Any?): Boolean {
        controller ?: return false
        if (!readBoolean(controller, "hasNotification", false)) return false
        val notification = readHierarchyField(controller, "notificationStackScrollLayout") as? ViewGroup
            ?: return false
        for (index in 0 until notification.childCount) {
            val child = notification.getChildAt(index)
            if (notificationContentClassName(child)?.substringAfterLast('.') ==
                "MiuiMediaHeaderView" && child.visibility == View.VISIBLE &&
                child.alpha > MIN_VISIBLE_ALPHA
            ) return true
        }
        return false
    }

    private fun scheduleFreshnessExpiry(snapshot: LyricSnapshot) {
        cancelFreshnessExpiry()
        if (!snapshot.visible) return
        freshnessGeneration = attachmentGeneration
        val delay = (snapshot.updatedAtElapsedMs + LYRIC_SNAPSHOT_FRESH_MS -
            SystemClock.elapsedRealtime()).coerceAtLeast(0L) + 1L
        mainHandler.postDelayed(freshnessExpiry, delay)
    }

    private fun cancelFreshnessExpiry() {
        freshnessGeneration = -1L
        mainHandler.removeCallbacks(freshnessExpiry)
    }

    private fun clearReverseAnchorGate() {
        reverseAnchorGateActive = false
        reverseAnchorGate.clear()
        reverseExpectedRect = null
        mainHandler.removeCallbacks(reverseAnchorProbe)
    }

    private fun findHost(controller: Any, root: ViewGroup): FrameLayout? {
        (readHierarchyField(controller, "keyguardTranslationInfo") as? FrameLayout)?.let { return it }
        val id = root.resources.getIdentifier(
            "keyguard_translation_info",
            "id",
            "com.android.systemui"
        )
        return root.findViewById(id)
    }

    private fun invokePublicNoArgInt(owner: Any?, name: String): Int = runCatching {
        owner ?: return -1
        (owner.javaClass.getMethod(name).invoke(owner) as? Number)?.toInt() ?: -1
    }.getOrDefault(-1)

    private fun readBoolean(owner: Any, name: String, fallback: Boolean): Boolean =
        (readHierarchyField(owner, name) as? Boolean) ?: fallback

    private fun readFloat(owner: Any, name: String, fallback: Float): Float =
        (readHierarchyField(owner, name) as? Number)?.toFloat() ?: fallback

    private fun isSecurityOrEditorObscured(controller: Any): Boolean {
        val editorState = readHierarchyField(controller, "editorState")?.toString()
        val keyguardStateController = readHierarchyField(controller, "keyguardStateController")
        val quickSettingsController = readHierarchyField(controller, "quickSettingsControllerImpl")
        return readBoolean(controller, "keyguardBouncerShowing", true) ||
            readFloat(controller, "keyguardBouncerFraction", 1f) > 0.01f ||
            (editorState != null && editorState != "IDEL") ||
            (readHierarchyField(keyguardStateController, "mKeyguardGoingAway") as? Boolean) == true ||
            invokeNoArgBoolean(quickSettingsController, "getExpanded", false)
    }

    private fun invokeNoArgInt(owner: Any?, name: String): Int = runCatching {
        owner ?: return 0
        (owner.javaClass.getDeclaredMethod(name).apply { isAccessible = true }.invoke(owner) as? Number)
            ?.toInt() ?: 0
    }.getOrDefault(0)

    private fun invokeNoArgBoolean(owner: Any?, name: String, fallback: Boolean): Boolean =
        runCatching {
            owner ?: return fallback
            owner.javaClass.getDeclaredMethod(name).apply { isAccessible = true }.invoke(owner) as? Boolean
                ?: fallback
        }.getOrDefault(fallback)

    private fun minWidth(view: View): Int =
        (MIN_WIDTH_DP * view.resources.displayMetrics.density).roundToInt()

    private fun minHeight(view: View): Int =
        (MIN_HEIGHT_DP * view.resources.displayMetrics.density).roundToInt()

    private val DEFAULT_LOCKSCREEN_PROFILE =
        SceneCompiler.compile(SceneCompiler.safeDefaultDocument())
            .profiles.getValue(SceneCompiler.SURFACE_LOCKSCREEN)
}
