package com.eza.hyperglow.aod

import android.content.Context
import android.os.SystemClock
import com.eza.hyperglow.logging.AppLog
import com.eza.hyperglow.bridge.SpicyBridgeDocument
import com.eza.hyperglow.bridge.SpicyBridgeState
import com.eza.hyperglow.bridge.SpicyBridgeStore
import com.eza.hyperglow.bridge.spicyBridgeDocumentMismatch
import com.eza.hyperglow.customization.SceneCompiler
import com.eza.hyperglow.producer.LyricProducerArbiter
import com.eza.hyperglow.logging.currentProcessUserId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

internal data class FallbackRefreshSession(
    val producerId: String,
    val generation: Int,
    val trackUri: String,
    val status: String
)

internal data class ProjectionSessionIdentity(
    val producerId: String,
    val generation: Int,
    val trackUri: String
) {
    companion object {
        fun from(state: SpicyBridgeState) = ProjectionSessionIdentity(
            producerId = state.producerId,
            generation = state.generation,
            trackUri = state.trackUri
        )
    }
}

internal data class ProjectionPublicationToken(
    val generation: Long,
    val session: ProjectionSessionIdentity
)

internal class ProjectionPublicationGuard {
    private var generation = 0L
    private var activeSession: ProjectionSessionIdentity? = null

    @Synchronized
    fun begin(state: SpicyBridgeState?): ProjectionPublicationToken? {
        generation++
        activeSession = state?.let(ProjectionSessionIdentity::from)
        return activeSession?.let { ProjectionPublicationToken(generation, it) }
    }

    @Synchronized
    fun current(state: SpicyBridgeState): ProjectionPublicationToken? {
        val session = ProjectionSessionIdentity.from(state)
        if (session != activeSession) return null
        return ProjectionPublicationToken(generation, session)
    }

    @Synchronized
    fun invalidate() {
        generation++
        activeSession = null
    }

    @Synchronized
    fun canPublish(
        token: ProjectionPublicationToken,
        candidate: SpicyBridgeState,
        current: SpicyBridgeState?,
        capturedDocument: Any?,
        currentDocument: Any?
    ): Boolean = token.generation == generation &&
        token.session == activeSession &&
        candidate === current &&
        ProjectionSessionIdentity.from(candidate) == token.session &&
        capturedDocument === currentDocument

    // Invalidation waits for an accepted commit, or wins before its final validation. The lock
    // order is engine -> guard -> bridge; the bridge never acquires the guard or engine monitor.
    @Synchronized
    fun publishIfCurrent(validate: () -> Boolean, publish: () -> Unit): Boolean {
        if (!validate()) return false
        publish()
        return true
    }
}

internal class ProjectionReleaseGate {
    private var generation = 0L

    @Synchronized
    fun schedule(): Long = ++generation

    @Synchronized
    fun cancel() {
        generation++
    }

    @Synchronized
    fun isCurrent(token: Long): Boolean = token == generation
}

internal fun isFreshProjectionSession(
    current: SpicyBridgeState?,
    expected: ProjectionSessionIdentity,
    nowElapsedMs: Long
): Boolean = current != null && ProjectionSessionIdentity.from(current) == expected &&
    nowElapsedMs - current.receivedAtElapsedMs <= SpicyBridgeStore.STALE_AFTER_MS

internal fun shouldSkipSupersededProjectionSample(
    sample: SpicyBridgeState,
    current: SpicyBridgeState?,
    nowElapsedMs: Long
): Boolean = sample !== current &&
    isFreshProjectionSession(current, ProjectionSessionIdentity.from(sample), nowElapsedMs)

/**
 * Polls for a producer that went quiet, but only while a state is held. This process stays in the
 * foreground around the clock, so an unconditional poll woke it every second with nothing playing.
 */
internal suspend fun expireWhileStateHeld(
    states: Flow<SpicyBridgeState?>,
    expireIfStale: () -> Unit
) {
    states.map { it != null }.distinctUntilChanged().collectLatest { held ->
        while (held) {
            delay(STALE_POLL_MS)
            expireIfStale()
        }
    }
}

