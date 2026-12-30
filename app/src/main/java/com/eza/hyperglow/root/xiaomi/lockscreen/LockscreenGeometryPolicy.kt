package com.eza.hyperglow.root.xiaomi.lockscreen

import android.view.View
import com.eza.hyperglow.customization.CompiledSurfaceProfile
import com.eza.hyperglow.customization.DEFAULT_CARD_ALPHA
import com.eza.hyperglow.customization.normalizeCardColor
import com.eza.hyperglow.root.projection.LYRIC_SNAPSHOT_FRESH_MS
import com.eza.hyperglow.root.projection.LyricRetentionAnchor
import com.eza.hyperglow.root.projection.LyricSnapshot
import com.eza.hyperglow.root.projection.PAUSED_AOD_KEEP_ALIVE_MS
import com.eza.hyperglow.root.projection.edgeFor
import com.eza.hyperglow.root.projection.freezeAt
import com.eza.hyperglow.root.projection.isAuthorizedForPresentation
import com.eza.hyperglow.root.projection.pauseLingerRemainingMs
import com.eza.hyperglow.root.render.isSongChangeMetadataPlaceholder
import com.eza.hyperglow.root.render.metadataWidgetHeightDp
import com.eza.hyperglow.root.render.textSizeModeMultiplier
import com.eza.hyperglow.root.surface.PlacementEngine
import com.eza.hyperglow.root.surface.PlacementEnvironment
import com.eza.hyperglow.root.surface.PlacementRect
import com.eza.hyperglow.root.surface.ResolvedPlacement
import com.eza.hyperglow.root.surface.WidgetMeasurement
import kotlin.math.abs
import kotlin.math.roundToInt

internal data class LockscreenSceneRect(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int
) {
    val width: Int get() = right - left
    val height: Int get() = bottom - top
}

internal data class LockscreenVisibilityInputs(
    val featureEnabled: Boolean,
    val supported: Boolean,
    val defaultTheme: Boolean,
    val primaryDisplay: Boolean,
    val keyguardShowing: Boolean,
    val bouncerShowing: Boolean,
    val freshSnapshot: Boolean,
    val usableArea: Boolean
)

internal data class LockscreenNotificationCandidate(
    val className: String,
    val top: Int,
    val bottom: Int = top + 1,
    val left: Int = 0,
    val right: Int = 0
)

internal data class LockscreenNotificationClipBounds(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int
)

internal data class LockscreenNotificationBounds(
    val top: Int,
    val bottom: Int,
    val left: Int = 0,
    val right: Int = 0
)

internal data class LockscreenNotificationGeometry(
    val effectiveBounds: LockscreenNotificationBounds?,
    val cachedBounds: LockscreenNotificationBounds?
)

internal const val TOP_MARGIN_DP = 16f
internal const val MEDIA_CARD_GAP_DP = 12f
internal const val NOTIFICATION_GAP_DP = 8f
internal const val NATIVE_BLUR_RADIUS_DP = 28f
internal const val NOTIFICATION_GEOMETRY_DEAD_BAND_DP = 8f
internal const val BOTTOM_RESERVE_DP = 120f
internal const val MIN_WIDTH_DP = 160f
internal const val MIN_HEIGHT_DP = 72f
internal const val PROGRESS_HEIGHT_DP = 4f
internal const val PROGRESS_GAP_DP = 10f
internal const val PRIMARY_BLOCK_HEIGHT_DP = 80f
internal const val SECONDARY_BLOCK_HEIGHT_DP = 48f
internal const val CARD_HORIZONTAL_PADDING_DP = 16f
internal const val CARD_VERTICAL_PADDING_DP = 16f
internal const val CARD_CORNER_RADIUS_DP = 28f
internal const val LOCKSCREEN_CARD_WIDTH_FRACTION = 0.92f
internal const val MIN_VISIBLE_ALPHA = 0.01f
internal const val MAX_NOTIFICATION_TRACE_CHILDREN = 6
internal const val VISIBILITY_DIAGNOSTIC_INTERVAL_MS = 2_000L
internal const val NOTIFICATION_TRACE_INTERVAL_MS = 1_000L
internal const val REVERSE_ANCHOR_MINIMUM_DELAY_MS = 48L
internal const val REVERSE_ANCHOR_QUIET_PERIOD_MS = 32L
internal const val REVERSE_ANCHOR_FALLBACK_DEADLINE_MS = 240L
internal const val REVERSE_ANCHOR_PROBE_MS = 16L
internal const val LOCKSCREEN_ENTRY_SLIDE_DP = 20f

