package com.eza.hyperglow.bridge

import android.content.Context
import android.os.Binder
import android.os.SystemClock

object CallerValidator {
    private const val SPOTIFY_PACKAGE = "com.spotify.music"
    private val trustedUids = TrustedUidCache()

    fun isSpotify(context: Context): Boolean =
        trustedUids.isTrusted(Binder.getCallingUid(), SystemClock.elapsedRealtime()) { uid ->
            context.packageManager.getPackagesForUid(uid).orEmpty().contains(SPOTIFY_PACKAGE)
        }
}

/**
 * Remembers accepted callers briefly, because the bridge is called several times a second.
 *
 * A uid is not a permanent identity: uninstalling Spotify frees it for another package, so an
 * acceptance expires after [ttlMs]. Refusals are never remembered, because a lookup made while
 * Spotify is being replaced finds no package and would lock the real caller out.
 */
internal class TrustedUidCache(private val ttlMs: Long = TRUSTED_UID_TTL_MS) {
    private val acceptedAtElapsedMs = HashMap<Int, Long>()

    fun isTrusted(uid: Int, nowElapsedMs: Long, lookup: (Int) -> Boolean): Boolean {
        synchronized(this) {
            acceptedAtElapsedMs.values.removeAll { nowElapsedMs - it >= ttlMs }
            if (uid in acceptedAtElapsedMs) return true
        }
        // Outside the lock, so refused callers cannot queue the real one behind their lookups.
        if (!lookup(uid)) return false
        synchronized(this) { acceptedAtElapsedMs[uid] = nowElapsedMs }
        return true
    }
}

internal const val TRUSTED_UID_TTL_MS = 5_000L