private const val STALE_POLL_MS = 1_000L

object AodProjectionEngine {
    private val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
    private var scheduler: Job? = null
    private var transitionKeepAlive: Job? = null
    private var fallbackSession: FallbackRefreshSession? = null
    private var releaseJob: Job? = null
    private var documentClearJob: Job? = null
    private var pauseConfirmJob: Job? = null
    private var pendingPauseSession: ProjectionSessionIdentity? = null
    private var confirmedPauseSession: ProjectionSessionIdentity? = null
    private var sessionKey = ""
    @Volatile
    private var lastKeepAliveAt = 0L
    @Volatile
    private var lastKeepAliveIntent = false
    private var lastDocumentMismatch = ""
    private var lastDocumentSkew = ""
    @Volatile
    private var lastAodEnabled: Boolean? = null
    @Volatile
    private var lastCustomizationPublishAt = Long.MIN_VALUE
    private var started = false
    private var appContext: Context? = null
    private val producers = LyricProducerArbiter.Default
    private val publicationGuard = ProjectionPublicationGuard()
    private val releaseGate = ProjectionReleaseGate()
    private val powerSessionPolicy = AodPowerSessionPolicy()
    private val metadataIntroPolicy = SongMetadataIntroPolicy()
    private val responseCreditOutroPolicy = ResponseCreditOutroPolicy()

    @Synchronized
    fun start(context: Context) {
        if (started) return
        appContext = context.applicationContext
        started = true
        publishCustomizationIfDue(SystemClock.elapsedRealtime())
        producers.start()
        scope.launch {
            producers.updates.collect(::handleState)
        }
        scope.launch {
            expireWhileStateHeld(producers.updates) { producers.expireIfStale() }
        }
    }

    @Synchronized
    private fun handleState(state: SpicyBridgeState?) {
        // A queued sample can be replaced by another Binder update before collection. Skip it
        // before changing session/document state; the current sample will drive pause or playback.
        if (state != null && shouldSkipSupersededProjectionSample(
                state, producers.currentState(), SystemClock.elapsedRealtime()
            )
        ) return
        val publicationToken = publicationGuard.begin(state)
        if (state == null) {
            stopScheduler()
            cancelPauseConfirmation()
            scheduleRelease()
            scheduleDocumentClear()
            return
        }
        cancelDocumentClear()
        val heldDocument = producers.currentDocument()
        if (shouldClearMismatchedDocument(heldDocument, state)) {
            heldDocument?.let { logDocumentMismatch(it, state) }
            producers.clearDocument()
        } else {
            heldDocument?.let { logDocumentIdentitySkew(it, state) }
        }
        cancelRelease()
        if (!producers.isCurrentActive(state)) {
            if (shouldSkipSupersededProjectionSample(
                    state, producers.currentState(), SystemClock.elapsedRealtime()
                )
            ) return
            cancelPauseConfirmation()
            releaseNow(playbackActive = false)
            return
        }
        if (!state.playing) {
            val session = ProjectionSessionIdentity.from(state)
            if (!shouldOpenPauseGrace(session, confirmedPauseSession)) {
                cancelPendingPauseConfirmation()
                releaseNow(playbackActive = false, pauseRetentionEligible = true)
            } else if (isPlayingTransportGap(state)) {
                cancelPendingPauseConfirmation()
                releaseNow(playbackActive = true)
            } else {
                schedulePauseConfirmation(session)
            }
            return
        }
        cancelPauseConfirmation()
        if (shouldShowPlaybackFallback(state.status, state.playing)) {
            stopScheduler()
            project(state, publicationToken = requireNotNull(publicationToken))
            startStatusKeepAlive(state)
            return
        }
        if (state.status != "ready") {
            releaseNow(playbackActive = state.playing)
            return
        }
        stopStatusKeepAlive()
        ensureScheduler(state)
        project(state, publicationToken = requireNotNull(publicationToken))
    }

