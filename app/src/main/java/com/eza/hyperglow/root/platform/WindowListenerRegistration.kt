package com.eza.hyperglow.root.platform

import android.view.View
import android.view.ViewTreeObserver

/**
 * Remembers which observer a window listener was added to.
 *
 * `View.getViewTreeObserver()` returns the window's observer only while the view is attached. After
 * detach it returns a fresh floating one, so removing through the view is a silent no-op and leaves
 * the listener on the window. The AOD root lives inside the notification-shade window, which
 * outlives every AOD session, so each session used to add one more permanent per-frame callback.
 *
 * [O] is `ViewTreeObserver`; it is a parameter only because the framework class is final.
 */
internal class WindowListenerRegistration<O : Any>(
    private val isAlive: (O) -> Boolean,
    private val add: (O) -> Unit,
    private val remove: (O) -> Unit
) {
    private var registered: O? = null

    fun register(observer: O?) {
        unregister(current = null)
        if (observer == null || !isAlive(observer)) return
        add(observer)
        registered = observer
    }

    /**
     * [current] covers a registration made before the view attached: attaching merges the floating
     * observer into the window's and kills it, which moves the listener to [current].
     */
    fun unregister(current: O?) {
        val observer = registered ?: return
        registered = null
        when {
            isAlive(observer) -> remove(observer)
            current != null && isAlive(current) -> remove(current)
        }
    }

    val isRegistered: Boolean get() = registered != null
}

internal fun preDrawRegistration(
    listener: ViewTreeObserver.OnPreDrawListener
): WindowListenerRegistration<ViewTreeObserver> = WindowListenerRegistration(
    isAlive = ViewTreeObserver::isAlive,
    add = { it.addOnPreDrawListener(listener) },
    remove = { it.removeOnPreDrawListener(listener) }
)

internal fun globalLayoutRegistration(
    listener: ViewTreeObserver.OnGlobalLayoutListener
): WindowListenerRegistration<ViewTreeObserver> = WindowListenerRegistration(
    isAlive = ViewTreeObserver::isAlive,
    add = { it.addOnGlobalLayoutListener(listener) },
    remove = { it.removeOnGlobalLayoutListener(listener) }
)

internal fun WindowListenerRegistration<ViewTreeObserver>.unregisterFrom(view: View?) =
    unregister(view?.viewTreeObserver)
