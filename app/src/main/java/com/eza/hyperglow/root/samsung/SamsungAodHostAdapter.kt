package com.eza.hyperglow.root.samsung

import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import com.eza.hyperglow.customization.CompiledSurfaceProfile
import com.eza.hyperglow.root.aod.AodDrawWakeReleaseMode
import com.eza.hyperglow.root.aod.AodHostAdapter
import com.eza.hyperglow.root.aod.AodHostCallbacks
import com.eza.hyperglow.root.aod.AodHostDrawWakeContext
import com.eza.hyperglow.root.aod.AodHostStockLayout
import com.eza.hyperglow.root.aod.AodRenderedClockBounds
import com.eza.hyperglow.root.aod.AodStockReserve
import com.eza.hyperglow.root.aod.RenderedBoundsCollector
import com.eza.hyperglow.root.aod.applyAodSurfaceWakeVisuals
import com.eza.hyperglow.root.aod.didLayoutBoundsChange
import com.eza.hyperglow.root.aod.stockBottomInRoot
import com.eza.hyperglow.root.aod.usableAodClockBounds
import com.eza.hyperglow.root.capability.XiaomiCapability
import com.eza.hyperglow.root.platform.HookLogger
import com.eza.hyperglow.root.platform.HostCapabilityRegistry
import com.eza.hyperglow.root.platform.SurfaceEvidence
import com.eza.hyperglow.root.platform.globalLayoutRegistration
import com.eza.hyperglow.root.platform.preDrawRegistration
import com.eza.hyperglow.root.platform.unregisterFrom
import com.eza.hyperglow.root.projection.LyricSnapshot
import com.eza.hyperglow.root.projection.shouldRequestAodWake
import com.eza.hyperglow.root.render.CanvasCadenceDriver
import com.eza.hyperglow.root.surface.LyricSurfaceKind
import com.eza.hyperglow.root.surface.PlacementEnvironment
import com.eza.hyperglow.root.surface.PlacementRect
import java.lang.ref.WeakReference
import kotlin.math.roundToInt

/**
 * Samsung One UI AOD host adapter.
 *
 * Encapsulates Samsung's plugin-based AOD structure: `aod_overlay_container`, plugin-owned leaf
 * scanning and inter-row gap geometry, populated-container rendered bounds tracking,
 * `OnPreDrawListener` stock suppression, bounded `PowerManager.DRAW_WAKE_LOCK` lease/settle
 * management, and 30 Hz ALPM Choreographer pacing.
 */
internal object SamsungAodHostAdapter : AodHostAdapter {
    private const val TAG = "SamsungAodHost"
    private const val STOCK_GEOMETRY_RECHECK_DEBOUNCE_MS = 120L

    private val mainHandler: Handler by lazy { Handler(Looper.getMainLooper()) }
    private val scanner = SamsungPluginStockScanner()
    private val renderedBoundsCollector = RenderedBoundsCollector()
    private val stockRootLocation = IntArray(2)
    private val layoutRootLocation = IntArray(2)
    private val layoutChildLocation = IntArray(2)

    private var rootRef = WeakReference<ViewGroup>(null)
    private var containerRef = WeakReference<FrameLayout>(null)
    private var callbacks: AodHostCallbacks? = null
    private var attached = false
    private var lastStockGap: AodRenderedClockBounds? = null
    private var lastPluginStockBands: List<AodRenderedClockBounds> = emptyList()
    private var renderedClockBounds: AodRenderedClockBounds? = null

    private val suppressor = SamsungPluginStockSuppressor(
        scanner = scanner,
        rootProvider = { rootRef.get() }
    )
    private val drawWakeLease = SamsungDrawWakeLease(
        mainHandlerProvider = { mainHandler },
        rootProvider = { rootRef.get() },
        isSceneActiveProvider = { attached }
    )

    private val containerLayoutListener = View.OnLayoutChangeListener {
        _, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
        if (didLayoutBoundsChange(left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom)) {
            callbacks?.requestLayout()
        }
    }

    private val populatedContainerPreDrawListener = ViewTreeObserver.OnPreDrawListener {
        val root = rootRef.get() ?: return@OnPreDrawListener true
        val container = containerRef.get() ?: return@OnPreDrawListener true
        if (container.childCount <= 0 || suppressor.isHidden ||
            callbacks?.currentSnapshotRenderable() != true
        ) {
            return@OnPreDrawListener true
        }
        val nextBounds = renderedBoundsCollector.measure(root, container, renderedClockBounds)
        if (nextBounds != null && nextBounds != renderedClockBounds) {
            renderedClockBounds = nextBounds
            callbacks?.requestLayout()
        }
        true
    }

