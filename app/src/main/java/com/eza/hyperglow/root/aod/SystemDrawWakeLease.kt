package com.eza.hyperglow.root.aod

import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.view.ViewGroup
import com.eza.hyperglow.root.platform.HookLogger
import com.eza.hyperglow.root.surface.LyricSurfaceKind

internal enum class AodDrawWakeReleaseMode {
    RELEASE_IMMEDIATELY,
    SETTLE_PULSE
}

/**
 * Surface-only draw-wake renewal policy for AOD hosts without `AOD_LIFETIME_GUARD` (both Samsung
 * One UI `DozeService` and partially supported Xiaomi builds). Renews a bounded `DRAW_WAKE_LOCK`
 * while playing lyrics render or animate so SurfaceFlinger stays in `STATE_DOZE`, and releases on
 * pause, hidden, detached, or static untimed states.
 */
internal fun shouldActivateSurfaceOnlyDrawWakeRenewal(
    surfaceKind: LyricSurfaceKind,
    hasAodSurface: Boolean,
    attached: Boolean,
    sceneActive: Boolean,
    effectivelyVisible: Boolean,
    keepAlive: Boolean,
    playbackActive: Boolean,
    animationActive: Boolean
): Boolean {
    if (surfaceKind != LyricSurfaceKind.AOD || !attached || !sceneActive) return false
    if (!hasAodSurface || !effectivelyVisible) return false
    return playbackActive && (keepAlive || animationActive)
}

internal fun shouldSkipRedundantSystemDrawWakePulse(
    wakeRequired: Boolean,
    drawWakeRenewalActive: Boolean,
    systemWakeLockHeld: Boolean,
    lastPulseElapsedMs: Long,
    nowElapsedMs: Long,
    renewIntervalMs: Long
): Boolean = !wakeRequired &&
    drawWakeRenewalActive &&
    systemWakeLockHeld &&
    lastPulseElapsedMs > 0L &&
    nowElapsedMs >= lastPulseElapsedMs &&
    nowElapsedMs - lastPulseElapsedMs < renewIntervalMs

internal fun resolveDrawWakeReleaseMode(
    attached: Boolean,
    sceneActive: Boolean,
    surfaceWasVisible: Boolean
): AodDrawWakeReleaseMode = if (attached && sceneActive && surfaceWasVisible) {
    AodDrawWakeReleaseMode.SETTLE_PULSE
} else {
    AodDrawWakeReleaseMode.RELEASE_IMMEDIATELY
}

/**
 * Host-neutral bounded non-reference-counted `PowerManager.DRAW_WAKE_LOCK` (`0x80`) manager.
 *
 * Used directly by Samsung One UI (`SamsungAodHostAdapter`) and as the fallback draw-wake path on
 * Xiaomi AOD builds whose root does not expose `mWakeLock`.
 */
