package com.eza.hyperglow.root.xiaomi.power

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.eza.hyperglow.root.platform.HostCapabilityRegistry
import com.eza.hyperglow.root.platform.HookLogger
import com.eza.hyperglow.root.aod.isNewAodWakeSignal
import com.eza.hyperglow.root.capability.XiaomiCapability
import com.eza.hyperglow.root.projection.LyricKeepAliveSignal
import com.eza.hyperglow.root.projection.LyricSnapshot
import com.eza.hyperglow.root.projection.PAUSED_AOD_KEEP_ALIVE_MS
import com.eza.hyperglow.root.surface.LyricSurfaceKind
import com.eza.hyperglow.root.projection.SystemUiLyricSubscriber

internal object AodPowerCoordinator : SystemUiLyricSubscriber {
    override val surfaceKind = LyricSurfaceKind.AOD

    private val mainHandler = Handler(Looper.getMainLooper())
    private var surfaceAttached = false
    private val panel = AodPanelState()
    private var aodEnabled = false
    private var projectionVisible = false
    private var keepAliveRequested = false
    private var graceEligible = false
    private var graceActive = false
    private var lastWakeSignal = Long.MIN_VALUE
    private var lastDetachedRetrySignal = Long.MIN_VALUE
    private var lastSameSongResumeWakeElapsedMs = Long.MIN_VALUE
    private var pausedBeforeResume = false
    private var lifetimeActive = false
    private var lifetimeActiveSinceElapsedMs = Long.MIN_VALUE
    private var hideRaceRecoveryPending = false
    /** What last moved the guard. Reported with the transition so a release names its own cause. */
    private var guardCause = "init"
    private val graceExpiry = Runnable {
        if (!graceActive) return@Runnable
        graceActive = false
        graceEligible = false
        keepAliveRequested = false
        guardCause = "grace-expired"
        // Expiry hands the panel back to Xiaomi, which darkens it. Lyrics returning in the same song
        // carry the same wake identity, so forget it or they return to a dark panel.
        lastWakeSignal = Long.MIN_VALUE
        lastDetachedRetrySignal = Long.MIN_VALUE
        HookLogger.i(TAG, "AOD power grace expired")
        updateLifetimeGuard()
    }

    fun onSurfaceAttached() = onMain {
        panel.onSurfaceAttached()
        if (surfaceAttached) return@onMain
        surfaceAttached = true
        guardCause = "surface-attached"
        updateLifetimeGuard()
    }

    fun onSurfaceDetached() = onMain {
        panel.onSurfaceDetached()
        if (!surfaceAttached) return@onMain
        surfaceAttached = false
        guardCause = "surface-detached"
        updateLifetimeGuard()
    }

    fun onAodHostVisibility(visible: Boolean) = onMain { panel.onHostVisibility(visible) }

