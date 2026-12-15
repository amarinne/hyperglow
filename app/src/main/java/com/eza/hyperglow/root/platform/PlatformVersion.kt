package com.eza.hyperglow.root.platform

import android.os.Build
import java.util.concurrent.TimeUnit

/**
 * Runtime HyperOS generation detection for SystemUI hooks and host adapters.
 *
 * HyperOS 4.0.2 SystemUI builds do not always report `Build.VERSION.SDK_INT >= 37`, so
 * `ro.mi.os.version.name` (e.g. `OS4.0.2.0.VNBCNXM`) and the OS4-only
 * `KeyguardPanelViewController.access$updateNotificationState` synthetic accessor take
 * precedence over the SDK integer fallback.
 */
internal object PlatformVersion {
    @Volatile
    private var confirmedOs4 = false

    val isHyperOs4OrNewer: Boolean
        get() = confirmedOs4 || inferredHyperOs4OrNewer

    val rawVersionName: String? by lazy {
        systemProperty(HYPER_OS_VERSION_PROPERTY)?.takeIf { it.isNotBlank() }
            ?: getpropVersionName()
    }

    fun confirmFromSystemUiClassLoader(loader: ClassLoader) {
        if (confirmedOs4) return
        val os4Accessor = runCatching {
            Class.forName(KEYGUARD_PANEL_CONTROLLER, false, loader)
                .declaredMethods
                .any { it.name.startsWith("access$") && it.name.contains("updateNotificationState") }
        }.getOrDefault(false)
        if (os4Accessor) confirmedOs4 = true
    }

    private val inferredHyperOs4OrNewer: Boolean by lazy {
        detectHyperOs4OrNewer(rawVersionName, Build.VERSION.SDK_INT)
    }

    private fun systemProperty(key: String): String? = runCatching {
        (Class.forName("android.os.SystemProperties")
            .getDeclaredMethod("get", String::class.java)
            .invoke(null, key) as? String)?.trim()
    }.getOrNull()

    private fun getpropVersionName(): String? = runCatching {
        val process = ProcessBuilder("/system/bin/getprop", HYPER_OS_VERSION_PROPERTY)
            .redirectErrorStream(true)
            .start()
        var output = ""
        val reader = Thread {
            output = runCatching {
                process.inputStream.bufferedReader().use { it.readText() }
            }.getOrDefault("")
        }.apply {
            isDaemon = true
            start()
        }
        val exited = process.waitFor(1, TimeUnit.SECONDS)
        if (!exited) {
            process.destroyForcibly()
            reader.join(100L)
            return@runCatching null
        }
        reader.join(1_000L)
        if (reader.isAlive) null else output.trim().takeIf { it.isNotBlank() }
    }.getOrNull()

    private const val HYPER_OS_VERSION_PROPERTY = "ro.mi.os.version.name"
    private const val KEYGUARD_PANEL_CONTROLLER =
        "com.android.keyguard.panel.KeyguardPanelViewController"
}

internal const val HYPER_OS_4_API = 37

private val HYPER_OS_MAJOR_REGEX = Regex("""(?:OS|HyperOS)\s*(\d+)""", RegexOption.IGNORE_CASE)
private val BARE_MAJOR_REGEX = Regex("""^\s*(\d+)\.\d+""")

internal fun parseHyperOsMajorVersion(versionName: String?): Int? {
    if (versionName.isNullOrBlank()) return null
    return HYPER_OS_MAJOR_REGEX.find(versionName)?.groupValues?.getOrNull(1)?.toIntOrNull()
        ?: BARE_MAJOR_REGEX.find(versionName)?.groupValues?.getOrNull(1)?.toIntOrNull()
}

internal fun detectHyperOs4OrNewer(rawVersionName: String?, sdkInt: Int): Boolean {
    val major = parseHyperOsMajorVersion(rawVersionName)
    if (major != null) return major >= 4
    return sdkInt >= HYPER_OS_4_API
}
