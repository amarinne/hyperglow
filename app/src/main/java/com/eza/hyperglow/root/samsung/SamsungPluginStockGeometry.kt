package com.eza.hyperglow.root.samsung

import android.view.View
import android.view.ViewGroup
import com.eza.hyperglow.root.aod.AodRenderedClockBounds
import com.eza.hyperglow.root.aod.AodStockReserve
import com.eza.hyperglow.root.platform.HookLogger
import java.util.IdentityHashMap
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Samsung's AOD plugin composes into SystemUI's notification-panel view alongside this tagged
 * overlay container (`aod_overlay_container`), which stays empty (`0x0`, no children) while the
 * plugin APK draws clock, date, notification, and battery rows directly into the panel.
 */
internal const val SAMSUNG_STOCK_CONTAINER_TAG = "aod_overlay_container"
internal const val AOD_PLUGIN_PACKAGE = "com.samsung.android.app.aodservice"

private val AOD_PLUGIN_LOADER_MARKERS = listOf("aodservice")

/** Samsung AOD 8.x can expose a panel-wide plugin leaf that is shorter than the full root. */
private const val STOCK_BACKGROUND_LEAF_HEIGHT_FRACTION = 0.75f
private const val STOCK_BACKGROUND_LEAF_WIDTH_FRACTION = 0.05f

/** Rows of stock AOD content closer together than this share of the panel are one row. */
internal const val STOCK_BAND_MERGE_FRACTION = 0.015f

/** Readability floor fraction for lyrics placed in a compact measured gap. */
internal const val GAP_MIN_LYRIC_HEIGHT_FRACTION = 0.4f

/**
 * True when a class loader description names the Samsung AOD plugin.
 */
internal fun isAodPluginLoader(loaderDescription: String?): Boolean {
    if (loaderDescription.isNullOrEmpty()) return false
    val lower = loaderDescription.lowercase()
    return AOD_PLUGIN_LOADER_MARKERS.any(lower::contains)
}

/** Plugin ownership flows through framework-class leaf views inside the plugin's row container. */
internal fun isAodPluginContentView(
    pluginOwnedAncestor: Boolean,
    pluginLoaderMatch: Boolean
): Boolean = pluginOwnedAncestor || pluginLoaderMatch

/**
 * True for a leaf that covers the panel, which is what a stock AOD background image reports.
 */
internal fun isStockAodBackgroundLeaf(
    width: Int,
    height: Int,
    rootWidth: Int,
    rootHeight: Int
): Boolean = rootWidth > 0 && rootHeight > 0 &&
    height.toFloat() >= rootHeight * STOCK_BACKGROUND_LEAF_HEIGHT_FRACTION &&
    width.toFloat() >= rootWidth * STOCK_BACKGROUND_LEAF_WIDTH_FRACTION

/** Samsung's expanded-media host can be a childless, panel-sized CardView between updates. */
internal fun isSamsungAodNonContentResource(resourceName: String): Boolean =
    resourceName.endsWith(":id/expand_content_rootview")

internal fun aodStockBandMergeGapPx(rootHeight: Int): Int =
    (rootHeight.coerceAtLeast(0) * STOCK_BAND_MERGE_FRACTION).roundToInt()

/** Merges measured Samsung plugin leaves into contiguous vertical rows, ordered top to bottom. */
internal fun aodStockContentBands(
    spans: List<AodRenderedClockBounds>,
    mergeGapPx: Int
): List<AodRenderedClockBounds> {
    val sorted = spans.filter { it.height > 0 }.sortedBy { it.top }
    if (sorted.isEmpty()) return emptyList()
    val tolerance = mergeGapPx.coerceAtLeast(0)
    val bands = ArrayList<AodRenderedClockBounds>(sorted.size)
    var top = sorted.first().top
    var bottom = sorted.first().bottom
    for (span in sorted.drop(1)) {
        if (span.top - bottom <= tolerance) {
            bottom = maxOf(bottom, span.bottom)
        } else {
            bands.add(AodRenderedClockBounds(top, bottom))
            top = span.top
            bottom = span.bottom
        }
    }
    bands.add(AodRenderedClockBounds(top, bottom))
    return bands
}

/** Free vertical runs between stock rows, tallest first. */
internal fun aodStockLyricGaps(
    bands: List<AodRenderedClockBounds>,
    rootHeight: Int
): List<AodRenderedClockBounds> {
    if (rootHeight <= 0 || bands.size < 2) return emptyList()
    val ordered = bands.sortedBy { it.top }
    val gaps = ArrayList<AodRenderedClockBounds>(ordered.size - 1)
    for (index in 0 until ordered.size - 1) {
        val top = ordered[index].bottom.coerceIn(0, rootHeight)
        val bottom = ordered[index + 1].top.coerceIn(0, rootHeight)
        if (bottom > top) gaps.add(AodRenderedClockBounds(top, bottom))
    }
    return gaps.sortedByDescending { it.height }
}

/**
 * Picks the vertical gap the lyrics should occupy between Samsung's stock AOD rows.
 *
 * Preference order: the tallest gap that still fits a lyric line, else the tallest gap at all,
 * else the taller edge above/below the stock rows (ties break toward panel center).
 */
