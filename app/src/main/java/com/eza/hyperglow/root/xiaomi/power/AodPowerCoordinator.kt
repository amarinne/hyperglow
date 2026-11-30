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
import com.eza.hyperglow.customization.CompiledCustomization

internal object AodPowerCoordinator : SystemUiLyricSubscriber {
    override val surfaceKind = LyricSurfaceKind.AOD

    override fun onCustomization(configuration: CompiledCustomization) {
        AodBrightnessController.setBrightnessOverride(
            enabled = configuration.aodBrightnessOverride,
            level = configuration.aodBrightnessLevel
        )
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private var surfaceAttached = false
    private var aodDisplayOff = false
    private var aodEnabled = false
    private var projectionVisible = false
    private var keepAliveRequested = false
    private var graceEligible = false
    private var graceActive = false
    private var lastWakeSignal = Long.MIN_VALUE
    private var lastDetachedRetrySignal = Long.MIN_VALUE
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
        HookLogger.i(TAG, "AOD power grace expired")
        updateLifetimeGuard()
    }

    fun onSurfaceAttached() {
        if (surfaceAttached) return
        surfaceAttached = true
        guardCause = "surface-attached"
        updateLifetimeGuard()
    }

    fun onSurfaceDetached() {
        aodDisplayOff = false
        if (!surfaceAttached) return
        surfaceAttached = false
        guardCause = "surface-detached"
        updateLifetimeGuard()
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
    fun onAodDisplayState(state: Int) {
        val off = isAodDisplayOffState(state)
        if (off == aodDisplayOff) return
        aodDisplayOff = off
        if (!off || lastWakeSignal == Long.MIN_VALUE) return
        if (!shouldRecoverRacedAodHide(
                surfaceAttached = surfaceAttached,
                keepAliveRequested = keepAliveRequested,
                recoveryPending = hideRaceRecoveryPending,
                lifetimeActiveSinceElapsedMs = lifetimeActiveSinceElapsedMs,
                nowElapsedMs = SystemClock.elapsedRealtime()
            )
        ) return
        hideRaceRecoveryPending = false
        HookLogger.i(TAG, "AOD hide race recovery signal=$lastWakeSignal")
        dispatchWake(signal = lastWakeSignal, allowed = aodEnabled, forceRetry = true)
    }

    override fun onLyricSnapshot(snapshot: LyricSnapshot) {
        projectionVisible = snapshot.visible
        guardCause = "snapshot visible=${snapshot.visible} playing=${snapshot.playbackActive} " +
            "keepAlive=${snapshot.keepAlive} aodEnabled=${snapshot.aodEnabled} grace=$graceActive"
        if (snapshot.visible) {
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
            startGrace()
        } else {
            cancelGrace()
            keepAliveRequested = false
            graceEligible = false
        }
        updateLifetimeGuard()
        dispatchWake(
            snapshot.wakeSignal,
            snapshot.aodEnabled && snapshot.visible && snapshot.playbackActive
        )
    }

    override fun onLyricKeepAlive(signal: LyricKeepAliveSignal) {
        guardCause = "keepalive playing=${signal.playbackActive} keepAlive=${signal.keepAlive} " +
            "grace=$graceActive"
        if (!signal.playbackActive) {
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
        aodDisplayOff = false
        hideRaceRecoveryPending = false
        lastWakeSignal = Long.MIN_VALUE
        lastDetachedRetrySignal = Long.MIN_VALUE
        AodBrightnessController.setBrightnessOverride(false, DEFAULT_READABLE_BRIGHTNESS)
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
            hideRaceRecoveryPending = active && !aodDisplayOff
        }
        AodLifetimeController.setLyricActive(active)
    }

    private fun dispatchWake(signal: Long, allowed: Boolean, forceRetry: Boolean = false) {
        val newSignal = isNewAodWakeSignal(lastWakeSignal, signal)
        if (!allowed || (!newSignal && !forceRetry)) return
        // Consume a content wake identity before calling the broker. A rejected request usually
        // means Xiaomi has torn down the AOD host; leaving the identity unrecorded turns every
        // heartbeat into another normal request and creates an attach/wake loop. The bounded
        // detached retry below remains available once for that same identity.
        if (newSignal) lastWakeSignal = signal
        if (forceRetry) lastDetachedRetrySignal = signal
        val accepted = AodWakeBroker.requestWake(signal)
        HookLogger.i(
            TAG,
            "AOD wake requested signal=$signal attached=$surfaceAttached " +
                "displayOff=$aodDisplayOff retry=$forceRetry accepted=$accepted"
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
    private const val DEFAULT_READABLE_BRIGHTNESS = 255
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

internal fun shouldActivateAodPowerLifetime(
    surfaceAttached: Boolean,
    keepAliveRequested: Boolean,
    capabilityAvailable: Boolean
): Boolean = surfaceAttached && keepAliveRequested && capabilityAvailable
