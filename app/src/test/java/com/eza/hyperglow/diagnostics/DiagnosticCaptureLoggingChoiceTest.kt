package com.eza.hyperglow.diagnostics

import android.content.SharedPreferences
import java.lang.reflect.Proxy
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DiagnosticCaptureLoggingChoiceTest {
    @Test
    fun switchMovedDuringACaptureIsTheSettingRestoredWhenItEnds() {
        for (choice in listOf(true, false)) {
            val stored = mutableMapOf<String, Any?>("active" to true, "previous_logging" to !choice)
            val prefs = preferences(stored)

            assertTrue(recordLoggingChoiceDuringCapture(prefs, choice))

            val restored = resolveDiagnosticCaptureLifecycleAction(
                DiagnosticCaptureLifecycleEvent.TIMEOUT,
                previousDiagnosticLogging = prefs.getBoolean("previous_logging", !choice)
            )
            assertEquals(choice, restored.diagnosticLoggingEnabled)
        }
    }

    @Test
    fun switchMovedWithoutACaptureLeavesNoCaptureStateBehind() {
        val stored = mutableMapOf<String, Any?>()
        assertTrue(recordLoggingChoiceDuringCapture(preferences(stored), true))
        assertTrue(stored.isEmpty())
    }

    @Test
    fun settingsShowTheUsersChoiceNotTheTemporaryCaptureValue() {
        val capturing = preferences(mutableMapOf("active" to true, "previous_logging" to false))
        assertFalse(loggingChoiceBehindCapture(capturing, effective = true))
        assertTrue(loggingChoiceBehindCapture(preferences(mutableMapOf()), effective = true))
    }

    @Test
    fun switchMovedWhileLogsAreCollectedIsRestoredInsteadOfStaleSessionChoice() = runBlocking {
        for (initial in listOf(false, true)) {
            val latest = !initial
            val stored = mutableMapOf<String, Any?>(
                "active" to true,
                "report_id" to "rpt-1234",
                "previous_logging" to initial
            )
            val prefs = preferences(stored)
            val session = DiagnosticCaptureSession(
                reportId = "rpt-1234",
                category = HyperGlowReportCategory.LOCKSCREEN_SURFACE,
                description = "Lyrics paused during test",
                startedAtUtcMillis = 1_000L,
                startedAtElapsedMillis = 500L,
                previousDiagnosticLogging = initial
            )
            var appliedLogging: Boolean? = null
            var cleared = false

            val finished = finishDiagnosticCapture(
                session = session,
                collect = {
                    // User moves the diagnostic logging switch while logs are being collected.
                    assertTrue(recordLoggingChoiceDuringCapture(prefs, latest))
                    emptyCapturedData()
                },
                endSession = {
                    endDiagnosticCaptureSession(
                        prefs = prefs,
                        session = session,
                        event = DiagnosticCaptureLifecycleEvent.FINISH,
                        applyDiagnosticLogging = { enabled ->
                            appliedLogging = enabled
                            true
                        },
                        clearSession = {
                            cleared = true
                            stored.clear()
                        },
                        clearPendingDraft = {},
                        cancelTimeout = {}
                    )
                },
                nowUtcMillis = { 2_000L }
            )

            assertTrue(finished != null)
            assertTrue(cleared)
            assertEquals(latest, appliedLogging)
        }
    }

    @Test
    fun cancelledSessionDuringCollectionDoesNotOverwriteLaterLoggingChoice() = runBlocking {
        val stored = mutableMapOf<String, Any?>(
            "active" to true,
            "report_id" to "rpt-1234",
            "previous_logging" to false
        )
        val prefs = preferences(stored)
        val session = DiagnosticCaptureSession(
            reportId = "rpt-1234",
            category = HyperGlowReportCategory.LOCKSCREEN_SURFACE,
            description = "Lyrics paused during test",
            startedAtUtcMillis = 1_000L,
            startedAtElapsedMillis = 500L,
            previousDiagnosticLogging = false
        )
        var applied = false

        val finished = finishDiagnosticCapture(
            session = session,
            collect = {
                // Capture was cancelled/expired while collect() was running.
                stored.clear()
                emptyCapturedData()
            },
            endSession = {
                endDiagnosticCaptureSession(
                    prefs = prefs,
                    session = session,
                    event = DiagnosticCaptureLifecycleEvent.FINISH,
                    applyDiagnosticLogging = {
                        applied = true
                        true
                    },
                    clearSession = {},
                    clearPendingDraft = {},
                    cancelTimeout = {}
                )
            }
        )

        assertNull(finished)
        assertFalse(applied)
    }

    private fun emptyCapturedData() = CapturedDiagnosticData(
        outcome = "ok",
        rootAccessStatus = "granted",
        logs = "",
        crashExcerpt = "",
        lsposedLines = "",
        commandFailures = emptyList(),
        truncationFlags = emptyMap()
    )

    private fun preferences(stored: MutableMap<String, Any?>): SharedPreferences {
        val editor = Proxy.newProxyInstance(
            javaClass.classLoader,
            arrayOf(SharedPreferences.Editor::class.java)
        ) { proxy, method, args ->
            when (method.name) {
                "putBoolean" -> proxy.also { stored[args[0] as String] = args[1] }
                "putString" -> proxy.also { stored[args[0] as String] = args[1] }
                "clear" -> proxy.also { stored.clear() }
                "commit" -> true
                else -> error("Unexpected ${method.name}")
            }
        }
        return Proxy.newProxyInstance(
            javaClass.classLoader,
            arrayOf(SharedPreferences::class.java)
        ) { _, method, args ->
            when (method.name) {
                "getBoolean" -> stored[args[0] as String] ?: args[1]
                "getString" -> stored[args[0] as String] as? String ?: args[1]
                "edit" -> editor
                else -> error("Unexpected ${method.name}")
            }
        } as SharedPreferences
    }
}