internal fun lockscreenCardRgb(color: String): Int = when (normalizeCardColor(color)) {
    "charcoal" -> 0xFF1A1A1A.toInt()
    "deep_purple" -> 0xFF2C2740.toInt()
    else -> normalizeCardColor(color).let { token ->
        if (token.matches(Regex("#[0-9a-fA-F]{6}"))) {
            token.substring(1).toLongOrNull(16)?.toInt()?.let { 0xFF000000.toInt() or it } ?: 0xFF000000.toInt()
        } else 0xFF000000.toInt()
    }
}

internal fun lockscreenCardPaintColor(color: String, alpha: Float): Int {
    val rgb = lockscreenCardRgb(color)
    val safeAlpha = alpha.takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: DEFAULT_CARD_ALPHA
    return ((safeAlpha * 255f).roundToInt().coerceIn(0, 255) shl 24) or
        (rgb and 0x00FFFFFF)
}


private val LOCKSCREEN_NOTIFICATION_CONTENT_CLASSES = setOf(
    "ExpandableNotificationRow",
    "MiuiMediaHeaderView",
    "ZenModeView"
)

internal data class LockscreenLayoutResult(
    val rect: LockscreenSceneRect,
    val profile: CompiledSurfaceProfile,
    val progressVisible: Boolean,
    val mediaHeaderOffsetPx: Int = 0,
    val notificationOffsetPx: Int = 0
)

internal fun shouldShowLockscreen(inputs: LockscreenVisibilityInputs): Boolean =
    inputs.featureEnabled &&
        inputs.supported &&
        // Custom lockscreen themes are allowed; clock/notification geometry and usableArea guard placement.
        inputs.primaryDisplay &&
        inputs.keyguardShowing &&
        !inputs.bouncerShowing &&
        inputs.freshSnapshot &&
        inputs.usableArea

internal fun shouldRenderLockscreenSnapshot(
    snapshot: LyricSnapshot?,
    profileEnabled: Boolean,
    transitionFailed: Boolean,
    nowElapsedMs: Long,
    dozeDelegated: Boolean = false
): Boolean = snapshot != null &&
    snapshot.visible &&
    snapshot.isAuthorizedForPresentation() &&
    // In full-screen AOD this surface is the AOD, so the AOD switch decides, not the lockscreen one.
    (if (dozeDelegated) snapshot.aodEnabled else snapshot.lockscreenEnabled) &&
    profileEnabled &&
    !transitionFailed &&
    !snapshot.metadata.startsWith("AOD DEMO") &&
    nowElapsedMs - snapshot.updatedAtElapsedMs <= LYRIC_SNAPSHOT_FRESH_MS

/**
 * The keyguard window gets no draw lock of its own in doze, so frames drawn while the panel is in
 * `DOZE_SUSPEND` never reach it. Same intent as the AOD surface: playing lyrics with keepalive.
 */
internal fun shouldHoldDozeDrawLease(
    dozeDelegated: Boolean,
    visible: Boolean,
    keepAlive: Boolean,
    playbackActive: Boolean
): Boolean = dozeDelegated && visible && keepAlive && playbackActive

/**
 * The reveal fades the card in from alpha 0 on Choreographer. In doze the first Handler tick reads
 * that 0, stops the canvas cadence, and nothing restarts it, so a dozing card appears at once.
 */
internal fun shouldAnimateLockscreenReveal(
    wasVisible: Boolean,
    handoffActive: Boolean,
    dozeDelegated: Boolean
): Boolean = !wasVisible && !handoffActive && !dozeDelegated

internal fun freezeLockscreenSnapshot(
    snapshot: LyricSnapshot,
    nowElapsedMs: Long
): LyricSnapshot = snapshot.freezeAt(nowElapsedMs, keepAliveWhileFrozen = false).copy(
    playbackActive = false,
    pauseRetentionEligible = true
)

internal fun resolveLockscreenMediaSnapshot(
    latest: LyricSnapshot?,
    retained: LyricSnapshot?,
    mediaPlayerPresent: Boolean,
    transitionSourceActive: Boolean = false
): LyricSnapshot? = if (transitionSourceActive) {
    latest?.takeIf { it.visible } ?: retained
} else if (!mediaPlayerPresent) {
    null
} else {
    latest?.takeIf { it.visible } ?: retained
}

