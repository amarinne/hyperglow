package com.eza.hyperglow.root.samsung

import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import com.eza.hyperglow.root.aod.HiddenStockContent
import com.eza.hyperglow.root.platform.HookLogger
import com.eza.hyperglow.root.platform.preDrawRegistration
import com.eza.hyperglow.root.platform.unregisterFrom
import java.lang.ref.WeakReference

/**
 * Full-screen canvas stock-content suppressor for Samsung One UI AOD.
 *
 * Samsung's AOD plugin (`com.samsung.android.app.aodservice`) leaves `aod_overlay_container`
 * empty and draws its clock, date, notification, and battery rows directly into the panel,
 * rewriting their visibility on every clock tick. This suppressor locates plugin-owned subtrees,
 * records each target's prior visibility, and holds `View.GONE` via a pre-draw listener until
 * full-screen mode ends or the surface detaches.
 */
internal class SamsungPluginStockSuppressor(
    private val scanner: SamsungPluginStockScanner,
    private val rootProvider: () -> ViewGroup?
) {
    @Volatile
    private var hiddenByModule = false
    private val hiddenContent = ArrayList<HiddenStockContent>()

    private val preDrawHold = ViewTreeObserver.OnPreDrawListener {
        reassert()
        true
    }
    private val holdRegistration = preDrawRegistration(preDrawHold)

    val isHidden: Boolean get() = hiddenByModule

    fun update(
        root: ViewGroup?,
        container: FrameLayout?,
        suppressRequested: Boolean,
        renderable: Boolean
    ) {
        if (!suppressRequested || !renderable || root == null || container == null) {
            restore()
            return
        }
        if (hiddenByModule) return
        val targets = findTargets(root, container)
        if (targets.isEmpty()) return
        hiddenContent.clear()
        targets.forEach { target ->
            hiddenContent.add(HiddenStockContent(WeakReference(target), target.visibility))
            target.visibility = View.GONE
        }
        hiddenByModule = true
        setPreDrawHold(active = true)
        HookLogger.i(
            TAG,
            "Stock AOD content suppressed for full-screen canvas targets=" +
                targets.joinToString(",") { it.javaClass.simpleName }
        )
    }

    fun reassert() {
        if (!hiddenByModule) return
        hiddenContent.forEach { hidden ->
            val view = hidden.view.get() ?: return@forEach
            if (view.visibility != View.GONE) view.visibility = View.GONE
        }
    }

    fun restore() {
        if (!hiddenByModule) return
        hiddenByModule = false
        setPreDrawHold(active = false)
        hiddenContent.forEach { hidden ->
            hidden.view.get()?.let { view ->
                if (view.visibility == View.GONE) view.visibility = hidden.priorVisibility
            }
        }
        hiddenContent.clear()
        HookLogger.i(TAG, "Stock AOD content restored")
    }

    private fun findTargets(root: ViewGroup, container: FrameLayout): List<View> =
        if (container.childCount > 0) listOf(container) else scanner.findPluginSubtreeRoots(root)

    private fun setPreDrawHold(active: Boolean) {
        if (active == holdRegistration.isRegistered) return
        val root = rootProvider()
        if (active) holdRegistration.register(root?.viewTreeObserver)
        else holdRegistration.unregisterFrom(root)
    }

    companion object {
        private const val TAG = "SamsungStockSuppress"
    }
}
