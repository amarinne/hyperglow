package com.eza.hyperglow.ui

import com.eza.hyperglow.aod.AodProjectionEngine
import com.eza.hyperglow.customization.normalizePauseLingerMs

/**
 * How long lyrics stay after the user pauses, or null when they stay. A pause looks like a song
 * change until it has lasted [AodProjectionEngine.PAUSE_CONFIRM_MS], and the stored time starts then.
 */
internal fun pauseLingerVisibleSeconds(pauseLingerMs: Long): Int? =
    normalizePauseLingerMs(pauseLingerMs)
        .takeIf { it >= 0L }
        ?.let { ((it + AodProjectionEngine.PAUSE_CONFIRM_MS) / 1_000L).toInt() }
