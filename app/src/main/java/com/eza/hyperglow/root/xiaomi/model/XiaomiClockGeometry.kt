package com.eza.hyperglow.root.xiaomi.model

import com.eza.hyperglow.root.aod.AodRenderedClockBounds
import com.eza.hyperglow.root.aod.AodStockReserve
import com.eza.hyperglow.root.surface.PlacementRect
import kotlin.math.roundToInt

internal enum class AodSceneZone {
    STOCK,
    CLOCK_TOP,
    CLOCK_BOTTOM
}

internal data class AodClockGeometry(
    val mode: Int,
    val baseTranslationY: Float,
    val translationYStep: Float,
    val viewTop: Int,
    val viewHeight: Int,
    val translationXStep: Int = 0
)

internal data class AodClockZoneBounds(
    val topTranslationY: Float,
    val bottomTranslationY: Float,
    val topContentTop: Int,
    val topContentBottom: Int,
    val bottomContentTop: Int,
    val bottomContentBottom: Int
) {
    fun contentTop(zone: AodSceneZone, fallback: Int): Int = when (zone) {
        AodSceneZone.CLOCK_TOP -> topContentTop
        AodSceneZone.CLOCK_BOTTOM -> bottomContentTop
        AodSceneZone.STOCK -> fallback
    }

    fun contentBottom(zone: AodSceneZone, fallback: Int): Int = when (zone) {
        AodSceneZone.CLOCK_TOP -> topContentBottom
        AodSceneZone.CLOCK_BOTTOM -> bottomContentBottom
        AodSceneZone.STOCK -> fallback
    }
}

internal data class AodClockPlacementDecision(
    val requestedTranslationX: Int,
    val requestedTranslationY: Float,
    val appliedTranslationX: Int,
    val appliedTranslationY: Float,
    val clockTop: Int,
    val clockBottom: Int,
    val lyricTopSafe: Int,
    val zone: AodSceneZone,
    val zoneChanged: Boolean,
    val overridden: Boolean
)

internal data class AodBurnInPatternSlot(
    val zone: AodSceneZone,
    val horizontalStep: Int
)

internal data class AodNaturalTranslation(
    val x: Int,
    val y: Float
)

internal fun naturalAodTranslation(
    geometry: AodClockGeometry,
    moveCurrent: Int
): AodNaturalTranslation? {
    if (!geometry.baseTranslationY.isFinite() ||
        !geometry.translationYStep.isFinite() ||
        geometry.translationYStep <= 0f ||
        geometry.viewHeight <= 0
    ) return null
    val halfStep = moveCurrent / 2
    val verticalStep: Int
    val horizontalStep: Int
    when (geometry.mode) {
        0 -> {
            horizontalStep = halfStep % 3 - 1
            verticalStep = halfStep / 3
        }
        2, 3 -> {
            horizontalStep = 0
            verticalStep = halfStep
        }
        else -> return null
    }
    return AodNaturalTranslation(
        x = geometry.translationXStep * horizontalStep,
        y = geometry.baseTranslationY +
            geometry.translationYStep * verticalStep - geometry.viewTop
    )
}

internal fun aodBurnInPatternSlots(pattern: String): List<AodBurnInPatternSlot> = when (pattern) {
    "static_top" -> listOf(
        AodBurnInPatternSlot(AodSceneZone.CLOCK_TOP, 0)
    )
    "static_bottom" -> listOf(
        AodBurnInPatternSlot(AodSceneZone.CLOCK_BOTTOM, 0)
    )
    "vertical_swap" -> listOf(
        AodBurnInPatternSlot(AodSceneZone.CLOCK_BOTTOM, 0),
        AodBurnInPatternSlot(AodSceneZone.CLOCK_TOP, 0)
    )
    "four_corner" -> listOf(
        AodBurnInPatternSlot(AodSceneZone.CLOCK_BOTTOM, 1),
        AodBurnInPatternSlot(AodSceneZone.CLOCK_TOP, -1),
        AodBurnInPatternSlot(AodSceneZone.CLOCK_BOTTOM, -1),
        AodBurnInPatternSlot(AodSceneZone.CLOCK_TOP, 1)
    )
    else -> listOf(
        AodBurnInPatternSlot(AodSceneZone.CLOCK_BOTTOM, 1),
        AodBurnInPatternSlot(AodSceneZone.CLOCK_TOP, -1),
        AodBurnInPatternSlot(AodSceneZone.CLOCK_BOTTOM, 0),
        AodBurnInPatternSlot(AodSceneZone.CLOCK_TOP, 1),
        AodBurnInPatternSlot(AodSceneZone.CLOCK_BOTTOM, -1),
        AodBurnInPatternSlot(AodSceneZone.CLOCK_TOP, 0)
    )
}

