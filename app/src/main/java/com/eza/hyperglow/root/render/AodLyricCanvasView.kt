package com.eza.hyperglow.root.render

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Shader
import android.graphics.Typeface
import android.os.SystemClock
import android.util.SparseArray
import android.view.View
import com.eza.hyperglow.root.platform.HookLogger
import com.eza.hyperglow.root.platform.SurfaceEvidence
import com.eza.hyperglow.root.surface.LyricSurfaceKind
import kotlin.math.max
import kotlin.math.roundToInt

private const val SWEEP_BAND_FRACTION = 0.4f

/** Bounded Spicy live-card renderer shared across AOD and lockscreen surfaces. */
internal class AodLyricCanvasView(
    context: Context,
    private val surfaceKind: LyricSurfaceKind = LyricSurfaceKind.AOD,
    private val verifiedDozeHost: Boolean = false,
    private val cadenceDriver: CanvasCadenceDriver = InteractiveVsyncCadence()
) : View(context) {
    enum class Alignment { START, CENTER, END }

    private var content = AodCanvasContent(
        trackGeneration = 0L,
        metadata = "",
        original = "",
        romanized = "",
        translated = "",
        alignedRight = false,
        lineLevelSync = false,
        lineStartMs = 0,
        lineEndMs = 0,
        positionMs = 0,
        sampledAtElapsedMs = 0,
        speed = 1f,
        words = emptyList(),
        ruby = emptyList(),
        layoutGroups = emptyList(),
        weight = "Medium",
        textSizeMode = "normal",
        textSizeCustom = 100,
        secondaryMode = "Main only",
        animationMode = "Gradient",
        glowMode = "Off",
        motionMode = "Fluid",
        lineSyncFillMode = "Top to bottom",
        overflowMode = "Wrap",
        transitionMode = "Fade up",
        fontFamily = "noto",
        alignmentMode = "auto",
        metadataVisible = true,
        metadataAnchor = "top",
        metadataLayout = "stacked",
        metadataSizePercent = 100,
        adaptiveSectioning = true,
        palette = emptyMap(),
        secondaryTextBright = true,
        lyricLineLimit = 3
    )
    private var resolvedPalette = resolveAodPalette(emptyMap())
    private var alignment = Alignment.START
    private var textDirection = AodTextDirection.LTR
    private var layout = LayoutState(emptyList(), OriginalLayout(emptyList(), 0f, 0f, false))
    private var exitSnapshot: CanvasSnapshot? = null
    private var transitionStartedAt = 0L
    private var handoffActive = false
    private var suppressNextLineTransition = false
    private var timingEffectEnabled = false
    private var cadenceWindowStartedAt = 0L
    private var cadenceCallbackCount = 0
    private var cadenceDrawCount = 0
    private var cadenceMaxDrawGapMs = 0L
    private var cadenceLastDrawAt = 0L
    private var verticalAlignment = AodCanvasVerticalAlignment.CENTER
    private var verticalBias: Float? = null
    private var orientationStep = 0
    private var landscapeTextScale = 1f
    /** TEMPORARY: last logged wrapped-row index per section (crossing diag). */
    private val crossingTracker = HashMap<Long, Int>()
    /**
     * Committed presentation decisions for the unwrap-on-floor policy:
     * section id -> (section count at decision time, unwrapped). A committed
     * section keeps its recorded presentation through same-geometry rebuilds
     * (late timing refinements may not flip it); a section-count change
     * (duet join or leave) re-evaluates once.
     */
    private val sectionPresentation = HashMap<DuetSectionId, Pair<Int, Boolean>>()
    /**
     * Committed draw scales for the conveyor: section id -> scale. An
     * anchored section keeps its committed scale through partner swaps — the
     * continuing line never resizes; newcomers size themselves into the
     * leftover area, and only a genuine combined overflow rescales everyone.
     */
    private val sectionScaleCommit = HashMap<DuetSectionId, Float>()
    /** Last laid-out logical frame, to distinguish real frame changes from size churn. */
    private var lastLogicalFrameWidth = 0
    private var lastLogicalFrameHeight = 0
    /** Visual section ids of the last layout, for positional slot assignment. */
    private var lastOrderedIds: List<DuetSectionId> = emptyList()
    /**
     * Last rendered section tops by line id. A continuing line keeps its
     * exact top across rebuilds, so the survivor of a join/leave/change
     * never moves; newcomers stack adjacently. Cleared only when the
     * coordinate space itself changes (track generation, orientation step,
     * alignment change) — metadata on/off publication re-solves against the
     * new area while keeping section anchors.
     */
    private var sectionTops: Map<DuetSectionId, Float> = emptyMap()
    /** Center of the last lyric block, for anchoring full swaps. */
    private var lastBlockCenter: Float? = null
    private var anchorGeneration: Long? = null

    private fun clearSectionAnchors() {
        sectionTops = emptyMap()
        // Section-local decisions key off the same geometry as the anchors:
        // a frame change re-fits presentations and scales at the new budget
        // instead of replaying commits from a stale one.
        sectionPresentation.clear()
        sectionScaleCommit.clear()
        lastBlockCenter = null
        wrapCache.clear()
    }

    /**
     * Native-style logical frame: side steps lay out in long-axis x short-axis
     * coordinates (as if the window itself rotated), then one rigid transform
     * maps that frame onto the portrait view. Portrait steps use view size.
     */
    private fun isSideStep(): Boolean = orientationStep == 90 || orientationStep == 270

    internal fun layoutFrameWidth(): Int =
        if (isSideStep()) maxOf(width, height) else width

    internal fun layoutFrameHeight(): Int =
        if (isSideStep()) minOf(width, height) else height

    /**
     * Logical-frame content padding in pixels. Percent config resolves to px
     * against the logical axes (X% of frame width, Y% of frame height), which
     * a symmetric View padding cannot express once the frame is rotated.
     */
    private var logicalPadLeft = 0f
    private var logicalPadTop = 0f
    private var logicalPadRight = 0f
    private var logicalPadBottom = 0f

    fun setLogicalPadding(leftPx: Int, topPx: Int, rightPx: Int, bottomPx: Int) {
        val next = floatArrayOf(
            leftPx.coerceAtLeast(0).toFloat(),
            topPx.coerceAtLeast(0).toFloat(),
            rightPx.coerceAtLeast(0).toFloat(),
            bottomPx.coerceAtLeast(0).toFloat()
        )
        if (logicalPadLeft == next[0] && logicalPadTop == next[1] &&
            logicalPadRight == next[2] && logicalPadBottom == next[3]
        ) return
        logicalPadLeft = next[0]
        logicalPadTop = next[1]
        logicalPadRight = next[2]
        logicalPadBottom = next[3]
        clearSectionAnchors()
        rebuildLayout()
    }
    private val density = resources.displayMetrics.density
    private val scaledDensity = resources.displayMetrics.scaledDensity
    private val fontContext = runCatching {
        context.createPackageContext("com.eza.hyperglow", Context.CONTEXT_IGNORE_SECURITY)
    }.getOrNull()
    private val metadataPaint = paint(14f, 0xB3FFFFFF.toInt(), Typeface.NORMAL)
    private val metadataArtistPaint = paint(14f * SONG_INFO_ARTIST_SCALE, 0xB3FFFFFF.toInt(), Typeface.NORMAL)
    private val introArtistPaint = paint(27f * SONG_INFO_ARTIST_SCALE, Color.WHITE, Typeface.NORMAL)
    private val originalPaint = paint(27f, Color.WHITE, Typeface.NORMAL)
    private val romanizedPaint = paint(17f, Color.WHITE, Typeface.NORMAL)
    private val translatedPaint = paint(17f, Color.WHITE, Typeface.ITALIC)
    private val rubyPaint = paint(11f, 0xB3FFFFFF.toInt(), Typeface.NORMAL).apply {
        textAlign = Paint.Align.CENTER
    }
    private val horizontalSweepShaders = SparseArray<LinearGradient>(4)
    private val horizontalRtlSweepShaders = SparseArray<LinearGradient>(4)
    private val verticalSweepShaders = SparseArray<LinearGradient>(4)
    private val sweepMatrix = Matrix()
    private var currentRenderStyle = captureRenderStyle()
    private val surfaceFirstFrameEvidenceKey = "lyrics_first_frame_" + surfaceKind.name.lowercase()
    private var firstFrameEvidenceKey = surfaceFirstFrameEvidenceKey
    private var contentBoundsChangedListener: (() -> Unit)? = null
    private var cadenceStateChangedListener: (() -> Unit)? = null
    private val typefaceCache = HashMap<TypefaceKey, Typeface>(3)
    private var sceneActive = false
    private var aggregatedVisible = false
    private val cadenceGate = EffectiveCadenceGate()
    private val cadenceGateActiveCallback: () -> Boolean = { cadenceGate.isActive }
    private val effectiveCadenceActiveCallback: () -> Boolean = ::effectiveCadenceActive
    private val stopCadenceCallback: () -> Unit = ::stopCadence
    private val runCadenceFrameCallback: () -> Unit = ::runCadenceFrame
    private var pendingCadenceDraw = false

    private fun runCadenceFrame() {
        recordDozeCadenceCallback()
        if (exitSnapshot != null && isExitTransitionExpired(
                transitionStartedAt,
                SystemClock.elapsedRealtime(),
                ENTER_TRANSITION_MS
            )
        ) {
            transitionStartedAt = 0L
            exitSnapshot = null
            contentBoundsChangedListener?.invoke()
        }
        pendingCadenceDraw = true
        invalidate()
        val interval = frameIntervalForTiming(
            contentVisible = cadenceGate.isActive,
            timingActive = timingEffectActive(),
            exitTransitionActive = exitSnapshot != null
        )
        if (interval > 0L) scheduleFrame(interval)
        else stopCadence()
    }

    init {
        setLayerType(LAYER_TYPE_NONE, null)
    }

    fun setContent(incomingContent: AodCanvasContent) {
        val nextContent = incomingContent.copy(
            animationMode = normalizeAodAnimation(incomingContent.animationMode),
            motionMode = normalizeAodMotion(incomingContent.motionMode),
            overflowMode = normalizeAodOverflow(incomingContent.overflowMode)
        )
        // Heartbeats republish the same singing line with a fresh position.
        // A full rebuild for that re-measures every word on the main thread
        // and reads as a canvas flash; identical layout inputs only advance
        // timing and cadence state. A paused line can resume through this
        // path (speed flips 0 <-> 1), so the karaoke gate and frame loop
        // must re-evaluate; the redraw itself only matters when the draw
        // depends on timing, transition, or mutable draw-only styling.
        if (layoutEquivalent(this.content, nextContent)) {
            this.content = nextContent
            timingEffectEnabled = hasActiveCanvasTiming(
                nextContent.lineLevelSync,
                nextContent.lineSyncFillMode,
                nextContent.lineStartMs,
                nextContent.lineEndMs,
                nextContent.words + nextContent.secondLine?.words.orEmpty(),
                nextContent.speed
            )
            syncCadence()
            if (!cadenceGate.isActive || (content.lyricFps == 0 && !cadenceDriver.suppressesOffBeatInvalidation)) invalidate()
            return
        }
        val lineChanged = this.content.original.isNotBlank() &&
            aodLineTransitionKey(this.content) != aodLineTransitionKey(nextContent)
        val resuming = suppressNextLineTransition
        suppressNextLineTransition = false
        if (shouldStartLineTransition(
                lineChanged,
                nextContent.transitionMode,
                handoffActive,
                resuming
            )
        ) {
            exitSnapshot = CanvasSnapshot(content, layout, currentRenderStyle)
            transitionStartedAt = SystemClock.elapsedRealtime()
        } else if (resuming || nextContent.transitionMode == "None") {
            exitSnapshot = null
            transitionStartedAt = 0L
        }
        this.content = nextContent
        timingEffectEnabled = hasActiveCanvasTiming(
            nextContent.lineLevelSync,
            nextContent.lineSyncFillMode,
            nextContent.lineStartMs,
            nextContent.lineEndMs,
            nextContent.words + nextContent.secondLine?.words.orEmpty(),
            nextContent.speed
        )
        resolvedPalette = resolveAodPalette(nextContent.palette)
        textDirection = resolvedAodTextDirection(nextContent.original, nextContent.words)
        alignment = when (resolvedAodPhysicalAlignment(
            nextContent.alignmentMode,
            nextContent.alignedRight,
            textDirection
        )) {
            "center" -> Alignment.CENTER
            "end" -> Alignment.END
            else -> Alignment.START
        }
        val typeface = resolveTypeface(nextContent.fontFamily, nextContent.weight)
        originalPaint.typeface = typeface
        introArtistPaint.typeface = typeface
        if (nextContent.fontFamily != "auto") {
            val regularTypeface = resolveTypeface(nextContent.fontFamily, "Regular")
            metadataPaint.typeface = regularTypeface
            metadataArtistPaint.typeface = regularTypeface
            romanizedPaint.typeface = regularTypeface
            translatedPaint.typeface = Typeface.create(regularTypeface, Typeface.ITALIC)
            rubyPaint.typeface = regularTypeface
        } else {
            metadataPaint.typeface = Typeface.create("sans-serif", Typeface.NORMAL)
            metadataArtistPaint.typeface = Typeface.create("sans-serif", Typeface.NORMAL)
            romanizedPaint.typeface = Typeface.create("sans-serif", Typeface.NORMAL)
            translatedPaint.typeface = Typeface.create("sans-serif", Typeface.ITALIC)
            rubyPaint.typeface = Typeface.create("sans-serif", Typeface.NORMAL)
        }
        sizePaints()
        currentRenderStyle = captureRenderStyle()
        rebuildLayout()
        syncCadence()
        if (!cadenceGate.isActive || (content.lyricFps == 0 && !cadenceDriver.suppressesOffBeatInvalidation)) invalidate()
    }

    /**
     * Landscape-only text multiplier, applied on top of the profile size while
     * a side orientation step is active. Portrait rendering is untouched.
     */
    fun setLandscapeTextScale(scale: Float) {
        val normalized = if (scale.isFinite()) scale.coerceIn(0.5f, 2f) else 1f
        if (landscapeTextScale == normalized) return
        landscapeTextScale = normalized
        sizePaints()
        // Text-scale changes resize sections but not the logical frame, so
        // anchored tops stay valid: the survivor holds its position across
        // orientation-scale publication, and the clamp re-pins only when the
        // new heights genuinely cannot fit.
        currentRenderStyle = captureRenderStyle()
        rebuildLayout()
        invalidate()
    }

    private fun effectiveTextScale(): Float =
        if (orientationStep == 90 || orientationStep == 270) landscapeTextScale else 1f

    private fun sizePaints() {
        val baseSp = content.primaryTextSizeSp(effectiveTextScale())
        originalPaint.textSize = baseSp * scaledDensity
        introArtistPaint.textSize = originalPaint.textSize * songInfoArtistScale(
            content.metadataArtistSizePercent
        )
        metadataPaint.textSize = 14f * metadataTextSizeMultiplier(
            content.metadataSizePercent
        ) * effectiveTextScale() * scaledDensity
        metadataArtistPaint.textSize = metadataPaint.textSize * songInfoArtistScale(
            content.metadataArtistSizePercent
        )
        romanizedPaint.textSize = max(14f, kotlin.math.round(baseSp * 0.48f)) * scaledDensity
        translatedPaint.textSize = max(13f, kotlin.math.round(baseSp * 0.48f) - 1f) * scaledDensity
        rubyPaint.textSize = originalPaint.textSize * 0.46f
    }

    fun stop() {
        val changed = cadenceGate.update(false)
        cancelScheduledFrames()
        resetDozeCadenceStats()
        exitSnapshot = null
        transitionStartedAt = 0L
        suppressNextLineTransition = true
        contentBoundsChangedListener?.invoke()
        if (changed == CadenceChange.STOP) cadenceStateChangedListener?.invoke()
    }

    fun isCadenceActive(): Boolean = cadenceGate.isActive

    /** Names the frames this canvas draws for another surface; null restores its own. */
    fun setFirstFrameEvidenceKey(key: String?) {
        firstFrameEvidenceKey = key ?: surfaceFirstFrameEvidenceKey
    }

    /** Re-evaluates cadence after visibility or alpha changes without double-posting an active frame. */
    fun syncCadenceIfNeeded() {
        syncCadence()
    }

    /** Re-arms the cadence so a driver that changed pacing takes effect immediately. */
    fun restartCadence() {
        if (!cadenceGate.isActive) return syncCadence()
        cancelScheduledFrames()
        scheduleFrame(0L)
    }

    fun setCadenceStateChangedListener(listener: (() -> Unit)?) {
        cadenceStateChangedListener = listener
    }

    /** Content the canvas is currently drawing, for layout diagnostics. */
    internal fun contentDiagnostic(): String {
        val current = content
        return "gen=${current.trackGeneration} chars=${current.original.length} " +
            "words=${current.words.size} second=${current.secondLine != null}"
    }

    fun setContentBoundsChangedListener(listener: (() -> Unit)?) {
        contentBoundsChangedListener = listener
        listener?.invoke()
    }

    fun setVerticalAlignment(alignment: AodCanvasVerticalAlignment) {
        if (verticalAlignment == alignment) return
        verticalAlignment = alignment
        clearSectionAnchors()
        rebuildLayout()
        invalidate()
    }

    fun visibleContentVerticalBounds(): AodCanvasVerticalBounds? =
        unionAodCanvasVerticalBounds(
            scaledLayoutBounds(layout),
            exitSnapshot?.layout?.let(::scaledLayoutBounds)
        )

    /** Layout bounds mapped through per-section fit scales, metadata as-is. */
    private fun scaledLayoutBounds(state: LayoutState): AodCanvasVerticalBounds? {
        val tops = measuredSectionTops(state.rows)
        var top = Float.POSITIVE_INFINITY
        var bottom = Float.NEGATIVE_INFINITY
        for (placed in state.rows) {
            var rowTop = placed.baseline + placed.row.paint.fontMetrics.ascent
            var rowBottom = rowTop + placed.row.height
            if (placed.row.kind != RowKind.METADATA) {
                val scale = state.sectionScales[placed.row.blockIndex] ?: 1f
                if (scale != 1f) {
                    val origin = tops[placed.row.blockIndex] ?: rowTop
                    rowTop = origin + scale * (rowTop - origin)
                    rowBottom = origin + scale * (rowBottom - origin)
                }
            }
            if (rowTop < top) top = rowTop
            if (rowBottom > bottom) bottom = rowBottom
        }
        if (!top.isFinite() || !bottom.isFinite() || bottom <= top) return null
        return AodCanvasVerticalBounds(
            top.coerceIn(0f, layoutFrameHeight().toFloat()),
            bottom.coerceIn(0f, layoutFrameHeight().toFloat())
        )
    }

    fun setHandoffActive(active: Boolean) {
        handoffActive = active
        if (active) {
            exitSnapshot = null
            transitionStartedAt = 0L
        }
        syncCadence()
    }

    fun setSceneActive(active: Boolean) {
        if (sceneActive == active) return
        sceneActive = active
        syncCadence()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        aggregatedVisible = isShown
        syncCadence()
    }

    override fun onDetachedFromWindow() {
        stop()
        aggregatedVisible = false
        super.onDetachedFromWindow()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        syncCadence()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        syncCadence()
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        aggregatedVisible = isVisible
        syncCadence()
    }

    /** The display went dark or lit up again; nothing else restarts a loop that a dark panel ended. */
    override fun onScreenStateChanged(screenState: Int) {
        super.onScreenStateChanged(screenState)
        syncCadence()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        // Xiaomi layout passes publish transient physical size churn that
        // leaves the logical frame unchanged (side steps render long x short
        // inside the same portrait view). Only a logical-frame change makes
        // anchored coordinates meaningless; everything else keeps the
        // episode and rebuilds silently.
        val logicalChanged = layoutFrameWidth() != lastLogicalFrameWidth ||
            layoutFrameHeight() != lastLogicalFrameHeight
        lastLogicalFrameWidth = layoutFrameWidth()
        lastLogicalFrameHeight = layoutFrameHeight()
        if (logicalChanged) clearSectionAnchors()
        rebuildLayout()
    }

    override fun setPadding(left: Int, top: Int, right: Int, bottom: Int) {
        super.setPadding(left, top, right, bottom)
        rebuildLayout()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        recordDozeDraw()
        val fromCadenceTick = pendingCadenceDraw
        pendingCadenceDraw = false
        if (shouldSyncCadenceOnDraw(fromCadenceTick, cadenceGate.isActive)) syncCadence()
        // Native-style rotation: layout runs in the logical frame
        // (long x short for side steps), then one rigid transform maps it
        // onto the fullscreen portrait view. No oversized child, no manual
        // translation, no viewport strip.
        val step = orientationStep
        val logical = if (step == 90 || step == 270) {
            canvas.save().also {
                val logicalWidth = layoutFrameWidth().toFloat()
                val logicalHeight = layoutFrameHeight().toFloat()
                canvas.translate(width / 2f, height / 2f)
                canvas.rotate(if (step == 90) 90f else 270f)
                canvas.translate(-logicalWidth / 2f, -logicalHeight / 2f)
                canvas.clipRect(0f, 0f, logicalWidth, logicalHeight)
            }
        } else if (step == 180) {
            canvas.save().also { canvas.rotate(180f, width / 2f, height / 2f) }
        } else -1
        val snapshot = exitSnapshot
        if (snapshot == null) {
            drawMetadata(canvas, layout)
            drawRows(canvas, layout, content, 1f, 0f)
            if (logical != -1) canvas.restoreToCount(logical)
            scheduleBackpressureCheck()
            return
        }
        val elapsed = (SystemClock.elapsedRealtime() - transitionStartedAt).coerceAtLeast(0L)
        val exitProgress = (elapsed / EXIT_TRANSITION_MS.toFloat()).coerceIn(0f, 1f)
        val enterProgress = (elapsed / ENTER_TRANSITION_MS.toFloat()).coerceIn(0f, 1f)
        val metadataMorph = shouldMorphSongChangeMetadata(
            previousOriginal = snapshot.content.original,
            previousMetadata = snapshot.content.metadata,
            previousLineStartMs = snapshot.content.lineStartMs,
            previousLineEndMs = snapshot.content.lineEndMs,
            previousHasTimedWords = snapshot.content.words.any { it.endMs > it.startMs },
            nextMetadata = content.metadata,
            nextMetadataVisible = content.metadataVisible
        ) && canDrawMetadataMorph(snapshot)
        if (metadataMorph) {
            drawMetadataMorph(canvas, snapshot, enterProgress)
        } else if (snapshot.content.metadata != content.metadata ||
            snapshot.content.metadataVisible != content.metadataVisible ||
            snapshot.content.metadataAnchor != content.metadataAnchor
        ) {
            drawMetadata(canvas, snapshot.layout, 1f - exitProgress, snapshot.renderStyle)
            drawMetadata(canvas, layout, enterProgress)
        } else {
            drawMetadata(canvas, layout)
        }
        // Section-ownership transition: continuing sections draw exactly
        // once at full opacity from the incoming layout (the survivor never
        // crossfades against itself — source-over compositing of two 50%
        // passes yields 75% combined alpha, the join brightness dip);
        // departing sections fade out with the exit pass; arriving sections
        // fade in with the enter pass. Solo-to-solo keeps the full
        // crossfade. Layouts predating section identity fall back to the
        // legacy full-canvas passes.
        val sectionIdsKnown = snapshot.layout.sectionIds.isNotEmpty() &&
            layout.sectionIds.isNotEmpty()
        if (sectionIdsKnown) {
            val passes = resolveDuetTransitionPasses(
                snapshot.layout.sectionIds,
                layout.sectionIds,
                snapshot.layout.blocks.map { it.originalLayout.lineCount },
                layout.blocks.map { it.originalLayout.lineCount }
            )
            val duetTransition = snapshot.layout.blocks.size > 1 || layout.blocks.size > 1
            val slide = content.transitionMode == "Fade up" && !duetTransition
            drawRows(
                canvas,
                snapshot.layout,
                snapshot.content.withMutedEffects(),
                1f - exitProgress,
                if (slide) -14f * density * exitProgress else 0f,
                snapshot.renderStyle,
                skipOriginal = metadataMorph,
                blockFilter = { block -> block in passes.departingExitBlocks }
            )
            drawRows(
                canvas,
                layout,
                content,
                1f,
                0f,
                blockFilter = { block -> block in passes.continuingEnterBlocks }
            )
            drawRows(
                canvas,
                layout,
                content,
                enterProgress,
                if (slide) 14f * density * (1f - enterProgress) else 0f,
                blockFilter = { block -> block in passes.arrivingEnterBlocks }
            )
        } else {
            val duetTransition = snapshot.layout.blocks.size > 1 || layout.blocks.size > 1
            val slide = content.transitionMode == "Fade up" && !duetTransition
            drawRows(
                canvas,
                snapshot.layout,
                snapshot.content.withMutedEffects(),
                1f - exitProgress,
                if (slide) -14f * density * exitProgress else 0f,
                snapshot.renderStyle,
                skipOriginal = metadataMorph
            )
            drawRows(
                canvas,
                layout,
                content,
                enterProgress,
                if (slide) 14f * density * (1f - enterProgress) else 0f
            )
        }
        if (logical != -1) canvas.restoreToCount(logical)
        if (enterProgress >= 1f) {
            transitionStartedAt = 0L
            exitSnapshot = null
            contentBoundsChangedListener?.invoke()
        }
        scheduleBackpressureCheck()
    }

    private fun scheduleBackpressureCheck() {
        cadenceDriver.onDrawFinished(this, cadenceGateActiveCallback)
    }

    private fun drawRows(
        canvas: Canvas,
        drawLayout: LayoutState,
        drawContent: AodCanvasContent,
        alpha: Float,
        translateY: Float,
        renderStyle: RenderStyleSnapshot? = null,
        skipOriginal: Boolean = false,
        blockFilter: ((Int) -> Boolean)? = null
    ) {
        if (alpha <= 0f) return
        val lyricGroups = drawLayout.lyricRowsByBlock
        if (lyricGroups.isEmpty()) return
        var hasDrawableRow = false
        for (groupIndex in lyricGroups.indices) {
            val group = lyricGroups[groupIndex]
            if (blockFilter?.invoke(group.blockIndex) == false) continue
            if (!skipOriginal || group.hasNonOriginalRow) {
                hasDrawableRow = true
                break
            }
        }
        if (!hasDrawableRow) return
        val savedContent = content
        val savedLayout = layout
        if (renderStyle != null) applyRenderStyle(renderStyle)
        content = drawContent
        layout = drawLayout
        val layer = if (alpha < 1f) {
            canvas.saveLayerAlpha(0f, 0f, layoutFrameWidth().toFloat(), layoutFrameHeight().toFloat(), (255f * alpha).toInt())
        } else {
            canvas.save()
        }
        if (translateY != 0f) canvas.translate(0f, translateY)
        // All lyric draw paths (original, ruby, secondary, timed sweeps, and
        // scaled duet sections) share this logical clip. This enforces both
        // horizontal padding edges even when an indivisible word or animated
        // visual overhang exceeds its measured advance width.
        canvas.clipRect(
            logicalPadLeft,
            logicalPadTop,
            layoutFrameWidth() - logicalPadRight,
            layoutFrameHeight() - logicalPadBottom
        )
        // Each section draws at its own fit scale around its precomputed
        // alignment-aware pivot, so a tall newcomer shrinks itself without
        // moving the survivor's alignment edge.
        val blocks = blockDrawDataFor(drawLayout, drawContent)
        val deferred = if (blocks.size <= 1) {
            emptySet()
        } else {
            deferredDuetBlockIndices(
                blocks.map { it.lineStartMs },
                projectedPosition()
            )
        }
        var recordedEvidence = false
        for (groupIndex in lyricGroups.indices) {
            val group = lyricGroups[groupIndex]
            val blockIndex = group.blockIndex
            if (blockFilter?.invoke(blockIndex) == false || blockIndex in deferred) continue
            if (!recordedEvidence) {
                SurfaceEvidence.once(firstFrameEvidenceKey)
                recordedEvidence = true
            }
            val scale = if (drawLayout.hasScaledSections) {
                drawLayout.sectionScales[blockIndex] ?: 1f
            } else {
                1f
            }
            if (scale == 1f) {
                drawLyricBlock(canvas, group, blocks, drawContent, skipOriginal)
            } else {
                val save = canvas.save()
                val originX = drawLayout.sectionPivotsX[blockIndex]
                    ?: (layoutFrameWidth() / 2f)
                val originY = drawLayout.sectionTops[blockIndex] ?: group.firstRowTop
                canvas.translate(originX, originY)
                canvas.scale(scale, scale)
                canvas.translate(-originX, -originY)
                drawLyricBlock(canvas, group, blocks, drawContent, skipOriginal)
                canvas.restoreToCount(save)
            }
        }
        canvas.restoreToCount(layer)
        content = savedContent
        layout = savedLayout
        if (renderStyle != null) applyRenderStyle(currentRenderStyle)
    }

    /**
     * Draws one lyric section's rows: shared line-level sweep where it
     * applies, word-timed originals, and static secondary rows. The caller
     * owns the canvas transform; all coordinates stay in layout space.
     */
    private fun drawLyricBlock(
        canvas: Canvas,
        group: BlockRowGroup,
        blocks: List<BlockDrawData>,
        drawContent: AodCanvasContent,
        skipOriginal: Boolean
    ) {
        val block = blocks.getOrNull(group.blockIndex)
        val original = group.originalRow
        val usesSharedSweep = block != null && original != null &&
            shouldUseSharedLineLevelSweep(
                drawContent.lineLevelSync,
                block.originalLayout.lines.isNotEmpty(),
                drawContent.animationMode,
                block.lineStartMs,
                block.lineEndMs
            )
        if (usesSharedSweep) {
            drawSharedLineLevelBlock(canvas, group.rows, original, block)
            return
        }
        val rows = group.rows
        for (index in rows.indices) {
            val row = rows[index]
            when (row.row.kind) {
                RowKind.METADATA -> Unit
                RowKind.ORIGINAL -> if (!skipOriginal && block != null) {
                    drawOriginal(canvas, row.baseline, block)
                }
                else -> drawText(canvas, row.row, row.baseline)
            }
        }
    }

    /**
     * Line-level sweep for one lyric section: each concurrent block runs the
     * same sweep mode with its own progress window, so overlapping lines fill
     * independently inside their own canvas sections.
     */
    private fun drawSharedLineLevelBlock(
        canvas: Canvas,
        group: List<PositionedRow>,
        original: PositionedRow,
        block: BlockDrawData
    ) {
        clearBlockSweepShaders()
        val mode = resolvedLineSyncFillMode(content.lineLevelSync, content.lineSyncFillMode)
        val progress = blockProgress(block)
        if (mode == "Left to right (whole block)") {
            drawWholeBlockSweepRows(canvas, group, original.baseline, progress, block)
            return
        }
        drawSecondaryRowsStatic(canvas, group, bright = content.secondaryTextBright)
        drawOriginalRubyRows(canvas, original.baseline, block, bright = true)
        when (mode) {
            "None" -> {
                drawUntimedLines(canvas, original.baseline, bright = true, progress, block)
            }
            "Left to right (main only)" -> {
                drawContinuousLineFill(canvas, original.baseline, progress, block)
                clearBlockSweepShaders()
            }
            else -> {
                drawUntimedLines(canvas, original.baseline, false, progress, block)
                val blockTop = (original.baseline + original.row.paint.fontMetrics.ascent)
                    .coerceAtLeast(logicalPadTop)
                val blockBottom = (blockTop + original.row.height)
                    .coerceAtMost((layoutFrameHeight() - logicalPadBottom))
                applyBlockSweepShaders(
                    origin = blockTop,
                    progress = progress,
                    extent = blockBottom - blockTop
                )
                drawUntimedLines(canvas, original.baseline, true, progress, block)
                clearBlockSweepShaders()
            }
        }
    }

    private fun drawWholeBlockSweepRows(
        canvas: Canvas,
        rows: List<PositionedRow>,
        baseline: Float,
        progress: Float,
        block: BlockDrawData
    ) {
        drawSecondaryRowsStatic(canvas, rows, bright = false)
        drawOriginalRubyRows(canvas, baseline, block, bright = false)
        drawUntimedLines(canvas, baseline, bright = false, progress, block)
        applyWholeBlockHorizontalSweepShaders(progress)
        drawSecondaryRowsStatic(
            canvas,
            rows,
            bright = content.secondaryTextBright,
            keepShader = true
        )
        drawOriginalRubyRows(canvas, baseline, block, bright = true)
        drawUntimedLines(canvas, baseline, bright = true, progress, block)
        clearBlockSweepShaders()
    }

    private fun drawSecondaryRowsStatic(
        canvas: Canvas,
        rows: List<PositionedRow>,
        bright: Boolean,
        keepShader: Boolean = false
    ) {
        var rowIndex = 0
        while (rowIndex < rows.size) {
            val positioned = rows[rowIndex]
            if (positioned.row.kind == RowKind.ORIGINAL ||
                positioned.row.kind == RowKind.METADATA
            ) {
                rowIndex++
                continue
            }
            setTextAlpha(
                positioned.row.paint,
                staticSecondaryTextFactor(bright),
                1f,
                resolvedPalette.secondaryText
            )
            if (!keepShader) positioned.row.paint.shader = null
            positioned.row.paint.clearShadowLayer()
            var lineIndex = 0
            while (lineIndex < positioned.row.lines.size) {
                val line = positioned.row.lines[lineIndex]
                drawDirectionalText(
                    canvas,
                    line.text,
                    line.startX,
                    positioned.baseline + positioned.row.lineBaselineOffset(lineIndex),
                    positioned.row.paint,
                    resolvedAodTextDirection(line.text)
                )
                lineIndex++
            }
            rowIndex++
        }
    }

    private fun drawOriginalRubyRows(
        canvas: Canvas,
        baseline: Float,
        block: BlockDrawData,
        bright: Boolean
    ) {
        val originalLayout = block.originalLayout
        var precedingRuby = 0f
        originalLayout.lines.forEachIndexed { lineIndex, line ->
            val lineBaseline = blockLineBaseline(
                originalLayout,
                baseline,
                lineIndex,
                precedingRuby,
                line.rubyHeight
            )
            if (line.ruby.isNotEmpty()) drawRuby(canvas, line, lineBaseline, bright)
            precedingRuby += line.rubyHeight
        }
    }

    private fun captureRenderStyle(): RenderStyleSnapshot = RenderStyleSnapshot(
        metadataPaint = Paint(metadataPaint),
        metadataArtistPaint = Paint(metadataArtistPaint),
        originalPaint = Paint(originalPaint),
        introArtistPaint = Paint(introArtistPaint),
        romanizedPaint = Paint(romanizedPaint),
        translatedPaint = Paint(translatedPaint),
        rubyPaint = Paint(rubyPaint),
        palette = resolvedPalette,
        alignment = alignment,
        textDirection = textDirection
    )

    private fun applyRenderStyle(style: RenderStyleSnapshot) {
        metadataPaint.set(style.metadataPaint)
        metadataArtistPaint.set(style.metadataArtistPaint)
        originalPaint.set(style.originalPaint)
        introArtistPaint.set(style.introArtistPaint)
        romanizedPaint.set(style.romanizedPaint)
        translatedPaint.set(style.translatedPaint)
        rubyPaint.set(style.rubyPaint)
        resolvedPalette = style.palette
        alignment = style.alignment
        textDirection = style.textDirection
    }

    private fun drawMetadata(
        canvas: Canvas,
        drawLayout: LayoutState,
        alpha: Float = 1f,
        renderStyle: RenderStyleSnapshot? = null
    ) {
        if (alpha <= 0f) return
        val metadata = drawLayout.rows.firstOrNull { it.row.kind == RowKind.METADATA } ?: return
        if (renderStyle != null) applyRenderStyle(renderStyle)
        canvas.save()
        canvas.clipRect(logicalPadLeft, logicalPadTop, layoutFrameWidth() - logicalPadRight, layoutFrameHeight() - logicalPadBottom)
        metadata.row.lines.forEachIndexed { index, line ->
            val paint = line.paint ?: metadata.row.paint
            paint.color = resolvedPalette.metadataText
            paint.alpha = (255f * alpha.coerceIn(0f, 1f)).roundToInt()
            canvas.drawText(
                line.text,
                line.startX,
                metadata.baseline + metadata.row.lineBaselineOffset(index),
                paint
            )
        }
        canvas.restore()
        if (renderStyle != null) applyRenderStyle(currentRenderStyle)
    }

    private fun canDrawMetadataMorph(snapshot: CanvasSnapshot): Boolean =
        snapshot.layout.original.lines.size == 1 &&
            snapshot.layout.rows.count { it.row.kind == RowKind.ORIGINAL } == 1 &&
            layout.rows.firstOrNull { it.row.kind == RowKind.METADATA }
                ?.row?.lines?.size == 1

    private fun drawMetadataMorph(
        canvas: Canvas,
        snapshot: CanvasSnapshot,
        progress: Float
    ) {
        val sourceRow = snapshot.layout.rows.firstOrNull {
            it.row.kind == RowKind.ORIGINAL
        } ?: return
        val sourceLine = snapshot.layout.original.lines.singleOrNull() ?: return
        val destinationRow = layout.rows.firstOrNull {
            it.row.kind == RowKind.METADATA
        } ?: return
        val destinationLine = destinationRow.row.lines.singleOrNull() ?: return
        val value = progress.coerceIn(0f, 1f)
        // A title-less stacked row morphs from a lone artist line, so the landing
        // size follows that line's smaller paint rather than the title paint.
        val destinationPaint = destinationLine.paint ?: currentRenderStyle.metadataPaint
        val paint = Paint(
            if (value < 0.5f) snapshot.renderStyle.originalPaint
            else destinationPaint
        ).apply {
            textSize = snapshot.renderStyle.originalPaint.textSize +
                (destinationPaint.textSize -
                    snapshot.renderStyle.originalPaint.textSize) * value
            color = interpolateAodColor(
                snapshot.renderStyle.palette.primaryText,
                currentRenderStyle.palette.metadataText,
                value
            )
            alpha = 255
            shader = null
            clearShadowLayer()
        }
        val x = sourceLine.startX + (destinationLine.startX - sourceLine.startX) * value
        val y = sourceRow.baseline + (destinationRow.baseline - sourceRow.baseline) * value
        canvas.save()
        canvas.clipRect(logicalPadLeft, logicalPadTop, layoutFrameWidth() - logicalPadRight, layoutFrameHeight() - logicalPadBottom)
        canvas.drawText(content.metadata, x, y, paint)
        canvas.restore()
    }

    private fun rebuildLayout() {
        // Episode state snapshot: blank, placeholder, and degenerate passes
        // restore everything below instead of committing.
        val savedTops = sectionTops
        val savedCenter = lastBlockCenter
        val savedOrder = lastOrderedIds
        val savedAnchorGen = anchorGeneration
        // Blank gap builds, song-change intro placeholders, and pre-layout
        // zero-size frames clear the screen but must not commit episode
        // state: wiping anchors/order (or flip-flopping the generation) makes
        // the next real build re-place everything.
        val built = buildLyricLayout()
        val frameUsable = layoutFrameWidth() > 0 && layoutFrameHeight() > 0
        val hasLyricRows = built.first.rows.any { it.row.kind != RowKind.METADATA }
        val timingValid = content.lineEndMs > content.lineStartMs
        if (shouldCommitLayoutState(hasLyricRows, frameUsable, timingValid)) {
            // Anchors commit once per rebuild from the single full-size pass.
            sectionTops = built.second
            lastBlockCenter = built.third
        } else {
            sectionTops = savedTops
            lastBlockCenter = savedCenter
            lastOrderedIds = savedOrder
            anchorGeneration = savedAnchorGen
        }
        layout = built.first
        contentBoundsChangedListener?.invoke()
    }

    /** Lyric area vertical bounds (top to bottom) for the current content. */
    private fun lyricAreaBounds(hasMetadata: Boolean): Pair<Float, Float> {
        val frameHeight = layoutFrameHeight().toFloat()
        if (!hasMetadata) return logicalPadTop to (frameHeight - logicalPadBottom)
        val anchor = if (content.metadataAnchor == "bottom") "bottom" else "top"
        // Reserve what the song-info stack actually occupies: stacked mode mixes a full-size
        // title with smaller artist lines, so one title-sized step would over-reserve the block.
        val lines = metadataTextLines()
        val ascents = FloatArray(lines.size) { index ->
            (lines[index].paint ?: metadataPaint).fontMetrics.ascent
        }
        val descents = FloatArray(lines.size) { index ->
            val metrics = (lines[index].paint ?: metadataPaint).fontMetrics
            metrics.descent + max(0f, metrics.bottom - metrics.descent)
        }
        val offsets = mixedSizeLineBaselineOffsets(ascents, descents)
        val bounds = metadataLayoutBounds(
            anchor,
            frameHeight,
            logicalPadTop,
            logicalPadBottom,
            ascents.firstOrNull() ?: metadataPaint.fontMetrics.ascent,
            descents.lastOrNull() ?: metadataPaint.fontMetrics.descent,
            10f * density,
            offsets.lastOrNull() ?: 0f
        )
        return bounds.lyricStart to bounds.lyricEnd
    }

    private fun buildLyricLayout(): Triple<LayoutState, Map<DuetSectionId, Float>, Float?> {
        val metadataRows = ArrayList<Row>(1)
        val metadataPlaceholder = isSongChangeMetadataPlaceholder(
            content.original,
            content.metadata,
            content.lineStartMs,
            content.lineEndMs,
            content.words.any { it.endMs > it.startMs }
        )
        // The intro placeholder presents the same song-info stack in the lyric row, so it
        // suppresses the separate metadata row to avoid drawing the block twice.
        if (content.metadataVisible && content.metadata.isNotBlank() && !metadataPlaceholder) {
            metadataRows += row(RowKind.METADATA, content.metadata, metadataPaint, 0f, true)
                .copy(blockIndex = -1)
        }
        val primary = MainLineData(content)
        val second = content.secondLine
            ?.takeIf { it.text.isNotBlank() }
            ?.let { MainLineData(it) }
        // Duet slot conveyor, earliest first: the line already on screen
        // keeps its exact rows while a newcomer stacks adjacently, an
        // expired line's slot stays logically reserved, and the next arrival
        // takes it. A lone fresh line centers exactly as before.
        // Keep the previous visual membership before replacing the ordered
        // ids below. When a duet leaves, the remaining line must be treated
        // as a fresh solo so the configured vertical bias (50% by default)
        // is applied again instead of retaining the duet's lower slot.
        val wasDuet = lastOrderedIds.size > 1
        val primaryId = DuetSectionId(
            content.trackGeneration, content.lineStartMs, content.lineEndMs, content.sourceRowOrdinal
        )
        val ordered: List<Pair<DuetSectionId, MainLineData>>
        if (second == null) {
            ordered = listOf(primaryId to primary)
        } else {
            val secondId = DuetSectionId(
                content.trackGeneration, second.lineStartMs, second.lineEndMs, second.sourceRowOrdinal
            )
            val byId = mapOf(primaryId to primary, secondId to second)
            ordered = if (primaryId == secondId) {
                listOf(primaryId to primary, secondId to second)
            } else {
                // Positional slots: continuing lines keep their slot, the
                // newcomer inherits the vacated one. Line 3 takes line 1's
                // place above line 2 instead of appending below it.
                assignDuetSlots(listOf(primaryId, secondId), lastOrderedIds)
                    .map { it to byId.getValue(it) }
            }
        }
        lastOrderedIds = ordered.map { it.first }
        val orderedIds = ordered.map { it.first }
        val duetEnded = shouldRecenterAfterDuet(wasDuet, orderedIds.size)
        if (duetEnded) {
            clearSectionAnchors()
            lastOrderedIds = orderedIds
        }
        forcedHits.clear()
        sectionPresentation.keys.retainAll(orderedIds.toSet())
        // Anchor continuity: only a new track invalidates line coordinates.
        // Metadata on/off publication changes the lyric area, not section
        // identity, so anchors survive and placement re-solves against the
        // new area; a full swap (nothing continues) re-centers through the
        // slot helper on the last block center.
        if (content.trackGeneration != anchorGeneration) {
            sectionTops = emptyMap()
            sectionPresentation.clear()
            sectionScaleCommit.clear()
            lastBlockCenter = null
            anchorGeneration = content.trackGeneration
        }
        // Every lone line uses the configured free anchor. Duet slot memory
        // must not pin later solos after the overlap ends.
        // Landscape anchored sections cap secondary rows at one line each so
        // the pair fits without shrinking the survivor; fresh solos and
        // portrait keep legacy two-line secondaries. Participation comes
        // from section count, not anchor presence: anchors appear after the
        // first build, so deriving policy from them flips a solo's sizing.
        val freshSolo = orderedIds.size == 1
        val secondaryCap = duetSecondaryLineCap(!freshSolo, isSideStep())
        var primaryVisualIndex = 0
        val built = ordered.mapIndexed { index, (id, data) ->
            if (id == primaryId) {
                primaryVisualIndex = index
            }
            buildLyricBlock(data, index, secondaryCap)
        }.toMutableList()
        val hasMetadata = metadataRows.isNotEmpty()
        val area = lyricAreaBounds(hasMetadata)
        val areaHeight = (area.second - area.first).coerceAtLeast(0f)
        // Shared fit: every section draws at one common scale, sized by the
        // combined stack against the whole lyric area. A tall section never
        // pays for the pair alone, sections keep matching glyph sizes, and
        // nobody shrinks unless the combined content genuinely exceeds the
        // canvas. A lone section is the degenerate case of the same formula.
        fun sectionStackHeight(triple: Triple<OriginalLayout, List<Row>, BlockDrawData>): Float {
            var total = 0f
            for (row in triple.second) total += row.height + row.gapBefore
            // The primary row is built from the uniform lyric line box, but a mixed-size
            // block (stacked song-info intro) owns its real text height. Scaling and
            // centering both measure this total, so it has to be the drawn height.
            val primaryRow = triple.second.firstOrNull { it.kind == RowKind.ORIGINAL }
            if (triple.first.mixedSize && primaryRow != null) {
                total += triple.first.stackedHeight - primaryRow.height
            }
            return total
        }
        val sectionTotals = built.map(::sectionStackHeight)
        val wrappedShared = resolveSharedDuetScale(sectionTotals.sum(), areaHeight)
        // Unwrap-on-floor policy (landscape only): a section that actually
        // shrinks (the shared fit drops below full size) presents one line
        // per row instead of several wrapped rows — but only when the
        // single-line form stays within tolerance of the wrapped scale, so
        // wide lines that would unwrap into a far tinier line keep their
        // wrap. Portrait keeps the wrapped stack: the narrow frame
        // width-binds every single line, so unwrapping there only shrinks
        // the section below its wrapped form. A committed decision
        // reproduces its recorded presentation exactly on every rebuild —
        // including rebuilding the single-line form — so the section cannot
        // flip back to wrapped after its anchor commits.
        val unwrappedSections = HashSet<Int>()
        val drawAvailableWidth = (layoutFrameWidth() - logicalPadLeft - logicalPadRight).coerceAtLeast(1f)
        val unwrapAllowed = isSideStep() && !content.usesStaticTypography()
        built.forEachIndexed { index, triple ->
            val id = orderedIds[index]
            val recorded = sectionPresentation[id]
            if (unwrapAllowed && recorded != null && recorded.first == orderedIds.size &&
                sectionTops.containsKey(id)
            ) {
                if (recorded.second) {
                    built[index] = buildLyricBlock(ordered[index].second, index, 1, forceSingleLine = true)
                    unwrappedSections.add(index)
                }
                return@forEachIndexed
            }
            if (!unwrapAllowed || triple.first.lineCount <= 1 || wrappedShared >= 1f) {
                return@forEachIndexed
            }
            val candidate = buildLyricBlock(ordered[index].second, index, 1, forceSingleLine = true)
            val candidateCombined = sectionTotals.sum() - sectionTotals[index] +
                sectionStackHeight(candidate)
            var widest = 0f
            candidate.first.lines.forEach { line ->
                val (visualLeft, visualRight) = visualExtents(line.text, line.paint ?: originalPaint, line.width)
                widest = maxOf(widest, visualRight - visualLeft)
            }
            for (row in candidate.second) {
                for (line in row.lines) {
                    val (visualLeft, visualRight) = visualExtents(line.text, line.paint ?: row.paint, line.width)
                    widest = maxOf(widest, visualRight - visualLeft)
                }
            }
            val candidateScale = minOf(
                resolveSharedDuetScale(candidateCombined, areaHeight),
                resolveVisualWidthFitScale(widest, drawAvailableWidth)
            )
            val wantUnwrapped = shouldUnwrapShrunkSection(wrappedShared, candidateScale)
            sectionPresentation[id] = orderedIds.size to wantUnwrapped
            if (wantUnwrapped) {
                built[index] = candidate
                unwrappedSections.add(index)
            }
        }
        val rows = ArrayList<Row>(8)
        rows += metadataRows
        built.forEach { rows += it.second }
        val blocks = built.map { it.third }
        val layouts = built.map { it.first }
        val finalTotals = built.map(::sectionStackHeight)
        val sectionScales = HashMap<Int, Float>()
        // Conveyor scale: anchored sections keep their committed scale
        // through partner swaps (the continuing line never resizes).
        // Newcomers size themselves into the leftover area at an exact fit;
        // a fresh formation shares one exact scale so the pair keeps
        // matching glyph sizes; only when a newcomer cannot fit the leftover
        // at all does the whole set rescale to the uniform shared fit.
        fun widthCappedScale(index: Int, base: Float): Float {
            var widest = 0f
            built[index].first.lines.forEach { line ->
                val (visualLeft, visualRight) = visualExtents(line.text, line.paint ?: originalPaint, line.width)
                widest = maxOf(widest, visualRight - visualLeft)
            }
            for (row in built[index].second) {
                for (line in row.lines) {
                    val (visualLeft, visualRight) = visualExtents(line.text, line.paint ?: row.paint, line.width)
                    widest = maxOf(widest, visualRight - visualLeft)
                }
            }
            return content.sectionFitScale(base, widest, drawAvailableWidth)
        }
        fun commitScale(index: Int, base: Float) {
            val scale = widthCappedScale(index, base)
            sectionScales[index] = scale
            sectionScaleCommit[orderedIds[index]] = scale
        }
        val continuing = built.indices.filter { index ->
            !content.usesStaticTypography() && sectionTops.containsKey(orderedIds[index]) &&
                sectionScaleCommit.containsKey(orderedIds[index])
        }
        continuing.forEach { index ->
            sectionScales[index] = widthCappedScale(
                index,
                sectionScaleCommit.getValue(orderedIds[index])
            )
        }
        val newcomers = built.indices.filter { index -> index !in continuing }
        val committedDrawn = continuing.sumOf { index ->
            (finalTotals[index] * sectionScaleCommit.getValue(orderedIds[index])).toDouble()
        }
        val leftover = (areaHeight - committedDrawn).toFloat().coerceAtLeast(0f)
        val leftoverFits = HashMap<Int, Float>()
        var newcomerOverflow = false
        for (index in newcomers) {
            val fit = resolveSharedDuetScale(finalTotals[index], leftover)
            if (finalTotals[index] > leftover) {
                newcomerOverflow = true
                break
            }
            leftoverFits[index] = fit
        }
        when {
            // Fully continuing set: the committed scales stand untouched.
            newcomers.isEmpty() -> Unit
            // Formation with no committed sections: one shared exact scale.
            continuing.isEmpty() -> {
                val shared = resolveSharedDuetScale(finalTotals.sum(), areaHeight)
                built.indices.forEach { commitScale(it, shared) }
            }
            // A newcomer cannot fit the leftover: rescale the whole set to
            // the uniform shared fit.
            newcomerOverflow -> {
                val shared = resolveSharedDuetScale(finalTotals.sum(), areaHeight)
                built.indices.forEach { commitScale(it, shared) }
            }
            // Survivor-first: continuing sections keep their scales; the
            // newcomer takes what remains.
            else -> newcomers.forEach { index ->
                commitScale(index, leftoverFits.getValue(index))
            }
        }
        sectionScaleCommit.keys.retainAll(orderedIds.toSet())
        built.forEachIndexed { index, triple ->
            if (sectionScales[index] == null) sectionScales[index] = 1f
        }
        val topsByBlock: Map<Int, Float>?
        if (freshSolo) {
            topsByBlock = null
        } else {
            // Scaled adjacency: stack against drawn edges so a shrunk section
            // leaves no gap and a tall newcomer lands in the freed slot.
            val scaled = LinkedHashMap<DuetSectionId, Float>()
            for ((index, id) in orderedIds.withIndex()) {
                var total = 0f
                for (row in built[index].second) total += row.height + row.gapBefore
                scaled[id] = total * (sectionScales[index] ?: 1f)
            }
            // First render of this section set (no anchors yet) centers the
            // stack at the area center deterministically. A stale
            // lastBlockCenter from the previous line or the song-change intro
            // would misplace the whole stack and only settle on the next
            // line change — exactly the first-render overlap.
            val tops = LinkedHashMap(placeDuetSectionTops(
                orderedIds,
                scaled,
                (area.first + area.second) / 2f,
                sectionTops,
                if (sectionTops.isEmpty()) null else lastBlockCenter
            ))
            // Drawn-space chaining with consistency-checked anchors. The
            // first section owns its anchored top (the conveyor slot). Every
            // later section keeps its anchor only while it agrees with the
            // previous section's current drawn bottom; a mismatch means the
            // survivor's height changed after this anchor was committed
            // (e.g. the entrance burst where the primary's secondary lanes
            // publish late and grow the section), and the dependent section
            // re-chains instead of overlapping or leaving a gap.
            var expectedTop = tops[orderedIds[0]]
            var prevBottom = expectedTop?.plus(scaled[orderedIds[0]] ?: 0f)
            for (index in 1 until orderedIds.size) {
                val id = orderedIds[index]
                val anchored = sectionTops[id]
                val chained = prevBottom
                val top = when {
                    anchored != null && chained != null &&
                        kotlin.math.abs(anchored - chained) <= ANCHOR_CONSISTENCY_PX -> anchored
                    chained != null -> chained
                    else -> anchored ?: (area.first + area.second) / 2f
                }
                tops[id] = top
                expectedTop = top
                prevBottom = top + (scaled[id] ?: 0f)
            }
            topsByBlock = tops.mapKeys { (id, _) -> orderedIds.indexOf(id) }
        }
        val positioned = positionRows(rows, layouts, topsByBlock)
        // Anchored sections define their own placement; the free vertical
        // anchor only moves a fresh lone section, preserving legacy behavior.
        // Anchored blocks are then clamped on their drawn bounds into the
        // lyric area as a whole, so the block re-pins instead of running
        // off-screen. The survivor moves only when clipping is unavoidable.
        val drawnBeforeClamp = if (topsByBlock != null) {
            drawnSpanBounds(positioned, topsByBlock, sectionScales)
        } else {
            null
        }
        val clampShift = if (drawnBeforeClamp != null) {
            resolveBlockClampShift(
                drawnBeforeClamp.first,
                drawnBeforeClamp.second,
                area.first,
                area.second
            )
        } else {
            0f
        }
        val finalPositioned = if (topsByBlock == null) {
            applyVerticalBias(positioned)
        } else if (clampShift == 0f) {
            positioned
        } else {
            positioned.map { it.copy(baseline = it.baseline + clampShift) }
        }
        // Anchors are measured from what is actually drawn (post ruby
        // clearance), so the next pass continues from truth, not intent.
        val measured = measuredSectionTops(finalPositioned)
        val committedTops = LinkedHashMap<DuetSectionId, Float>()
        for ((block, top) in measured) {
            if (block >= 0 && block < orderedIds.size) committedTops[orderedIds[block]] = top
        }
        // Full-swap fallback centers on drawn truth (post clamp shift).
        val blockCenter = if (drawnBeforeClamp != null) {
            (drawnBeforeClamp.first + clampShift + drawnBeforeClamp.second + clampShift) / 2f
        } else {
            var spanTop = Float.POSITIVE_INFINITY
            var spanBottom = Float.NEGATIVE_INFINITY
            for (placed in finalPositioned) {
                if (placed.row.kind == RowKind.METADATA) continue
                val rowTop = placed.baseline + placed.row.paint.fontMetrics.ascent
                val rowBottom = rowTop + placed.row.height
                if (rowTop < spanTop) spanTop = rowTop
                if (rowBottom > spanBottom) spanBottom = rowBottom
            }
            if (spanTop.isFinite() && spanBottom.isFinite() && spanBottom > spanTop) {
                (spanTop + spanBottom) / 2f
            } else {
                null
            }
        }
        // TEMPORARY full layout-input trace (remove after device capture):
        // every wrap/size input per section (breaks, texts, words, offsets,
        // groups, secondary rows, base size, fit scale, tops, transitions).
        if (HookLogger.traceEnabled) {
            val inTransition = exitSnapshot != null
            val baseSp = originalPaint.textSize / scaledDensity
            val summary = ordered.mapIndexed { index, (id, data) ->
                val hit = forcedHits.getOrNull(index) ?: false
                val nullOffsets = data.words.count { transportedWordOffset(data.text, it) == null }
                var sec = 0
                if (data.romanized.isNotBlank()) sec += 1
                if (data.translated.isNotBlank()) sec += 2
                if (data.ruby.isNotEmpty()) sec += 4
                val top = committedTops[id]?.roundToInt() ?: -1
                val fit = sectionScales[index] ?: 1f
                val sectionRows = built[index].second
                val rom = sectionRows.filter { it.kind == RowKind.ROMANIZED }.sumOf { it.lines.size }
                val trans = sectionRows.filter { it.kind == RowKind.TRANSLATED }.sumOf { it.lines.size }
                "${id.lineStartMs}..${id.lineEndMs}:${built[index].first.lineCount}:" +
                    "${data.text.length}:${data.words.size}:$nullOffsets:" +
                    "${data.text.hashCode()}:${if (hit) "f" else "-"}:" +
                    "${if (index in unwrappedSections) "u" else "-"}:$top:$sec:" +
                    "${if (inTransition) "t" else "-"}:$fit:$rom:$trans:" +
                    "${data.layoutGroups.size}"
            }
            HookLogger.i(
                "AodDuetLayout",
                "DuetLayout gen=${content.trackGeneration} sections=$summary " +
                    "base=${"%.1f".format(baseSp)} limit=${content.lyricLineLimit} " +
                    "size=${content.textSizeMode}/${content.textSizeCustom} credit=${content.isCredit} " +
                    "landscape=${landscapeTextScale}@step=${orientationStep} " +
                    "font=${content.fontFamily}/${content.weight} " +
                    "md=${content.metadata.length}:${content.metadata.hashCode()} " +
                    "pal=${content.palette.hashCode()} bri=${content.secondaryTextBright} " +
                    "view=${System.identityHashCode(this)} frame=${width}x${height} " +
                    "anchors=${sectionTops.size} center=$lastBlockCenter meta=$hasMetadata"
            )
        }
        // Precomputed per-section draw transforms: alignment-aware horizontal
        // pivot (START/END/CENTER preserves the alignment edge through the
        // shrink) plus the vertical top. Drawing consumes these; onDraw
        // never rescans extents.
        val sectionTopsForPivot = measuredSectionTops(finalPositioned)
        val sectionPivotsX = HashMap<Int, Float>()
        built.forEachIndexed { index, triple ->
            var left = Float.POSITIVE_INFINITY
            var right = Float.NEGATIVE_INFINITY
            val block = triple.third
            block.originalLayout.lines.forEach { line ->
                if (line.startX < left) left = line.startX
                if (line.startX + line.width > right) right = line.startX + line.width
            }
            for (row in triple.second) {
                for (line in row.lines) {
                    if (line.startX < left) left = line.startX
                    if (line.startX + line.width > right) right = line.startX + line.width
                }
            }
            sectionPivotsX[index] = if (left.isFinite() && right > left) {
                resolveDuetSectionPivotX(block.alignment, left, right)
            } else {
                layoutFrameWidth() / 2f
            }
        }
        return Triple(
            LayoutState(
                finalPositioned,
                built[primaryVisualIndex].first,
                blocks,
                sectionScales = sectionScales,
                sectionIds = orderedIds,
                sectionPivotsX = sectionPivotsX
            ),
            committedTops,
            blockCenter
        )
    }

    /** Section tops measured from drawn rows, keyed by visual block index. */
    private fun measuredSectionTops(positioned: List<PositionedRow>): Map<Int, Float> {
        val tops = HashMap<Int, Float>()
        for (placed in positioned) {
            if (placed.row.kind == RowKind.METADATA) continue
            val top = placed.baseline + placed.row.paint.fontMetrics.ascent - placed.row.gapBefore
            val block = placed.row.blockIndex
            val current = tops[block]
            if (current == null || top < current) tops[block] = top
        }
        return tops
    }

    /**
     * Drawn span of lyric rows: each section mapped through its fit scale
     * about its top, which is how the canvas actually draws it. Sections at
     * full size contribute their layout bounds unchanged.
     */
    private fun drawnSpanBounds(
        positioned: List<PositionedRow>,
        topsByBlock: Map<Int, Float>,
        scales: Map<Int, Float>
    ): Pair<Float, Float>? {
        var top = Float.POSITIVE_INFINITY
        var bottom = Float.NEGATIVE_INFINITY
        for (placed in positioned) {
            if (placed.row.kind == RowKind.METADATA) continue
            val scale = scales[placed.row.blockIndex] ?: 1f
            var rowTop = placed.baseline + placed.row.paint.fontMetrics.ascent
            var rowBottom = rowTop + placed.row.height
            if (scale != 1f) {
                val origin = topsByBlock[placed.row.blockIndex] ?: rowTop
                rowTop = origin + scale * (rowTop - origin)
                rowBottom = origin + scale * (rowBottom - origin)
            }
            if (rowTop < top) top = rowTop
            if (rowBottom > bottom) bottom = rowBottom
        }
        if (!top.isFinite() || !bottom.isFinite() || bottom <= top) return null
        return top to bottom
    }

    /**
     * Lays out one lyric section (original plus its own secondary rows) with
     * the existing builders by scoping content, alignment, and direction to
     * that line, so concurrent sections share wrapping, ruby, and secondary
     * logic with no fork. Returns the wrapped layout, its rows, and the draw
     * data the frame loop needs beyond shared paints and global modes.
     */
    private fun buildLyricBlock(
        line: MainLineData,
        blockIndex: Int,
        maxSecondaryLines: Int = MAX_SECONDARY_LINES,
        forceSingleLine: Boolean = false
    ): Triple<OriginalLayout, List<Row>, BlockDrawData> {
        val savedContent = content
        val savedAlignment = alignment
        val savedDirection = textDirection
        content = content.copy(
            sourceRowOrdinal = line.sourceRowOrdinal,
            original = line.text,
            romanized = line.romanized,
            translated = line.translated,
            alignedRight = line.alignedRight,
            lineStartMs = line.lineStartMs,
            lineEndMs = line.lineEndMs,
            words = line.words,
            ruby = line.ruby,
            layoutGroups = line.layoutGroups,
            secondLine = null
        )
        val direction = resolvedAodTextDirection(line.text, line.words)
        textDirection = direction
        alignment = when (
            resolvedAodPhysicalAlignment(content.alignmentMode, line.alignedRight, direction)
        ) {
            "center" -> Alignment.CENTER
            "end" -> Alignment.END
            else -> Alignment.START
        }
        try {
            val lineId = DuetSectionId(
                content.trackGeneration,
                content.lineStartMs,
                content.lineEndMs,
                content.sourceRowOrdinal
            )
            val originalLayout = buildOriginalLayout(lineId, forceSingleLine)
            val rows = ArrayList<Row>(3)
            if (line.text.isNotBlank()) {
                val metrics = originalPaint.fontMetrics
                val lineHeight = metrics.descent - metrics.ascent + 2f * density
                rows += Row(
                    RowKind.ORIGINAL,
                    line.text,
                    originalPaint,
                    originalRowHeight(
                        lineHeight,
                        originalLayout.lineCount,
                        originalLayout.rubyHeight,
                        originalLayout.lineGap
                    ),
                    if (content.isCredit) 0f else 8f * density,
                    emptyList(),
                    lineHeight,
                    blockIndex
                )
            }
            val showReading = content.secondaryMode == "Transliteration" ||
                content.secondaryMode == "Both"
            val showTranslation = content.secondaryMode == "Translation" ||
                content.secondaryMode == "Both"
            if (showReading && line.romanized.isNotBlank()) {
                val lines = transliterationLines(originalLayout, maxSecondaryLines, forceSingleLine)
                    ?: wrapSecondaryText(
                        line.romanized,
                        romanizedPaint,
                        originalLayout.lineCount,
                        maxSecondaryLines,
                        forceSingleLine
                    )
                rows += rowWithLines(
                    RowKind.ROMANIZED, line.romanized, romanizedPaint, 2f * density, lines,
                    blockIndex
                )
            }
            if (showTranslation && line.translated.isNotBlank()) {
                rows += rowWithLines(
                    RowKind.TRANSLATED,
                    line.translated,
                    translatedPaint,
                    2f * density,
                    wrapSecondaryText(
                        line.translated,
                        translatedPaint,
                        originalLayout.lineCount,
                        maxSecondaryLines,
                        forceSingleLine
                    ),
                    blockIndex
                )
            }
        return Triple(
                originalLayout,
                rows,
                BlockDrawData(
                    originalLayout,
                    line.words,
                    line.lineStartMs,
                    line.lineEndMs,
                    alignment,
                    direction
                )
            )
        } finally {
            content = savedContent
            alignment = savedAlignment
            textDirection = savedDirection
        }
    }

    /**
     * Free vertical anchor for the full-screen canvas: 0 puts the block at the
     * top padding, 1 at the bottom padding, 0.5 keeps legacy placement exactly.
     * Null restores legacy alignment behavior.
     */
    fun setVerticalBias(bias: Float?) {
        val normalized = bias?.takeIf { it.isFinite() }?.coerceIn(0f, 1f)
        if (verticalBias == normalized) return
        verticalBias = normalized
        clearSectionAnchors()
        rebuildLayout()
        invalidate()
    }

    /**
     * Landscape render step. Layout runs in the logical long-axis frame and
     * one rigid transform in `onDraw` maps it onto the fullscreen portrait
     * view, so longer lines survive with no clipping and no oversized child.
     */
    fun setOrientationStep(step: Int) {
        if (step != 0 && step != 90 && step != 180 && step != 270) return
        if (orientationStep == step) return
        orientationStep = step
        sizePaints()
        currentRenderStyle = captureRenderStyle()
        clearSectionAnchors()
        rebuildLayout()
        invalidate()
    }

    private fun applyVerticalBias(positioned: List<PositionedRow>): List<PositionedRow> {
        val bias = verticalBias ?: return positioned
        if (positioned.isEmpty()) return positioned
        var spanTop = Float.POSITIVE_INFINITY
        var spanBottom = Float.NEGATIVE_INFINITY
        for (row in positioned) {
            val ascent = row.row.paint.fontMetrics.ascent
            val top = row.baseline + ascent
            val bottom = if (content.isCredit) top + row.row.height
            else row.baseline + row.row.paint.fontMetrics.descent
            spanTop = minOf(spanTop, top)
            spanBottom = maxOf(spanBottom, bottom)
        }
        val shift = resolveVerticalBiasShift(
            spanTop = spanTop,
            spanBottom = spanBottom,
            topBound = logicalPadTop,
            bottomBound = (layoutFrameHeight() - logicalPadBottom),
            bias = bias
        )
        if (shift == 0f) return positioned
        return positioned.map { it.copy(baseline = it.baseline + shift) }
    }

    private fun verticalBounds(state: LayoutState): AodCanvasVerticalBounds? {
        if (state.rows.isEmpty()) return null
        var top = Float.POSITIVE_INFINITY
        var bottom = Float.NEGATIVE_INFINITY
        state.rows.forEach { positioned ->
            val rowTop = positioned.baseline + positioned.row.paint.fontMetrics.ascent
            top = minOf(top, rowTop)
            bottom = maxOf(bottom, rowTop + positioned.row.height)
        }
        if (!top.isFinite() || !bottom.isFinite() || bottom <= top) return null
        return AodCanvasVerticalBounds(
            top.coerceIn(0f, layoutFrameHeight().toFloat()),
            bottom.coerceIn(0f, layoutFrameHeight().toFloat())
        )
    }

    private fun row(kind: RowKind, text: String, paint: Paint, gap: Float, allowWrap: Boolean = true): Row {
        val lines = if (kind == RowKind.METADATA) {
            metadataTextLines()
        } else if (allowWrap) {
            wrapSecondaryText(text, paint, MAX_SECONDARY_LINES)
        } else {
            listOf(textLine(text, paint.measureText(text), paint, alignmentFor(kind)))
        }
        return rowWithLines(kind, text, paint, gap, lines)
    }

    /**
     * Laid-out song-info lines for the current layout mode. Single mode joins
     * title and artist into one middle-dot line; stacked keeps one row per
     * piece. Either way a piece too wide for the frame wraps onto further
     * lines instead of shrinking the whole block down to fit one line.
     */
    private fun metadataTextLines(): List<TextLine> {
        if (content.metadataLayout == "single") {
            val single = metadataSingleLineText(content.metadata)
            if (single.isEmpty()) return emptyList()
            return wrapMetadataText(single, metadataPaint)
        }
        val pieces = metadataLineTexts(content.metadata)
        val artistIndexes = metadataArtistPieceIndexes(pieces.size, content.metadataLayout)
        return pieces.flatMapIndexed { index, piece ->
            // Stacked mode keeps the title at song-info size and drops the artist
            // credit(s) to a smaller line, matching the Now Playing hierarchy.
            val artist = index in artistIndexes
            val paint = if (artist) metadataArtistPaint else metadataPaint
            wrapMetadataText(piece, paint)
        }
    }

    private fun wrapMetadataText(text: String, paint: Paint): List<TextLine> =
        staticTextLineRanges(text) { fitStaticText(it, paint) }.map { range ->
            val line = text.substring(range)
            textLine(line, paint.measureText(line), paint, linePaint = paint)
        }

    /** Include ink overhangs in the wrap budget so width fitting cannot shrink static text. */
    private fun fitStaticText(text: String, paint: Paint): Int {
        val available = (layoutFrameWidth() - logicalPadLeft - logicalPadRight).coerceAtLeast(1f)
        var count = paint.breakText(text, true, available, null).coerceAtLeast(1)
        while (count > 1) {
            val prefix = text.substring(0, count)
            val (left, right) = visualExtents(prefix, paint, paint.measureText(prefix))
            if (right - left <= available) break
            count = text.offsetByCodePoints(count, -1)
        }
        return count
    }

    /** Paint a line renders with: stacked song-info carries a smaller artist paint per line. */
    private fun Row.paintAt(index: Int): Paint =
        lines.getOrNull(index)?.paint ?: paint

    private fun Row.ascentAt(index: Int): Float = paintAt(index).fontMetrics.ascent

    /** Descent including the font's below-baseline overshoot, matching the line box step. */
    private fun Row.descentAt(index: Int): Float {
        val metrics = paintAt(index).fontMetrics
        return metrics.descent + max(0f, metrics.bottom - metrics.descent)
    }

    private fun Row.baselineOffsets(): FloatArray =
        mixedSizeLineBaselineOffsets(
            FloatArray(lines.size) { ascentAt(it) },
            FloatArray(lines.size) { descentAt(it) }
        )

    /** Baseline of [index] relative to the row's first baseline. */
    private fun Row.lineBaselineOffset(index: Int): Float {
        if (index <= 0) return 0f
        var offset = 0f
        for (line in 0 until index) offset += descentAt(line) - ascentAt(line + 1)
        return offset
    }

    private fun Row.stackHeight(): Float = mixedSizeLineStackHeight(
        baselineOffsets(),
        FloatArray(lines.size) { ascentAt(it) },
        FloatArray(lines.size) { descentAt(it) }
    )

    /** Largest single-line box in the row; the step a uniform-size stack would use. */
    private fun Row.uniformLineHeight(): Float {
        var tallest = 0f
        for (index in lines.indices) {
            tallest = max(tallest, descentAt(index) - ascentAt(index))
        }
        return tallest
    }

    /**
 * Baseline for one line of a lyric block. A block that mixes sizes — the stacked
 * song-info intro — advances by its own per-line metrics; every other block keeps
 * the single uniform step, which is the same arithmetic with one shared size.
 */
    private fun blockLineBaseline(
        layout: OriginalLayout,
        baseline: Float,
        lineIndex: Int,
        precedingRuby: Float,
        rubyHeight: Float
    ): Float = baseline + layout.baselineOffset(lineIndex) + precedingRuby + rubyHeight

    private fun rowWithLines(
        kind: RowKind,
        text: String,
        paint: Paint,
        gap: Float,
        lines: List<TextLine>,
        blockIndex: Int = 0
    ): Row {
        val probe = Row(kind, text, paint, 0f, gap, lines, 0f, blockIndex)
        return probe.copy(
            height = probe.stackHeight(),
            lineHeight = probe.uniformLineHeight()
        )
    }

    /**
     * Stacks lyric rows inside the padded frame. A null [sectionTops] keeps
     * the legacy placement exactly (centered, top-aligned, or metadata
     * stacked lone section). A provided map pins each visual section at its
     * top so continuing lines never move; the caller derives those tops from
     * slot arrival order. [blockLayouts] runs in visual section order,
     * index-aligned with [Row.blockIndex].
     */
    private fun positionRows(
        rows: List<Row>,
        blockLayouts: List<OriginalLayout>,
        sectionTops: Map<Int, Float>?
    ): List<PositionedRow> {
        val positioned = ArrayList<PositionedRow>(rows.size)
        val metadata = rows.firstOrNull { it.kind == RowKind.METADATA }
        if (metadata != null) {
            val anchor = when (content.metadataAnchor) {
                "bottom" -> "bottom"
                else -> "top"
            }
            val metadataBounds = metadataLayoutBounds(
                anchor,
                layoutFrameHeight().toFloat(),
                logicalPadTop,
                logicalPadBottom,
                metadata.ascentAt(0),
                metadata.descentAt(metadata.lines.size.coerceAtLeast(1) - 1),
                10f * density,
                metadata.lineBaselineOffset(metadata.lines.size - 1)
            )
            val metadataBaseline = metadataBounds.metadataBaseline
            positioned += PositionedRow(metadata, metadataBaseline, false)
            val lyricRows = rows.filterNot { it.kind == RowKind.METADATA }
            if (sectionTops == null) {
                val gap = 10f * density
                if (anchor == "bottom") {
                    var bottom = metadataBounds.lyricEnd
                    lyricRows.asReversed().forEach { row ->
                        bottom -= row.height
                        positioned += PositionedRow(row, bottom - row.paint.fontMetrics.ascent, true)
                        bottom -= row.gapBefore
                    }
                    positioned.sortBy { it.baseline }
                } else {
                    var top = metadataBounds.lyricStart
                    lyricRows.forEach { row ->
                        top += row.gapBefore
                        positioned += PositionedRow(row, top - row.paint.fontMetrics.ascent, true)
                        top += row.height
                    }
                }
            } else {
                placeSectionsAtTops(
                    positioned,
                    lyricRows,
                    sectionTops,
                    topPin = metadataBounds.lyricStart
                )
            }
        } else {
            if (sectionTops == null) {
                val total = rows.sumOf { (it.height + it.gapBefore).toDouble() }.toFloat()
                val topPadding = logicalPadTop
                val bottomPadding = (layoutFrameHeight() - logicalPadBottom)
                val available = (bottomPadding - topPadding).coerceAtLeast(0f)
                var top = if (verticalAlignment == AodCanvasVerticalAlignment.TOP) {
                    topPadding
                } else {
                    topPadding + max(0f, (available - total) / 2f)
                }
                rows.forEach { row ->
                    top += row.gapBefore
                    positioned += PositionedRow(row, top - row.paint.fontMetrics.ascent, true)
                    top += row.height
                }
            } else {
                placeSectionsAtTops(
                    positioned,
                    rows.filter { it.kind != RowKind.METADATA },
                    sectionTops,
                    topPin = logicalPadTop
                )
            }
        }
        // Ruby clearance runs per lyric section: the top section keeps its
        // legacy top-padding bound, while lower sections clear their own top
        // edge so their readings cannot overlap the section above them.
        // Block layouts run in visual section order, index-aligned with
        // Row.blockIndex.
        var result: List<PositionedRow> = positioned
        val lyricGroups = positioned
            .filter { it.row.kind != RowKind.METADATA }
            .groupBy { it.row.blockIndex }
        for ((blockIndex, group) in lyricGroups) {
            val blockLayout = blockLayouts.getOrNull(blockIndex)
                ?: blockLayouts.firstOrNull() ?: continue
            val firstOriginal = group.firstOrNull { it.row.kind == RowKind.ORIGINAL }
                ?: continue
            val firstLine = blockLayout.lines.firstOrNull() ?: continue
            if (firstLine.rubyHeight <= 0f) continue
            val bound = if (blockIndex == 0) {
                logicalPadTop
            } else {
                group.minOf { it.baseline + it.row.paint.fontMetrics.ascent }
            }
            val firstBaseBaseline = firstOriginal.baseline + firstLine.rubyHeight
            val top = rubyClipTop(
                firstBaseBaseline,
                originalPaint.fontMetrics.ascent,
                firstLine.rubyHeight
            )
            val shift = rubyTopShift(top, bound)
            if (shift == 0f) continue
            val groupSet = group.toSet()
            result = result.map {
                if (it in groupSet) it.copy(baseline = it.baseline + shift) else it
            }
        }
        return result
    }

    /**
     * Lays lyric sections top-down from their slot tops. Sections stay in
     * visual order, so a newcomer lands adjacently without shifting the
     * survivor. Unknown blocks (defensive only: every visual block arrives
     * with a top) continue after the lowest placed row.
     */
    private fun placeSectionsAtTops(
        positioned: ArrayList<PositionedRow>,
        lyricRows: List<Row>,
        sectionTops: Map<Int, Float>,
        topPin: Float
    ) {
        var cursor: Float? = null
        for ((block, group) in lyricRows.groupBy { it.blockIndex }.toSortedMap()) {
            var top = sectionTops[block] ?: cursor ?: topPin
            for (row in group) {
                top += row.gapBefore
                positioned += PositionedRow(row, top - row.paint.fontMetrics.ascent, true)
                top += row.height
            }
            cursor = maxOf(cursor ?: top, top)
        }
        positioned.sortBy { it.baseline }
    }

    private fun drawOriginal(canvas: Canvas, baseline: Float, block: BlockDrawData) {
        val originalLayout = block.originalLayout
        val lines = originalLayout.lines
        if (!originalLayout.timed) {
            val progress = if (content.animationMode == "Minimal") 1f else blockProgress(block)
            if (resolvedLineSyncFillMode(content.lineLevelSync, content.lineSyncFillMode) ==
                "Top to bottom"
            ) {
                drawUntimedTopToBottom(canvas, baseline, progress, block)
            } else {
                var precedingRuby = 0f
                var lineIndex = 0
                while (lineIndex < lines.size) {
                    val line = lines[lineIndex]
                    val lineBaseline = blockLineBaseline(
                        originalLayout,
                        baseline,
                        lineIndex,
                        precedingRuby,
                        line.rubyHeight
                    )
                    val clipSave = clipOriginalLine(canvas, lineBaseline, line.rubyHeight)
                    if (line.ruby.isNotEmpty()) {
                        drawRuby(canvas, line, lineBaseline)
                    }
                    drawLineFill(
                        canvas,
                        line,
                        lineBaseline,
                        originalLayout.continuousFill(progress, lineIndex),
                        false,
                        block.textDirection
                    )
                    if (clipSave != -1) canvas.restoreToCount(clipSave)
                    precedingRuby += line.rubyHeight
                    lineIndex++
                }
            }
            return
        }
        val position = projectedPosition()
        // TEMPORARY wrapped-line crossing diagnostic (remove after capture):
        // logs once per wrapped-row change per section — transition state,
        // section scale, and the crossing indices — to isolate the
        // wrapped-line-crossing blink from the duet-join dissolve.
        if (HookLogger.traceEnabled && lines.size > 1) {
            val activeIndex = lines.indexOfFirst { line ->
                line.words.any { position >= it.word.startMs && position < it.word.endMs }
            }.takeIf { it >= 0 } ?: lines.indexOfFirst { line ->
                line.words.any { position < it.word.endMs }
            }
            if (activeIndex >= 0) {
                val key = block.lineStartMs
                if (crossingTracker[key] != activeIndex) {
                    crossingTracker[key] = activeIndex
                    HookLogger.i(
                        "AodDuetCrossing",
                        "crossing block=${block.lineStartMs} row=$activeIndex/${lines.size} " +
                            "pos=$position exit=${exitSnapshot != null} " +
                            "scale=${layout.sectionScales[layout.blocks.indexOf(block)] ?: 1f}"
                    )
                }
            }
        }
        var precedingRuby = 0f
        var lineIndex = 0
        while (lineIndex < lines.size) {
            val line = lines[lineIndex]
            val lineBaseline = blockLineBaseline(
                originalLayout,
                baseline,
                lineIndex,
                precedingRuby,
                line.rubyHeight
            )
            val lineClipSave = clipOriginalLine(canvas, lineBaseline, line.rubyHeight)
            if (line.ruby.isNotEmpty()) {
                drawRuby(canvas, line, lineBaseline)
            }
            var precedingWidth = 0f
            var wordIndex = 0
            while (wordIndex < line.words.size) {
                val placed = line.words[wordIndex]
                val word = placed.word
                val width = placed.width
                val wordX = timedWordDrawX(
                    line.startX,
                    line.width,
                    precedingWidth,
                    width,
                    block.textDirection
                )
                val progress = timedWordProgress(position, word.startMs, word.endMs)
                val active = position >= word.startMs && position < word.endMs
                val sung = position >= word.endMs
                val animated = content.animationMode != "Minimal"
                val scale = if (animated && active) scaleSpline(progress) else if (animated && !sung) 0.95f else 1f
                val y = if (animated && active) yOffsetSpline(progress) * originalPaint.textSize
                else if (animated && !sung) 0.01f * originalPaint.textSize else 0f
                val glow = if (content.animationMode != "Minimal" && content.glowMode != "Off" && active) {
                    0.55f * glowSpline(progress)
                } else 0f
                canvas.save()
                val wordBaseline = lineBaseline
                if (animated) canvas.scale(scale, scale, wordX + width / 2f, wordBaseline)
                applyGlow(originalPaint, glow)
                originalPaint.shader = null
                setTextAlpha(
                    originalPaint,
                    if (content.animationMode == "Minimal" || sung) 1f else 0.35f,
                    1f,
                    if (sung) resolvedPalette.sungText else resolvedPalette.unsungText
                )
                drawDirectionalText(
                    canvas,
                    word.text,
                    wordX,
                    wordBaseline + y,
                    originalPaint,
                    resolvedAodTextDirection(word.text, listOf(word))
                )
                if (active && content.animationMode == "Gradient") {
                    setTextAlpha(originalPaint, 1f, 1f, resolvedPalette.sungText)
                    applySoftSweep(
                        originalPaint,
                        resolvedPalette.sungText,
                        origin = wordX,
                        progress = progress,
                        extent = width,
                        vertical = false,
                        direction = block.textDirection
                    )
                    drawDirectionalText(
                        canvas,
                        word.text,
                        wordX,
                        wordBaseline + y,
                        originalPaint,
                        resolvedAodTextDirection(word.text, listOf(word))
                    )
                    originalPaint.shader = null
                }
                originalPaint.clearShadowLayer()
                canvas.restore()
                precedingWidth += width + placed.gapAfter
                wordIndex++
            }
            if (lineClipSave != -1) canvas.restoreToCount(lineClipSave)
            precedingRuby += line.rubyHeight
            lineIndex++
        }
    }

    private fun drawUntimedTopToBottom(
        canvas: Canvas,
        baseline: Float,
        progress: Float,
        block: BlockDrawData
    ) {
        val originalLayout = block.originalLayout
        val lines = originalLayout.lines
        val firstLine = lines.firstOrNull()
        val firstLineBaseline = firstLine?.let {
            blockLineBaseline(
                originalLayout,
                baseline,
                0,
                0f,
                it.rubyHeight
            )
        } ?: baseline
        val blockTop = max(
            logicalPadTop,
            rubyClipTop(firstLineBaseline, originalPaint.fontMetrics.ascent, firstLine?.rubyHeight ?: 0f)
        )
        val blockHeight = originalRowHeight(
            originalLayout.lineHeight,
            lines.size,
            originalLayout.rubyHeight,
            originalLayout.lineGap
        )
        clearBlockSweepShaders()
        drawUntimedLines(canvas, baseline, false, progress, block)
        drawOriginalRubyRows(canvas, baseline, block, bright = false)
        applyBlockSweepShaders(
            origin = blockTop,
            progress = progress,
            extent = blockHeight
        )
        drawUntimedLines(canvas, baseline, true, progress, block)
        drawOriginalRubyRows(canvas, baseline, block, bright = true)
        clearBlockSweepShaders()
    }

    private fun drawContinuousLineFill(
        canvas: Canvas,
        baseline: Float,
        progress: Float,
        block: BlockDrawData
    ) {
        val originalLayout = block.originalLayout
        var precedingRuby = 0f
        var lineIndex = 0
        while (lineIndex < originalLayout.lines.size) {
            val line = originalLayout.lines[lineIndex]
            val lineBaseline = blockLineBaseline(
                originalLayout,
                baseline,
                lineIndex,
                precedingRuby,
                line.rubyHeight
            )
            val clipSave = clipOriginalLine(canvas, lineBaseline, line.rubyHeight)
            drawLineFill(
                canvas,
                line,
                lineBaseline,
                originalLayout.continuousFill(progress, lineIndex),
                false,
                block.textDirection
            )
            if (clipSave != -1) canvas.restoreToCount(clipSave)
            precedingRuby += line.rubyHeight
            lineIndex++
        }
    }

    private fun drawUntimedLines(
        canvas: Canvas,
        baseline: Float,
        bright: Boolean,
        progress: Float,
        block: BlockDrawData
    ) {
        val originalLayout = block.originalLayout
        var precedingRuby = 0f
        var lineIndex = 0
        while (lineIndex < originalLayout.lines.size) {
            val line = originalLayout.lines[lineIndex]
            val lineBaseline = blockLineBaseline(
                originalLayout,
                baseline,
                lineIndex,
                precedingRuby,
                line.rubyHeight
            )
            val clipSave = clipOriginalLine(canvas, lineBaseline, line.rubyHeight)
            val glow = if (content.animationMode != "Minimal" && content.glowMode != "Off" && !bright) {
                0.55f * glowSpline(progress)
            } else 0f
            val paint = line.paint ?: originalPaint
            applyGlow(paint, glow)
            setTextAlpha(
                paint,
                if (bright) 1f else 0.35f,
                1f,
                if (bright) resolvedPalette.sungText else resolvedPalette.unsungText
            )
            drawOriginalText(canvas, line, lineBaseline, block.textDirection)
            paint.clearShadowLayer()
            if (clipSave != -1) canvas.restoreToCount(clipSave)
            precedingRuby += line.rubyHeight
            lineIndex++
        }
    }

    private fun drawRuby(
        canvas: Canvas,
        line: OriginalLine,
        baseBaseline: Float,
        bright: Boolean = true
    ) {
        rubyPaint.color = resolvedPalette.secondaryText
        rubyPaint.alpha = (255f * steadyTextAlpha(if (bright) 1f else 0.35f)).toInt()
        val gap = line.rubyHeight + rubyPaint.fontMetrics.ascent
        val baseline = baseBaseline + originalPaint.fontMetrics.ascent -
            gap - rubyPaint.fontMetrics.descent
        var index = 0
        while (index < line.ruby.size) {
            val placement = line.ruby[index]
            canvas.drawText(
                placement.reading,
                rubyDrawCenterX(line.startX, placement.rubyCenterX),
                baseline,
                rubyPaint
            )
            index++
        }
    }

    private fun clipOriginalLine(canvas: Canvas, baseBaseline: Float, rubyHeight: Float): Int {
        if (content.overflowMode == "Wrap") return -1
        val save = canvas.save()
        canvas.clipRect(
            -Float.MAX_VALUE,
            max(logicalPadTop, rubyClipTop(baseBaseline, originalPaint.fontMetrics.ascent, rubyHeight)),
            Float.MAX_VALUE,
            (layoutFrameHeight() - logicalPadBottom)
        )
        return save
    }

    private fun effectiveCadenceActive(): Boolean = isEffectiveCadenceActive(
        attached = isAttachedToWindow,
        sceneActive = sceneActive,
        ownVisible = visibility == VISIBLE,
        windowVisible = windowVisibility == VISIBLE,
        aggregatedVisible = aggregatedVisible && isShown,
        effectiveAlpha = effectiveAlpha(),
        timedOrTransitionActive = timingEffectActive() || exitSnapshot != null,
        handoffActive = handoffActive,
        verifiedDozeHost = verifiedDozeHost,
        panelDark = isPanelDark(this)
    )

    private fun timingEffectActive(): Boolean = timingEffectEnabled

    private fun effectiveAlpha(): Float {
        var value = alpha * transitionAlpha
        var ancestor = parent as? View
        while (ancestor != null) {
            value *= ancestor.alpha * ancestor.transitionAlpha
            if (value <= EFFECTIVE_ALPHA_THRESHOLD) return value
            ancestor = ancestor.parent as? View
        }
        return value
    }

    private fun syncCadence() {
        applyCadenceActive(effectiveCadenceActive())
    }

    private fun stopCadence() {
        applyCadenceActive(false)
    }

    private fun applyCadenceActive(nextActive: Boolean) {
        when (cadenceGate.update(nextActive)) {
            CadenceChange.START -> {
                cancelScheduledFrames()
                resetDozeCadenceStats()
                scheduleFrame(0L)
                cadenceStateChangedListener?.invoke()
            }
            CadenceChange.STOP -> {
                cancelScheduledFrames()
                resetDozeCadenceStats()
                cadenceStateChangedListener?.invoke()
            }
            CadenceChange.NONE -> Unit
        }
    }

    internal fun wakeContentProfile(): AodWakeContentProfile {
        val paused = content.speed <= 0f
        val hasTimedWords = content.words.any { it.endMs > it.startMs } ||
            content.secondLine?.words?.any { it.endMs > it.startMs } == true
        val hasLineWindow = content.lineEndMs > content.lineStartMs
        val trimmedOriginal = content.original.trim()
        val isInterlude = trimmedOriginal == "•••" || trimmedOriginal == "···" ||
            trimmedOriginal == "..." || trimmedOriginal == "…"
        val hasLineSweep = !paused && !hasTimedWords && !isInterlude &&
            hasLineWindow && content.lineLevelSync && content.animationMode != "None"
        return AodWakeContentProfile(
            wordKaraoke = !paused && hasTimedWords,
            lineSweep = hasLineSweep,
            interludeDots = !paused && isInterlude && hasLineWindow,
            lineTransition = exitSnapshot != null,
            paused = paused
        )
    }

    private fun scheduleFrame(delayMs: Long) {
        val floorNanos = resolveContentAwareMinIntervalFloorNanos(
            isAodSurface = surfaceKind == LyricSurfaceKind.AOD,
            profile = wakeContentProfile(),
            lyricFps = content.lyricFps
        )
        cadenceDriver.scheduleNext(
            view = this,
            delayMs = delayMs,
            isActive = effectiveCadenceActiveCallback,
            onInactive = stopCadenceCallback,
            onTick = runCadenceFrameCallback,
            minIntervalFloorNanos = floorNanos
        )
    }

    private fun cancelScheduledFrames() {
        pendingCadenceDraw = false
        cadenceDriver.cancel(this)
    }

    private fun resetDozeCadenceStats() {
        cadenceWindowStartedAt = 0L
        cadenceCallbackCount = 0
        cadenceDrawCount = 0
        cadenceMaxDrawGapMs = 0L
        cadenceLastDrawAt = 0L
    }

    private fun recordDozeCadenceCallback() {
        if (!verifiedDozeHost || !HookLogger.traceEnabled) return
        val now = SystemClock.elapsedRealtime()
        if (cadenceWindowStartedAt == 0L) cadenceWindowStartedAt = now
        cadenceCallbackCount++
        if (now - cadenceWindowStartedAt < CADENCE_DIAGNOSTIC_WINDOW_MS) return
        val mode = cadenceDriver.modeTag
        val drainSuffix = cadenceDriver.consumeDiagnosticSuffix()
        HookLogger.i(
            CADENCE_DIAGNOSTIC_TAG,
            "callbacks=$cadenceCallbackCount draws=$cadenceDrawCount " +
                "maxDrawGapMs=$cadenceMaxDrawGapMs mode=$mode$drainSuffix"
        )
        cadenceWindowStartedAt = now
        cadenceCallbackCount = 0
        cadenceDrawCount = 0
        cadenceMaxDrawGapMs = 0L
    }

    private fun recordDozeDraw() {
        if (!verifiedDozeHost || !HookLogger.traceEnabled) return
        val now = SystemClock.elapsedRealtime()
        if (cadenceLastDrawAt > 0L) {
            cadenceMaxDrawGapMs = maxOf(cadenceMaxDrawGapMs, now - cadenceLastDrawAt)
        }
        cadenceLastDrawAt = now
        cadenceDrawCount++
    }

    /** Break cache by line id: first layout wins, later builds reuse its ranges. */
    private var wrapCache = HashMap<DuetSectionId, FrozenLineWrap>()
    /** TEMPORARY: per-section frozen-break hit flags for the current build. */
    private var forcedHits = ArrayList<Boolean>()

    private fun buildOriginalLayout(
        lineId: DuetSectionId?,
        forceSingleLine: Boolean = false
    ): OriginalLayout {
        if (content.isCredit) {
            val lines = staticTextLineRanges(content.original) { text ->
                fitStaticText(text, originalPaint)
            }.map { range ->
                val text = content.original.substring(range.first, range.last + 1)
                originalLine(text, originalPaint.measureText(text), range.first, range.last + 1)
            }
            val metrics = originalPaint.fontMetrics
            return OriginalLayout(lines, metrics.descent - metrics.ascent + 2f * density,
                ORIGINAL_LINE_GAP_DP * density, false)
        }
        // Metadata placeholders keep explicit title/artist rows even in Clip or landscape mode.
        // A long title or artist wraps onto further lines at lyric size instead
        // of shrinking the whole intro down to fit one line.
        if (isSongChangeMetadataPlaceholder(content.original, content.metadata,
                content.lineStartMs, content.lineEndMs, content.words.any { it.endMs > it.startMs })) {
            val pieces = if (content.metadataLayout == "single") {
                listOf(metadataSingleLineText(content.metadata))
            } else {
                metadataLineTexts(content.metadata)
            }
            // Stacked intros keep the title at lyric size and drop the artist
            // credit(s) to a smaller line, matching the Now Playing hierarchy.
            val artistIndexes = metadataArtistPieceIndexes(pieces.size, content.metadataLayout)
            val painted = pieces.flatMapIndexed { index, piece ->
                val paint = if (index in artistIndexes) introArtistPaint else originalPaint
                wrapMetadataOriginalLine(piece, paint).map { it to paint }
            }
            val lines = painted.map { it.first }
            // Each line carries its own ascent/descent so the artist line sits under the title
            // instead of dropping by a title-sized step. Single-line mode is one size, so it
            // keeps the ordinary uniform block.
            val metrics = originalPaint.fontMetrics
            val lineHeight = metrics.descent - metrics.ascent + 2f * density
            val mixed = artistIndexes.isNotEmpty()
            return OriginalLayout(
                lines,
                lineHeight,
                ORIGINAL_LINE_GAP_DP * density,
                false,
                if (mixed) FloatArray(painted.size) { painted[it].second.fontMetrics.ascent }
                else FloatArray(0),
                if (mixed) FloatArray(painted.size) { line ->
                    val fm = painted[line].second.fontMetrics
                    fm.descent + max(0f, fm.bottom - fm.descent)
                } else FloatArray(0)
            )
        }
        val words = coalesceRubyWords(
            content.original,
            content.words.filter { it.text.isNotBlank() },
            content.ruby
        )
        val available = (layoutFrameWidth() - logicalPadLeft - logicalPadRight).coerceAtLeast(1f)
        val forced = if (lineId != null && !forceSingleLine && content.overflowMode == "Wrap" &&
            layoutFrameWidth() > 0 && layoutFrameHeight() > 0 && available > 1f
        ) {
            // A freeze from a smaller frame (pre-layout, portrait step,
            // metadata-present area) locks a bloated wrap in forever; repair
            // it once by re-wrapping under the canonical minimal-count policy.
            validFrozenWrap(wrapCache[lineId], content.original)
                ?.takeIf { frozen ->
                    frozenWrapIsMinimal(
                        frozen,
                        measureLine = { range ->
                            originalPaint.measureText(
                                content.original.substring(range.first, range.last + 1)
                            )
                        },
                        gap = 8f * density,
                        available = available
                    )
                }
        } else {
            null
        }
        forcedHits.add(forced != null)
        val lines = when {
            // Explicit single-line presentation: every timed word stays an
            // independent timed word on one visual line — no bucket
            // assignment, no frozen ranges, no wrap-cache traffic. Ruby and
            // source offsets survive because the line spans the full text.
            forceSingleLine && words.isNotEmpty() ->
                layoutWordLines(words, 8f * density, forceSingleLine = true)
            forceSingleLine && content.original.isNotEmpty() -> listOf(
                originalLine(
                    content.original,
                    originalPaint.measureText(content.original),
                    0,
                    content.original.length
                )
            )
            words.isEmpty() ->
                if (content.adaptiveSectioning) layoutTextByGroups(forced)
                else wrapText(content.original, originalPaint, forced)
            else -> layoutWordLines(words, 8f * density, forced)
        }
        val metrics = originalPaint.fontMetrics
        val laidOut = OriginalLayout(
            assignRuby(lines),
            metrics.descent - metrics.ascent + 2f * density,
            ORIGINAL_LINE_GAP_DP * density,
            words.isNotEmpty()
        )
        if (lineId != null && !forceSingleLine && content.overflowMode == "Wrap" &&
            layoutFrameWidth() > 0 && layoutFrameHeight() > 0 && available > 1f
        ) {
            frozenRangesFrom(laidOut.lines.map { it.charStart to it.charEnd }, content.original)?.let {
                if (wrapCache.size >= 256) wrapCache.clear()
                wrapCache[lineId] = it
            }
        }
        return laidOut
    }

    private fun layoutTextByGroups(forced: List<IntRange>? = null): List<OriginalLine> {
        if (forced != null) {
            val synthetic = forced.map { range ->
                val slice = content.original.substring(range.first, range.last + 1)
                AodCanvasWord(slice, "", 0L, 0L, false, range.first, range.last + 1)
            }
            return layoutWordLines(synthetic, 8f * density, forced)
        }
        val ranges = coveredLayoutRanges(content.original, content.layoutGroups)
        if (ranges.isEmpty()) return wrapText(content.original, originalPaint)
        val synthetic = ranges.mapIndexed { index, range ->
            val nextStart = ranges.getOrNull(index + 1)?.first ?: range.last + 1
            val boundaryAfter = index < ranges.lastIndex && content.original
                .substring(range.last + 1, nextStart).any { it.isWhitespace() }
            AodCanvasWord(
                content.original.substring(range.first, range.last + 1),
                "",
                0L,
                0L,
                boundaryAfter,
                range.first,
                range.last + 1
            )
        }
        return layoutWordLines(synthetic, 8f * density)
    }

    private fun layoutWordLines(
        words: List<AodCanvasWord>,
        gap: Float,
        forced: List<IntRange>? = null,
        forceSingleLine: Boolean = false
    ): List<OriginalLine> {
        val available = (layoutFrameWidth() - logicalPadLeft - logicalPadRight).coerceAtLeast(1f)
        val maxLines = lyricLayoutLineLimit(words.size)
        val offsets = wordOffsets(words)
        val placed = words.mapIndexed { index, word ->
            val wordWidth = originalPaint.measureText(word.text)
            val gapAfter = if (index == words.lastIndex) {
                0f
            } else {
                authoredWordSeparator(content.original, word, words[index + 1])
                    ?.let(originalPaint::measureText)
                    ?: aodWordGapAfter(word.boundaryAfter, gap)
            }
            PlacedWord(word, wordWidth, gapAfter, offsets[index])
        }
        if (content.overflowMode != "Wrap" || forceSingleLine) {
            return listOf(wordLine(placed))
        }
        if (forced != null) {
            // Frozen breaks from the line's first layout: every word lands in
            // the range owning most of it, so resegmented publications keep
            // the sentence shape with fresh timings. Offset-less words fall
            // back to free layout; empty buckets drop (a degenerate
            // segmentation converges through the derived store below).
            val offsets = wordOffsets(words)
            if (offsets.all { it != null }) {
                val buckets = Array(forced.size) { mutableListOf<PlacedWord>() }
                for ((index, placedWord) in placed.withIndex()) {
                    buckets[majorityRangeIndex(forced, offsets[index]!!)] += placedWord
                }
                val lines = buckets.filter { it.isNotEmpty() }.map { wordLine(it) }
                if (lines.isNotEmpty() && lines.all { it.width <= available }) {
                    return lines
                }
            }
        }
        if (!content.adaptiveSectioning) {
            return legacyAttachedWordLineRanges(
                words,
                placed.map(PlacedWord::width),
                placed.map(PlacedWord::gapAfter),
                available,
                maxLines
            ).map { range ->
                val lineWords = range.map(placed::get)
                wordLine(lineWords)
            }
        }
        val groupIds = attachAodPunctuationGroups(
            words,
            lexicalGroupIds(offsets, content.layoutGroups)
        )
        val chunks = ArrayList<List<PlacedWord>>()
        var index = 0
        while (index < placed.size) {
            val groupId = groupIds[index]
            var end = index + 1
            if (groupId != null) while (end < placed.size && groupIds[end] == groupId) end++
            val chunk = placed.subList(index, end)
            val chunkWidth = chunk.sumOf { (it.width + it.gapAfter).toDouble() }.toFloat()
            if (chunkWidth > available && chunk.size > 1) chunk.forEach { chunks += listOf(it) }
            else chunks += chunk.toList()
            index = end
        }
        // Include each chunk's trailing separator while packing so rendered
        // inter-chunk gaps cannot escape the padded drawable width.
        val chunkWidths = chunks.map { chunk ->
            // Keep the separator after each chunk while packing. The final
            // separator is removed by wordLine(), but retaining it here is
            // conservative and prevents a rendered inter-chunk gap from
            // escaping the padded drawable width.
            chunk.sumOf { (it.width + it.gapAfter).toDouble() }.toFloat()
        }
        val lines = balancedChunkRanges(
            chunkWidths,
            available,
            maxLines,
            chunks.map { chunk -> endsWithClausePunctuation(chunk.lastOrNull()?.word?.text.orEmpty()) }
        ).map { range ->
            val lineWords = range.flatMap { chunks[it] }
            wordLine(lineWords)
        }
        return lines.ifEmpty { listOf(originalLine("", 0f, null, null)) }
    }

    private fun wordLine(words: List<PlacedWord>): OriginalLine {
        val mapped = words.mapNotNull { word -> word.offset?.let { it.first to it.last + 1 } }
        val offsets = mapped.takeIf { it.size == words.size }
        val start = offsets?.minOf { it.first }
        val end = offsets?.maxOf { it.second }
        val text = if (start != null && end != null && start >= 0 && end <= content.original.length) {
            content.original.substring(start, end)
        } else {
            buildString {
                words.forEachIndexed { index, placed ->
                    append(placed.word.text)
                    if (index < words.lastIndex && placed.gapAfter > 0f) append(' ')
                }
            }
        }
        val width = words.sumOf { (it.width + it.gapAfter).toDouble() }.toFloat() -
            (words.lastOrNull()?.gapAfter ?: 0f)
        return originalLine(
            text,
            width,
            start,
            end
        )
            .copy(words = words)
    }

    private fun wrapText(
        text: String,
        paint: Paint,
        forced: List<IntRange>? = null
    ): List<OriginalLine> {
        if (text.isBlank()) return emptyList()
        val available = (layoutFrameWidth() - logicalPadLeft - logicalPadRight).coerceAtLeast(1f)
        if (forced != null) {
            val frozen = forced.map { range ->
                val slice = text.substring(range.first, range.last + 1)
                originalLine(slice, paint.measureText(slice), range.first, range.last + 1)
            }
            if (frozen.all { it.width <= available }) return frozen
        }
        if (content.overflowMode != "Wrap") {
            return listOf(originalLine(text, paint.measureText(text), 0, text.length))
        }
        val maxLines = lyricLayoutLineLimit()
        val lines = ArrayList<OriginalLine>(maxLines)
        var remaining = text
        var charStart = 0
        while (remaining.isNotEmpty() && lines.size < maxLines) {
            val count = paint.breakText(remaining, true, available, null).coerceAtLeast(1)
            val line = remaining.take(count)
            lines += originalLine(line, paint.measureText(line), charStart, charStart + line.length)
            remaining = remaining.drop(count)
            charStart += count
        }
        return lines
    }

    private fun lyricLayoutLineLimit(wordCount: Int = content.words.size): Int =
        resolvedLyricLayoutLineLimit(
            content.lyricLineLimit,
            content.original.length,
            wordCount
        )

    /**
     * Wraps one song-info piece (title or artist) for the intro placeholder at
     * lyric size, without applying lyric overflow or line limits.
     */
    private fun wrapMetadataOriginalLine(
        piece: String,
        paint: Paint
    ): List<OriginalLine> {
        return staticTextLineRanges(piece) { fitStaticText(it, paint) }.map { range ->
            val line = piece.substring(range)
            originalLine(
                line,
                paint.measureText(line),
                null,
                null,
                linePaint = paint.takeUnless { it === originalPaint }
            )
        }
    }

    private fun transliterationLines(
        originalLayout: OriginalLayout,
        maxLines: Int = MAX_SECONDARY_LINES,
        hardSingleLine: Boolean = false
    ): List<TextLine>? {
        if (originalLayout.lines.isEmpty() || originalLayout.lines.any { it.words.isEmpty() }) return null
        val available = (layoutFrameWidth() - logicalPadLeft - logicalPadRight).coerceAtLeast(1f)
        val sourceWords = originalLayout.lines.flatMap { it.words }.map { it.word }
        if (sourceWords.isEmpty()) return null
        val spaceWidth = romanizedPaint.measureText(" ")
        val timedIndexes = timedRomanizedWordIndexes(sourceWords)
        val segments = timedIndexes.mapIndexed { renderedIndex, sourceIndex ->
            val word = sourceWords[sourceIndex]
            val text = word.romanized.trim()
            val nextSourceIndex = timedIndexes.getOrNull(renderedIndex + 1)
            SecondaryTimedSegment(
                text = text,
                width = romanizedPaint.measureText(text),
                gapAfter = if (nextSourceIndex != null && word.boundaryAfter) spaceWidth else 0f,
                startMs = word.startMs,
                endMs = word.endMs
            )
        }
        if (segments.isEmpty()) return null
        val mergedWidth = segments.sumOf { (it.width + it.gapAfter).toDouble() }.toFloat()
        // Single-line cap applies only when the merged line fits: genuinely
        // long readings keep two lines instead of clipping. Hard single-line
        // mode (unwrap-on-floor) drops the escape instead — the section
        // scale now handles width, and the timed segments stay intact on
        // the one line for word-accurate karaoke.
        val effectiveMax = when {
            hardSingleLine -> 1
            maxLines <= 1 && mergedWidth > available -> MAX_SECONDARY_LINES
            else -> maxLines.coerceAtLeast(1)
        }
        return secondaryTimedVisualRanges(
            segments,
            available,
            effectiveMax,
            wrap = content.adaptiveSectioning && content.overflowMode == "Wrap"
        ).map { range ->
            val lineSegments = range.map(segments::get).mapIndexed { index, segment ->
                if (index == range.count() - 1) segment.copy(gapAfter = 0f) else segment
            }
            val text = buildString {
                lineSegments.forEach { segment ->
                    append(segment.text)
                    if (segment.gapAfter > 0f) append(' ')
                }
            }
            val lineWidth = lineSegments.sumOf { (it.width + it.gapAfter).toDouble() }.toFloat()
            textLine(text, lineWidth, romanizedPaint).copy(timedSegments = lineSegments)
        }
    }

    private fun wrapSecondaryText(
        text: String,
        paint: Paint,
        preferredLines: Int,
        maxLines: Int = MAX_SECONDARY_LINES,
        hardSingleLine: Boolean = false,
        linePaint: Paint? = null
    ): List<TextLine> {
        // Hard single-line mode (unwrap-on-floor) bypasses token wrapping
        // and the two-line escape: one TextLine with the complete text; the
        // section scale handles the width.
        if (!content.adaptiveSectioning || content.overflowMode != "Wrap" || hardSingleLine) {
            return listOf(textLine(text, paint.measureText(text), paint, linePaint = linePaint))
        }
        val available = (layoutFrameWidth() - logicalPadLeft - logicalPadRight).coerceAtLeast(1f)
        val tokens = secondaryTokens(text).flatMap { token ->
            if (paint.measureText(token) <= available) {
                listOf(token)
            } else {
                val pieces = ArrayList<String>()
                var remaining = token
                while (remaining.isNotEmpty()) {
                    val count = paint.breakText(remaining, true, available, null).coerceAtLeast(1)
                    pieces += remaining.take(count)
                    remaining = remaining.drop(count)
                }
                pieces
            }
        }
        if (tokens.isEmpty()) return emptyList()
        val effectiveCap = if (maxLines <= 1 && paint.measureText(text) > available) {
            MAX_SECONDARY_LINES
        } else {
            maxLines.coerceAtLeast(1)
        }
        val resolvedMaxLines = if (paint.measureText(text) > available) {
            maxOf(preferredLines, effectiveCap)
        } else {
            preferredLines
        }.coerceIn(1, effectiveCap)
        return balancedTokenLineTexts(
            tokens,
            tokens.map(paint::measureText),
            paint.measureText(" "),
            available,
            resolvedMaxLines
        ).map { line -> textLine(line, paint.measureText(line), paint, linePaint = linePaint) }
    }

    private fun textLine(
        text: String,
        width: Float,
        paint: Paint,
        lineAlignment: Alignment = alignment,
        linePaint: Paint? = null
    ): TextLine {
        val visual = visualExtents(text, paint, width)
        return TextLine(
            text,
            width,
            alignedStart(width, lineAlignment, visual.first, visual.second),
            paint = linePaint
        )
    }

    private fun originalLine(
        text: String,
        width: Float,
        charStart: Int?,
        charEnd: Int?,
        linePaint: Paint? = null
    ): OriginalLine {
        val visual = visualExtents(text, linePaint ?: originalPaint, width)
        return OriginalLine(
            text,
            emptyList(),
            width,
            alignedStart(width, alignment, visual.first, visual.second),
            charStart,
            charEnd,
            paint = linePaint
        )
    }

    private fun wordOffsets(words: List<AodCanvasWord>): List<IntRange?> =
        words.map { transportedWordOffset(content.original, it) }

    private fun assignRuby(lines: List<OriginalLine>): List<OriginalLine> = lines.map { line ->
        val lineStart = line.charStart
        val lineEnd = line.charEnd
        if (lineStart == null || lineEnd == null) return@map line

        val placements = content.ruby.asSequence()
            .filter { segment ->
                segment.start >= 0 && segment.end > segment.start &&
                    segment.end <= content.original.length &&
                    segment.start < lineEnd && segment.end > lineStart
            }
            .sortedBy { it.start }
            .mapNotNull { segment ->
                val baseStart = maxOf(segment.start, lineStart)
                val baseEnd = minOf(segment.end, lineEnd)
                val baseRun = measureBaseRun(line, baseStart, baseEnd) ?: return@mapNotNull null
                val geometry = rubySpanGeometry(
                    baseRun.x,
                    baseRun.width,
                    rubyPaint.measureText(segment.reading)
                )
                RubyPlacement(
                    baseStart = baseStart,
                    baseEnd = baseEnd,
                    baseX = geometry.baseX,
                    baseWidth = geometry.baseWidth,
                    spanX = geometry.spanX,
                    spanWidth = geometry.spanWidth,
                    extraWidth = 0f,
                    baseOffset = 0f,
                    rubyCenterX = geometry.rubyCenterX,
                    reading = segment.reading
                )
            }
            .toList()
        val rubyHeight = if (placements.isEmpty()) 0f else {
            rubyReservation(originalPaint.textSize, rubyPaint.fontMetrics.ascent)
        }
        val baseVisual = visualExtents(line.text, originalPaint, line.width)
        val visualLeft = minOf(
            baseVisual.first,
            placements.minOfOrNull { it.spanX } ?: baseVisual.first
        )
        val visualRight = maxOf(
            baseVisual.second,
            placements.maxOfOrNull { it.spanX + it.spanWidth } ?: baseVisual.second
        )
        line.copy(
            startX = alignedStart(line.width, alignment, visualLeft, visualRight),
            ruby = placements,
            rubyHeight = rubyHeight,
            textRuns = originalTextRuns(
                line.text.length,
                placements.map { placement ->
                    OriginalTextRun(
                        (placement.baseStart - lineStart).coerceIn(0, line.text.length),
                        (placement.baseEnd - lineStart).coerceIn(0, line.text.length),
                        placement.baseX
                    )
                }
            ) { end -> originalPaint.measureText(line.text, 0, end) }
        )
    }

    private fun measureBaseRun(line: OriginalLine, start: Int, end: Int): BaseRun? {
        if (start >= end) return null
        val lineStart = line.charStart ?: return null
        if (line.words.isEmpty()) {
            val localStart = (start - lineStart).coerceIn(0, line.text.length)
            val localEnd = (end - lineStart).coerceIn(localStart, line.text.length)
            val prefixWidth = originalPaint.measureText(line.text, 0, localStart)
            return BaseRun(
                prefixWidth,
                originalPaint.measureText(line.text, localStart, localEnd)
            )
        }

        var x = 0f
        var firstX: Float? = null
        var lastX = 0f
        line.words.forEach { placed ->
            val offset = placed.offset
            if (offset != null) {
                val wordStart = offset.first
                val wordEnd = offset.last + 1
                val overlapStart = maxOf(start, wordStart)
                val overlapEnd = minOf(end, wordEnd)
                if (overlapStart < overlapEnd) {
                    val localStart = overlapStart - wordStart
                    val localEnd = overlapEnd - wordStart
                    val runStart = x + originalPaint.measureText(placed.word.text, 0, localStart)
                    val runEnd = x + originalPaint.measureText(placed.word.text, 0, localEnd)
                    if (firstX == null) firstX = runStart
                    lastX = runEnd
                }
            }
            x += placed.width + placed.gapAfter
        }
        val baseX = firstX ?: return null
        return BaseRun(baseX, (lastX - baseX).coerceAtLeast(0f))
    }

    private fun drawLineFill(
        canvas: Canvas,
        line: OriginalLine,
        baseline: Float,
        progress: Float,
        clipToPaddedWidth: Boolean,
        direction: AodTextDirection
    ) {
        val x = line.startX
        val clipSave = if (clipToPaddedWidth) canvas.save() else -1
        if (clipToPaddedWidth) canvas.clipRect(logicalPadLeft, logicalPadTop, layoutFrameWidth() - logicalPadRight, layoutFrameHeight() - logicalPadBottom)
        val paint = line.paint ?: originalPaint
        val glow = if (content.animationMode != "Minimal" && content.glowMode != "Off") {
            0.55f * glowSpline(progress)
        } else 0f
        applyGlow(paint, glow)
        paint.shader = null
        setTextAlpha(paint, 0.35f, 1f, resolvedPalette.unsungText)
        drawOriginalText(canvas, line, baseline, direction)
        setTextAlpha(paint, 1f, 1f, resolvedPalette.sungText)
        applySoftSweep(
            paint,
            resolvedPalette.sungText,
            origin = x,
            progress = progress,
            extent = line.width,
            vertical = false,
            direction = direction
        )
        drawOriginalText(canvas, line, baseline, direction)
        paint.shader = null
        paint.clearShadowLayer()
        if (clipToPaddedWidth) canvas.restoreToCount(clipSave)
    }

    private fun drawOriginalText(
        canvas: Canvas,
        line: OriginalLine,
        baseline: Float,
        direction: AodTextDirection
    ) {
        // Stacked song-change intros carry a smaller artist paint on artist
        // lines; lyric lines fall back to the shared lyric paint untouched.
        val paint = line.paint ?: originalPaint
        if (line.ruby.isEmpty()) {
            drawDirectionalText(canvas, line.text, line.startX, baseline, paint, direction)
            return
        }
        if (line.textRuns.isEmpty()) {
            drawDirectionalText(canvas, line.text, line.startX, baseline, paint, direction)
            return
        }
        var index = 0
        while (index < line.textRuns.size) {
            val run = line.textRuns[index]
            drawDirectionalTextRun(
                canvas,
                line.text,
                run.start,
                run.end,
                line.startX + run.x,
                baseline,
                paint,
                direction
            )
            index++
        }
    }

    private fun drawText(canvas: Canvas, row: Row, baseline: Float) {
        var lineIndex = 0
        while (lineIndex < row.lines.size) {
            val line = row.lines[lineIndex]
            val lineBaseline = baseline + row.lineBaselineOffset(lineIndex)
            if (row.kind == RowKind.METADATA) {
                val paint = line.paint ?: row.paint
                paint.color = resolvedPalette.metadataText
                paint.alpha = 255
                canvas.drawText(line.text, line.startX, lineBaseline, paint)
            } else {
                drawSecondaryLine(canvas, row.paint, line.text, line.startX, lineBaseline)
            }
            lineIndex++
        }
    }

    private fun alignmentFor(kind: RowKind): Alignment = if (kind == RowKind.METADATA) {
        when (content.alignmentMode) {
            "start" -> Alignment.START
            "center" -> Alignment.CENTER
            "end" -> Alignment.END
            else -> Alignment.START
        }
    } else {
        alignment
    }

    private fun alignedStart(
        textWidth: Float,
        lineAlignment: Alignment = alignment,
        visualLeft: Float = 0f,
        visualRight: Float = textWidth
    ): Float = edgeSafeAlignedStart(
        canvasWidth = layoutFrameWidth().toFloat(),
        paddingLeft = logicalPadLeft,
        paddingRight = logicalPadRight,
        visualLeft = visualLeft,
        visualRight = visualRight,
        alignment = when (lineAlignment) {
            Alignment.START -> "start"
            Alignment.CENTER -> "center"
            Alignment.END -> "end"
        },
        safetyInset = if (lineAlignment == Alignment.END) END_EDGE_SAFETY_DP * density else 0f
    )

    private fun visualExtents(text: String, paint: Paint, advanceWidth: Float): Pair<Float, Float> {
        if (text.isEmpty()) return 0f to advanceWidth
        val bounds = Rect()
        paint.getTextBounds(text, 0, text.length, bounds)
        return minOf(0f, bounds.left.toFloat()) to maxOf(advanceWidth, bounds.right.toFloat())
    }

    private fun projectedPosition(): Long {
        val elapsed = (SystemClock.elapsedRealtime() - content.sampledAtElapsedMs).coerceAtLeast(0L)
        return content.positionMs + (elapsed * content.speed).toLong()
    }

    private fun blockProgress(block: BlockDrawData): Float =
        progress(projectedPosition(), block.lineStartMs, block.lineEndMs)

    /**
     * Draw data for every lyric section in [drawLayout], falling back to the
     * primary line when a layout predates sections (initial empty layout).
     */
    private fun blockDrawDataFor(
        drawLayout: LayoutState,
        drawContent: AodCanvasContent
    ): List<BlockDrawData> = if (drawLayout.blocks.isNotEmpty()) {
        drawLayout.blocks
    } else {
        listOf(
            BlockDrawData(
                drawLayout.original,
                drawContent.words,
                drawContent.lineStartMs,
                drawContent.lineEndMs,
                alignment,
                textDirection
            )
        )
    }

    private fun progress(position: Long, start: Long, end: Long): Float =
        if (end <= start) if (position >= end) 1f else 0f
        else ((position - start).toFloat() / (end - start)).coerceIn(0f, 1f)

    private fun scaleSpline(t: Float): Float = if (t <= 0.7f) lerp(0.95f, 1.0505f, t / 0.7f)
    else lerp(1.0505f, 1f, (t - 0.7f) / 0.3f)

    private fun yOffsetSpline(t: Float): Float = if (t <= 0.9f) lerp(0.01f, -(1f / 60f), t / 0.9f)
    else lerp(-(1f / 60f), 0f, (t - 0.9f) / 0.1f)

    private fun glowSpline(t: Float): Float = when {
        t <= 0.15f -> lerp(0f, 1f, t / 0.15f)
        t <= 0.6f -> 1f
        else -> lerp(1f, 0f, (t - 0.6f) / 0.4f)
    }

    private fun lerp(a: Float, b: Float, t: Float) = a + (b - a) * t.coerceIn(0f, 1f)

    private fun setTextAlpha(
        paint: Paint,
        factor: Float,
        brightness: Float,
        color: Int = resolvedPalette.primaryText
    ) {
        paint.color = color
        paint.alpha = (255f * (steadyTextAlpha(factor) * brightness).coerceIn(0f, 1f)).toInt()
    }

    private fun applySoftSweep(
        paint: Paint,
        color: Int,
        origin: Float,
        progress: Float,
        extent: Float,
        vertical: Boolean,
        direction: AodTextDirection = AodTextDirection.LTR
    ) {
        val shaders = when {
            vertical -> verticalSweepShaders
            direction == AodTextDirection.RTL -> horizontalRtlSweepShaders
            else -> horizontalSweepShaders
        }
        var shader = shaders[color]
        if (shader == null) {
            val transparent = Color.argb(0, Color.red(color), Color.green(color), Color.blue(color))
            val middle = Color.argb(184, Color.red(color), Color.green(color), Color.blue(color))
            shader = if (vertical) {
                LinearGradient(
                    0f,
                    0f,
                    0f,
                    1f,
                    intArrayOf(color, middle, transparent),
                    floatArrayOf(0f, 0.45f, 1f),
                    Shader.TileMode.CLAMP
                )
            } else {
                LinearGradient(
                    0f,
                    0f,
                    1f,
                    0f,
                    if (direction == AodTextDirection.RTL) {
                        intArrayOf(transparent, middle, color)
                    } else {
                        intArrayOf(color, middle, transparent)
                    },
                    floatArrayOf(0f, 0.45f, 1f),
                    Shader.TileMode.CLAMP
                )
            }
            shaders.put(color, shader)
        }
        val safeExtent = extent.coerceAtLeast(0f)
        val zone = gradientSweepZone(progress, safeExtent, SWEEP_BAND_FRACTION, direction)
        val band = zone.end - zone.start
        val start = origin + zone.start
        sweepMatrix.setScale(if (vertical) 1f else band, if (vertical) band else 1f)
        sweepMatrix.postTranslate(if (vertical) 0f else start, if (vertical) start else 0f)
        shader.setLocalMatrix(sweepMatrix)
        paint.shader = shader
    }

    private fun applyBlockSweepShaders(origin: Float, progress: Float, extent: Float) {
        applySoftSweep(originalPaint, resolvedPalette.sungText, origin, progress, extent, vertical = true)
    }

    private fun applyWholeBlockHorizontalSweepShaders(progress: Float) {
        val origin = logicalPadLeft
        val extent = (layoutFrameWidth() - logicalPadLeft - logicalPadRight).coerceAtLeast(0f)
        applySoftSweep(
            originalPaint, resolvedPalette.sungText, origin, progress, extent, false, textDirection
        )
        applySoftSweep(
            romanizedPaint, resolvedPalette.secondaryText, origin, progress, extent, false, textDirection
        )
        applySoftSweep(
            translatedPaint, resolvedPalette.secondaryText, origin, progress, extent, false, textDirection
        )
        applySoftSweep(
            rubyPaint, resolvedPalette.secondaryText, origin, progress, extent, false, textDirection
        )
    }

    private fun clearBlockSweepShaders() {
        originalPaint.shader = null
        romanizedPaint.shader = null
        translatedPaint.shader = null
        rubyPaint.shader = null
    }

    private fun applyGlow(paint: Paint, glow: Float) {
        if (glow > 0.02f) {
            val alpha = (255f * glow.coerceIn(0f, 1f)).toInt()
            paint.setShadowLayer(
                7f * glow,
                0f,
                0f,
                Color.argb(
                    alpha,
                    Color.red(resolvedPalette.glow),
                    Color.green(resolvedPalette.glow),
                    Color.blue(resolvedPalette.glow)
                )
            )
        }
    }

    private fun drawSecondaryLine(
        canvas: Canvas,
        paint: Paint,
        text: String,
        x: Float,
        baseline: Float
    ) {
        setTextAlpha(
            paint,
            staticSecondaryTextFactor(content.secondaryTextBright),
            1f,
            resolvedPalette.secondaryText
        )
        paint.shader = null
        paint.clearShadowLayer()
        drawDirectionalText(
            canvas,
            text,
            x,
            baseline,
            paint,
            resolvedAodTextDirection(text)
        )
    }

    private fun drawDirectionalText(
        canvas: Canvas,
        text: String,
        x: Float,
        baseline: Float,
        paint: Paint,
        direction: AodTextDirection
    ) {
        if (text.isEmpty()) return
        canvas.drawTextRun(
            text,
            0,
            text.length,
            0,
            text.length,
            x,
            baseline,
            direction == AodTextDirection.RTL,
            paint
        )
    }

    private fun drawDirectionalTextRun(
        canvas: Canvas,
        text: String,
        start: Int,
        end: Int,
        x: Float,
        baseline: Float,
        paint: Paint,
        direction: AodTextDirection
    ) {
        if (start >= end) return
        canvas.drawTextRun(
            text,
            start,
            end,
            0,
            text.length,
            x,
            baseline,
            direction == AodTextDirection.RTL,
            paint
        )
    }

    private fun paint(sizeSp: Float, color: Int, weight: Int) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = sizeSp * scaledDensity
        setColor(color)
        typeface = Typeface.create("sans-serif", weight)
        isSubpixelText = true
    }

    private fun resolveTypeface(family: String, weight: String): Typeface {
        val key = TypefaceKey(family, weight)
        typefaceCache[key]?.let { return it }
        val asset = if (family == "noto") {
            "fonts/NotoSans-" + when (weight) {
                "Bold" -> "Bold"
                "Medium" -> "Medium"
                else -> "Regular"
            } + ".ttf"
        } else if (family == "apple") {
            if (weight == "Regular") "fonts/lyrics_medium.ttf" else "fonts/sf-pro-display-bold.ttf"
        } else if (weight == "Bold") {
            "fonts/sf-pro-display-bold.ttf"
        } else {
            "fonts/spotifymix-medium.ttf"
        }
        val typeface = runCatching {
            Typeface.createFromAsset(fontContext?.assets ?: context.assets, asset)
        }.getOrElse {
            val fallback = if (family == "apple") "sans-serif" else "sans-serif-medium"
            Typeface.create(fallback, if (weight == "Bold") Typeface.BOLD else Typeface.NORMAL)
        }
        typefaceCache[key] = typeface
        return typeface
    }

    private enum class RowKind { METADATA, ORIGINAL, ROMANIZED, TRANSLATED }
    private data class Row(
        val kind: RowKind,
        val text: String,
        val paint: Paint,
        val height: Float,
        val gapBefore: Float,
        val lines: List<TextLine>,
        val lineHeight: Float,
        /** Lyric section this row belongs to, in visual arrival order: -1 metadata, then 0, 1. */
        val blockIndex: Int = 0
    )
    private data class PlacedWord(
        val word: AodCanvasWord,
        val width: Float,
        val gapAfter: Float,
        val offset: IntRange?
    )
    private data class OriginalLine(
        val text: String,
        val words: List<PlacedWord>,
        val width: Float,
        val startX: Float,
        val charStart: Int?,
        val charEnd: Int?,
        val ruby: List<RubyPlacement> = emptyList(),
        val rubyHeight: Float = 0f,
        val textRuns: List<OriginalTextRun> = emptyList(),
        /** Smaller artist paint for stacked song-change intros; null draws with the lyric paint. */
        val paint: Paint? = null
    )
    private data class TextLine(
        val text: String,
        val width: Float,
        val startX: Float,
        val timedSegments: List<SecondaryTimedSegment> = emptyList(),
        /** Smaller song-info artist paint in stacked mode; null draws with the row paint. */
        val paint: Paint? = null
    )
    private data class BaseRun(val x: Float, val width: Float)
    private data class RubyPlacement(
        val baseStart: Int,
        val baseEnd: Int,
        val baseX: Float,
        val baseWidth: Float,
        val spanX: Float,
        val spanWidth: Float,
        val extraWidth: Float,
        val baseOffset: Float,
        val rubyCenterX: Float,
        val reading: String
    )
    private data class CanvasSnapshot(
        val content: AodCanvasContent,
        val layout: LayoutState,
        val renderStyle: RenderStyleSnapshot
    )
    private data class RenderStyleSnapshot(
        val metadataPaint: Paint,
        val metadataArtistPaint: Paint,
        val originalPaint: Paint,
        val introArtistPaint: Paint,
        val romanizedPaint: Paint,
        val translatedPaint: Paint,
        val rubyPaint: Paint,
        val palette: AodResolvedPalette,
        val alignment: Alignment,
        val textDirection: AodTextDirection
    )
    private data class PositionedRow(val row: Row, val baseline: Float, val animate: Boolean)
    private data class OriginalLayout(
        val lines: List<OriginalLine>,
        val lineHeight: Float,
        val lineGap: Float,
        val timed: Boolean,
        /**
         * Per-line ascent and descent, set only when a block mixes font sizes — the stacked
         * song-info intro puts a smaller artist line under a full-size title. Empty for every
         * ordinary lyric block, which keeps the single-size line box.
         */
        val lineAscents: FloatArray = FloatArray(0),
        val lineDescents: FloatArray = FloatArray(0)
    ) {
        val lineCount: Int
            get() = lines.size
        val rubyHeight: Float
            get() = lines.sumOf { it.rubyHeight.toDouble() }.toFloat()
        private val totalLineWidth = lines.sumOf { it.width.coerceAtLeast(0f).toDouble() }.toFloat()
        private val precedingWidths = FloatArray(lines.size).also { values ->
            var preceding = 0f
            lines.forEachIndexed { index, line ->
                values[index] = preceding
                preceding += line.width.coerceAtLeast(0f)
            }
        }
        private val mixedOffsets: FloatArray
            get() = mixedSizeLineBaselineOffsets(lineAscents, lineDescents, lineGap)

        /** True when lines carry different sizes and cannot share one line box. */
        val mixedSize: Boolean
            get() = lineAscents.size == lines.size && lineAscents.isNotEmpty()

        /** Baseline of [lineIndex] relative to the block's first baseline. */
        fun baselineOffset(lineIndex: Int): Float =
            if (mixedSize) mixedOffsets[lineIndex.coerceIn(0, lines.size - 1)]
            else lineIndex * (lineHeight + lineGap)

        /** Text height of the whole block, line gaps included. */
        val stackedHeight: Float
            get() = if (mixedSize) {
                mixedSizeLineStackHeight(mixedOffsets, lineAscents, lineDescents) +
                    lineGap * (lines.size - 1).coerceAtLeast(0)
            } else {
                lineHeight * lines.size + lineGap * (lines.size - 1).coerceAtLeast(0)
            }

        fun continuousFill(progress: Float, lineIndex: Int): Float {
            val width = lines[lineIndex].width.coerceAtLeast(0f)
            if (width == 0f || totalLineWidth <= 0f) return 0f
            return ((progress.coerceIn(0f, 1f) * totalLineWidth - precedingWidths[lineIndex]) / width)
                .coerceIn(0f, 1f)
        }
    }
    private data class BlockRowGroup(
        val blockIndex: Int,
        val rows: List<PositionedRow>,
        val originalRow: PositionedRow?,
        val hasNonOriginalRow: Boolean,
        val firstRowTop: Float
    )

    private data class LayoutState(
        val rows: List<PositionedRow>,
        val original: OriginalLayout,
        /** Per-section draw data in visual order, index-aligned with [Row.blockIndex]. */
        val blocks: List<BlockDrawData> = emptyList(),
        /** Per-section fit scale by visual block index; missing means full size. */
        val sectionScales: Map<Int, Float> = emptyMap(),
        /** Section identity in visual order, for transition pass matching. */
        val sectionIds: List<DuetSectionId> = emptyList(),
        /** Precomputed alignment-aware horizontal pivot per visual block. */
        val sectionPivotsX: Map<Int, Float> = emptyMap()
    ) {
        val hasScaledSections: Boolean = sectionScales.values.any { it != 1f }
        val lyricRowsByBlock: List<BlockRowGroup> = buildList {
            val grouped = rows.filter { it.row.kind != RowKind.METADATA }
                .groupBy { it.row.blockIndex }
                .toSortedMap()
            for ((blockIndex, group) in grouped) {
                val first = group.first()
                add(
                    BlockRowGroup(
                        blockIndex = blockIndex,
                        rows = group,
                        originalRow = group.firstOrNull { it.row.kind == RowKind.ORIGINAL },
                        hasNonOriginalRow = group.any { it.row.kind != RowKind.ORIGINAL },
                        firstRowTop = first.baseline + first.row.paint.fontMetrics.ascent -
                            first.row.gapBefore
                    )
                )
            }
        }
        val sectionTops: Map<Int, Float> = if (!hasScaledSections) {
            emptyMap()
        } else {
            val tops = HashMap<Int, Float>()
            for (placed in rows) {
                if (placed.row.kind == RowKind.METADATA) continue
                val top = placed.baseline + placed.row.paint.fontMetrics.ascent -
                    placed.row.gapBefore
                val block = placed.row.blockIndex
                val current = tops[block]
                if (current == null || top < current) tops[block] = top
            }
            tops
        }
    }

    /**
     * Everything draw needs for one lyric section beyond shared paints and
     * global modes: its own wrapped layout, timed words, active window, and
     * resolved reading direction.
     */
    private data class BlockDrawData(
        val originalLayout: OriginalLayout,
        val words: List<AodCanvasWord>,
        val lineStartMs: Long,
        val lineEndMs: Long,
        val alignment: Alignment,
        val textDirection: AodTextDirection
    )

    /** One sung line to lay out: the primary or the concurrent overlap. */
    private data class MainLineData(
        val text: String,
        val romanized: String,
        val translated: String,
        val alignedRight: Boolean,
        val lineStartMs: Long,
        val lineEndMs: Long,
        val words: List<AodCanvasWord>,
        val ruby: List<AodCanvasRuby>,
        val layoutGroups: List<AodCanvasLayoutGroup>,
        val sourceRowOrdinal: Int
    ) {
        constructor(content: AodCanvasContent) : this(
            content.original,
            content.romanized,
            content.translated,
            content.alignedRight,
            content.lineStartMs,
            content.lineEndMs,
            content.words,
            content.ruby,
            content.layoutGroups,
            content.sourceRowOrdinal
        )

        constructor(second: AodCanvasSecondLine) : this(
            second.text,
            second.romanized,
            second.translated,
            second.alignedRight,
            second.lineStartMs,
            second.lineEndMs,
            second.words,
            second.ruby,
            second.layoutGroups,
            second.sourceRowOrdinal
        )
    }
    private data class TypefaceKey(val family: String, val weight: String)

    companion object {
        internal const val MAX_SECONDARY_LINES = 2
        private const val ENTER_TRANSITION_MS = 210L
        private const val EXIT_TRANSITION_MS = 130L
        private const val ORIGINAL_LINE_GAP_DP = 4f
        private const val END_EDGE_SAFETY_DP = 4f
        private const val CADENCE_DIAGNOSTIC_WINDOW_MS = 10_000L
        private const val CADENCE_DIAGNOSTIC_TAG = "AodCanvasCadence"
    }
}