    @Synchronized
    private fun ensureScheduler(state: SpicyBridgeState) {
        val key = "${state.producerId}:${state.generation}:${state.trackUri}"
        if (scheduler?.isActive == true && sessionKey == key) return
        stopScheduler()
        val expectedSession = ProjectionSessionIdentity.from(state)
        sessionKey = key
        scheduler = scope.launch {
            while (true) {
                val current = producers.currentState() ?: break
                val now = SystemClock.elapsedRealtime()
                if (!isFreshProjectionSession(current, expectedSession, now) ||
                    current.status != "ready" || !current.playing
                ) break
                val publicationToken = publicationGuard.current(current) ?: break
                // A replaced sample must not stop this session's ticker. Final publication still
                // requires the exact live sample; a rejected tick cannot renew the old snapshot.
                if (project(current, now, publicationToken) && keepAliveDue(lastKeepAliveAt, now)) {
                    AodStateBridge.refreshVisibleState()
                    lastKeepAliveAt = now
                }
                delay(100L)
            }
        }
    }

    @Synchronized
    private fun startStatusKeepAlive(state: SpicyBridgeState) {
        if (!AodStateBridge.hasVisibleState()) return
        val expected = fallbackRefreshSession(state)
        if (transitionKeepAlive?.isActive == true && fallbackSession == expected) return
        stopStatusKeepAlive()
        fallbackSession = expected
        val expectedSession = ProjectionSessionIdentity.from(state)
        transitionKeepAlive = scope.launch {
            while (true) {
                delay(FALLBACK_REFRESH_INTERVAL_MS)
                val current = producers.currentState() ?: break
                val now = SystemClock.elapsedRealtime()
                if (!isFreshProjectionSession(current, expectedSession, now) ||
                    !canRefreshFallback(expected, current)
                ) break
                val publicationToken = publicationGuard.current(current) ?: break
                if (project(current, now, publicationToken) && keepAliveDue(lastKeepAliveAt, now)) {
                    AodStateBridge.refreshVisibleState()
                    lastKeepAliveAt = now
                }
            }
        }
    }

    @Synchronized
    private fun stopStatusKeepAlive() {
        transitionKeepAlive?.cancel()
        transitionKeepAlive = null
        fallbackSession = null
    }

    /**
     * A non-playing edge is provisional. Spotify reports the old generation as not playing about a
     * second before the next track arrives, so an immediate pause classification releases AOD
     * lifetime and replays Xiaomi's hide in the middle of a song change. The edge is published as a
     * still-playing transport gap first; only a producer that is still non-playing on the same
     * session after the bounded window becomes real pause retention.
     */
    @Synchronized
    private fun schedulePauseConfirmation(session: ProjectionSessionIdentity) {
        if (pauseConfirmJob?.isActive == true && pendingPauseSession == session) return
        cancelPendingPauseConfirmation()
        pendingPauseSession = session
        releaseNow(playbackActive = true)
        pauseConfirmJob = scope.launch {
            val steps = pauseConfirmDelayStepsMs()
            steps.forEachIndexed { index, stepMs ->
                delay(stepMs)
                if (index < steps.lastIndex && isPendingPauseConfirmation(session)) {
                    AodStateBridge.refreshActiveHiddenState()
                }
            }
            confirmPause(session)
        }
    }

    @Synchronized
    private fun isPendingPauseConfirmation(session: ProjectionSessionIdentity): Boolean =
        pendingPauseSession == session

    @Synchronized
    private fun confirmPause(session: ProjectionSessionIdentity) {
        if (pendingPauseSession != session) return
        pauseConfirmJob = null
        pendingPauseSession = null
        val current = producers.currentState()
        if (!shouldCommitPauseRetention(
                pendingSession = session,
                current = current,
                currentActive = current != null && producers.isCurrentActive(current)
            )
        ) return
        confirmedPauseSession = session
        releaseNow(playbackActive = false, pauseRetentionEligible = true)
    }

    @Synchronized
    private fun cancelPendingPauseConfirmation() {
        pauseConfirmJob?.cancel()
        pauseConfirmJob = null
        pendingPauseSession = null
    }

    @Synchronized
    private fun cancelPauseConfirmation() {
        cancelPendingPauseConfirmation()
        confirmedPauseSession = null
    }

