package com.eza.hyperglow.root.aod

internal const val FULLSCREEN_BURN_IN_MAX_SHIFT_PX = 8
internal const val FULLSCREEN_BURN_IN_DEFAULT_INTERVAL_MS = 60_000L
internal const val FULLSCREEN_BURN_IN_MIN_INTERVAL_MS = 30_000L
internal const val FULLSCREEN_BURN_IN_MAX_INTERVAL_MS = 300_000L

internal data class FullscreenBurnInOffset(
    val dxPx: Int,
    val dyPx: Int
) {
    companion object {
        val ZERO = FullscreenBurnInOffset(0, 0)
    }
}

internal data class FullscreenBurnInBounds(
    val overlayWidth: Int,
    val overlayHeight: Int,
    val slackLeftPx: Int,
    val slackTopPx: Int,
    val slackRightPx: Int,
    val slackBottomPx: Int
)

/**
 * Deterministic closed orbit within [-8, +8] px on both axes.
 * Consecutive steps differ by at least 4 px so thick lyric strokes do not rest on the same OLED
 * subpixels. A scene applies its step before it becomes visible, so a reveal never jumps.
 */
private val FULLSCREEN_BURN_IN_PATTERN: List<FullscreenBurnInOffset> = listOf(
    FullscreenBurnInOffset(0, 0),
    FullscreenBurnInOffset(4, -4),
    FullscreenBurnInOffset(8, 0),
    FullscreenBurnInOffset(4, 4),
    FullscreenBurnInOffset(0, 8),
    FullscreenBurnInOffset(-4, 4),
    FullscreenBurnInOffset(-8, 0),
    FullscreenBurnInOffset(-4, -4),
    FullscreenBurnInOffset(0, -8),
    FullscreenBurnInOffset(6, -6),
    FullscreenBurnInOffset(6, 6),
    FullscreenBurnInOffset(-6, 6),
    FullscreenBurnInOffset(-6, -6)
)

internal fun fullscreenBurnInStepCount(): Int = FULLSCREEN_BURN_IN_PATTERN.size

internal fun resolveFullscreenBurnInIntervalMs(configuredIntervalMs: Long): Long =
    if (configuredIntervalMs <= 0L) {
        FULLSCREEN_BURN_IN_DEFAULT_INTERVAL_MS
    } else {
        configuredIntervalMs.coerceIn(
            FULLSCREEN_BURN_IN_MIN_INTERVAL_MS,
            FULLSCREEN_BURN_IN_MAX_INTERVAL_MS
        )
    }

internal fun shouldRunFullscreenBurnIn(
    suppressStockAodContent: Boolean,
    stockContentHidden: Boolean,
    surfaceAttached: Boolean,
    renderable: Boolean
): Boolean = suppressStockAodContent && stockContentHidden && surfaceAttached && renderable

/**
 * Computes physical screen-axis slack available inside the overlay root without letting any
 * drawn content cross `[0, overlayWidth] x [0, overlayHeight]`.
 *
 * In side landscape orientations (90° / 270°), logical X maps onto physical Y and logical Y maps
 * onto physical X.
 */
internal fun computeFullscreenBurnInBounds(
    overlayWidth: Int,
    overlayHeight: Int,
    surfacePadLeftPx: Int,
    surfacePadRightPx: Int,
    logicalPadXPx: Int,
    logicalPadYPx: Int,
    isSideOrientation: Boolean
): FullscreenBurnInBounds {
    val safePadLeft = surfacePadLeftPx.coerceAtLeast(0)
    val safePadRight = surfacePadRightPx.coerceAtLeast(0)
    val safeLogicalX = logicalPadXPx.coerceAtLeast(0)
    val safeLogicalY = logicalPadYPx.coerceAtLeast(0)
    val slackLeft: Int
    val slackRight: Int
    val slackTop: Int
    val slackBottom: Int
    if (isSideOrientation) {
        slackLeft = safePadLeft + safeLogicalY
        slackRight = safePadRight + safeLogicalY
        slackTop = safeLogicalX
        slackBottom = safeLogicalX
    } else {
        slackLeft = safePadLeft + safeLogicalX
        slackRight = safePadRight + safeLogicalX
        slackTop = safeLogicalY
        slackBottom = safeLogicalY
    }
    return FullscreenBurnInBounds(
        overlayWidth = overlayWidth.coerceAtLeast(0),
        overlayHeight = overlayHeight.coerceAtLeast(0),
        slackLeftPx = slackLeft,
        slackTopPx = slackTop,
        slackRightPx = slackRight,
        slackBottomPx = slackBottom
    )
}

internal fun fullscreenBurnInOffsetForStep(
    step: Int,
    bounds: FullscreenBurnInBounds,
    maxShiftPx: Int = FULLSCREEN_BURN_IN_MAX_SHIFT_PX
): FullscreenBurnInOffset {
    if (bounds.overlayWidth <= 0 || bounds.overlayHeight <= 0 || maxShiftPx <= 0) {
        return FullscreenBurnInOffset.ZERO
    }
    val index = Math.floorMod(step, FULLSCREEN_BURN_IN_PATTERN.size)
    val raw = FULLSCREEN_BURN_IN_PATTERN[index]
    val minX = -minOf(maxShiftPx, bounds.slackLeftPx.coerceAtLeast(0))
    val maxX = minOf(maxShiftPx, bounds.slackRightPx.coerceAtLeast(0))
    val minY = -minOf(maxShiftPx, bounds.slackTopPx.coerceAtLeast(0))
    val maxY = minOf(maxShiftPx, bounds.slackBottomPx.coerceAtLeast(0))
    return FullscreenBurnInOffset(
        dxPx = raw.dxPx.coerceIn(minX, maxX),
        dyPx = raw.dyPx.coerceIn(minY, maxY)
    )
}
