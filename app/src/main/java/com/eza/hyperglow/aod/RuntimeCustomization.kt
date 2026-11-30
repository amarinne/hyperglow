package com.eza.hyperglow.aod

import android.content.Context
import com.eza.hyperglow.BuildConfig
import com.eza.hyperglow.customization.CompiledCustomization
import com.eza.hyperglow.customization.CustomizationDocument
import com.eza.hyperglow.customization.SceneCompiler
import com.eza.hyperglow.customization.normalizePauseLingerMs
import com.eza.hyperglow.logging.DiagnosticLoggingPreferences
import com.eza.hyperglow.logging.DiagnosticLoggingRuntime
import com.eza.hyperglow.logging.DiagnosticTraceFile
import com.eza.hyperglow.logging.currentProcessUserId
import com.eza.hyperglow.logging.diagnosticLoggingEnabled

internal fun setDiagnosticLogging(context: Context, enabled: Boolean): Boolean {
    if (!DiagnosticLoggingPreferences.write(context, enabled)) return false
    val effective = DiagnosticLoggingPreferences.read(context)
    DiagnosticLoggingRuntime.setEnabled(effective)
    DiagnosticTraceFile.setDirectory(context.applicationContext.filesDir.takeIf { effective })
    AodStateBridge.publishConfiguration(
        RuntimeCustomization.loadCompiled(context),
        currentProcessUserId()
    )
    return true
}

internal object RuntimeCustomization {
    fun loadCompiled(context: Context): CompiledCustomization {
        val preferences = AodRenderPreferences.read(context)
        return withDiagnosticLogging(
            CustomizationRepository.loadCompiled(context),
            DiagnosticLoggingPreferences.read(context),
            pauseLingerMs = preferences.pauseLingerMs,
            lockscreenKeepAwake = preferences.lockscreenKeepAwake,
            raiseToAod = preferences.raiseToAod,
            suppressLockscreenEditorLongPress = preferences.suppressLockscreenEditorLongPress,
            aodBrightnessOverride = preferences.aodBrightnessOverride,
            aodBrightnessLevel = preferences.aodBrightnessLevel
        )
    }

    fun compile(
        document: CustomizationDocument,
        diagnosticLogging: Boolean,
        pauseLingerMs: Long = 5_000L,
        lockscreenKeepAwake: Boolean = false,
        raiseToAod: Boolean = false,
        suppressLockscreenEditorLongPress: Boolean = false,
        aodBrightnessOverride: Boolean = false,
        aodBrightnessLevel: Int = 255
    ): CompiledCustomization = withDiagnosticLogging(
        SceneCompiler.compile(document),
        diagnosticLogging,
        pauseLingerMs = pauseLingerMs,
        lockscreenKeepAwake = lockscreenKeepAwake,
        raiseToAod = raiseToAod,
        suppressLockscreenEditorLongPress = suppressLockscreenEditorLongPress,
        aodBrightnessOverride = aodBrightnessOverride,
        aodBrightnessLevel = aodBrightnessLevel
    )

    internal fun withDiagnosticLogging(
        configuration: CompiledCustomization,
        diagnosticLogging: Boolean,
        available: Boolean = BuildConfig.TRACE_LOGGING_AVAILABLE,
        pauseLingerMs: Long = configuration.pauseLingerMs,
        lockscreenKeepAwake: Boolean = configuration.lockscreenKeepAwake,
        raiseToAod: Boolean = configuration.raiseToAod,
        suppressLockscreenEditorLongPress: Boolean =
            configuration.suppressLockscreenEditorLongPress,
        aodBrightnessOverride: Boolean = configuration.aodBrightnessOverride,
        aodBrightnessLevel: Int = configuration.aodBrightnessLevel
    ): CompiledCustomization = requireNotNull(
        SceneCompiler.finalizeCompiled(
            configuration.copy(
                revision = 0L,
                hash = "",
                diagnosticLogging = diagnosticLoggingEnabled(
                    available,
                    diagnosticLogging
                ),
                pauseLingerMs = normalizePauseLingerMs(pauseLingerMs),
                lockscreenKeepAwake = lockscreenKeepAwake,
                raiseToAod = raiseToAod,
                suppressLockscreenEditorLongPress = suppressLockscreenEditorLongPress,
                aodBrightnessOverride = aodBrightnessOverride,
                aodBrightnessLevel = aodBrightnessLevel.coerceIn(10, 255)
            )
        )
    )
}
