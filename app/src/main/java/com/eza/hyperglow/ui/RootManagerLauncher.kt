package com.eza.hyperglow.ui

import android.content.Context
import android.content.Intent

internal val ROOT_MANAGER_PACKAGES = listOf(
    "com.topjohnwu.magisk",
    "me.weishu.kernelsu",
    "com.rifsxd.ksunext",
    "me.bmax.apatch"
)

internal fun openRootManager(context: Context): Boolean {
    val packageManager = context.packageManager
    for (packageName in ROOT_MANAGER_PACKAGES) {
        val intent = packageManager.getLaunchIntentForPackage(packageName) ?: continue
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (runCatching { context.startActivity(intent) }.isSuccess) return true
    }
    return false
}