    @Synchronized
    private fun scheduleRelease() {
        if (releaseJob?.isActive == true) return
        val releaseToken = releaseGate.schedule()
        releaseJob = scope.launch {
            delay(TRANSITION_GRACE_MS)
            releaseIfCurrent(releaseToken)
        }
    }

    @Synchronized
    private fun releaseIfCurrent(releaseToken: Long) {
        if (!releaseGate.isCurrent(releaseToken)) return
        val current = producers.currentState()
        if (current != null && producers.isCurrentActive(current) && current.playing) return
        releaseJob = null
        // The producer clears the old session at a song boundary before the next one exists, so an
        // absent session means playback state is unknown, not stopped. Asserting a stop there
        // withdrew Xiaomi lifetime suppression for the length of every boundary that outran the
        // transition grace. A session that is present and not playing is a real pause and still
        // releases. Holding across an absent session is bounded by the SystemUI power grace, which
        // expires on its own if no next session arrives.
        releaseNow(playbackActive = current == null && lastKeepAliveIntent)
    }

    @Synchronized
    private fun cancelRelease() {
        releaseGate.cancel()
        releaseJob?.cancel()
        releaseJob = null
    }

    /**
     * A null producer state is a transport gap, not proof that the timed document ended. Spotify can
     * withdraw state while rebuilding the same session; clearing the document immediately degraded
     * the returning song to line fallback and expired keepalive at the presentation lease.
     */
    @Synchronized
    private fun scheduleDocumentClear() {
        if (documentClearJob?.isActive == true) return
        val retainedDocument = producers.currentDocument() ?: return
        documentClearJob = scope.launch {
            delay(DOCUMENT_TRANSPORT_GRACE_MS)
            clearDocumentAfterTransportGrace(retainedDocument)
        }
    }

    @Synchronized
    private fun clearDocumentAfterTransportGrace(retainedDocument: SpicyBridgeDocument) {
        documentClearJob = null
        if (shouldClearRetainedDocument(
                retainedDocument = retainedDocument,
                currentDocument = producers.currentDocument(),
                currentState = producers.currentState()
            )
        ) producers.clearDocument()
    }

    @Synchronized
    private fun cancelDocumentClear() {
        documentClearJob?.cancel()
        documentClearJob = null
    }

    @Synchronized
    private fun releaseNow(
        playbackActive: Boolean = false,
        pauseRetentionEligible: Boolean = false
    ) {
        cancelRelease()
        publicationGuard.invalidate()
        stopStatusKeepAlive()
        stopScheduler()
        if (!playbackActive) powerSessionPolicy.clear()
        val keepAlive = retainedTransportGapKeepAlive(playbackActive, lastKeepAliveIntent)
        if (!keepAlive) lastKeepAliveIntent = false
        AodStateBridge.publish(
            AodDisplayState(
                visible = false,
                playbackActive = playbackActive,
                pauseRetentionEligible = pauseRetentionEligible,
                keepAlive = keepAlive,
                userId = currentProcessUserId()
            )
        )
    }

