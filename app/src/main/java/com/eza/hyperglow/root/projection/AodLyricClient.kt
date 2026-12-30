package com.eza.hyperglow.root.projection

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.os.UserHandle
import com.eza.hyperglow.aod.AodStateWireBundleCodec
import com.eza.hyperglow.aod.AodStateWireCodec
import com.eza.hyperglow.aod.AodStateWireMessage
import com.eza.hyperglow.aod.IAodLyricBridge
import com.eza.hyperglow.aod.IAodLyricCallback
import com.eza.hyperglow.root.capability.XiaomiCapabilityBundleCodec
import com.eza.hyperglow.root.capability.XiaomiCapabilityReport
import com.eza.hyperglow.root.capability.missingProbeNames
import com.eza.hyperglow.root.customization.CompiledCustomizationBundleCodec
import com.eza.hyperglow.root.customization.CompiledCustomizationBundleCodec.WirePayload
import com.eza.hyperglow.root.platform.HostCapabilityRegistry
import com.eza.hyperglow.root.platform.HookLogger

private const val RETRY_DELAY_BASE_MS = 1_000L
private const val RETRY_DELAY_CAP_MS = 30_000L

/**
 * Whether an arriving state message may replace one that has not been delivered yet.
 *
 * The mailbox holds a single latest message, which is right for two snapshots: the newer one
 * supersedes the older. A keepalive is not a substitute for a snapshot. It only renews the snapshot
 * the consumer already holds and carries the revision of a snapshot it assumes arrived, so letting
 * it overwrite an undelivered snapshot left the projection one revision behind, rejecting every
 * keepalive that followed, and expiring five seconds later — which withdraws the AOD lifetime
 * guard, replays Xiaomi's hide, and drops the lyrics to the bottom of the screen mid-song.
 *
 * An older message never replaces a newer one: the projection rejects it on arrival, so the newer
 * one it displaced would simply be lost. A full state still replaces a keepalive of its own
 * revision whatever their stamps, because only the full state carries the lyric.
 */
internal fun shouldReplacePendingState(
    pending: AodStateWireMessage?,
    incoming: AodStateWireMessage
): Boolean {
    if (pending == null) return true
    val incomingIsKeepAlive = incoming is AodStateWireMessage.KeepAlive
    val pendingIsKeepAlive = pending is AodStateWireMessage.KeepAlive
    if (incomingIsKeepAlive && !pendingIsKeepAlive) return false
    if (incoming.revision != pending.revision) return incoming.revision > pending.revision
    return incomingIsKeepAlive != pendingIsKeepAlive ||
        incoming.updatedAtElapsedMs >= pending.updatedAtElapsedMs
}

/**
 * Preserve a pending state while applying a newer same-revision heartbeat to its scalar fields. A
 * heartbeat cannot carry the lyric body, but dropping it here lets a stale `keepAlive=false` expire
 * the AOD lease before the next full snapshot arrives.
 */
internal fun mergePendingKeepAlive(
    pending: AodStateWireMessage?,
    incoming: AodStateWireMessage.KeepAlive
): AodStateWireMessage? {
    if (pending == null ||
        pending.revision != incoming.revision ||
        pending.userId != incoming.userId ||
        incoming.updatedAtElapsedMs <= pending.updatedAtElapsedMs
    ) return null
    return when (pending) {
        is AodStateWireMessage.Snapshot -> pending.copy(
            updatedAtElapsedMs = incoming.updatedAtElapsedMs,
            keepAlive = incoming.keepAlive,
            wakeSignal = incoming.wakeSignal,
            playbackActive = incoming.playbackActive,
            pauseRetentionEligible = incoming.pauseRetentionEligible
        )
        is AodStateWireMessage.Hidden -> pending.copy(
            updatedAtElapsedMs = incoming.updatedAtElapsedMs,
            keepAlive = incoming.keepAlive,
            wakeSignal = incoming.wakeSignal,
            playbackActive = incoming.playbackActive,
            pauseRetentionEligible = incoming.pauseRetentionEligible
        )
        is AodStateWireMessage.KeepAlive -> null
    }
}

