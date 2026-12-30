package com.eza.hyperglow.diagnostics

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.os.SystemClock
import com.eza.hyperglow.logging.DiagnosticLoggingPreferences
import com.eza.hyperglow.aod.setDiagnosticLogging
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal data class DiagnosticCaptureSession(
    val reportId: String,
    val category: HyperGlowReportCategory,
    val description: String,
    val startedAtUtcMillis: Long,
    val startedAtElapsedMillis: Long,
    val previousDiagnosticLogging: Boolean
)

internal data class FinishedDiagnosticCapture(
    val session: DiagnosticCaptureSession,
    val finishedAtUtcMillis: Long,
    val data: CapturedDiagnosticData
)

internal enum class DiagnosticCaptureLifecycleEvent {
    START,
    FINISH,
    CANCEL,
    TIMEOUT,
    SUCCESSFUL_UPLOAD
}

internal data class DiagnosticCaptureLifecycleAction(
    val diagnosticLoggingEnabled: Boolean,
    val deleteActiveCaptureState: Boolean,
    val deletePendingDraft: Boolean
)

internal fun resolveDiagnosticCaptureLifecycleAction(
    event: DiagnosticCaptureLifecycleEvent,
    previousDiagnosticLogging: Boolean
): DiagnosticCaptureLifecycleAction = when (event) {
    DiagnosticCaptureLifecycleEvent.START -> DiagnosticCaptureLifecycleAction(
        diagnosticLoggingEnabled = true,
        deleteActiveCaptureState = false,
        deletePendingDraft = true
    )
    DiagnosticCaptureLifecycleEvent.FINISH -> DiagnosticCaptureLifecycleAction(
        diagnosticLoggingEnabled = previousDiagnosticLogging,
        deleteActiveCaptureState = true,
        deletePendingDraft = false
    )
    DiagnosticCaptureLifecycleEvent.CANCEL,
    DiagnosticCaptureLifecycleEvent.TIMEOUT -> DiagnosticCaptureLifecycleAction(
        diagnosticLoggingEnabled = previousDiagnosticLogging,
        deleteActiveCaptureState = true,
        deletePendingDraft = true
    )
    DiagnosticCaptureLifecycleEvent.SUCCESSFUL_UPLOAD -> DiagnosticCaptureLifecycleAction(
        diagnosticLoggingEnabled = previousDiagnosticLogging,
        deleteActiveCaptureState = true,
        deletePendingDraft = true
    )
}

internal fun isDiagnosticCaptureExpired(startedAtElapsedMillis: Long, nowElapsedMillis: Long): Boolean =
    startedAtElapsedMillis < 0L || nowElapsedMillis < startedAtElapsedMillis ||
        nowElapsedMillis - startedAtElapsedMillis >= DiagnosticLimits.CAPTURE_TTL_MS

/**
 * A capture turns logging on for itself and puts the user's setting back when it ends. A switch the
 * user moves while it runs becomes that setting; restoring the older one undid their choice up to
 * half an hour later.
 */
internal fun recordLoggingChoiceDuringCapture(prefs: SharedPreferences, enabled: Boolean): Boolean =
    !prefs.getBoolean(KEY_ACTIVE, false) ||
        prefs.edit().putBoolean(KEY_PREVIOUS_LOGGING, enabled).commit()

/** The user's own logging setting, which a running capture hides behind its temporary one. */
internal fun loggingChoiceBehindCapture(prefs: SharedPreferences, effective: Boolean): Boolean =
    if (prefs.getBoolean(KEY_ACTIVE, false)) prefs.getBoolean(KEY_PREVIOUS_LOGGING, false)
    else effective

/**
 * Reads the logging choice to restore when ending [sessionReportId]. Re-reading preferences at
 * session end rather than reusing the [DiagnosticCaptureSession] snapshot taken before log
 * collection keeps a switch moved during collection. Returns null when the capture was already
 * ended or replaced by a newer session.
 */
internal fun resolveLoggingChoiceForSessionEnd(
    prefs: SharedPreferences,
    sessionReportId: String,
    fallbackPreviousLogging: Boolean
): Boolean? {
    if (!prefs.getBoolean(KEY_ACTIVE, false)) return null
    val activeReportId = prefs.getString(KEY_REPORT_ID, "").orEmpty()
    if (activeReportId.isNotEmpty() && activeReportId != sessionReportId) return null
    return prefs.getBoolean(KEY_PREVIOUS_LOGGING, fallbackPreviousLogging)
}

