package com.eza.hyperglow.logging

import android.content.Context
import com.eza.hyperglow.BuildConfig

internal fun diagnosticLoggingEnabled(available: Boolean, requested: Boolean): Boolean =
    available && requested

internal object DiagnosticLoggingRuntime {
    @Volatile
    private var requested = false

    val enabled: Boolean
        get() = diagnosticLoggingEnabled(BuildConfig.TRACE_LOGGING_AVAILABLE, requested)

    fun setEnabled(enabled: Boolean) {
        requested = enabled
    }
}

internal object DiagnosticLoggingPreferences {
    private const val PREFS = "diagnostics"
    private const val KEY_DIAGNOSTIC_LOGGING = "diagnostic_logging"

    fun read(context: Context): Boolean = diagnosticLoggingEnabled(
        available = BuildConfig.TRACE_LOGGING_AVAILABLE,
        requested = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_DIAGNOSTIC_LOGGING, false)
    )

    fun write(context: Context, enabled: Boolean): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(
                KEY_DIAGNOSTIC_LOGGING,
                diagnosticLoggingEnabled(BuildConfig.TRACE_LOGGING_AVAILABLE, enabled)
            )
            .commit()
}