internal fun retainedLockscreenSnapshotAfterUpdate(
    incoming: LyricSnapshot,
    lastVisible: LyricSnapshot?,
    retained: LyricSnapshot?,
    anchor: LyricRetentionAnchor?,
    nowElapsedMs: Long,
    pauseLingerMs: Long = 5_000L
): LyricSnapshot? = if (incoming.visible) {
    null
} else if (incoming.pauseRetentionEligible) {
    val pauseAtElapsedMs = anchor.edgeFor(
        pauseRetentionEligible = true,
        fallbackElapsedMs = incoming.updatedAtElapsedMs.coerceIn(0L, nowElapsedMs)
    )
    // Only a card this pause episode already owns may be reused. An ordinary Spotify pause is
    // published as a still-playing transport gap first, so reusing that gap card measured the
    // `After Spotify pauses` window from the gap edge and spent it before the pause existed: a
    // confirmed pause whose gap outlived the configured window dropped the card on the spot.
    val candidate = retained?.takeIf { it.pauseRetentionEligible } ?: lastVisible?.let {
        freezeLockscreenSnapshot(it, pauseAtElapsedMs)
    }
    candidate?.takeIf {
        pauseLingerRemainingMs(it.sampledAtElapsedMs, pauseLingerMs, nowElapsedMs) != null
    }
} else if (incoming.playbackActive) {
    val gapAtElapsedMs = anchor.edgeFor(
        pauseRetentionEligible = false,
        fallbackElapsedMs = nowElapsedMs
    )
    (retained?.takeIf { it.playbackActive } ?: lastVisible?.freezeAt(
        gapAtElapsedMs,
        keepAliveWhileFrozen = false
    )?.copy(playbackActive = true, pauseRetentionEligible = false))
        ?.takeIf { nowElapsedMs - gapAtElapsedMs < PAUSED_AOD_KEEP_ALIVE_MS }
} else {
    null
}

/**
 * The remaining `After Spotify pauses` window for a retained card, or null when that clock does not
 * govern it at all.
 *
 * A still-playing hidden edge is a transport gap, not a pause. Its card is bounded by the gap's own
 * 30-second bound inside [retainedLockscreenSnapshotAfterUpdate], so arming this clock against it
 * retired the previous track's line a few seconds into an ordinary song change.
 */
internal fun lockscreenPauseLingerRemainingMs(
    retained: LyricSnapshot?,
    pauseLingerMs: Long,
    nowElapsedMs: Long
): Long? = retained
    ?.takeIf { it.pauseRetentionEligible }
    ?.let { pauseLingerRemainingMs(it.sampledAtElapsedMs, pauseLingerMs, nowElapsedMs) }

internal fun shouldKeepLockscreenAwake(
    enabled: Boolean,
    visible: Boolean,
    bouncerShowing: Boolean,
    mediaPlayerPresent: Boolean,
    playbackSpeed: Float
): Boolean = enabled && visible && !bouncerShowing && mediaPlayerPresent && playbackSpeed > 0f

internal fun isLockscreenNotificationContentClass(className: String): Boolean =
    className.substringAfterLast('.') in LOCKSCREEN_NOTIFICATION_CONTENT_CLASSES

internal fun shouldUseLockscreenNotificationGeometry(
    hasNotification: Boolean,
    stackShown: Boolean
): Boolean = hasNotification && stackShown

internal fun shouldIncludeLockscreenNotificationChild(
    visibility: Int,
    alpha: Float,
    linkageActive: Boolean
): Boolean = visibility != View.GONE &&
    (linkageActive || visibility == View.VISIBLE && alpha > MIN_VISIBLE_ALPHA)

