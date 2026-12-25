package com.eza.hyperglow.root.aod

import android.view.View
import android.view.ViewGroup
import com.eza.hyperglow.customization.CompiledSurfaceProfile
import com.eza.hyperglow.root.projection.LyricSnapshot
import com.eza.hyperglow.root.render.CanvasCadenceDriver
import com.eza.hyperglow.root.surface.PlacementEnvironment
import com.eza.hyperglow.root.surface.SurfaceEnvironment

/**
 * Host-resolved layout inputs returned by an [AodHostAdapter] on each layout pass.
 */
internal data class AodHostStockLayout(
    val placementEnvironment: PlacementEnvironment,
    val maxHeightFraction: Float,
    val minimumLyricHeight: Float,
    val stockReserve: AodStockReserve,
    val stockBottom: Int,
    val diagnosticSummary: String
)

/**
 * Host-neutral inputs for updating the OEM draw-wake renewal/lease state.
 */
internal data class AodHostDrawWakeContext(
    val root: ViewGroup?,
    val attached: Boolean,
    val sceneActive: Boolean,
    val effectivelyVisible: Boolean,
    val surfaceWasVisible: Boolean,
    val keepAlive: Boolean,
    val playbackActive: Boolean,
    val animationActive: Boolean
)

/**
 * Narrow callbacks exposed by [AodSurfaceController] to the currently attached [AodHostAdapter].
 */
internal interface AodHostCallbacks {
    fun requestLayout()

    /** Runs surface layout synchronously on the main thread (for already-coalesced updates). */
    fun layoutNow()

    fun onSceneActiveChanged(active: Boolean)

    fun onHandoffStateChanged(active: Boolean)

    fun onTransitionFailedHiddenChanged(hidden: Boolean)

    fun onExternalSnapshot(snapshot: LyricSnapshot)

    fun hideSurface(pulse: Boolean)

    fun currentSurface(): View?

    fun currentCanvasVisibility(): Int?

    fun currentRoot(): ViewGroup?

    fun currentSnapshot(): LyricSnapshot?

    fun currentSnapshotRenderable(): Boolean

    fun isInitialRevealActive(): Boolean

    fun currentEnvironment(): SurfaceEnvironment

    fun updateEnvironment(transform: (SurfaceEnvironment) -> SurfaceEnvironment)

    fun attachmentGeneration(): Long

    fun effectiveSurfaceAlpha(view: View): Float

    fun surfaceAlphaChain(view: View): String
}

/**
 * Deep OEM host abstraction separating Xiaomi HyperOS/MIUI AOD from Samsung One UI AOD.
 *
 * [AodSurfaceController] owns only host-neutral surface lifecycle, snapshot retention,
 * orientation rotation, canvas presentation, and overlay rendering. Every OEM-specific structural
 * difference (container lookup, clock/plugin geometry, stock suppression enforcement, linkage
 * transitions, draw-wake lease/pulse, and doze cadence pacing) lives inside the active adapter.
 */
internal interface AodHostAdapter {
    val hostId: String

    fun isSurfaceCapabilityAvailable(): Boolean

    fun supportsFullAod(): Boolean

    fun supportsVideoDepth(): Boolean

    /** Validates host prerequisites before replacing any currently attached surface. */
    fun canAttach(root: ViewGroup): Boolean

    fun createCadenceDriver(root: ViewGroup): CanvasCadenceDriver

    fun scheduleRevealFrame(directSurface: View, frame: Runnable, immediate: Boolean)

    fun cancelRevealFrame(directSurface: View?, frame: Runnable)

    fun onAttach(
        root: ViewGroup,
        directSurface: View,
        generation: Long,
        callbacks: AodHostCallbacks
    )

    fun onPostAttachReplay(root: ViewGroup) = Unit

    fun onDetach(root: ViewGroup?)

    fun resolveIncomingSnapshot(snapshot: LyricSnapshot): LyricSnapshot = snapshot

    fun onSnapshotUpdated(
        snapshot: LyricSnapshot,
        renderable: Boolean,
        wasFollowingPosition: Boolean
    )

    fun onSurfaceHidden(renderable: Boolean)

    fun onHideCompleted(root: ViewGroup?, wasVisible: Boolean, pulse: Boolean) = Unit

    /**
     * Gets one redraw of an otherwise still scene onto a dozing panel, with the shortest draw lock
     * that does it. A no-op while renewal already keeps the panel accepting frames.
     */
    fun presentStaticFrame(root: ViewGroup)

    fun isStockContentHidden(): Boolean

    fun reassertStockSuppression() = Unit

    fun resolveStockLayout(
        root: ViewGroup,
        profile: CompiledSurfaceProfile,
        marginPx: Int,
        minLyricHeightPx: Float,
        stockContentHidden: Boolean
    ): AodHostStockLayout

    /** Runs right before [AodSurfaceController] synchronizes surface alpha and visibility. */
    fun onBeforeVisibilitySync(directSurface: View) = Unit

    /** Runs at the end of a successful layout pass. */
    fun onSurfaceLayoutCompleted(
        directSurface: View,
        visible: Boolean,
        wasVisible: Boolean
    ) = Unit

    /** Runs when an incoming snapshot updates an already-visible surface. */
    fun onSurfaceRendered(canReuseLayout: Boolean) = Unit

    fun isSceneActive(): Boolean = true

    fun isHandoffActive(): Boolean = false

    fun isTransitionFailedHidden(): Boolean = false

    /** True while the host temporarily owns `directSurface.alpha` (e.g. Xiaomi stock-motion fade). */
    fun holdsSurfaceAlpha(): Boolean = false

    fun onDisplayStateChanged(displayState: Int) = Unit

    fun updateDrawWake(context: AodHostDrawWakeContext)

    fun requestWakeIfAllowed(
        root: ViewGroup,
        directSurface: View,
        wakeRequired: Boolean,
        attached: Boolean,
        effectivelyVisible: Boolean,
        initialRevealActive: Boolean
    )
}

/** Shared visual wake helper applied by host adapters when a new wake signal fires. */
internal fun applyAodSurfaceWakeVisuals(
    root: ViewGroup,
    directSurface: View,
    handoffActive: Boolean,
    initialRevealActive: Boolean
) {
    directSurface.visibility = View.VISIBLE
    if (!handoffActive && !initialRevealActive) directSurface.alpha = 1f
    directSurface.invalidate()
    root.invalidate()
}