    /** Panel and surface edges can arrive on Xiaomi's own threads; all state here is main-only. */
    private fun onMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block() else mainHandler.post(block)
    }

    /**
     * A hide already in flight when keepalive intent arrives cannot be suppressed, so a presenting
     * AOD can vanish moments after the guard activates. That single race is recoverable by
     * re-asserting the wake identity once the doze state has settled. Display power is not otherwise
     * ours to override: a sensor/pocket pause, a deliberate sleep, and an expired session all reach
     * the same off edge, and re-waking those fights Xiaomi in a loop. Recovery is therefore armed
     * only by an inactive-to-active guard edge observed while AOD was still presenting, and is
     * consumed by the first off edge inside the bounded hide-animation window.
     */
    fun onAodDisplayState(state: Int) = onMain {
        val turnedOff = panel.onDisplayState(isAodDisplayOffState(state))
        if (!turnedOff || lastWakeSignal == Long.MIN_VALUE) return@onMain
        if (!shouldRecoverRacedAodHide(
                surfaceAttached = surfaceAttached,
                keepAliveRequested = keepAliveRequested,
                recoveryPending = hideRaceRecoveryPending,
                lifetimeActiveSinceElapsedMs = lifetimeActiveSinceElapsedMs,
                nowElapsedMs = SystemClock.elapsedRealtime()
            )
        ) return@onMain
        hideRaceRecoveryPending = false
        HookLogger.i(TAG, "AOD hide race recovery signal=$lastWakeSignal")
        dispatchWake(
            signal = lastWakeSignal,
            allowed = aodEnabled,
            keepAlive = true,
            forceRetry = true
        )
    }

    override fun onLyricSnapshot(snapshot: LyricSnapshot) {
        projectionVisible = snapshot.visible
        guardCause = "snapshot visible=${snapshot.visible} playing=${snapshot.playbackActive} " +
            "keepAlive=${snapshot.keepAlive} aodEnabled=${snapshot.aodEnabled} grace=$graceActive"
        val resumedFromPause: Boolean
        if (snapshot.visible) {
            resumedFromPause = snapshot.playbackActive && pausedBeforeResume
            if (snapshot.playbackActive) pausedBeforeResume = false
            aodEnabled = snapshot.aodEnabled
            keepAliveRequested = snapshot.aodEnabled && snapshot.playbackActive && snapshot.keepAlive
            graceEligible = hasPersistentAodPowerIntent(snapshot)
            cancelGrace()
        } else if (shouldStartAodPowerGrace(
                aodEnabled = aodEnabled,
                playbackActive = snapshot.playbackActive,
                keepAliveRequested = keepAliveRequested,
                graceEligible = graceEligible
            )
        ) {
            resumedFromPause = false
            startGrace()
        } else {
            resumedFromPause = false
            if (!snapshot.playbackActive && lastWakeSignal != Long.MIN_VALUE) {
                pausedBeforeResume = true
            }
            cancelGrace()
            keepAliveRequested = false
            graceEligible = false
        }
        updateLifetimeGuard()
        val nowElapsedMs = SystemClock.elapsedRealtime()
        val wakeAllowed = snapshot.aodEnabled && snapshot.visible && snapshot.playbackActive
        val sameSongResume = resumedFromPause && snapshot.wakeSignal == lastWakeSignal
        val aodOff = !surfaceAttached || panel.displayOff || panel.hostHidden
        val resumeWake = shouldWakeOnSameSongResume(
            allowed = wakeAllowed,
            previousSignal = lastWakeSignal,
            incomingSignal = snapshot.wakeSignal,
            pausedBeforeResume = resumedFromPause,
            aodOff = aodOff,
            lastResumeWakeElapsedMs = lastSameSongResumeWakeElapsedMs,
            nowElapsedMs = nowElapsedMs
        )
        // A decision made for a dark AOD, or by the cooldown, is final. Without this the detached retry
        // or the hide-race recovery woke AOD about a second after the cooldown had refused it.
        if (settlesSameSongResume(
                sameSongResume = sameSongResume,
                aodOff = aodOff,
                cooldownActive = isSameSongResumeCooldownActive(
                    lastSameSongResumeWakeElapsedMs,
                    nowElapsedMs
                )
            )
        ) {
            lastDetachedRetrySignal = snapshot.wakeSignal
            if (!resumeWake) hideRaceRecoveryPending = false
        }
        dispatchWake(
            signal = snapshot.wakeSignal,
            allowed = wakeAllowed,
            keepAlive = snapshot.keepAlive,
            resumeWake = resumeWake,
            nowElapsedMs = nowElapsedMs
        )
    }

    override fun onLyricKeepAlive(signal: LyricKeepAliveSignal) {
        guardCause = "keepalive playing=${signal.playbackActive} keepAlive=${signal.keepAlive} " +
            "grace=$graceActive"
        if (!signal.playbackActive) {
            if (lastWakeSignal != Long.MIN_VALUE) pausedBeforeResume = true
            cancelGrace()
            keepAliveRequested = false
            graceEligible = false
        } else if (signal.keepAlive && shouldAcceptKeepAliveHeartbeat(
                projectionVisible = projectionVisible,
                graceActive = graceActive
            )
        ) {
            keepAliveRequested = aodEnabled
            cancelGrace()
        } else if (!graceActive) {
            keepAliveRequested = false
            graceEligible = false
        }
        updateLifetimeGuard()
        dispatchWake(
            signal = signal.wakeSignal,
            allowed = aodEnabled,
            keepAlive = signal.keepAlive,
            forceRetry = shouldRetryDetachedAodWake(
                surfaceAttached = surfaceAttached,
                keepAliveRequested = keepAliveRequested,
                signal = signal.wakeSignal,
                lastRetriedSignal = lastDetachedRetrySignal
            )
        )
    }

    override fun onLyricProjectionDisconnected() = clear("projection-disconnected")

    override fun onLyricProjectionStale() {
        if (shouldRetainAodPowerOnProjectionStale(keepAliveRequested)) {
            // A frozen app process keeps its Binder alive, so no disconnect ever follows this edge.
            // Without the grace the hide suppression outlived the lyrics until the process thawed.
            startGrace()
            guardCause = "projection-stale-retained"
            updateLifetimeGuard()
        } else {
            clear("projection-stale")
        }
    }

    /**
     * Both entry points name themselves. A release here used to be logged under whatever cause the
     * previous snapshot or heartbeat left behind, which read as a guard dropping while every input
     * it prints was nominal.
     */
    private fun clear(cause: String) {
        guardCause = cause
        cancelGrace()
        keepAliveRequested = false
        graceEligible = false
        aodEnabled = false
        projectionVisible = false
        // The panel state survives on purpose: a lost projection does not light a dark panel, and
        // reading it as lit armed the hide-race recovery for an AOD that was already off.
        pausedBeforeResume = false
        hideRaceRecoveryPending = false
        lastWakeSignal = Long.MIN_VALUE
        lastDetachedRetrySignal = Long.MIN_VALUE
        // The resume cooldown survives on purpose: a bridge reconnect must not reopen it.
        updateLifetimeGuard()
    }

    private fun updateLifetimeGuard() {
        val capabilityAvailable = HostCapabilityRegistry.hasCapability(
            XiaomiCapability.AOD_LIFETIME_GUARD
        )
        val active = shouldActivateAodPowerLifetime(
            surfaceAttached = surfaceAttached,
            keepAliveRequested = keepAliveRequested,
            capabilityAvailable = capabilityAvailable
        )
        // A release names the snapshot it came from, but the guard has two further inputs. Without
        // them a release that reports every snapshot field as nominal has no attributable cause.
        AodLifetimeController.noteGuardCause(
            "$guardCause attached=$surfaceAttached capability=$capabilityAvailable"
        )
        if (active != lifetimeActive) {
            lifetimeActive = active
            lifetimeActiveSinceElapsedMs = if (active) SystemClock.elapsedRealtime() else Long.MIN_VALUE
            hideRaceRecoveryPending = active && !panel.displayOff
        }
        AodLifetimeController.setLyricActive(active)
    }

    private fun dispatchWake(
        signal: Long,
        allowed: Boolean,
        keepAlive: Boolean,
        forceRetry: Boolean = false,
        resumeWake: Boolean = false,
        nowElapsedMs: Long = SystemClock.elapsedRealtime()
    ) {
        val newSignal = isNewAodWakeSignal(lastWakeSignal, signal)
        if (!allowed || (!newSignal && !forceRetry && !resumeWake)) return
        // Consume a content wake identity before calling the broker. A rejected request usually
        // means Xiaomi has torn down the AOD host; leaving the identity unrecorded turns every
        // heartbeat into another normal request and creates an attach/wake loop. The bounded
        // detached retry below remains available once for that same identity.
        if (newSignal) lastWakeSignal = signal
        if (!shouldDispatchAodWake(newSignal, keepAlive, forceRetry, resumeWake)) return
        if (forceRetry) lastDetachedRetrySignal = signal
        val accepted = AodWakeBroker.requestWake(signal)
        if (resumeWake && accepted) {
            lastSameSongResumeWakeElapsedMs = nowElapsedMs
        }
        HookLogger.i(
            TAG,
            "AOD wake requested signal=$signal attached=$surfaceAttached " +
                "displayOff=${panel.displayOff} hostHidden=${panel.hostHidden} " +
                "retry=$forceRetry resume=$resumeWake accepted=$accepted"
        )
    }

    private fun startGrace() {
        if (graceActive) return
        graceActive = true
        mainHandler.removeCallbacks(graceExpiry)
        mainHandler.postDelayed(graceExpiry, PAUSED_AOD_KEEP_ALIVE_MS)
        HookLogger.i(TAG, "AOD power grace started")
    }

    private fun cancelGrace() {
        graceActive = false
        mainHandler.removeCallbacks(graceExpiry)
    }

    private const val TAG = "AodPowerCoordinator"
}