internal class GenerationBoundLatest<T> {
    private var generation = -1L
    private var value: T? = null

    fun offer(generation: Long, currentGeneration: Long, value: T): Boolean {
        if (generation != currentGeneration) return false
        this.generation = generation
        this.value = value
        return true
    }

    fun peek(currentGeneration: Long): T? = value.takeIf { generation == currentGeneration }

    fun take(currentGeneration: Long): T? {
        val result = value.takeIf { generation == currentGeneration }
        clear()
        return result
    }

    fun clear() {
        generation = -1L
        value = null
    }
}

internal class AodLyricClient(
    private val onConfiguration: (WirePayload) -> Unit,
    private val onState: (AodStateWireMessage) -> Unit,
    private val onDisconnected: () -> Unit,
    private val capabilitySnapshotProvider: () -> XiaomiCapabilityReport =
        HostCapabilityRegistry::snapshot
) : LyricProjectionClient {
    private val mainHandler = Handler(Looper.getMainLooper())
    private var context: Context? = null
    private var bindingUser: UserHandle? = null
    private var bridge: IAodLyricBridge? = null
    private var connection: ServiceConnection? = null
    private var callback: IAodLyricCallback? = null
    private var bound = false
    // Binder threads check both against the mailboxes, so every write happens under this monitor.
    // Volatile covers the main-thread reads that do not take it.
    @Volatile
    private var stopped = true
    @Volatile
    private var bindingGeneration = 0L
    private var lastCapabilityReportGeneration = -1L
    private var lastCapabilityReportSignature: String? = null
    private var bindAttemptCount = 0
    private var retryAttempt = 0
    private var bindUserId = -1
    private var lastNoBridgeReportElapsedMs = -1L
    private val connectWatchdog = Runnable { onConnectWatchdog() }
    private val pendingConfiguration = GenerationBoundLatest<WirePayload>()
    private val pendingState = GenerationBoundLatest<AodStateWireMessage>()
    private val retry = Runnable { attemptBind() }
    private val deliverCapabilityReport = Runnable { if (!stopped) reportCapabilities() }
    private val deliverConfiguration = Runnable {
        val configuration = synchronized(this) {
            if (stopped) {
                pendingConfiguration.clear()
                null
            } else {
                pendingConfiguration.take(bindingGeneration)
            }
        } ?: return@Runnable
        try {
            onConfiguration(configuration)
        } catch (error: Exception) {
            HookLogger.e(TAG, "Configuration apply failed", error)
        }
    }
    private val deliverState = Runnable {
        val state = synchronized(this) {
            if (stopped) {
                pendingState.clear()
                null
            } else {
                pendingState.take(bindingGeneration)
            }
        } ?: return@Runnable
        try {
            onState(state)
        } catch (error: Exception) {
            HookLogger.e(TAG, "State apply failed", error)
        }
    }

    private fun createCallback(generation: Long) = object : IAodLyricCallback.Stub() {
        override fun onConfiguration(configuration: Bundle?) {
            if (configuration == null) return
            synchronized(this@AodLyricClient) {
                if (stopped || generation != bindingGeneration) return
            }
            // This callback is one-way Binder. Never retain its Bundle past this method.
            val ownedPayload = try {
                CompiledCustomizationBundleCodec.snapshotFromBundle(configuration)
            } catch (error: Exception) {
                HookLogger.w(TAG, "Rejected malformed configuration payload", error)
                return
            }
            if (ownedPayload == null) {
                HookLogger.w(TAG, "Rejected invalid configuration payload")
                return
            }
            synchronized(this@AodLyricClient) {
                if (stopped || !pendingConfiguration.offer(
                        generation = generation,
                        currentGeneration = bindingGeneration,
                        value = ownedPayload
                    )
                ) return
            }
            mainHandler.removeCallbacks(deliverConfiguration)
            mainHandler.post(deliverConfiguration)
        }

        override fun onState(state: Bundle?) {
            if (state == null) return
            synchronized(this@AodLyricClient) {
                if (stopped || generation != bindingGeneration) return
            }
            // Decode while Binder owns the Bundle; only the immutable message crosses callback return.
            val ownedEnvelope = try {
                AodStateWireBundleCodec.envelopeFromBundle(state)
            } catch (error: Exception) {
                HookLogger.w(TAG, "Rejected malformed state payload", error)
                return
            }
            val ownedMessage = AodStateWireCodec.decode(ownedEnvelope)
            if (ownedMessage == null) {
                HookLogger.w(
                    TAG,
                    "Rejected invalid state payload reason=" +
                        AodStateWireCodec.decodeRejectReason(ownedEnvelope)
                )
                return
            }
            synchronized(this@AodLyricClient) {
                if (stopped || generation != bindingGeneration) return
                val pending = pendingState.peek(bindingGeneration)
                val merged = if (ownedMessage is AodStateWireMessage.KeepAlive) {
                    mergePendingKeepAlive(pending, ownedMessage)
                } else null
                if (merged != null) {
                    if (!pendingState.offer(
                            generation = generation,
                            currentGeneration = bindingGeneration,
                            value = merged
                        )
                    ) return
                    HookLogger.i(
                        TAG,
                        "Keepalive merged into pending state revision=${merged.revision}"
                    )
                } else if (!shouldReplacePendingState(pending, ownedMessage)) {
                    HookLogger.i(
                        TAG,
                        "State superseded by pending revision=${pending?.revision} " +
                            "incoming=${ownedMessage.revision}"
                    )
                    return
                }
                if (merged == null && !pendingState.offer(
                        generation = generation,
                        currentGeneration = bindingGeneration,
                        value = ownedMessage
                    )
                ) return
            }
            mainHandler.removeCallbacks(deliverState)
            mainHandler.post(deliverState)
        }
    }

    private fun createConnection(generation: Long, registeredCallback: IAodLyricCallback) =
        object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                if (stopped || generation != bindingGeneration || connection !== this) return
                mainHandler.removeCallbacks(connectWatchdog)
                val remote = IAodLyricBridge.Stub.asInterface(service) ?: run {
                    HookLogger.bootstrap(TAG, "bridge_service_null")
                    resetBindingAndRetry(generation, this)
                    return
                }
                bridge = remote
                HookLogger.bootstrap(TAG, "bridge_service_connected")
                try {
                    remote.registerCallback(registeredCallback)
                    HookLogger.bootstrap(TAG, "bridge_callback_registered")
                    HookLogger.i(TAG, "Bridge connected")
                    retryAttempt = 0
                    reportCapabilities()
                } catch (error: Exception) {
                    HookLogger.bootstrap(TAG, "bridge_callback_registration_failed")
                    HookLogger.w(TAG, "Bridge callback registration failed", error)
                    resetBindingAndRetry(generation, this)
                }
            }

            override fun onServiceDisconnected(name: ComponentName?) {
                HookLogger.bootstrap(TAG, "bridge_service_disconnected attempt=$bindAttemptCount")
                resetBindingAndRetry(generation, this)
            }
            override fun onBindingDied(name: ComponentName?) {
                HookLogger.bootstrap(TAG, "bridge_binding_died attempt=$bindAttemptCount")
                resetBindingAndRetry(generation, this)
            }
            override fun onNullBinding(name: ComponentName?) {
                HookLogger.bootstrap(TAG, "bridge_null_binding attempt=$bindAttemptCount")
                resetBindingAndRetry(generation, this)
            }
        }

    override fun bind(hostContext: Context?, userId: Int) {
        if (hostContext == null) {
            HookLogger.bootstrap(TAG, "bridge_bind_skipped_no_context")
            HookLogger.w(TAG, "Bind skipped without host context")
            return
        }
        val userUid = userId.toLong() * PER_USER_RANGE
        if (userId < 0 || userUid > Int.MAX_VALUE) {
            HookLogger.bootstrap(TAG, "bridge_bind_skipped_invalid_user")
            HookLogger.w(TAG, "Bind skipped for invalid selected user")
            return
        }
        context = hostContext.applicationContext ?: hostContext
        bindingUser = UserHandle.getUserHandleForUid(userUid.toInt())
        bindUserId = userId
        synchronized(this) { stopped = false }
        HostCapabilityRegistry.setReportChangedListener(::requestCapabilityReport)
        HookLogger.bootstrap(TAG, "bridge_bind_requested user=${userId.coerceIn(-1, 99_999)}")
        attemptBind()
    }

    private fun attemptBind() {
        if (stopped || bound) return
        val appContext = context ?: return
        val user = bindingUser ?: return
        val generation = synchronized(this) { ++bindingGeneration }
        bindAttemptCount++
        retryAttempt++
        val registeredCallback = createCallback(generation)
        val serviceConnection = createConnection(generation, registeredCallback)
        callback = registeredCallback
        connection = serviceConnection
        bound = try {
            appContext.bindServiceAsUser(
                Intent().setComponent(ComponentName(APP_PACKAGE, SERVICE_CLASS)),
                serviceConnection,
                Context.BIND_AUTO_CREATE,
                user
            )
        } catch (error: Exception) {
            HookLogger.w(TAG, "Bind failed", error)
            false
        }
        if (shouldLogBindAttempt(retryAttempt)) {
            HookLogger.bootstrap(
                TAG,
                if (bound) {
                    "bridge_bind_accepted attempt=$bindAttemptCount"
                } else {
                    "bridge_bind_rejected attempt=$bindAttemptCount " +
                        "user=${bindUserId.coerceIn(-1, 99_999)}"
                }
            )
        }
        if (!bound) {
            // A refused bind still registers the connection with LoadedApk; retries run every 30 s
            // for as long as the app is missing or stopped, so each one has to be released.
            runCatching { appContext.unbindService(serviceConnection) }
            callback = null
            connection = null
            scheduleRetry()
        } else {
            mainHandler.removeCallbacks(connectWatchdog)
            mainHandler.postDelayed(connectWatchdog, CONNECT_WATCHDOG_MS)
        }
    }

    private fun onConnectWatchdog() {
        if (stopped || !bound || bridge != null) return
        HookLogger.bootstrap(
            TAG,
            "bridge_connect_timeout attempt=$bindAttemptCount " +
                "user=${bindUserId.coerceIn(-1, 99_999)}"
        )
    }

    private fun resetBindingAndRetry(generation: Long, serviceConnection: ServiceConnection) {
        mainHandler.post {
            if (stopped || generation != bindingGeneration || connection !== serviceConnection) return@post
            mainHandler.removeCallbacks(connectWatchdog)
            mainHandler.removeCallbacks(deliverConfiguration)
            mainHandler.removeCallbacks(deliverState)
            synchronized(this) {
                bindingGeneration++
                pendingConfiguration.clear()
                pendingState.clear()
            }
            bridge = null
            callback = null
            connection = null
            lastNoBridgeReportElapsedMs = -1L
            if (bound) context?.let {
                try {
                    it.unbindService(serviceConnection)
                } catch (_: Exception) {
                }
            }
            bound = false
            try {
                onDisconnected()
            } catch (_: Exception) {
            }
            scheduleRetry()
        }
    }

    private fun scheduleRetry() {
        if (stopped) return
        mainHandler.removeCallbacks(retry)
        mainHandler.postDelayed(retry, retryDelayMs(retryAttempt))
    }

    /** Hook installs report in bursts from class-loader threads; one report on main covers them. */
    private fun requestCapabilityReport() {
        mainHandler.removeCallbacks(deliverCapabilityReport)
        mainHandler.post(deliverCapabilityReport)
    }

    override fun unbind() {
        HostCapabilityRegistry.setReportChangedListener(null)
        mainHandler.removeCallbacks(deliverCapabilityReport)
        synchronized(this) {
            stopped = true
            bindingGeneration++
            pendingConfiguration.clear()
            pendingState.clear()
        }
        mainHandler.removeCallbacks(connectWatchdog)
        mainHandler.removeCallbacks(retry)
        mainHandler.removeCallbacks(deliverConfiguration)
        mainHandler.removeCallbacks(deliverState)
        try {
            callback?.let {
                try {
                    bridge?.unregisterCallback(it)
                } catch (_: Exception) {
                }
            }
        } finally {
            try {
                val serviceConnection = connection
                if (bound && serviceConnection != null) {
                    context?.let {
                        try {
                            it.unbindService(serviceConnection)
                        } catch (_: Exception) {
                        }
                    }
                }
            } finally {
                bridge = null
                callback = null
                connection = null
                retryAttempt = 0
                bindAttemptCount = 0
                lastCapabilityReportGeneration = -1L
                lastCapabilityReportSignature = null
                lastNoBridgeReportElapsedMs = -1L
                context = null
                bindingUser = null
                bound = false
            }
        }
    }

    override fun reportCapabilities() {
        if (Looper.myLooper() != Looper.getMainLooper()) return requestCapabilityReport()
        val remote = bridge
        if (remote == null) {
            val now = SystemClock.elapsedRealtime()
            if (lastNoBridgeReportElapsedMs < 0L ||
                now - lastNoBridgeReportElapsedMs >= NO_BRIDGE_REPORT_MARKER_INTERVAL_MS
            ) {
                lastNoBridgeReportElapsedMs = now
                HookLogger.bootstrap(TAG, "capability_report_skipped_no_bridge")
            }
            return
        }
        try {
            val snapshot = capabilitySnapshotProvider()
            val signature = capabilityReportSignature(snapshot)
            if (lastCapabilityReportGeneration == bindingGeneration &&
                lastCapabilityReportSignature == signature
            ) {
                return
            }
            remote.reportCapabilities(XiaomiCapabilityBundleCodec.toBundle(snapshot))
            lastCapabilityReportGeneration = bindingGeneration
            lastCapabilityReportSignature = signature
            val present = snapshot.rawProbes.values.count { it }
            HookLogger.bootstrap(
                TAG,
                "capability_report_sent probes=$present/${snapshot.rawProbes.size} " +
                    "profile=${snapshot.profileState.wireValue} " +
                    "missing=${missingProbeNames(snapshot.rawProbes)}"
            )
        } catch (error: Exception) {
            HookLogger.bootstrap(TAG, "capability_report_failed")
            HookLogger.w(TAG, "Capability report failed", error)
        }
    }

    companion object {
        private const val TAG = "AodLyricClient"
        private const val APP_PACKAGE = "com.eza.hyperglow"
        private const val SERVICE_CLASS = "com.eza.hyperglow.aod.AodLyricBridgeService"
        private const val PER_USER_RANGE = 100_000L
        private const val NO_BRIDGE_REPORT_MARKER_INTERVAL_MS = 5_000L
        private const val CONNECT_WATCHDOG_MS = 5_000L
    }
}