    private fun project(
        state: SpicyBridgeState,
        now: Long = SystemClock.elapsedRealtime(),
        publicationToken: ProjectionPublicationToken
    ): Boolean {
        publishCustomizationIfDue(now)
        val capturedDocument = producers.currentDocument()
        val document = capturedDocument?.takeIf { it.matches(state) }
        val prefs = appContext?.let(AodRenderPreferences::read) ?: AodRenderConfig()
        val compiled = appContext?.let(CustomizationRepository::loadCompiled)
        val aodProfile = compiled?.profiles?.get(SceneCompiler.SURFACE_AOD)
        val aodEnabled = aodProfile?.enabled ?: prefs.aodEnabled
        logAodEnabledEdge(aodEnabled, profilePresent = aodProfile != null, prefs.aodEnabled)
        val lockscreenEnabled = compiled?.profiles?.get(SceneCompiler.SURFACE_LOCKSCREEN)?.enabled
            ?: prefs.lockscreenEnabled
        val duetEnabled = aodProfile?.duetEnabled ?: prefs.duetEnabled
        metadataIntroPolicy.setDurationMs(prefs.songIntroDurationMs)
        val projectedState = projectToDisplay(
            state = state,
            document = document,
            context = AodProjectionContext(
                userId = currentProcessUserId(),
                nowElapsedMs = now,
                positionMs = projectedPosition(state, now),
                prefs = prefs,
                aodEnabled = aodEnabled,
                lockscreenEnabled = lockscreenEnabled,
                metadataVisible = aodProfile?.metadataVisible ?: (prefs.metadataVisible != "hide"),
                duetEnabled = duetEnabled
            ),
            metadataIntroPolicy = metadataIntroPolicy,
            powerSessionPolicy = powerSessionPolicy,
            responseCreditOutroPolicy = responseCreditOutroPolicy
        )
        return publicationGuard.publishIfCurrent(
            validate = {
                publicationGuard.canPublish(
                    token = publicationToken,
                    candidate = state,
                    current = producers.currentState(),
                    capturedDocument = capturedDocument,
                    currentDocument = producers.currentDocument()
                ) && producers.isCurrentActive(state) && state.playing
            },
            publish = {
                logKeepAliveEdge(projectedState.keepAlive, document, state)
                lastKeepAliveIntent = projectedState.keepAlive
                AodStateBridge.publish(projectedState)
            }
        )
    }

    /**
     * Keepalive edges with the inputs that decided them.
     *
     * Without a document the decision falls back to the bounded song-change lease, and the SystemUI
     * log then shows a guard release with no cause beyond `keepAlive=false`. Naming the document and
     * timing state at the edge is what separates "this song has no timed lyrics" from "the timed
     * document was lost in transport".
     */
    private fun logKeepAliveEdge(
        keepAlive: Boolean,
        document: SpicyBridgeDocument?,
        state: SpicyBridgeState
    ) {
        if (keepAlive == lastKeepAliveIntent) return
        AppLog.i(
            TAG,
            "Keepalive $lastKeepAliveIntent->$keepAlive document=${document != null} " +
                "timed=${document?.let(::hasActualLyricTiming) == true} status=${state.status} " +
                "generation=${state.generation} track=${state.trackUri}"
        )
    }

    /**
     * The projection re-reads the compiled customization on every tick, so a single tick that resolves
     * `aodEnabled` false withdraws the SystemUI lifetime guard, replays Xiaomi's hide, and drops the
     * scene back to the stock clock before the next tick restores it. The edge records which of the
     * two sources answered so a one-tick flip is attributable.
     */
    private fun logAodEnabledEdge(aodEnabled: Boolean, profilePresent: Boolean, preference: Boolean) {
        if (aodEnabled == lastAodEnabled) return
        val previous = lastAodEnabled
        lastAodEnabled = aodEnabled
        if (previous == null) return
        AppLog.i(
            TAG,
            "AOD enabled $previous->$aodEnabled profile=$profilePresent preference=$preference"
        )
    }

    private fun logDocumentMismatch(document: SpicyBridgeDocument, state: SpicyBridgeState) {
        val detail = spicyBridgeDocumentMismatch(document, state) ?: return
        if (detail == lastDocumentMismatch) return
        lastDocumentMismatch = detail
        // Nothing re-requests a discarded document, so the rest of the song projects untimed.
        AppLog.w(TAG, "Discarded mismatched document $detail")
    }

    /**
     * Session bookkeeping can advance while a document for the previous value is still in flight.
     * The document stays usable (see SpicyBridgeDocument.matches); this records the divergence once
     * per distinct value so a later session can tell a benign skew from a real mismatch.
     */
    private fun logDocumentIdentitySkew(document: SpicyBridgeDocument, state: SpicyBridgeState) {
        if (document.producerId == state.producerId && document.generation == state.generation) {
            return
        }
        val detail = "producer document=${document.producerId} state=${state.producerId} " +
            "generation document=${document.generation} state=${state.generation}"
        if (detail == lastDocumentSkew) return
        lastDocumentSkew = detail
        AppLog.i(TAG, "Held document identity skew $detail")
    }