/**
 * What the AOD panel is physically doing. Only panel and surface edges move it, never the lyric
 * projection, so it stays true across a bridge disconnect.
 */
internal class AodPanelState {
    var displayOff = false
        private set
    var hostHidden = false
        private set

    fun onSurfaceAttached() {
        hostHidden = false
    }

    fun onSurfaceDetached() {
        displayOff = false
        hostHidden = false
    }

    fun onHostVisibility(visible: Boolean) {
        hostHidden = !visible
    }

    /**
     * Returns whether this is a real on-to-off edge. Display callbacks also fire for brightness and
     * refresh rate, and one of those during Xiaomi's hide animation would read as a visible AOD.
     */
    fun onDisplayState(off: Boolean): Boolean {
        if (off == displayOff) return false
        if (!off) hostHidden = false
        displayOff = off
        return off
    }
}

/**
 * Grace eligibility follows validated keepalive intent, not lyric timing. `Keep unsynced songs
 * active` produces persistent keepalive without timed rows, and those sessions need the same
 * protection from transient producer gaps at a song boundary.
 */
internal fun hasPersistentAodPowerIntent(snapshot: LyricSnapshot): Boolean =
    snapshot.playbackActive && snapshot.keepAlive

internal fun shouldStartAodPowerGrace(
    aodEnabled: Boolean,
    playbackActive: Boolean,
    keepAliveRequested: Boolean,
    graceEligible: Boolean
): Boolean = aodEnabled && playbackActive && keepAliveRequested && graceEligible

