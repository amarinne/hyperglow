package com.eza.hyperglow.bridge

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.PatternMatcher
import androidx.core.content.ContextCompat
import com.eza.hyperglow.logging.AppLog

internal data class SpotifyPackageReceiverFilterSpec(
    val actions: List<String>,
    val dataScheme: String,
    val schemeSpecificPart: String,
    val receiverFlags: Int
)

/**
 * Tracks one-time process-wide registration of [SpotifyPackageReceiver].
 * A failed registration leaves the flag unset so a later lifecycle edge can retry.
 */
internal class SpotifyPackageReceiverRegistrar {
    private var registered = false

    @Synchronized
    fun registerIfNeeded(register: () -> Boolean): Boolean {
        if (registered) return false
        val succeeded = register()
        if (succeeded) registered = true
        return succeeded
    }

    @Synchronized
    fun isRegistered(): Boolean = registered
}

/**
 * Grants Spotify's UID implicit package visibility to resolve HyperGlow's producer endpoints.
 *
 * Android's `AppsFilter` honors `android:forceQueryable` only for system apps, so user-installed
 * HyperGlow relies on a URI permission grant to `com.spotify.music`. Updating Spotify clears
 * non-retained implicit visibility grants for Spotify's UID while HyperGlow's foreground-service
 * process stays alive. Android 8.0+ blocks manifest receivers for `ACTION_PACKAGE_ADDED` and
 * `ACTION_PACKAGE_REPLACED` (only `ACTION_MY_PACKAGE_REPLACED` is exempt), so HyperGlow registers
 * [SpotifyPackageReceiver] dynamically on the application context and also re-grants on durable
 * process, service, and activity lifecycle edges.
 */
internal object SpotifyBridgeAccess {
    const val SPOTIFY_PACKAGE = "com.spotify.music"
    private const val TAG = "SpotifyBridgeAccess"
    private const val BRIDGE_URI = "content://com.eza.hyperglow.spicybridge/session"

    internal val PACKAGE_RECEIVER_FILTER_SPEC = SpotifyPackageReceiverFilterSpec(
        actions = listOf(Intent.ACTION_PACKAGE_ADDED, Intent.ACTION_PACKAGE_REPLACED),
        dataScheme = "package",
        schemeSpecificPart = SPOTIFY_PACKAGE,
        // ACTION_PACKAGE_ADDED and ACTION_PACKAGE_REPLACED are protected system broadcasts sent by
        // PackageManagerService (Process.SYSTEM_UID). RECEIVER_NOT_EXPORTED satisfies API 33/34+
        // explicit export rules, blocks third-party senders, and still receives SYSTEM_UID
        // broadcasts on API 31+ (including ContextCompat's API 31-32 signature permission check,
        // which SYSTEM_UID bypasses).
        receiverFlags = ContextCompat.RECEIVER_NOT_EXPORTED
    )

    private val packageReceiver = SpotifyPackageReceiver()
    private val receiverRegistrar = SpotifyPackageReceiverRegistrar()

    fun grant(context: Context, reason: String = "unspecified"): Boolean =
        runCatching {
            context.grantUriPermission(
                SPOTIFY_PACKAGE,
                Uri.parse(BRIDGE_URI),
                Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            )
            AppLog.i(TAG, "Granted bridge access to Spotify reason=$reason")
            true
        }.onFailure { error ->
            AppLog.w(TAG, "Could not grant bridge access to Spotify reason=$reason", error)
        }.getOrDefault(false)

    fun registerPackageReceiver(context: Context): Boolean {
        val appContext = context.applicationContext ?: context
        val newlyRegistered = receiverRegistrar.registerIfNeeded {
            runCatching {
                ContextCompat.registerReceiver(
                    appContext,
                    packageReceiver,
                    buildPackageIntentFilter(),
                    PACKAGE_RECEIVER_FILTER_SPEC.receiverFlags
                )
                true
            }.onFailure { error ->
                AppLog.w(TAG, "Could not register Spotify package receiver", error)
            }.getOrDefault(false)
        }
        if (newlyRegistered) {
            AppLog.i(TAG, "Registered Spotify package receiver")
        }
        return newlyRegistered
    }

    internal fun buildPackageIntentFilter(): IntentFilter = IntentFilter().apply {
        for (action in PACKAGE_RECEIVER_FILTER_SPEC.actions) {
            addAction(action)
        }
        addDataScheme(PACKAGE_RECEIVER_FILTER_SPEC.dataScheme)
        addDataSchemeSpecificPart(
            PACKAGE_RECEIVER_FILTER_SPEC.schemeSpecificPart,
            PatternMatcher.PATTERN_LITERAL
        )
    }

    internal fun packageChangeReason(action: String?, packageName: String?): String? {
        if (packageName != SPOTIFY_PACKAGE) return null
        return when (action) {
            Intent.ACTION_PACKAGE_ADDED -> "package_added"
            Intent.ACTION_PACKAGE_REPLACED -> "package_replaced"
            else -> null
        }
    }

    fun isSpotifyPackageChange(action: String?, packageName: String?): Boolean =
        packageChangeReason(action, packageName) != null

    internal fun dispatchPackageChange(
        action: String?,
        packageName: String?,
        onSpotifyChanged: (reason: String) -> Unit
    ): Boolean {
        val reason = packageChangeReason(action, packageName) ?: return false
        onSpotifyChanged(reason)
        return true
    }
}

internal class SpotifyPackageReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        SpotifyBridgeAccess.dispatchPackageChange(
            action = intent?.action,
            packageName = intent?.data?.schemeSpecificPart
        ) { reason ->
            SpotifyBridgeAccess.grant(context, reason = reason)
        }
    }
}
