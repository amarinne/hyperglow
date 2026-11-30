package com.eza.hyperglow.root.aod

import com.eza.hyperglow.root.projection.LyricRetentionAnchor
import com.eza.hyperglow.root.projection.LyricSnapshot
import com.eza.hyperglow.root.projection.PAUSED_AOD_KEEP_ALIVE_MS
import com.eza.hyperglow.root.projection.edgeFor
import com.eza.hyperglow.root.projection.freezeAt
import com.eza.hyperglow.root.projection.pauseLingerRemainingMs

internal fun shouldRenderAodSnapshot(
    sceneActive: Boolean,
    snapshotVisible: Boolean,
    featureEnabled: Boolean,
    profileEnabled: Boolean,
    transitionFailed: Boolean,
    spotifyAuthorized: Boolean = true
): Boolean = sceneActive && snapshotVisible && spotifyAuthorized && featureEnabled &&
    profileEnabled && !transitionFailed

internal fun isNewAodWakeSignal(previous: Long, incoming: Long): Boolean =
    incoming != 0L && incoming != previous

/**
 * A stock Spotify media-card removal terminates the AOD lyric scene, including a live scene.
 */
internal fun shouldClearAodForMediaPlayerRemoval(
    wasPresent: Boolean,
    isPresent: Boolean
): Boolean = wasPresent && !isPresent

internal fun retainedAodSnapshotAfterUpdate(
    incoming: LyricSnapshot,
    lastVisible: LyricSnapshot?,
    retained: LyricSnapshot?,
    anchor: LyricRetentionAnchor?,
    mediaPlayerPresent: Boolean,
    nowElapsedMs: Long,
    pauseLingerMs: Long = 5_000L
): LyricSnapshot? = when {
    incoming.visible -> null
    !mediaPlayerPresent -> null
    incoming.pauseRetentionEligible -> {
        val pauseAtElapsedMs = anchor.edgeFor(
            pauseRetentionEligible = true,
            fallbackElapsedMs = incoming.updatedAtElapsedMs.coerceIn(0L, nowElapsedMs)
        )
        val candidate = retained?.takeIf { it.pauseRetentionEligible } ?: lastVisible?.freezeAt(
            pauseAtElapsedMs,
            keepAliveWhileFrozen = false
        )?.copy(playbackActive = false, pauseRetentionEligible = true)
        candidate?.takeIf {
            pauseLingerRemainingMs(it.sampledAtElapsedMs, pauseLingerMs, nowElapsedMs) != null
        }
    }
    incoming.playbackActive -> {
        val gapAtElapsedMs = anchor.edgeFor(
            pauseRetentionEligible = false,
            fallbackElapsedMs = nowElapsedMs
        )
        val candidate = retained?.takeIf { it.playbackActive } ?: lastVisible?.freezeAt(
            gapAtElapsedMs,
            keepAliveWhileFrozen = lastVisible.keepAlive
        )?.copy(playbackActive = true, pauseRetentionEligible = false)
        // A still-playing hidden edge is a transport gap bounded by the power grace.
        candidate?.takeIf { nowElapsedMs - gapAtElapsedMs < PAUSED_AOD_KEEP_ALIVE_MS }
            ?.let { expirePausedAodKeepAlive(it, nowElapsedMs) }
    }
    else -> null
}

internal fun expirePausedAodKeepAlive(
    retained: LyricSnapshot,
    nowElapsedMs: Long
): LyricSnapshot {
    if (!retained.keepAlive) return retained
    val pausedForMs = (nowElapsedMs - retained.sampledAtElapsedMs).coerceAtLeast(0L)
    return if (pausedForMs >= PAUSED_AOD_KEEP_ALIVE_MS) {
        retained.copy(keepAlive = false)
    } else {
        retained
    }
}

internal fun hasTransportRetentionExpired(
    retained: LyricSnapshot,
    nowElapsedMs: Long
): Boolean = nowElapsedMs - retained.sampledAtElapsedMs >= PAUSED_AOD_KEEP_ALIVE_MS

internal fun retainedKeepAliveFromSignal(
    retained: LyricSnapshot?,
    authoritativeKeepAlive: Boolean
): Boolean = when {
    retained == null -> authoritativeKeepAlive
    !retained.playbackActive || retained.pauseRetentionEligible -> retained.keepAlive
    else -> authoritativeKeepAlive
}
