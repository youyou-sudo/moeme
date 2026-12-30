package dev.moemo.overlay

import android.graphics.Rect
import android.os.Build
import android.util.Log
import android.view.MotionEvent
import android.view.WindowInsets
import android.view.WindowManager
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * The panel's geometry and gestures: where it opens, the native edges that
 * resize it, the title bar that moves it, and the prefs that keep both.
 * The full-screen resize canvas itself is [PanelFrame]; this class decides
 * the rect and writes the WindowManager params once on release.
 */
internal class PanelGeometry(
    private val service: FloatingService,
    private val windowManager: WindowManager,
    private val frame: PanelFrame,
    private val ballParams: WindowManager.LayoutParams,
    private val params: WindowManager.LayoutParams,
) {
    private val density = service.resources.displayMetrics.density
    private val prefs = service.getSharedPreferences(
        FloatingService.PREFS,
        android.content.Context.MODE_PRIVATE,
    )
    private var isResizing = false
    private val startRect = Rect()
    private var dragLeft = false
    private var dragRight = false
    private var dragTop = false
    private var dragBottom = false
    private var downRawX = 0f
    private var downRawY = 0f
    private var moveDownX = 0f
    private var moveDownY = 0f
    private var moveStartX = 0
    private var moveStartY = 0

    init {
        frame.dragHandle.setOnTouchListener { _, event -> handleMoveTouch(event) }
    }

    fun resizing(): Boolean = isResizing

    fun layoutPanel() {
        val safe = safeInsets()
        val screen = screenSize()
        val minSize = dp(OverlayMotion.PANEL_MIN_W_DP).roundToInt()
        val gap = dp(OverlayMotion.GAP_DP).roundToInt()
        val maxW = (screen.first - safe[0] - safe[2] - gap * 2).coerceAtLeast(1)
        val maxH = (screen.second - safe[1] - safe[3] - gap * 2).coerceAtLeast(1)
        val key = orientationKey()
        val savedW = prefs.getInt("panel_w_$key", 0)
        val savedH = prefs.getInt("panel_h_$key", 0)
        val panelW = if (savedW > 0) {
            savedW.coerceIn(min(minSize, maxW), maxW)
        } else {
            min(dp(OverlayMotion.PANEL_W_DP).roundToInt(), maxW)
                .coerceAtLeast(min(minSize, maxW))
        }
        val panelH = if (savedH > 0) {
            savedH.coerceIn(min(minSize, maxH), maxH)
        } else {
            min(dp(OverlayMotion.PANEL_H_DP).roundToInt(), maxH)
        }

        val ballWindowPx = max(1, ballParams.width)
        val ballRight = ballParams.x + ballWindowPx
        val defaultX = if (ballParams.x < screen.first / 2) {
            ballRight + gap
        } else {
            ballParams.x - panelW - gap
        }.coerceIn(safe[0] + gap, max(safe[0] + gap, screen.first - safe[2] - panelW - gap))
        val centeredY = ballParams.y + ballWindowPx / 2 - panelH / 2
        val defaultY = centeredY.coerceIn(
            safe[1] + gap,
            max(safe[1] + gap, screen.second - safe[3] - panelH - gap),
        )
        val savedX = prefs.getInt("panel_x_$key", defaultX)
        val savedY = prefs.getInt("panel_y_$key", defaultY)
        val visX = savedX.coerceIn(safe[0], max(safe[0], screen.first - safe[2] - panelW))
        val visY = savedY.coerceIn(safe[1], max(safe[1], screen.second - safe[3] - panelH))
        val inset = frame.resizeInsetPx
        params.x = visX - inset
        params.y = visY - inset
        params.width = panelW + inset * 2
        params.height = panelH + inset * 2
    }

    internal data class ResizeEdges(
        val left: Boolean,
        val right: Boolean,
        val bottom: Boolean,
        val isOuter: Boolean,
    ) {
        val any: Boolean get() = left || right || bottom
        val isCorner: Boolean get() = (left || right) && bottom
    }

    /**
     * Hit-tests both the outer transparent resize ring and a slight inner band inside the visible
     * left/right/bottom border so users can ergonomically grab the edge from inside the panel.
     */
    internal fun hitTestResize(x: Float, y: Float): ResizeEdges? {
        val inset = frame.resizeInsetPx.toFloat()
        if (inset <= 0f) return null
        val w = params.width.toFloat()
        val h = params.height.toFloat()
        // Top outer edge moves the floating window; never resize from above the visible top border.
        if (y < inset) return null

        val outerLeft = x < inset
        val outerRight = x > w - inset
        val outerBottom = y > h - inset
        val isOuter = outerLeft || outerRight || outerBottom

        val innerBand = dp(OverlayMotion.RESIZE_INNER_BAND_DP)
        val hitLeft = x < inset + innerBand
        val hitRight = x > w - inset - innerBand
        val hitBottom = y > h - inset - innerBand
        if (!(hitLeft || hitRight || hitBottom)) return null

        // Outer ring keeps a generous 24dp corner span; inner band limits corners to the 12dp corner
        // overlap so horizontal swipes on bottom-bar items stay unaffected.
        val cornerSpan = inset + if (isOuter) dp(24f) else innerBand
        val nearLeft = x <= cornerSpan
        val nearRight = x >= w - cornerSpan
        val nearBottom = y >= h - cornerSpan
        val left = hitLeft || (nearLeft && hitBottom)
        val right = hitRight || (nearRight && hitBottom)
        val bottom = hitBottom || (nearBottom && (hitLeft || hitRight))
        if (!(left || right || bottom)) return null
        return ResizeEdges(left = left, right = right, bottom = bottom, isOuter = isOuter)
    }

    internal fun beginResize(edges: ResizeEdges, rawX: Float, rawY: Float): Boolean {
        if (!edges.any) return false
        startResize(edges.left, edges.right, false, edges.bottom, rawX, rawY)
        return true
    }

    /** Edge/corner resize: immediate capture on the outer ring, plus ongoing move/up handling. */
    fun handleResizeTouch(event: MotionEvent): Boolean {
        if (isResizing) {
            if (event.actionMasked == MotionEvent.ACTION_POINTER_DOWN || event.pointerCount > 1) {
                cancel(event.pointerCount)
                return true
            }
            when (event.actionMasked) {
                MotionEvent.ACTION_MOVE -> {
                    updateResize(event.rawX, event.rawY)
                    return true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    finishResize()
                    return true
                }
            }
            return true
        }
        if (event.actionMasked != MotionEvent.ACTION_DOWN) return false
        val edges = hitTestResize(event.x, event.y) ?: return false
        if (!edges.isOuter) return false
        return beginResize(edges, event.rawX, event.rawY)
    }

    private fun startResize(left: Boolean, right: Boolean, top: Boolean, bottom: Boolean, rawX: Float, rawY: Float) {
        dragLeft = left
        dragRight = right
        dragTop = top
        dragBottom = bottom
        downRawX = rawX
        downRawY = rawY
        startRect.set(params.x, params.y, params.x + params.width, params.y + params.height)
        isResizing = true
        frame.setDraggingBorder(true)
        Log.i(TAG, "resize start rect=$startRect")
    }

    private fun updateResize(rawX: Float, rawY: Float) {
        val inset = frame.resizeInsetPx
        val minWinPx = dp(OverlayMotion.PANEL_MIN_W_DP).roundToInt() + inset * 2
        val screen = screenSize()
        val dx = rawX - downRawX
        val dy = rawY - downRawY
        var left = startRect.left
        var right = startRect.right
        var top = startRect.top
        var bottom = startRect.bottom
        if (dragLeft) left = (startRect.left + dx).roundToInt().coerceIn(-inset, right - minWinPx)
        if (dragRight) right = (startRect.right + dx).roundToInt().coerceIn(left + minWinPx, screen.first + inset)
        if (dragTop) top = (startRect.top + dy).roundToInt().coerceIn(-inset, bottom - minWinPx)
        if (dragBottom) bottom = (startRect.bottom + dy).roundToInt().coerceIn(top + minWinPx, screen.second + inset)
        val width = max(1, right - left)
        val height = max(1, bottom - top)
        if (params.x == left && params.y == top && params.width == width && params.height == height) {
            return
        }
        params.x = left
        params.y = top
        params.width = width
        params.height = height
        if (frame.parent != null) {
            runCatching { windowManager.updateViewLayout(frame, params) }
                .onFailure { Log.w(TAG, "updateViewLayout (resize): ${it.message}") }
        }
    }

    private fun finishResize() {
        isResizing = false
        frame.setDraggingBorder(false)
        savePanelRect()
        Log.i(TAG, "resize end rect=[${params.x},${params.y},${params.x + params.width},${params.y + params.height}]")
    }

    fun cancel(pointers: Int = 0) {
        if (!isResizing) return
        params.x = startRect.left
        params.y = startRect.top
        params.width = startRect.width()
        params.height = startRect.height()
        if (frame.parent != null) {
            runCatching { windowManager.updateViewLayout(frame, params) }
                .onFailure { Log.w(TAG, "updateViewLayout (cancel): ${it.message}") }
        }
        isResizing = false
        frame.setDraggingBorder(false)
        Log.i(TAG, "resize cancel pointers=$pointers rect=$startRect")
    }

    internal fun handleMoveTouch(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                moveDownX = event.rawX
                moveDownY = event.rawY
                moveStartX = params.x
                moveStartY = params.y
                frame.setMoveDragging(true)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val screen = screenSize()
                val inset = frame.resizeInsetPx
                params.x = (moveStartX + event.rawX - moveDownX).toInt()
                    .coerceIn(-inset, max(-inset, screen.first - params.width + inset))
                params.y = (moveStartY + event.rawY - moveDownY).toInt()
                    .coerceIn(-inset, max(-inset, screen.second - params.height + inset))
                windowManager.updateViewLayout(frame, params)
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                frame.setMoveDragging(false)
                savePanelRect()
                return true
            }
        }
        return false
    }

    private fun savePanelRect() {
        val key = orientationKey()
        val inset = frame.resizeInsetPx
        prefs.edit()
            .putInt("panel_w_$key", max(1, params.width - inset * 2))
            .putInt("panel_h_$key", max(1, params.height - inset * 2))
            .putInt("panel_x_$key", params.x + inset)
            .putInt("panel_y_$key", params.y + inset)
            .apply()
    }

    private fun orientationKey(): String =
        if (service.resources.configuration.orientation ==
            android.content.res.Configuration.ORIENTATION_LANDSCAPE
        ) {
            "landscape"
        } else {
            "portrait"
        }

    private fun screenSize(): Pair<Int, Int> {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = windowManager.currentWindowMetrics.bounds
            return bounds.width() to bounds.height()
        }
        val dm = android.util.DisplayMetrics()
        @Suppress("DEPRECATION")
        windowManager.defaultDisplay.getRealMetrics(dm)
        return dm.widthPixels to dm.heightPixels
    }

    private fun safeInsets(): IntArray {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val insets = windowManager.currentWindowMetrics.windowInsets
                .getInsets(WindowInsets.Type.systemBars())
            return intArrayOf(insets.left, insets.top, insets.right, insets.bottom)
        }
        return intArrayOf(0, systemBar("status_bar_height"), 0, systemBar("navigation_bar_height"))
    }

    private fun systemBar(name: String): Int {
        val id = service.resources.getIdentifier(name, "dimen", "android")
        return if (id > 0) service.resources.getDimensionPixelSize(id) else 0
    }

    private fun dp(value: Float): Float = value * density

    companion object {
        private const val TAG = "MoemoPanel"
    }
}