internal fun lockscreenNotificationCandidateFromLayout(
    className: String,
    stackLeft: Int,
    stackTop: Int,
    childX: Float,
    childY: Float,
    layoutWidth: Int,
    layoutHeight: Int,
    actualHeight: Int,
    clipTopAmount: Int,
    clipBottomAmount: Int,
    clipBounds: LockscreenNotificationClipBounds?
): LockscreenNotificationCandidate? {
    val effectiveHeight = actualHeight.takeIf { it > 0 } ?: layoutHeight
    if (layoutWidth <= 0 || effectiveHeight <= 0) return null
    val visibleLeft = maxOf(0, clipBounds?.left ?: 0).coerceAtMost(layoutWidth)
    val visibleRight = minOf(layoutWidth, clipBounds?.right ?: layoutWidth)
        .coerceAtLeast(visibleLeft)
    val visibleTop = maxOf(clipTopAmount.coerceAtLeast(0), clipBounds?.top ?: 0)
        .coerceAtMost(effectiveHeight)
    val visibleBottom = minOf(
        effectiveHeight - clipBottomAmount.coerceAtLeast(0),
        clipBounds?.bottom ?: effectiveHeight
    ).coerceIn(visibleTop, effectiveHeight)
    if (visibleRight <= visibleLeft || visibleBottom <= visibleTop) return null
    val childLeft = stackLeft + childX.roundToInt()
    val childTop = stackTop + childY.roundToInt()
    return LockscreenNotificationCandidate(
        className = className,
        top = childTop + visibleTop,
        bottom = childTop + visibleBottom,
        left = childLeft + visibleLeft,
        right = childLeft + visibleRight
    )
}

internal fun topmostLockscreenNotificationTop(
    candidates: List<LockscreenNotificationCandidate>,
    hostHeight: Int
): Int? = lockscreenNotificationBounds(candidates, hostHeight)?.top

internal fun lockscreenNotificationBounds(
    candidates: List<LockscreenNotificationCandidate>,
    hostHeight: Int
): LockscreenNotificationBounds? {
    val visible = candidates.asSequence()
        .filter { isLockscreenNotificationContentClass(it.className) }
        .mapNotNull {
            val top = it.top.coerceIn(0, hostHeight)
            val bottom = it.bottom.coerceIn(0, hostHeight)
            if (bottom > top) {
                LockscreenNotificationBounds(top, bottom, it.left, it.right)
            } else {
                null
            }
        }
        .toList()
    if (visible.isEmpty()) return null
    return LockscreenNotificationBounds(
        visible.minOf { it.top },
        visible.maxOf { it.bottom },
        visible.map { it.left }.filter { it > 0 }.minOrNull() ?: 0,
        visible.map { it.right }.filter { it > 0 }.maxOrNull() ?: 0
    )
}

internal fun stabilizeNotificationBounds(
    current: LockscreenNotificationBounds?,
    lastApplied: LockscreenNotificationBounds?,
    deadBandPx: Int
): LockscreenNotificationBounds? {
    if (current == null) return null
    val last = lastApplied ?: return current
    val topDrift = abs(current.top - last.top)
    val bottomDrift = abs(current.bottom - last.bottom)
    return if (topDrift < deadBandPx && bottomDrift < deadBandPx) last else current
}

internal fun resolveLockscreenNotificationGeometry(
    hasNotification: Boolean,
    current: LockscreenNotificationBounds?,
    lastValid: LockscreenNotificationBounds?,
    hostHeight: Int
): LockscreenNotificationGeometry {
    if (!hasNotification) return LockscreenNotificationGeometry(null, null)
    val retained = current ?: lastValid
    return LockscreenNotificationGeometry(
        effectiveBounds = retained ?: LockscreenNotificationBounds(0, hostHeight),
        cachedBounds = retained
    )
}

internal fun largestLockscreenFreeRegion(
    rootWidth: Int,
    rootHeight: Int,
    clockBottom: Int,
    margin: Int,
    bottomReserve: Int,
    notificationBounds: LockscreenNotificationBounds?
): PlacementRect {
    val safeTop = (clockBottom + margin).coerceIn(0, rootHeight)
    val safeBottom = (rootHeight - bottomReserve).coerceIn(safeTop, rootHeight)
    if (notificationBounds == null) {
        return PlacementRect(0f, safeTop.toFloat(), rootWidth.toFloat(), safeBottom.toFloat())
    }
    val above = PlacementRect(
        0f,
        safeTop.toFloat(),
        rootWidth.toFloat(),
        (notificationBounds.top - margin).coerceIn(safeTop, safeBottom).toFloat()
    )
    val below = PlacementRect(
        0f,
        (notificationBounds.bottom + margin).coerceIn(safeTop, safeBottom).toFloat(),
        rootWidth.toFloat(),
        safeBottom.toFloat()
    )
    return if (below.height > above.height) below else above
}