    /**
     * Keepalive intent carried into a release.
     *
     * A non-playing edge inside the confirmation window is published as a still-playing transport
     * gap, and the spec is explicit that song changes never drop AOD. Publishing `keepAlive=false`
     * there contradicted that: the SystemUI coordinator reads `playbackActive` with no keepalive as
     * a withdrawal and releases Xiaomi's lifetime suppression, so every song change unguarded the
     * gap. On a long boundary Xiaomi's hide fired inside it, the panel went dark, and the surface
     * had to be woken and re-placed. Holding the last intent across the gap is what makes the
     * SystemUI-side grace a backstop instead of the only defence.
     *
     * A real release — a confirmed pause, a lost session — carries no intent and withdraws normally.
     */
    internal fun retainedTransportGapKeepAlive(
        playbackActive: Boolean,
        lastKeepAliveIntent: Boolean
    ): Boolean = playbackActive && lastKeepAliveIntent

    internal fun shouldClearMismatchedDocument(
        document: SpicyBridgeDocument?,
        state: SpicyBridgeState
    ): Boolean = document != null && !document.matches(state)

    internal fun shouldClearRetainedDocument(
        retainedDocument: SpicyBridgeDocument?,
        currentDocument: SpicyBridgeDocument?,
        currentState: SpicyBridgeState?
    ): Boolean = retainedDocument != null && currentDocument === retainedDocument && currentState == null

    private fun publishCustomizationIfDue(now: Long) {
        if (lastCustomizationPublishAt != Long.MIN_VALUE &&
            now - lastCustomizationPublishAt < CUSTOMIZATION_REFRESH_MS
        ) return
        val context = appContext ?: return
        lastCustomizationPublishAt = now
        AodStateBridge.publishConfiguration(
            RuntimeCustomization.loadCompiled(context),
            currentProcessUserId()
        )
    }

    @Synchronized
    private fun stopScheduler() {
        scheduler?.cancel()
        scheduler = null
        sessionKey = ""
        lastKeepAliveAt = 0L
    }

    fun projectedPosition(state: SpicyBridgeState, now: Long): Long {
        val projected = if (state.playing) {
            state.positionMs + ((now - state.sampledAtElapsedMs).coerceAtLeast(0L) * state.speed).toLong()
        } else state.positionMs
        return projected.coerceIn(0L, state.durationMs)
    }

    fun keepAliveDue(lastAt: Long, now: Long): Boolean =
        lastAt <= 0L || now - lastAt >= KEEP_ALIVE_INTERVAL_MS

    internal fun fallbackRefreshSession(state: SpicyBridgeState) = FallbackRefreshSession(
        state.producerId,
        state.generation,
        state.trackUri,
        state.status
    )

    internal fun canRefreshFallback(
        expected: FallbackRefreshSession,
        current: SpicyBridgeState
    ): Boolean = current.playing &&
        shouldShowPlaybackFallback(current.status, current.playing) &&
        fallbackRefreshSession(current) == expected

    internal fun fallbackRefreshIntervalMs(): Long = FALLBACK_REFRESH_INTERVAL_MS

    internal fun keepAliveIntervalMs(): Long = KEEP_ALIVE_INTERVAL_MS

    fun shouldShowPlaybackFallback(status: String, playing: Boolean): Boolean =
        playing && (status == "loading" || status == "no_lyrics")

    internal fun isPlayingTransportGap(state: SpicyBridgeState): Boolean =
        !state.playing && state.status == "loading"

    internal fun pauseConfirmWindowMs(): Long = PAUSE_CONFIRM_MS

    internal fun pauseConfirmDelayStepsMs(
        windowMs: Long = PAUSE_CONFIRM_MS,
        intervalMs: Long = KEEP_ALIVE_INTERVAL_MS
    ): List<Long> {
        if (windowMs <= 0L) return emptyList()
        val cadence = intervalMs.coerceAtLeast(1L)
        val steps = mutableListOf<Long>()
        var remaining = windowMs
        while (remaining > 0L) {
            val step = minOf(remaining, cadence)
            steps.add(step)
            remaining -= step
        }
        return steps
    }

