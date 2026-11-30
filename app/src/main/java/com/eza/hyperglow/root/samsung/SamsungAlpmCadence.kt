package com.eza.hyperglow.root.samsung

import com.eza.hyperglow.root.render.PacedVsyncCadence

/**
 * Samsung OLED panels drop their hardware TE oscillator to 30 Hz in ALPM/HLPM (`STATE_DOZE`)
 * even while SurfaceFlinger's `VSyncTracker` remains at 60 Hz or 120 Hz. Submitting on every
 * 60/120 Hz VSync saturates the BLAST BufferQueue and stalls `dequeueBuffer` / `syncQ` for
 * ~30 ms per frame; gating `Choreographer.FrameCallback` at 30 ms locks 30/60/120 Hz clocks
 * cleanly to 30.0 Hz in phase with the panel TE.
 */
internal const val SAMSUNG_DOZE_MIN_VSYNC_INTERVAL_NANOS = 30_000_000L
internal const val SAMSUNG_DOZE_BACKPRESSURE_THRESHOLD_NANOS = 5_000_000L
internal const val SAMSUNG_DOZE_REVEAL_DELAY_MS = 24L

/**
 * Samsung ALPM 30 Hz Choreographer cadence driver with post-draw BufferQueue backpressure draining.
 */
internal class SamsungAlpmVsyncCadence(
    minIntervalNanos: Long = SAMSUNG_DOZE_MIN_VSYNC_INTERVAL_NANOS,
    modeTag: String = if (minIntervalNanos > 0L) "vsync30" else "vsync"
) : PacedVsyncCadence(
    minIntervalNanos = minIntervalNanos,
    stallThresholdNanos = SAMSUNG_DOZE_BACKPRESSURE_THRESHOLD_NANOS,
    modeTag = modeTag
)