internal data class AboveMediaRegionPlan(
    val regions: List<PlacementRect>,
    val notificationAdjusted: Boolean
)

/**
 * Splits `[clockBottom + topMargin, mediaCardTop - mediaCardGap]` around real measured
 * notification bounds so `above_media` lyrics avoid being covered by notifications.
 */
internal fun planAboveMediaRegions(
    rootWidth: Int,
    clockBottom: Int,
    topMargin: Int,
    mediaCardTop: Int,
    mediaCardGap: Int,
    notificationGap: Int,
    notificationBounds: LockscreenNotificationBounds?
): AboveMediaRegionPlan {
    val top = clockBottom + topMargin
    val bottom = mediaCardTop - mediaCardGap
    if (bottom <= top) return AboveMediaRegionPlan(emptyList(), false)
    val full = PlacementRect(0f, top.toFloat(), rootWidth.toFloat(), bottom.toFloat())
    val bounds = notificationBounds?.takeIf { it.right > it.left }
        ?: return AboveMediaRegionPlan(listOf(full), false)
    if (bounds.bottom <= top || bounds.top >= bottom) {
        return AboveMediaRegionPlan(listOf(full), false)
    }
    val regions = buildList {
        val belowNotificationTop = maxOf(top, bounds.bottom + notificationGap)
        if (belowNotificationTop < bottom) {
            add(
                PlacementRect(
                    0f,
                    belowNotificationTop.toFloat(),
                    rootWidth.toFloat(),
                    bottom.toFloat()
                )
            )
        }
        val aboveNotificationBottom = minOf(bottom, bounds.top - notificationGap)
        if (top < aboveNotificationBottom) {
            add(
                PlacementRect(
                    0f,
                    top.toFloat(),
                    rootWidth.toFloat(),
                    aboveNotificationBottom.toFloat()
                )
            )
        }
    }
    return AboveMediaRegionPlan(regions, true)
}

/**
 * Fallback placement band below the media card / notification block when notifications squeeze
 * the `above_media` area below the minimum lyric height.
 */
internal fun belowMediaFallbackRegion(
    rootWidth: Int,
    rootHeight: Int,
    mediaCardTop: Int,
    mediaCardBottom: Int?,
    notificationGap: Int,
    bottomReserve: Int,
    notificationBounds: LockscreenNotificationBounds?
): PlacementRect? {
    val measuredBottom = notificationBounds
        ?.takeIf { it.right > it.left && it.bottom > mediaCardTop }
        ?.bottom
    val contentBottom = mediaCardBottom ?: measuredBottom ?: return null
    val top = (maxOf(contentBottom, measuredBottom ?: contentBottom) + notificationGap)
        .coerceIn(0, rootHeight)
    val bottom = (rootHeight - bottomReserve).coerceIn(top, rootHeight)
    if (bottom <= top) return null
    return PlacementRect(0f, top.toFloat(), rootWidth.toFloat(), bottom.toFloat())
}

internal fun lockscreenCardRegionAfterNotifications(
    rootWidth: Int,
    rootHeight: Int,
    clockBottom: Int,
    topMargin: Int,
    notificationGap: Int,
    bottomReserve: Int,
    notificationBounds: LockscreenNotificationBounds?
): PlacementRect {
    val safeTop = (clockBottom + topMargin).coerceIn(0, rootHeight)
    val safeBottom = (rootHeight - bottomReserve).coerceIn(safeTop, rootHeight)
    val contentTop = notificationBounds?.bottom?.plus(notificationGap)
        ?.coerceIn(safeTop, safeBottom)
        ?: safeTop
    return PlacementRect(
        0f,
        contentTop.toFloat(),
        rootWidth.toFloat(),
        safeBottom.toFloat()
    )
}