    /**
     * The still-playing grace opens once per session. A producer that keeps publishing while paused
     * must not reopen it through either a confirmation window or a `loading` transport gap,
     * otherwise a real pause flaps between keepalive and retention for as long as it lasts.
     */
    internal fun shouldOpenPauseGrace(
        session: ProjectionSessionIdentity,
        confirmedSession: ProjectionSessionIdentity?
    ): Boolean = confirmedSession != session

    /**
     * True only when the producer is still non-playing on the same session after the confirmation
     * window. A resumed producer or a new session means the non-playing edge was a song change.
     */
    internal fun shouldCommitPauseRetention(
        pendingSession: ProjectionSessionIdentity,
        current: SpicyBridgeState?,
        currentActive: Boolean
    ): Boolean = current != null && currentActive && !current.playing &&
        ProjectionSessionIdentity.from(current) == pendingSession

    fun staticPlaybackPlaceholder(status: String): String? =
        "♪".takeIf { status == "no_lyrics" }

    internal fun playbackFallback(status: String, line: String, metadata: String): String? =
        if (status == "loading") metadata.takeIf { it.isNotBlank() }
        else line.takeIf { it.isNotBlank() }

    fun isTimedDocumentType(type: String): Boolean =
        type.equals("Line", ignoreCase = true) || type.equals("Word", ignoreCase = true) ||
            type.equals("Syllable", ignoreCase = true)

    internal fun hasActualLyricTiming(document: SpicyBridgeDocument): Boolean =
        // Instrumental dot rows carry timing windows too, but are not sung lyrics. Counting an
        // interlude-only document as timed kept the AOD in its interlude scene and held keepalive
        // for songs whose provider returned no vocal rows.
        isTimedDocumentType(document.type) && document.rows.any {
            it.role != ROW_ROLE_INTERLUDE && it.endMs > it.startMs
        }

    internal fun shouldKeepAodAlive(
        playing: Boolean,
        aodEnabled: Boolean,
        keepAwake: Boolean,
        keepAwakeUnsynced: Boolean,
        hasTimedLyrics: Boolean
    ): Boolean = playing && aodEnabled && keepAwake &&
        (hasTimedLyrics || keepAwakeUnsynced)

    fun isLineLevelDocumentType(type: String): Boolean =
        type.equals("Line", ignoreCase = true)

    fun isEffectiveLineLevelSync(type: String, wordCount: Int): Boolean =
        isLineLevelDocumentType(type) ||
            (type.equals("Word", ignoreCase = true) ||
                type.equals("Syllable", ignoreCase = true)) && wordCount <= 0

    internal fun sessionWakeSignal(state: SpicyBridgeState, hasTimedLyrics: Boolean): Long {
        val phase = if (hasTimedLyrics) "timed" else "song"
        return "${state.producerId}|${state.generation}|${state.trackUri}|$phase"
            .hashCode()
            .toLong()
            .takeUnless { it == 0L } ?: 1L
    }

    internal fun trackGeneration(state: SpicyBridgeState): Long {
        val identity = "${state.producerId}\u0000${state.generation}\u0000${state.trackUri}"
        return identity.hashCode().toLong() and Long.MAX_VALUE
    }

    /**
     * The consumer expires a projection after five seconds without a message. At one beat per four
     * seconds a single late beat was enough to lose it, which withdrew the AOD lifetime guard and
     * dropped the scene back to the stock clock mid-song. Three beats per window absorb that.
     */
    private const val KEEP_ALIVE_INTERVAL_MS = 1_500L
    private const val FALLBACK_REFRESH_INTERVAL_MS = 1_000L
    private const val TRANSITION_GRACE_MS = 1_500L
    private const val DOCUMENT_TRANSPORT_GRACE_MS = 30_000L
    internal const val PAUSE_CONFIRM_MS = 5_000L
    private const val CUSTOMIZATION_REFRESH_MS = 1_000L
    private const val TAG = "AodProjection"
}
