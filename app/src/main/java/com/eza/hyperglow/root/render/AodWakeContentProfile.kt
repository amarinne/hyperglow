package com.eza.hyperglow.root.render

/**
 * Content-aware AOD animation profile used to cap draw cadence for pure line-level sweep
 * (~24 fps) while keeping word-by-word karaoke, interlude dots, and line transitions at full
 * paced host cadence.
 */
internal data class AodWakeContentProfile(
    val wordKaraoke: Boolean = false,
    val lineSweep: Boolean = false,
    val interludeDots: Boolean = false,
    val lineTransition: Boolean = false,
    val paused: Boolean = false
) {
    val continuousAnimation: Boolean
        get() = !paused && (wordKaraoke || lineSweep || interludeDots)

    val lineSweepOnly: Boolean
        get() = lineSweep && !wordKaraoke && !interludeDots && !lineTransition && !paused

    val staticContent: Boolean
        get() = !continuousAnimation && !lineTransition

    fun summary(): String =
        "word=$wordKaraoke line=$lineSweep dots=$interludeDots " +
            "trans=$lineTransition paused=$paused lineOnly=$lineSweepOnly"
}

/** 24 fps floor (~41.67 ms) for line-only AOD sweep when no word karaoke or transition runs. */
internal const val LINE_SWEEP_ONLY_MIN_INTERVAL_NANOS = 41_666_667L

internal fun resolveContentAwareMinIntervalFloorNanos(
    isAodSurface: Boolean,
    profile: AodWakeContentProfile,
    lyricFps: Int = 0
): Long = when {
    lyricFps > 0 -> 1_000_000_000L / lyricFps
    isAodSurface && profile.lineSweepOnly -> LINE_SWEEP_ONLY_MIN_INTERVAL_NANOS
    else -> 0L
}