    private val stockGeometryRecheck = Runnable {
        val root = rootRef.get() ?: return@Runnable
        val container = containerRef.get()
        if (container != null && container.childCount > 0) return@Runnable
        if (suppressor.isHidden) return@Runnable
        root.getLocationInWindow(stockRootLocation)
        val bands = scanner.measurePluginContentBands(root, stockRootLocation)
        if (bands != lastPluginStockBands) {
            lastPluginStockBands = bands
            callbacks?.requestLayout()
        }
    }

    private val stockGeometryGlobalLayoutListener = ViewTreeObserver.OnGlobalLayoutListener {
        val container = containerRef.get()
        if (container != null && container.childCount > 0) return@OnGlobalLayoutListener
        if (suppressor.isHidden) return@OnGlobalLayoutListener
        mainHandler.removeCallbacks(stockGeometryRecheck)
        mainHandler.postDelayed(stockGeometryRecheck, STOCK_GEOMETRY_RECHECK_DEBOUNCE_MS)
    }

    private val stockGeometryRegistration =
        globalLayoutRegistration(stockGeometryGlobalLayoutListener)
    private val populatedContainerRegistration =
        preDrawRegistration(populatedContainerPreDrawListener)

    override val hostId: String = "samsung-oneui"

    override fun isSurfaceCapabilityAvailable(): Boolean =
        HostCapabilityRegistry.hasCapability(XiaomiCapability.AOD_SURFACE)

    override fun supportsFullAod(): Boolean = false

    override fun supportsVideoDepth(): Boolean = false

    override fun canAttach(root: ViewGroup): Boolean {
        val container = root.findViewWithTag<FrameLayout>(SAMSUNG_STOCK_CONTAINER_TAG)
        if (container == null) {
            HookLogger.w(TAG, "$SAMSUNG_STOCK_CONTAINER_TAG unavailable; surface disabled")
            SurfaceEvidence.once("aod_surface_disabled_container")
            return false
        }
        return true
    }

    override fun createCadenceDriver(root: ViewGroup): CanvasCadenceDriver =
        SamsungAlpmVsyncCadence(SAMSUNG_DOZE_MIN_VSYNC_INTERVAL_NANOS)

    override fun scheduleRevealFrame(directSurface: View, frame: Runnable, immediate: Boolean) {
        if (immediate) directSurface.postOnAnimation(frame)
        else directSurface.postOnAnimationDelayed(frame, SAMSUNG_DOZE_REVEAL_DELAY_MS)
    }

    override fun cancelRevealFrame(directSurface: View?, frame: Runnable) {
        directSurface?.removeCallbacks(frame)
    }

    override fun onAttach(
        root: ViewGroup,
        directSurface: View,
        generation: Long,
        callbacks: AodHostCallbacks
    ) {
        val container = root.findViewWithTag<FrameLayout>(SAMSUNG_STOCK_CONTAINER_TAG)
        this.rootRef = WeakReference(root)
        this.containerRef = WeakReference(container)
        this.callbacks = callbacks
        this.attached = true
        stockGeometryRegistration.register(root.viewTreeObserver)
        container?.addOnLayoutChangeListener(containerLayoutListener)
        populatedContainerRegistration.register(container?.viewTreeObserver)
    }

    override fun onDetach(root: ViewGroup?) {
        attached = false
        suppressor.restore()
        scanner.clearCaches()
        mainHandler.removeCallbacks(stockGeometryRecheck)
        drawWakeLease.detach()
        stockGeometryRegistration.unregisterFrom(root)
        containerRef.get()?.removeOnLayoutChangeListener(containerLayoutListener)
        populatedContainerRegistration.unregisterFrom(containerRef.get())
        rootRef.clear()
        containerRef.clear()
        callbacks = null
        lastPluginStockBands = emptyList()
        lastStockGap = null
        renderedClockBounds = null
    }

    override fun onSnapshotUpdated(
        snapshot: LyricSnapshot,
        renderable: Boolean,
        wasFollowingPosition: Boolean
    ) {
        suppressor.update(
            root = rootRef.get(),
            container = containerRef.get(),
            suppressRequested = snapshot.suppressStockAodContent,
            renderable = renderable
        )
    }

    override fun onSurfaceHidden(renderable: Boolean) {
        suppressor.restore()
    }

    override fun onHideCompleted(root: ViewGroup?, wasVisible: Boolean, pulse: Boolean) {
        if (wasVisible && attached && root != null) {
            drawWakeLease.pulseSettle(root)
        }
    }

    override fun presentStaticFrame(root: ViewGroup) {
        if (!drawWakeLease.isRenewalActive) drawWakeLease.pulseSettle(root)
    }

    override fun isStockContentHidden(): Boolean = suppressor.isHidden

    override fun reassertStockSuppression() {
        suppressor.reassert()
    }