internal fun managedAodPatternRepeats(pattern: String): Boolean =
    pattern != "static_top" && pattern != "static_bottom"

internal fun aodStockClockReserve(
    zone: AodSceneZone,
    rootHeight: Int,
    clockTop: Int,
    clockBottom: Int,
    stockContentHidden: Boolean
): AodStockReserve {
    if (stockContentHidden || rootHeight <= 0) return AodStockReserve(0, 0)
    val height = rootHeight.coerceAtLeast(0)
    return if (zone == AodSceneZone.CLOCK_TOP) {
        AodStockReserve(clockBottom.coerceIn(0, height), 0)
    } else {
        AodStockReserve(0, (height - clockTop).coerceIn(0, height))
    }
}

internal fun managedAodPlacementChanged(
    previous: AodClockPlacementDecision,
    next: AodClockPlacementDecision
): Boolean = previous.appliedTranslationX != next.appliedTranslationX ||
    previous.appliedTranslationY != next.appliedTranslationY ||
    previous.clockTop != next.clockTop ||
    previous.clockBottom != next.clockBottom ||
    previous.lyricTopSafe != next.lyricTopSafe ||
    previous.zone != next.zone

internal fun managedAodClockDecision(
    pattern: String,
    step: Int,
    requestedTranslationX: Int,
    requestedTranslationY: Float,
    geometry: AodClockGeometry
): AodClockPlacementDecision? {
    val bounds = resolveAodClockZoneBounds(geometry) ?: return null
    val slots = aodBurnInPatternSlots(pattern)
    val slot = slots[Math.floorMod(step, slots.size)]
    val appliedY = when (slot.zone) {
        AodSceneZone.CLOCK_TOP -> bounds.topTranslationY
        AodSceneZone.CLOCK_BOTTOM -> bounds.bottomTranslationY
        AodSceneZone.STOCK -> requestedTranslationY
    }
    val requestedTop = (requestedTranslationY + geometry.viewTop).toInt()
    val requestedBottom = requestedTop + geometry.viewHeight
    return AodClockPlacementDecision(
        requestedTranslationX = requestedTranslationX,
        requestedTranslationY = requestedTranslationY,
        appliedTranslationX = geometry.translationXStep * slot.horizontalStep,
        appliedTranslationY = appliedY,
        clockTop = bounds.contentTop(slot.zone, requestedTop),
        clockBottom = bounds.contentBottom(slot.zone, requestedBottom),
        lyricTopSafe = bounds.topContentTop.coerceAtLeast(0),
        zone = slot.zone,
        zoneChanged = true,
        overridden = true
    )
}

internal fun resolveAodClockZoneBounds(geometry: AodClockGeometry): AodClockZoneBounds? {
    if (geometry.mode !in CONTROLLED_AOD_MODES ||
        !geometry.baseTranslationY.isFinite() ||
        !geometry.translationYStep.isFinite() ||
        geometry.translationYStep <= 0f ||
        geometry.viewHeight <= 0
    ) return null
    val topTranslation = geometry.baseTranslationY - geometry.viewTop
    val bottomTranslation = topTranslation + geometry.translationYStep * VERTICAL_ZONE_STEPS
    if (!topTranslation.isFinite() || !bottomTranslation.isFinite() ||
        bottomTranslation <= topTranslation
    ) return null
    val topContentTop = (topTranslation + geometry.viewTop).toInt()
    val bottomContentTop = (bottomTranslation + geometry.viewTop).toInt()
    return AodClockZoneBounds(
        topTranslationY = topTranslation,
        bottomTranslationY = bottomTranslation,
        topContentTop = topContentTop,
        topContentBottom = topContentTop + geometry.viewHeight,
        bottomContentTop = bottomContentTop,
        bottomContentBottom = bottomContentTop + geometry.viewHeight
    )
}