internal class SystemDrawWakeLease(
    private val logTag: String,
    private val mainHandlerProvider: () -> Handler = { Handler(Looper.getMainLooper()) },
    private val rootProvider: () -> ViewGroup?,
    private val isSceneActiveProvider: () -> Boolean
) {
    private val mainHandler: Handler by lazy(mainHandlerProvider)

    private var systemDrawWakeLock: PowerManager.WakeLock? = null
    private var drawWakeRenewalActive = false
    private var lastSystemDrawWakePulseAt = 0L
    private var lastDrawWakePulseResult: AodDrawWakePulseResult? = null
    private var lastDrawWakeRuntimeClass = ""

    private val renewalRunnable = object : Runnable {
        override fun run() {
            if (!drawWakeRenewalActive) return
            val root = rootProvider()
            if (root == null || !isSceneActiveProvider()) {
                setRenewalActive(active = false, settle = false)
                return
            }
            pulse(root, DRAW_WAKE_LOCK_MS)
            mainHandler.postDelayed(this, DRAW_WAKE_RENEW_INTERVAL_MS)
        }
    }

    val isRenewalActive: Boolean get() = drawWakeRenewalActive

    val lastPulseResult: AodDrawWakePulseResult? get() = lastDrawWakePulseResult

    fun setRenewalActive(active: Boolean, settle: Boolean = false) {
        if (drawWakeRenewalActive == active) return
        drawWakeRenewalActive = active
        mainHandler.removeCallbacks(renewalRunnable)
        HookLogger.i(logTag, "Draw wake renewal active=$active")
        if (!active) {
            if (settle) settle() else release(clearReference = false)
            return
        }
        rootProvider()?.let { pulse(it, DRAW_WAKE_LOCK_MS) }
        mainHandler.postDelayed(renewalRunnable, DRAW_WAKE_RENEW_INTERVAL_MS)
    }

    fun shouldSkipRedundantPulse(
        wakeRequired: Boolean,
        renewalActive: Boolean = drawWakeRenewalActive
    ): Boolean = shouldSkipRedundantSystemDrawWakePulse(
        wakeRequired = wakeRequired,
        drawWakeRenewalActive = renewalActive,
        systemWakeLockHeld = systemDrawWakeLock?.isHeld == true,
        lastPulseElapsedMs = lastSystemDrawWakePulseAt,
        nowElapsedMs = SystemClock.elapsedRealtime(),
        renewIntervalMs = DRAW_WAKE_RENEW_INTERVAL_MS
    )

    fun pulseForActiveState(root: ViewGroup, renewalActive: Boolean = drawWakeRenewalActive) {
        val timeoutMs = if (renewalActive) DRAW_WAKE_LOCK_MS else DRAW_WAKE_SETTLE_MS
        pulse(root, timeoutMs)
    }

    fun pulseSettle(root: ViewGroup) {
        pulse(root, DRAW_WAKE_SETTLE_MS)
    }

    fun pulse(root: ViewGroup, timeoutMs: Long = DRAW_WAKE_LOCK_MS) {
        val wakeLock = ensureWakeLock(root)
        if (wakeLock == null) {
            reportPulse(AodDrawWakePulseResult.MISSING_WAKE_LOCK, "")
            return
        }
        val runtimeClass = wakeLock.javaClass.name
        try {
            val boundedTimeoutMs = timeoutMs.coerceIn(1L, DRAW_WAKE_LOCK_MS)
            wakeLock.acquire(boundedTimeoutMs)
            lastSystemDrawWakePulseAt = if (boundedTimeoutMs >= DRAW_WAKE_LOCK_MS) {
                SystemClock.elapsedRealtime()
            } else {
                0L
            }
            reportPulse(AodDrawWakePulseResult.SUCCESS, runtimeClass)
        } catch (error: Exception) {
            reportPulse(AodDrawWakePulseResult.INVOCATION_FAILED, runtimeClass, error)
        }
    }

    fun settle() {
        lastSystemDrawWakePulseAt = 0L
        val wakeLock = systemDrawWakeLock ?: return
        try {
            if (wakeLock.isHeld) wakeLock.acquire(DRAW_WAKE_SETTLE_MS)
        } catch (error: Exception) {
            HookLogger.w(logTag, "System draw wake settle failed", error)
        }
    }

    fun release(clearReference: Boolean) {
        lastSystemDrawWakePulseAt = 0L
        val wakeLock = systemDrawWakeLock
        if (clearReference) systemDrawWakeLock = null
        if (wakeLock == null) return
        try {
            if (wakeLock.isHeld) wakeLock.release()
        } catch (error: Exception) {
            HookLogger.w(logTag, "System draw wake release failed", error)
        }
    }

    fun detach() {
        setRenewalActive(active = false, settle = false)
        release(clearReference = true)
        lastDrawWakePulseResult = null
        lastDrawWakeRuntimeClass = ""
    }

    private fun ensureWakeLock(root: ViewGroup): PowerManager.WakeLock? {
        systemDrawWakeLock?.let { return it }
        val appContext = root.context.applicationContext ?: root.context
        val powerManager = try {
            appContext.getSystemService(PowerManager::class.java)
        } catch (_: Exception) {
            null
        } ?: return null
        return try {
            powerManager.newWakeLock(POWER_MANAGER_DRAW_WAKE_LOCK, SYSTEM_DRAW_WAKE_TAG).apply {
                setReferenceCounted(false)
            }.also { systemDrawWakeLock = it }
        } catch (_: Exception) {
            null
        }
    }

    private fun reportPulse(
        result: AodDrawWakePulseResult,
        runtimeClass: String,
        error: Exception? = null
    ) {
        if (!shouldLogDrawWakePulseResult(lastDrawWakePulseResult, result) &&
            runtimeClass == lastDrawWakeRuntimeClass
        ) return
        lastDrawWakePulseResult = result
        lastDrawWakeRuntimeClass = runtimeClass
        val message = "Draw wake pulse result=${result.name.lowercase()} " +
            "class=${runtimeClass.ifEmpty { "none" }}"
        if (result == AodDrawWakePulseResult.SUCCESS) HookLogger.i(logTag, message)
        else HookLogger.w(logTag, message, error)
    }

    companion object {
        private const val POWER_MANAGER_DRAW_WAKE_LOCK = 0x00000080
        private const val SYSTEM_DRAW_WAKE_TAG = "HyperGlow:AodDraw"
        internal const val DRAW_WAKE_LOCK_MS = 5_500L
        internal const val DRAW_WAKE_RENEW_INTERVAL_MS = DRAW_WAKE_LOCK_MS / 2L
        internal const val DRAW_WAKE_SETTLE_MS = 500L
    }
}