internal fun aodStockLyricGap(
    bands: List<AodRenderedClockBounds>,
    rootHeight: Int,
    minHeightPx: Int
): AodRenderedClockBounds? {
    if (rootHeight <= 0 || bands.isEmpty()) return null
    val gaps = aodStockLyricGaps(bands, rootHeight)
    val center = rootHeight / 2f
    fun chooseCentered(candidates: List<AodRenderedClockBounds>): AodRenderedClockBounds? =
        candidates.maxWithOrNull(
            compareBy<AodRenderedClockBounds> { it.height }
                .thenBy { -abs((it.top + it.bottom) / 2f - center) }
        )
    chooseCentered(gaps.filter { it.height >= minHeightPx })?.let { return it }
    chooseCentered(gaps)?.let { return it }
    val ordered = bands.sortedBy { it.top }
    val above = AodRenderedClockBounds(0, ordered.first().top.coerceIn(0, rootHeight))
    val below = AodRenderedClockBounds(
        ordered.last().bottom.coerceIn(0, rootHeight),
        rootHeight
    )
    return chooseCentered(listOf(above, below).filter { it.height > 0 })
}

internal fun aodGapMinimumLyricHeight(
    minimumLyricHeight: Float,
    gapHeight: Float
): Float = if (gapHeight <= 0f) {
    minimumLyricHeight
} else {
    minOf(minimumLyricHeight, gapHeight * GAP_MIN_LYRIC_HEIGHT_FRACTION)
}

/** The stock band reserved around a measured gap: everything outside it is stock content. */
internal fun aodStockGapReserve(
    gap: AodRenderedClockBounds,
    rootHeight: Int
): AodStockReserve {
    if (rootHeight <= 0) return AodStockReserve(0, 0)
    val height = rootHeight.coerceAtLeast(0)
    return AodStockReserve(
        gap.top.coerceIn(0, height),
        (height - gap.bottom).coerceIn(0, height)
    )
}

/**
 * Class-loader-cached scanner that identifies views owned by `com.samsung.android.app.aodservice`
 * and measures visible leaf views into merged vertical row bands.
 */
internal class SamsungPluginStockScanner {
    private var aodPluginApkPathCache: String? = null
    private val pluginViewLoaderCache = IdentityHashMap<ClassLoader, Boolean>()
    private val scratchLocation = IntArray(2)

    fun clearCaches() {
        aodPluginApkPathCache = null
        pluginViewLoaderCache.clear()
    }

    fun isPluginView(root: ViewGroup, view: View): Boolean {
        val loader = view.javaClass.classLoader ?: return false
        pluginViewLoaderCache[loader]?.let { return it }
        val description = loader.toString()
        val matched = isAodPluginLoader(description) ||
            aodPluginApkPath(root)?.let { description.contains(it) } == true
        pluginViewLoaderCache[loader] = matched
        return matched
    }

    fun findPluginSubtreeRoots(root: ViewGroup): List<View> {
        val targets = ArrayList<View>()
        val stack = ArrayDeque<View>()
        var visited = 0
        stack.addLast(root)
        while (stack.isNotEmpty() && visited < MAX_STOCK_CONTENT_VIEWS) {
            val view = stack.removeLast()
            visited++
            if (view !is ViewGroup) continue
            for (index in 0 until view.childCount) {
                val child = view.getChildAt(index)
                if (isPluginView(root, child)) {
                    targets.add(child)
                } else if (child is ViewGroup) {
                    stack.addLast(child)
                }
            }
        }
        return targets
    }

    fun measurePluginContentBands(
        root: ViewGroup,
        rootLocation: IntArray
    ): List<AodRenderedClockBounds> {
        val stack = ArrayDeque<View>()
        val pluginOwnedStack = ArrayDeque<Boolean>()
        val leaves = ArrayList<AodRenderedClockBounds>()
        var visited = 0
        stack.addLast(root)
        pluginOwnedStack.addLast(false)
        while (stack.isNotEmpty() && visited < MAX_STOCK_CONTENT_VIEWS) {
            val view = stack.removeLast()
            val inheritedPluginOwnership = pluginOwnedStack.removeLast()
            visited++
            if (view.visibility != View.VISIBLE) continue
            val pluginOwned = isAodPluginContentView(
                pluginOwnedAncestor = inheritedPluginOwnership,
                pluginLoaderMatch = isPluginView(root, view)
            )
            if (view is ViewGroup && view.childCount > 0) {
                for (index in 0 until view.childCount) {
                    stack.addLast(view.getChildAt(index))
                    pluginOwnedStack.addLast(pluginOwned)
                }
                continue
            }
            if (!pluginOwned) continue
            if (view.width <= 0 || view.height <= 0) continue
            view.getLocationInWindow(scratchLocation)
            val childTop = scratchLocation[1] - rootLocation[1]
            val resourceName = runCatching {
                if (view.id == View.NO_ID) "" else view.resources.getResourceName(view.id)
            }.getOrDefault("")
            if (isSamsungAodNonContentResource(resourceName)) continue
            if (isStockAodBackgroundLeaf(view.width, view.height, root.width, root.height)) {
                continue
            }
            leaves.add(AodRenderedClockBounds(childTop, childTop + view.height))
        }
        return aodStockContentBands(leaves, aodStockBandMergeGapPx(root.height))
    }

    private fun aodPluginApkPath(root: ViewGroup): String? {
        val cached = aodPluginApkPathCache
        if (cached != null) return cached.ifEmpty { null }
        val path = runCatching {
            root.context.packageManager
                .getApplicationInfo(AOD_PLUGIN_PACKAGE, 0)
                .sourceDir
        }.getOrNull().orEmpty()
        aodPluginApkPathCache = path
        if (path.isNotEmpty()) {
            HookLogger.i(TAG, "AOD plugin apk=$path")
        }
        return path.ifEmpty { null }
    }

    companion object {
        private const val TAG = "SamsungPluginGeometry"
        private const val MAX_STOCK_CONTENT_VIEWS = 400
    }
}