    override fun resolveStockLayout(
        root: ViewGroup,
        profile: CompiledSurfaceProfile,
        marginPx: Int,
        minLyricHeightPx: Float,
        stockContentHidden: Boolean
    ): AodHostStockLayout {
        val container = containerRef.get()
        root.getLocationInWindow(layoutRootLocation)
        var stockTop = root.height
        var stockBottom = 0
        var foundStockContent = false
        var stockBands: List<AodRenderedClockBounds> = emptyList()
        if (container != null) {
            for (index in 0 until container.childCount) {
                val child = container.getChildAt(index)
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
        if (!foundStockContent) {
            val pluginBands = scanner.measurePluginContentBands(root, layoutRootLocation)
            lastPluginStockBands = pluginBands
            if (pluginBands.isNotEmpty()) {
                foundStockContent = true
                stockTop = pluginBands.minOf { it.top }
                stockBottom = pluginBands.maxOf { it.bottom }
                stockBands = pluginBands
            }
        }
        if (!foundStockContent) stockTop = 0

        val stockGap = if (!stockContentHidden && stockBands.isNotEmpty()) {
            aodStockLyricGap(stockBands, root.height, minLyricHeightPx.roundToInt())
        } else {
            null
        }
        val gapCanvas = stockGap?.let { gap ->
            val inset = if (gap.height >= marginPx * 3) marginPx else 0
            val top = (gap.top + inset).coerceIn(0, root.height)
            val bottom = (gap.bottom - inset).coerceIn(top, root.height)
            PlacementRect(0f, top.toFloat(), root.width.toFloat(), bottom.toFloat())
        }
        if (stockGap != null && stockGap != lastStockGap) {
            lastStockGap = stockGap
            HookLogger.i(
                TAG,
                "Stock AOD rows bands=" +
                    stockBands.joinToString(",") { "${it.top}..${it.bottom}" } +
                    " gap=${stockGap.top}..${stockGap.bottom}"
            )
        }
        val measuredClockBounds = renderedClockBounds?.takeIf { it.height > 0 }
            ?: AodRenderedClockBounds(stockTop, stockBottom)
        val effectiveClockBounds = usableAodClockBounds(measuredClockBounds, root.height)
        val safeCanvas = gapCanvas ?: PlacementRect(0f, 0f, root.width.toFloat(), root.height.toFloat())
        val placementEnvironment = PlacementEnvironment(
            safeCanvas = safeCanvas,
            stockClockBottom = gapCanvas?.top ?: (effectiveClockBounds.bottom + marginPx).toFloat(),
            bottomReserveTop = gapCanvas?.bottom ?: (root.height - marginPx).coerceAtLeast(0).toFloat()
        )
        val reserve = if (gapCanvas != null) {
            aodStockGapReserve(
                AodRenderedClockBounds(gapCanvas.top.roundToInt(), gapCanvas.bottom.roundToInt()),
                root.height
            )
        } else if (stockContentHidden || root.height <= 0) {
            AodStockReserve(0, 0)
        } else {
            AodStockReserve(0, (root.height - effectiveClockBounds.top).coerceIn(0, root.height))
        }
        val diagnostic = "host=samsung stock=$stockTop..$stockBottom found=$foundStockContent " +
            "bands=${stockBands.size} gap=${stockGap?.let { "${it.top}..${it.bottom}" } ?: "-"}"
        return AodHostStockLayout(
            placementEnvironment = placementEnvironment,
            maxHeightFraction = if (gapCanvas != null) 1f else profile.maxHeightFraction,
            minimumLyricHeight = if (gapCanvas != null) {
                aodGapMinimumLyricHeight(minLyricHeightPx, gapCanvas.height)
            } else {
                minLyricHeightPx
            },
            stockReserve = reserve,
            stockBottom = effectiveClockBounds.bottom,
            diagnosticSummary = diagnostic
        )
    }

    override fun isSceneActive(): Boolean = attached

    override fun updateDrawWake(context: AodHostDrawWakeContext) {
        val active = shouldActivateSamsungDrawWakeRenewal(
            surfaceKind = LyricSurfaceKind.AOD,
            hasAodSurface = isSurfaceCapabilityAvailable(),
            attached = context.attached,
            sceneActive = context.sceneActive,
            effectivelyVisible = context.effectivelyVisible,
            keepAlive = context.keepAlive,
            playbackActive = context.playbackActive,
            animationActive = context.animationActive
        )
        val releaseMode = SamsungDrawWakeLease.releaseMode(
            attached = context.attached,
            sceneActive = context.sceneActive,
            surfaceWasVisible = context.surfaceWasVisible
        )
        drawWakeLease.setRenewalActive(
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
        if (drawWakeLease.shouldSkipRedundantPulse(wakeRequired)) return
        if (wakeRequired) {
            applyAodSurfaceWakeVisuals(
                root = root,
                directSurface = directSurface,
                handoffActive = false,
                initialRevealActive = initialRevealActive
            )
            drawWakeLease.pulseForActiveState(root)
            HookLogger.i(TAG, "AOD wake signal applied")
        } else {
            drawWakeLease.pulseForActiveState(root)
        }
    }
}