internal fun endDiagnosticCaptureSession(
    prefs: SharedPreferences,
    session: DiagnosticCaptureSession,
    event: DiagnosticCaptureLifecycleEvent,
    applyDiagnosticLogging: (Boolean) -> Boolean,
    clearSession: () -> Unit,
    clearPendingDraft: () -> Unit,
    cancelTimeout: () -> Unit
): Boolean {
    val latestChoice = resolveLoggingChoiceForSessionEnd(
        prefs = prefs,
        sessionReportId = session.reportId,
        fallbackPreviousLogging = session.previousDiagnosticLogging
    ) ?: return false
    val action = resolveDiagnosticCaptureLifecycleAction(event, latestChoice)
    if (!applyDiagnosticLogging(action.diagnosticLoggingEnabled)) return false
    if (action.deleteActiveCaptureState) clearSession()
    if (action.deletePendingDraft) clearPendingDraft()
    cancelTimeout()
    return true
}

internal suspend fun finishDiagnosticCapture(
    session: DiagnosticCaptureSession,
    collect: suspend () -> CapturedDiagnosticData,
    endSession: () -> Boolean,
    nowUtcMillis: () -> Long = System::currentTimeMillis
): FinishedDiagnosticCapture? {
    var restored = false
    val data = try {
        collect()
    } finally {
        restored = endSession()
    }
    if (!restored) return null
    return FinishedDiagnosticCapture(
        session = session,
        finishedAtUtcMillis = nowUtcMillis(),
        data = data
    )
}

private const val KEY_ACTIVE = "active"
private const val KEY_REPORT_ID = "report_id"
private const val KEY_PREVIOUS_LOGGING = "previous_logging"

internal object DiagnosticCaptureManager {
    private const val PREFS = "diagnostic_capture"