/**
 * A new song or its timed lyrics wake AOD only while keepalive is wanted. With `Keep AOD active` off,
 * or past its time limit, each song relit the panel the user had asked to let sleep. The identity is
 * still consumed, so a resume of the same song is recognised as one.
 */
internal fun shouldDispatchAodWake(
    newSignal: Boolean,
    keepAlive: Boolean,
    forceRetry: Boolean,
    resumeWake: Boolean
): Boolean = newSignal && keepAlive || forceRetry || resumeWake

internal fun shouldRetryDetachedAodWake(
    surfaceAttached: Boolean,
    keepAliveRequested: Boolean,
    signal: Long,
    lastRetriedSignal: Long
): Boolean = !surfaceAttached && keepAliveRequested && signal != 0L && signal != lastRetriedSignal

/** A heartbeat cannot turn a hidden transport grace back into an unbounded active session. */
internal fun shouldAcceptKeepAliveHeartbeat(
    projectionVisible: Boolean,
    graceActive: Boolean
): Boolean = projectionVisible

internal fun shouldRetainAodPowerOnProjectionStale(keepAliveRequested: Boolean): Boolean =
    keepAliveRequested

/**
 * Bounded to the one unwinnable race: keepalive intent landing after Xiaomi's policy hide has
 * already run, so the presenting AOD disappears while the guard is nominally active. Every other
 * powered-off AOD belongs to Xiaomi. The armed flag is one-shot per guard activation and is never
 * armed when AOD was already dark, which is what separates the race from a sensor pause, a
 * deliberate sleep, or a session that simply ended.
 */
internal fun shouldRecoverRacedAodHide(
    surfaceAttached: Boolean,
    keepAliveRequested: Boolean,
    recoveryPending: Boolean,
    lifetimeActiveSinceElapsedMs: Long,
    nowElapsedMs: Long
): Boolean = surfaceAttached && keepAliveRequested && recoveryPending &&
    lifetimeActiveSinceElapsedMs != Long.MIN_VALUE &&
    nowElapsedMs - lifetimeActiveSinceElapsedMs <= HIDE_RACE_RECOVERY_WINDOW_MS

internal fun isAodDisplayOffState(state: Int): Boolean = state == 1

/** Bounds recovery to Xiaomi's hide animation; the captured race lost the panel 1.79 s in. */
internal const val HIDE_RACE_RECOVERY_WINDOW_MS = 2_500L

/**
 * Minimum spacing between same-song resume wakes after a pause turned AOD off.
 * Prevents pocket or headset double-tap pause/resume cycles from relighting the panel in a loop.
 */
internal const val SAME_SONG_RESUME_WAKE_COOLDOWN_MS = 30_000L

internal fun shouldWakeOnSameSongResume(
    allowed: Boolean,
    previousSignal: Long,
    incomingSignal: Long,
    pausedBeforeResume: Boolean,
    aodOff: Boolean,
    lastResumeWakeElapsedMs: Long,
    nowElapsedMs: Long,
    cooldownMs: Long = SAME_SONG_RESUME_WAKE_COOLDOWN_MS
): Boolean {
    if (!allowed || !pausedBeforeResume || !aodOff) return false
    if (incomingSignal == 0L || incomingSignal != previousSignal) return false
    return !isSameSongResumeCooldownActive(lastResumeWakeElapsedMs, nowElapsedMs, cooldownMs)
}

internal fun isSameSongResumeCooldownActive(
    lastResumeWakeElapsedMs: Long,
    nowElapsedMs: Long,
    cooldownMs: Long = SAME_SONG_RESUME_WAKE_COOLDOWN_MS
): Boolean = lastResumeWakeElapsedMs != Long.MIN_VALUE &&
    nowElapsedMs - lastResumeWakeElapsedMs < cooldownMs.coerceAtLeast(0L)

/**
 * Whether a resume settles the wake question, so no later path may answer it differently. A resume
 * that finds AOD still lit outside the cooldown settles nothing: the hide that follows a confirmed
 * pause starts half a second later, and recovering from it is what keeps the panel on.
 */
internal fun settlesSameSongResume(
    sameSongResume: Boolean,
    aodOff: Boolean,
    cooldownActive: Boolean
): Boolean = sameSongResume && (aodOff || cooldownActive)

internal fun shouldActivateAodPowerLifetime(
    surfaceAttached: Boolean,
    keepAliveRequested: Boolean,
    capabilityAvailable: Boolean
): Boolean = surfaceAttached && keepAliveRequested && capabilityAvailable
