package com.eza.hyperglow.root.xiaomi.aod

import com.eza.hyperglow.root.xiaomi.model.AodSceneZone

internal data class AodPositionUpdate(
    val generation: Long,
    val translationX: Float,
    val translationY: Float,
    val safeBottom: Int? = null,
    val clockTop: Int? = null,
    val clockBottom: Int? = null,
    val lyricTopSafe: Int? = null,
    val zone: AodSceneZone = AodSceneZone.STOCK,
    val startStockMotionReveal: Boolean = false
)

internal class AodPositionUpdateCoalescer {
    private var pending: AodPositionUpdate? = null

    @Synchronized
    fun offer(update: AodPositionUpdate): Boolean {
        val previous = pending
        val shouldSchedule = previous == null
        pending = if (previous != null &&
            previous.generation == update.generation &&
            previous.startStockMotionReveal &&
            !update.startStockMotionReveal
        ) {
            update.copy(startStockMotionReveal = true)
        } else {
            update
        }
        return shouldSchedule
    }

    @Synchronized
    fun drain(currentGeneration: Long): AodPositionUpdate? =
        pending.also { pending = null }?.takeIf { it.generation == currentGeneration }

    @Synchronized
    fun clearPendingReveal() {
        pending = pending?.copy(startStockMotionReveal = false)
    }

    @Synchronized
    fun clear() {
        pending = null
    }
}
