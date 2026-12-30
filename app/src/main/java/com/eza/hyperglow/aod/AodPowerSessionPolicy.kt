package com.eza.hyperglow.aod

internal data class AodPowerSessionDecision(
    val keepAlive: Boolean,
    val presentationLeaseActive: Boolean
)

internal class AodPowerSessionPolicy(
    private val songChangeLeaseMs: Long = DEFAULT_SONG_CHANGE_LEASE_MS
) {
    private var session: ProjectionSessionIdentity? = null
    private var leaseUntilElapsedMs = 0L
    /** Time AOD was actually held in this playing session; the finite duration bounds only this. */
    private var heldMs = 0L
    /** When the last decision held AOD, or null when it did not. */
    private var heldSinceElapsedMs: Long? = null
    /** A lease ends by itself, so a late next decision must not count the time after it. */
    private var heldUntilElapsedMs = Long.MAX_VALUE

    @Synchronized
    fun resolve(
        state: SpicyPowerSessionState,
        nowElapsedMs: Long,
        persistentKeepAlive: Boolean
    ): AodPowerSessionDecision {
        if (!state.playing || !state.aodEnabled || !state.keepAwake) {
            clear()
            return AodPowerSessionDecision(false, false)
        }
        settleHeldTime(nowElapsedMs)
        if (session != state.session) {
            session = state.session
            leaseUntilElapsedMs = nowElapsedMs + songChangeLeaseMs.coerceAtLeast(0L)
        }
        val leaseActive = nowElapsedMs < leaseUntilElapsedMs
        val requested = persistentKeepAlive || leaseActive
        if (!requested) return AodPowerSessionDecision(false, false)
        val durationMs = normalizeKeepAwakeDurationMs(state.keepAliveDurationMs)
        if (durationMs > 0L && heldMs >= durationMs) {
            return AodPowerSessionDecision(false, false)
        }
        heldSinceElapsedMs = nowElapsedMs
        heldUntilElapsedMs = if (persistentKeepAlive) Long.MAX_VALUE else leaseUntilElapsedMs
        return AodPowerSessionDecision(
            keepAlive = true,
            presentationLeaseActive = leaseActive && !persistentKeepAlive
        )
    }

    private fun settleHeldTime(nowElapsedMs: Long) {
        val since = heldSinceElapsedMs ?: return
        heldMs += (minOf(nowElapsedMs, heldUntilElapsedMs) - since).coerceAtLeast(0L)
        heldSinceElapsedMs = null
    }

    @Synchronized
    fun clear() {
        session = null
        leaseUntilElapsedMs = 0L
        heldMs = 0L
        heldSinceElapsedMs = null
    }

    companion object {
        const val DEFAULT_SONG_CHANGE_LEASE_MS = 8_000L
    }
}

internal data class SpicyPowerSessionState(
    val session: ProjectionSessionIdentity,
    val playing: Boolean,
    val aodEnabled: Boolean,
    val keepAwake: Boolean,
    val keepAliveDurationMs: Long = -1L
)