    fun recordLoggingChoice(context: Context, enabled: Boolean): Boolean =
        recordLoggingChoiceDuringCapture(
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE),
            enabled
        )

    fun loggingChoice(context: Context): Boolean = loggingChoiceBehindCapture(
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE),
        DiagnosticLoggingPreferences.read(context)
    )

    fun activeSession(context: Context): DiagnosticCaptureSession? {
        expireIfNeeded(context)
        return readSession(context)
    }

    fun start(
        context: Context,
        category: HyperGlowReportCategory,
        description: String
    ): DiagnosticCaptureSession? {
        require(isValidDiagnosticDescription(description))
        if (!cancel(context)) return null
        val previousDiagnosticLogging = DiagnosticLoggingPreferences.read(context)
        val startAction = resolveDiagnosticCaptureLifecycleAction(
            DiagnosticCaptureLifecycleEvent.START,
            previousDiagnosticLogging = previousDiagnosticLogging
        )
        if (startAction.deletePendingDraft) DiagnosticDraftStore.clear(context)
        val session = DiagnosticCaptureSession(
            reportId = DiagnosticReportId.generate(),
            category = category,
            description = description,
            startedAtUtcMillis = System.currentTimeMillis(),
            startedAtElapsedMillis = SystemClock.elapsedRealtime(),
            previousDiagnosticLogging = previousDiagnosticLogging
        )
        if (!writeSession(context, session)) return null
        if (!setDiagnosticLogging(context, startAction.diagnosticLoggingEnabled)) {
            clearSession(context)
            return null
        }
        scheduleTimeout(context, session.startedAtElapsedMillis)
        return session
    }

    suspend fun finish(context: Context): FinishedDiagnosticCapture? {
        val session = activeSession(context) ?: return null
        return finishDiagnosticCapture(
            session = session,
            collect = {
                withContext(Dispatchers.IO) {
                    DiagnosticCaptureCollector(DiagnosticRootProcessRunner)
                        .collect(
                            session.startedAtUtcMillis,
                            context.applicationInfo.sourceDir,
                            android.os.Process.myUid() / 100_000
                        )
                }
            },
            endSession = { endSession(context, session, DiagnosticCaptureLifecycleEvent.FINISH) }
        )
    }

    fun cancel(context: Context): Boolean {
        val session = readSession(context)
        if (session != null) {
            return endSession(context, session, DiagnosticCaptureLifecycleEvent.CANCEL)
        }
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (prefs.getBoolean(KEY_ACTIVE, false)) {
            if (setDiagnosticLogging(context, prefs.getBoolean(KEY_PREVIOUS_LOGGING, false))) {
                clearSession(context)
                DiagnosticDraftStore.clear(context)
            } else {
                return false
            }
        }
        cancelTimeout(context)
        return true
    }

    fun expireIfNeeded(context: Context): Boolean {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (!prefs.getBoolean(KEY_ACTIVE, false)) return false
        val session = readSession(context)
        if (session == null) {
            if (!setDiagnosticLogging(context, prefs.getBoolean(KEY_PREVIOUS_LOGGING, false))) {
                return false
            }
            clearSession(context)
            cancelTimeout(context)
            DiagnosticDraftStore.clear(context)
            return true
        }
        if (!isDiagnosticCaptureExpired(
                session.startedAtElapsedMillis,
                SystemClock.elapsedRealtime()
            )
        ) return false
        if (!endSession(context, session, DiagnosticCaptureLifecycleEvent.TIMEOUT)) return false
        return true
    }

    private fun endSession(
        context: Context,
        session: DiagnosticCaptureSession,
        event: DiagnosticCaptureLifecycleEvent
    ): Boolean = endDiagnosticCaptureSession(
        prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE),
        session = session,
        event = event,
        applyDiagnosticLogging = { enabled -> setDiagnosticLogging(context, enabled) },
        clearSession = { clearSession(context) },
        clearPendingDraft = { DiagnosticDraftStore.clear(context) },
        cancelTimeout = { cancelTimeout(context) }
    )

    private fun readSession(context: Context): DiagnosticCaptureSession? {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (!prefs.getBoolean(KEY_ACTIVE, false)) return null
        val category = HyperGlowReportCategory.fromWireValue(
            prefs.getString(KEY_CATEGORY, "").orEmpty()
        ) ?: return null
        val reportId = prefs.getString(KEY_REPORT_ID, "").orEmpty()
        val description = prefs.getString(KEY_DESCRIPTION, "").orEmpty()
        if (!isValidDiagnosticReportId(reportId) ||
            !isValidDiagnosticDescription(description)
        ) return null
        return DiagnosticCaptureSession(
            reportId = reportId,
            category = category,
            description = description,
            startedAtUtcMillis = prefs.getLong(KEY_STARTED_WALL, -1L),
            startedAtElapsedMillis = prefs.getLong(KEY_STARTED_ELAPSED, -1L),
            previousDiagnosticLogging = prefs.getBoolean(KEY_PREVIOUS_LOGGING, false)
        )
    }

    private fun writeSession(context: Context, session: DiagnosticCaptureSession): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_ACTIVE, true)
            .putString(KEY_REPORT_ID, session.reportId)
            .putString(KEY_CATEGORY, session.category.wireValue)
            .putString(KEY_DESCRIPTION, session.description)
            .putLong(KEY_STARTED_WALL, session.startedAtUtcMillis)
            .putLong(KEY_STARTED_ELAPSED, session.startedAtElapsedMillis)
            .putBoolean(KEY_PREVIOUS_LOGGING, session.previousDiagnosticLogging)
            .commit()

    private fun clearSession(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().clear().commit()
    }

    private fun scheduleTimeout(context: Context, startedAtElapsedMillis: Long) {
        context.getSystemService(AlarmManager::class.java)?.setAndAllowWhileIdle(
            AlarmManager.ELAPSED_REALTIME_WAKEUP,
            startedAtElapsedMillis + DiagnosticLimits.CAPTURE_TTL_MS,
            timeoutIntent(context)
        )
    }

    private fun cancelTimeout(context: Context) {
        context.getSystemService(AlarmManager::class.java)?.cancel(timeoutIntent(context))
    }

    private fun timeoutIntent(context: Context): PendingIntent = PendingIntent.getBroadcast(
        context,
        0,
        Intent(context, DiagnosticCaptureTimeoutReceiver::class.java),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )

    private const val KEY_CATEGORY = "category"
    private const val KEY_DESCRIPTION = "description"
    private const val KEY_STARTED_WALL = "started_wall"
    private const val KEY_STARTED_ELAPSED = "started_elapsed"
}

class DiagnosticCaptureTimeoutReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        DiagnosticCaptureManager.expireIfNeeded(context)
    }
}