internal fun estimatedLockscreenSceneHeight(
    profile: CompiledSurfaceProfile,
    density: Float,
    fontScale: Float = 1f,
    snapshot: LyricSnapshot? = null
): Float {
    // Song intros wrap without the lyric line cap.
    if (snapshot != null && isSongChangeMetadataPlaceholder(
            snapshot.original, snapshot.metadata, snapshot.lineStartMs, snapshot.lineEndMs,
            snapshot.words.any { it.endMs > it.startMs }
        )
    ) return Float.POSITIVE_INFINITY
    val textScale = textSizeModeMultiplier(profile.textSize, profile.textSizeCustom) *
        fontScale.coerceIn(0.8f, 1.5f)
    val secondaryRows = when (profile.secondaryMode) {
        "Both" -> 2
        "Transliteration", "Translation" -> 1
        else -> 0
    }
    val metadataHeight = if (profile.metadataVisible &&
        profile.widgets.any { it.type == "metadata" }
    ) metadataWidgetHeightDp(profile.metadataSizePercent) else 0f
    val progressHeight = if (profile.widgets.any { it.type == "media_progress" }) {
        PROGRESS_HEIGHT_DP + PROGRESS_GAP_DP
    } else {
        0f
    }
    val cardPadding = if (profile.backgroundStyle == "card") 24f else 0f
    val primaryBlockHeight = if (profile.lyricLineLimit == 0) {
        Float.POSITIVE_INFINITY
    } else {
        PRIMARY_BLOCK_HEIGHT_DP * profile.lyricLineLimit.coerceIn(1, 5) / 3f
    }
    return (primaryBlockHeight * textScale +
        SECONDARY_BLOCK_HEIGHT_DP * secondaryRows * textScale.coerceAtMost(1.25f) +
        metadataHeight + progressHeight + cardPadding) * density
}

/**
 * How far the media card moves up to make room for lyrics. It is sized for ordinary lyric lines and
 * takes no snapshot on purpose: a song intro is laid out taller, and sizing the shift for it moved
 * the card, and the skip button on it, away and back on every song change.
 */
internal fun lockscreenMediaCardShift(
    profile: CompiledSurfaceProfile,
    hostHeight: Int,
    density: Float,
    fontScale: Float,
    mediaCardTop: Int,
    lyricTop: Int,
    mediaCardGap: Int
): Int {
    val lyricHeight = minOf(
        hostHeight * profile.maxHeightFraction,
        estimatedLockscreenSceneHeight(profile, density, fontScale)
    ).roundToInt().coerceAtLeast((MIN_HEIGHT_DP * density).roundToInt())
    val room = mediaCardTop - lyricTop
    // Below the card, lyrics take the place the card leaves. Above it they need their own room.
    val available = if (profile.anchor == "above_media") room - mediaCardGap - lyricHeight else room
    return minOf(lyricHeight + mediaCardGap, available.coerceAtLeast(0))
}

/**
 * Whether a refresh has anything to lay out, reveal, or take down. Keyguard layout passes, lyric
 * lines, and heartbeats all request one, also while lock screen lyrics are off or nothing plays, and
 * each pass measures the clock and every notification row through reflection.
 */
internal fun needsLockscreenSceneRefresh(
    snapshotEligible: Boolean,
    surfaceHidden: Boolean,
    reverseAnchorPending: Boolean,
    traceEnabled: Boolean
): Boolean = snapshotEligible || !surfaceHidden || reverseAnchorPending || traceEnabled

/**
 * Minimum outer height for a song-change intro kept at lyric height (Below media player),
 * preserving [MIN_HEIGHT_DP] of inner lyric canvas after card vertical insets and any progress bar
 * so long wrapped titles do not shrink to unreadable sizes or clip at lyric line limits 1 and 2.
 */
internal fun minimumLockscreenIntroSceneHeight(
    profile: CompiledSurfaceProfile,
    density: Float,
    progressHeightWithGap: Float
): Float {
    val cardVerticalInset = if (profile.backgroundStyle == "card") {
        CARD_VERTICAL_PADDING_DP * 2f
    } else {
        0f
    }
    return (MIN_HEIGHT_DP + cardVerticalInset) * density + progressHeightWithGap
}

