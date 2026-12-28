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
        params.x = savedX.coerceIn(safe[0], max(safe[0], screen.first - safe[2] - panelW))
        params.y = savedY.coerceIn(safe[1], max(safe[1], screen.second - safe[3] - panelH))
        params.width = panelW
        params.height = panelH
    }

    /** Edge/corner resize. The window becomes a full-screen canvas; the
     *  panel body and NshView are laid out and scaled inside it. */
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
        // The AppBar owns its touches (drag to move, buttons); the
        // resize edges start below it so × and fullscreen always work.
        if (event.y <= dp(64f)) return false
        // 28dp edges, with a 48dp diamond around each corner that grabs both
        // edges at once (the bottom corners are the ones reachable).
        val edge = dp(28f)
        val corner = dp(48f)
        val nearLeft = event.x <= edge
        val nearRight = event.x >= params.width - edge
        val nearTop = event.y <= edge
        val nearBottom = event.y >= params.height - edge
        val cornerLeft = event.x <= corner
        val cornerRight = event.x >= params.width - corner
        val cornerTop = event.y <= corner
        val cornerBottom = event.y >= params.height - corner
        val left = nearLeft || (cornerLeft && (cornerTop || cornerBottom))
        val right = nearRight || (cornerRight && (cornerTop || cornerBottom))
        val top = nearTop || (cornerTop && (cornerLeft || cornerRight))
        val bottom = nearBottom || (cornerBottom && (cornerLeft || cornerRight))
        if (!(left || right || top || bottom)) return false
        startResize(left, right, top, bottom, event.rawX, event.rawY)
        return true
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
        Log.i(TAG, "resize start rect=$startRect")
    }

    private fun updateResize(rawX: Float, rawY: Float) {
        val minPx = dp(240f).roundToInt()
        val screen = screenSize()
        val dx = rawX - downRawX
        val dy = rawY - downRawY
        var left = startRect.left
        var right = startRect.right
        var top = startRect.top
        var bottom = startRect.bottom
        if (dragLeft) left = (startRect.left + dx).roundToInt().coerceIn(0, right - minPx)
        if (dragRight) right = (startRect.right + dx).roundToInt().coerceIn(left + minPx, screen.first)
        if (dragTop) top = (startRect.top + dy).roundToInt().coerceIn(0, bottom - minPx)
        if (dragBottom) bottom = (startRect.bottom + dy).roundToInt().coerceIn(top + minPx, screen.second)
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
        Log.i(TAG, "resize cancel pointers=$pointers rect=$startRect")
    }

    internal fun handleMoveTouch(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                moveDownX = event.rawX
                moveDownY = event.rawY
                moveStartX = params.x
                moveStartY = params.y
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val screen = screenSize()
                params.x = (moveStartX + event.rawX - moveDownX).toInt()
                    .coerceIn(0, max(0, screen.first - params.width))
                params.y = (moveStartY + event.rawY - moveDownY).toInt()
                    .coerceIn(0, max(0, screen.second - params.height))
                windowManager.updateViewLayout(frame, params)
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                savePanelRect()
                return true
            }
        }
        return false
    }

    private fun savePanelRect() {
        val key = orientationKey()
        prefs.edit()
            .putInt("panel_w_$key", params.width)
            .putInt("panel_h_$key", params.height)
            .putInt("panel_x_$key", params.x)
            .putInt("panel_y_$key", params.y)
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