internal fun resolveRenderedAodSceneZone(
    managedZone: AodSceneZone,
    renderedBounds: AodRenderedClockBounds?,
    rootHeight: Int,
    margin: Int
): AodSceneZone {
    if (managedZone == AodSceneZone.STOCK || renderedBounds == null ||
        renderedBounds.height <= 0 || rootHeight <= 0
    ) return managedZone
    val freeAbove = (renderedBounds.top - margin).coerceAtLeast(0)
    val freeBelow = (rootHeight - renderedBounds.bottom - margin).coerceAtLeast(0)
    return when {
        freeAbove > freeBelow -> AodSceneZone.CLOCK_BOTTOM
        freeBelow > freeAbove -> AodSceneZone.CLOCK_TOP
        else -> managedZone
    }
}

internal fun resolvedAodClockBounds(
    renderedBounds: AodRenderedClockBounds?,
    controlledTop: Int?,
    controlledBottom: Int?,
    measuredTop: Int,
    measuredBottom: Int,
    exactPhysicalBounds: AodRenderedClockBounds? = null,
    rememberedPhysicalBounds: AodRenderedClockBounds? = null
): AodRenderedClockBounds {
    val controlled = if (controlledTop != null && controlledBottom != null) {
        AodRenderedClockBounds(controlledTop, controlledBottom)
    } else {
        null
    }
    val validRendered = renderedBounds?.takeIf { it.height > 0 }
    val validControlled = controlled?.takeIf { it.height > 0 }
    val validPhysical = exactPhysicalBounds?.takeIf { it.height > 0 }
    val validRemembered = rememberedPhysicalBounds?.takeIf { it.height > 0 }
    return when {
        validPhysical != null -> validPhysical
        validRemembered != null -> validRemembered
        validControlled != null -> validControlled
        validRendered != null -> validRendered
        else -> AodRenderedClockBounds(measuredTop, measuredBottom)
    }
}

internal fun selectPhysicalAodClockBounds(
    systemUiBounds: AodRenderedClockBounds?,
    aodControllerBounds: AodRenderedClockBounds?
): AodRenderedClockBounds? = systemUiBounds ?: aodControllerBounds

internal fun brightLinkageClockBounds(rootHeight: Int): AodRenderedClockBounds =
    AodRenderedClockBounds(0, (rootHeight * BRIGHT_LINKAGE_CLOCK_RESERVE_FRACTION).roundToInt())

internal fun shouldUseBrightClockMorphGeometry(
    linkageMode: Boolean,
    morphingToAod: Boolean,
    linkageAwaitingDim: Boolean,
    displayState: Int
): Boolean = linkageMode && !isDimmedAodDisplayState(displayState) &&
    (morphingToAod || linkageAwaitingDim)

internal fun aodSceneSafeCanvas(
    rootWidth: Int,
    rootHeight: Int,
    clockTop: Int,
    lyricTopSafe: Int,
    margin: Int,
    zone: AodSceneZone
): PlacementRect = if (zone == AodSceneZone.CLOCK_BOTTOM) {
    val top = lyricTopSafe.coerceIn(0, rootHeight)
    val bottom = (clockTop - margin).coerceIn(top, rootHeight)
    PlacementRect(0f, top.toFloat(), rootWidth.toFloat(), bottom.toFloat())
} else {
    PlacementRect(0f, 0f, rootWidth.toFloat(), rootHeight.toFloat())
}

internal fun aodPlacementMaxHeightFraction(
    configuredFraction: Float,
    zone: AodSceneZone
): Float = if (zone == AodSceneZone.CLOCK_BOTTOM) 1f else configuredFraction

internal fun shouldRetryManagedAodPosition(attempts: Int, maximumAttempts: Int): Boolean =
    attempts < maximumAttempts

/**
 * Managed clock control stays off once the ROM geometry proved unreadable, so the scene actually
 * uses stock geometry. A changed pattern/interval re-arms one fresh attempt.
 */
internal fun shouldAttemptManagedPosition(
    latchedUnavailable: Boolean,
    scheduleChanged: Boolean
): Boolean = !latchedUnavailable || scheduleChanged

private val CONTROLLED_AOD_MODES = setOf(0, 3)
private const val VERTICAL_ZONE_STEPS = 8f
private const val BRIGHT_LINKAGE_CLOCK_RESERVE_FRACTION = 0.35f