internal fun resolveLockscreenScenePlacement(
    profile: CompiledSurfaceProfile,
    freeRegion: PlacementRect,
    hostHeight: Int,
    density: Float,
    fontScale: Float,
    snapshot: LyricSnapshot?,
    introKeepsLyricHeight: Boolean = false
): ResolvedPlacement {
    val isCredit = snapshot?.textSizeMode == "credit"
    val isIntro = snapshot != null && isSongChangeMetadataPlaceholder(
        snapshot.original,
        snapshot.metadata,
        snapshot.lineStartMs,
        snapshot.lineEndMs,
        snapshot.words.any { it.endMs > it.startMs }
    )
    val widgets = if (isCredit) profile.widgets.filterNot { it.type == "metadata" }
    else profile.widgets
    val metadataHeight = if (profile.metadataVisible &&
        widgets.any { it.type == "metadata" }
    ) metadataWidgetHeightDp(profile.metadataSizePercent) * density else 0f
    val progressHeightWithGap = if (widgets.any { it.type == "media_progress" }) {
        (PROGRESS_HEIGHT_DP + PROGRESS_GAP_DP) * density
    } else {
        0f
    }
    val estimatedHeight = estimatedLockscreenSceneHeight(
        profile, density, fontScale, snapshot.takeUnless { introKeepsLyricHeight }
    )
    val boundedEstimate = if (introKeepsLyricHeight && isIntro) {
        maxOf(
            estimatedHeight,
            minimumLockscreenIntroSceneHeight(profile, density, progressHeightWithGap)
        )
    } else {
        estimatedHeight
    }
    val desiredHeight = if (isCredit) freeRegion.height else minOf(
        hostHeight * profile.maxHeightFraction,
        boundedEstimate
    )
    val measurements = widgets.mapNotNull { widget ->
        when (widget.type) {
            "lyrics" -> WidgetMeasurement(
                widget,
                (desiredHeight - metadataHeight - progressHeightWithGap)
                    .coerceAtLeast(MIN_HEIGHT_DP * density)
            )
            "metadata" -> WidgetMeasurement(widget, metadataHeight)
            "media_progress" -> WidgetMeasurement(widget, progressHeightWithGap)
            else -> null
        }
    }
    val placementWidthFraction = if (profile.backgroundStyle == "card") {
        maxOf(profile.widthFraction, LOCKSCREEN_CARD_WIDTH_FRACTION)
    } else {
        profile.widthFraction
    }
    val placementProfile = profile.copy(
        anchor = if (profile.collisionPolicy == "avoid") "below_stock_clock" else profile.anchor,
        maxHeightFraction = if (isCredit || profile.collisionPolicy == "avoid") 1f
        else profile.maxHeightFraction,
        widthFraction = placementWidthFraction
    )
    return PlacementEngine.resolve(
        placementProfile,
        PlacementEnvironment(
            safeCanvas = freeRegion,
            stockClockBottom = freeRegion.top,
            bottomReserveTop = freeRegion.bottom
        ),
        measurements,
        minimumLyricHeight = MIN_HEIGHT_DP * density
    )
}

internal fun validLockscreenClockBottomCandidate(candidate: Int, hostHeight: Int): Int =
    if (hostHeight > 1 && candidate in 1 until hostHeight) candidate else 0

internal fun maximumLockscreenClockBottom(hostHeight: Int, candidates: List<Int>): Int =
    candidates.maxOrNull()?.coerceIn(0, hostHeight) ?: 0

internal fun preferredLockscreenClockBottom(
    hostHeight: Int,
    preferred: Int,
    fallbacks: List<Int>
): Int = preferred.takeIf { it > 0 }?.coerceIn(0, hostHeight)
    ?: maximumLockscreenClockBottom(hostHeight, fallbacks)

internal fun frameLayoutGeometryChanged(
    currentWidth: Int,
    currentHeight: Int,
    currentLeft: Int,
    currentTop: Int,
    width: Int,
    height: Int,
    left: Int,
    top: Int
): Boolean = currentWidth != width || currentHeight != height ||
    currentLeft != left || currentTop != top

internal class LockscreenAnchorStabilityGate(
    private val minimumDelayMs: Long,
    private val quietPeriodMs: Long,
    private val fallbackDeadlineMs: Long
) {
    private var startedAt = Long.MIN_VALUE
    private var changedAt = Long.MIN_VALUE
    private var candidate: LockscreenSceneRect? = null
    private var expected: LockscreenSceneRect? = null

    fun start(nowElapsedMs: Long, expectedRect: LockscreenSceneRect?) {
        startedAt = nowElapsedMs
        changedAt = nowElapsedMs
        candidate = null
        expected = expectedRect
    }

    fun observe(rect: LockscreenSceneRect, nowElapsedMs: Long): Boolean {
        val elapsed = nowElapsedMs - startedAt
        if (elapsed < minimumDelayMs) return false
        expected?.let {
            if (rect == it) return true
            if (elapsed < fallbackDeadlineMs) return false
        }
        if (candidate != rect) {
            candidate = rect
            changedAt = nowElapsedMs
        }
        return nowElapsedMs - changedAt >= quietPeriodMs || elapsed >= fallbackDeadlineMs
    }

    fun clear() {
        startedAt = Long.MIN_VALUE
        changedAt = Long.MIN_VALUE
        candidate = null
        expected = null
    }
}

