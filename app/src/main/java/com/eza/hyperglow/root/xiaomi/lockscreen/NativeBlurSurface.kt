package com.eza.hyperglow.root.xiaomi.lockscreen

import android.graphics.PixelFormat
import android.graphics.RectF
import android.os.Build
import android.view.RoundedRectBlurRegion
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import com.eza.hyperglow.root.platform.HookLogger
import com.eza.hyperglow.root.platform.PlatformVersion

/**
 * Real-time SurfaceFlinger backdrop blur layer for the HyperOS 4 lockscreen lyric card.
 *
 * Places a translucent `SurfaceView` behind the card and configures API 37's
 * `SurfaceView.setBlurRegions` + `RoundedRectBlurRegion` so live wallpapers blur directly
 * behind the card without touching `WallpaperManager`. Gated to HyperOS 4+ (`PlatformVersion`);
 * older OS versions leave [supported] false and fall back cleanly to the tinted card surface.
 */
internal class NativeBlurSurface(private val host: View) {
    private var surfaceView: SurfaceView? = null
    private var surfaceReady = false
    private var supported = PlatformVersion.isHyperOs4OrNewer
    private var lastSpec: Spec? = null
    private var cornerRadiiValues = 8

    init {
        if (!gateLogged) {
            gateLogged = true
            HookLogger.i(
                TAG,
                "gate os4=${PlatformVersion.isHyperOs4OrNewer} " +
                    "raw=${PlatformVersion.rawVersionName ?: "-"} " +
                    "sdk=${Build.VERSION.SDK_INT} supported=$supported"
            )
        }
    }

    private data class Spec(
        val width: Int,
        val height: Int,
        val cornerRadiusPx: Float,
        val blurRadiusPx: Float,
        val alpha: Float
    )

    fun update(
        bounds: RectF,
        cornerRadiusPx: Float,
        blurRadiusPx: Float,
        alpha: Float = 1f
    ): Boolean {
        if (!supported || bounds.width() <= 0f || bounds.height() <= 0f || blurRadiusPx <= 0f) {
            hide()
            return false
        }
        val parent = host.parent as? ViewGroup ?: return false
        val view = ensureView(parent) ?: return false
        val width = bounds.width().toInt().coerceAtLeast(1)
        val height = bounds.height().toInt().coerceAtLeast(1)
        val currentParams = view.layoutParams
        if (currentParams?.width != width || currentParams?.height != height) {
            view.layoutParams = FrameLayout.LayoutParams(width, height)
        }
        view.x = bounds.left
        view.y = bounds.top
        view.visibility = View.VISIBLE
        lastSpec = Spec(width, height, cornerRadiusPx, blurRadiusPx, alpha)
        if (surfaceReady) applyRegions()
        return true
    }

    fun hide() {
        surfaceView?.visibility = View.GONE
    }

    fun release() {
        val view = surfaceView ?: return
        surfaceView = null
        surfaceReady = false
        lastSpec = null
        runCatching { view.holder.removeCallback(holderCallback) }.getOrNull()
        (view.parent as? ViewGroup)?.removeView(view)
    }

    private fun ensureView(parent: ViewGroup): SurfaceView? {
        surfaceView?.let { return it }
        if (!supported) return null
        return runCatching {
            val view = SurfaceView(host.context).apply {
                holder.setFormat(PixelFormat.TRANSLUCENT)
                setWillNotDraw(true)
                isClickable = false
                isFocusable = false
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                visibility = View.VISIBLE
                holder.addCallback(holderCallback)
            }
            parent.addView(view, 0, FrameLayout.LayoutParams(1, 1))
            surfaceView = view
            view
        }.onFailure { error ->
            HookLogger.w(TAG, "create failed: ${error.message}")
            supported = false
        }.getOrNull()
    }

    private val holderCallback = object : SurfaceHolder.Callback {
        override fun surfaceCreated(holder: SurfaceHolder) {
            surfaceReady = true
            applyRegions()
        }

        override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
            surfaceReady = true
            applyRegions()
        }

        override fun surfaceDestroyed(holder: SurfaceHolder) {
            surfaceReady = false
        }
    }

    @Suppress("NewApi")
    private fun applyRegions() {
        val view = surfaceView ?: return
        val spec = lastSpec ?: return
        val radius = spec.cornerRadiusPx.coerceAtLeast(0f)
        val radii = if (cornerRadiiValues == 8) {
            floatArrayOf(radius, radius, radius, radius, radius, radius, radius, radius)
        } else {
            floatArrayOf(radius, radius, radius, radius)
        }
        runCatching {
            val region = RoundedRectBlurRegion(
                RectF(0f, 0f, spec.width.toFloat(), spec.height.toFloat()),
                radii,
                spec.alpha,
                spec.blurRadiusPx
            )
            view.setBlurRegions(listOf(region))
        }.onFailure { error ->
            if (cornerRadiiValues == 8) {
                cornerRadiiValues = 4
                applyRegions()
            } else {
                HookLogger.w(TAG, "setBlurRegions failed: ${error.message}")
                supported = false
                view.visibility = View.GONE
            }
        }.getOrNull()
    }

    private companion object {
        private const val TAG = "LyricCardNativeBlur"

        @Volatile
        private var gateLogged = false
    }
}