internal fun capabilityReportSignature(snapshot: XiaomiCapabilityReport): String = buildString {
    append(snapshot.protocolVersion).append('|')
    append(snapshot.systemUiVersion).append('|')
    append(snapshot.aodVersion).append('|')
    append(snapshot.profileState.wireValue).append('|')
    append(snapshot.capabilities.map { it.name }.sorted().joinToString(",")).append('|')
    append(
        snapshot.rawProbes.entries
            .sortedBy { it.key.name }
            .joinToString(",") { "${it.key.name}=${it.value}" }
    ).append('|')
    append(
        snapshot.hookInstallOutcomes.entries
            .sortedBy { it.key.wireKey }
            .joinToString(",") { "${it.key.wireKey}=${it.value.wireValue}" }
    ).append('|')
    append(snapshot.presentationStatus.evidenceMarkers.sorted().joinToString(","))
}

internal fun retryDelayMs(attempt: Int): Long {
    if (attempt <= 0) return RETRY_DELAY_BASE_MS
    var delay = RETRY_DELAY_BASE_MS
    repeat((attempt - 1).coerceAtMost(5)) {
        delay = (delay * 2L).coerceAtMost(RETRY_DELAY_CAP_MS)
    }
    return delay
}

internal fun shouldLogBindAttempt(attempt: Int): Boolean = when {
    attempt <= 0 -> false
    attempt <= 3 -> true
    attempt == 5 || attempt == 10 || attempt == 20 -> true
    attempt >= 50 && attempt % 50 == 0 -> true
    else -> false
}