internal class LockscreenSettledRectTracker(
    private val quietPeriodMs: Long
) {
    private var candidate: LockscreenSceneRect? = null
    private var changedAt = Long.MIN_VALUE
    private var settled: LockscreenSceneRect? = null

    fun observe(rect: LockscreenSceneRect, nowElapsedMs: Long) {
        if (candidate != rect) {
            candidate = rect
            changedAt = nowElapsedMs
            return
        }
        promote(nowElapsedMs)
    }

    fun settledRect(nowElapsedMs: Long): LockscreenSceneRect? {
        promote(nowElapsedMs)
        return settled
    }

    fun clear() {
        candidate = null
        changedAt = Long.MIN_VALUE
        settled = null
    }

    private fun promote(nowElapsedMs: Long) {
        val current = candidate ?: return
        if (nowElapsedMs - changedAt >= quietPeriodMs) settled = current
    }
}

internal fun calculateLockscreenSceneRect(
    rootWidth: Int,
    rootHeight: Int,
    clockBottom: Int,
    topMargin: Int,
    bottomReserve: Int,
    desiredWidth: Int,
    notificationTop: Int? = null,
    anchor: String = "below_stock_clock",
    verticalBias: Float = 0.5f,
    maximumHeight: Int? = null
): LockscreenSceneRect {
    val width = desiredWidth.coerceIn(0, rootWidth.coerceAtLeast(0))
    val left = ((rootWidth - width) / 2).coerceAtLeast(0)
    val safeTop = (clockBottom + topMargin).coerceIn(0, rootHeight.coerceAtLeast(0))
    val normalBottom = (rootHeight - bottomReserve).coerceAtLeast(0)
    val collisionBottom = notificationTop?.minus(topMargin) ?: normalBottom
    val safeBottom = minOf(normalBottom, collisionBottom).coerceAtLeast(safeTop)
    val availableHeight = safeBottom - safeTop
    val height = (maximumHeight ?: availableHeight).coerceIn(0, availableHeight)
    val top = when (anchor) {
        "screen_center" -> safeTop + (availableHeight - height) / 2
        "screen_bottom_safe" -> safeBottom - height
        "custom_vertical_bias" -> safeTop +
            ((availableHeight - height) * verticalBias.coerceIn(0f, 1f)).roundToInt()
        else -> safeTop
    }
    val bottom = top + height
    return LockscreenSceneRect(left, top, left + width, bottom)
}

internal fun shouldReuseLockscreenHost(
    currentHost: Any?,
    candidateHost: Any?,
    surfaceAttached: Boolean
): Boolean = currentHost === candidateHost && surfaceAttached

internal class LatestFrameRequestGate {
    private var pending = false

    fun request(): Boolean {
        if (pending) return false
        pending = true
        return true
    }

    fun consume(): Boolean {
        if (!pending) return false
        pending = false
        return true
    }

    fun cancel() {
        pending = false
    }
}

/**
 * Coalesces refreshes onto the next frame, or onto the Handler while dozing. HyperOS throttles the
 * Choreographer in doze, so a frame requested just before the dim edge may never run; [refreshNow]
 * withdraws it, or its pending gate would swallow every later request.
 */
internal class LockscreenRefreshScheduler(
    private val postFrame: (Runnable) -> Boolean,
    private val postHandler: (Runnable) -> Unit,
    private val cancelPosted: (Runnable) -> Unit,
    private val refresh: () -> Unit
) {
    private val gate = LatestFrameRequestGate()
    private val pass = Runnable { if (gate.consume()) refresh() }

    fun request(dozing: Boolean) {
        if (!gate.request()) return
        if (dozing || !postFrame(pass)) postHandler(pass)
    }

    fun refreshNow() {
        cancel()
        refresh()
    }

    fun cancel() {
        cancelPosted(pass)
        gate.cancel()
    }
}

internal class LockscreenMotionChangeTracker {
    private var fingerprint: Long? = null

    fun update(next: Long): Boolean {
        val previous = fingerprint
        fingerprint = next
        return previous != null && previous != next
    }

    fun clear() {
        fingerprint = null
    }
}
