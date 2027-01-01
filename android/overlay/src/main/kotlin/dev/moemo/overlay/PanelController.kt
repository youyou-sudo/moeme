package dev.moemo.overlay

import android.graphics.PixelFormat
import android.os.Build
import android.os.SystemClock
import android.view.Choreographer
import android.view.Gravity
import android.view.MotionEvent
import android.view.WindowManager
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.sqrt

/**
 * The floating panel window: opening and closing it, its motion, and the
 * NshView inside it. Geometry, resize gestures and prefs are [PanelGeometry];
 * the native header and content scaling are [PanelFrame].
 *
 * The NshView is created on the first open and kept when the panel closes:
 * only the window is removed, so the overlay's state and scroll survive.
 */
internal class PanelController(
    private val service: FloatingService,
    private val windowManager: WindowManager,
    private val ballParams: WindowManager.LayoutParams,
) {
    private val density = service.resources.displayMetrics.density
    private val frame: PanelFrame = PanelFrame(
        service,
        0,
        { openMain() },
        { close() },
    ).apply {
        appBarDragHeightPx = dp(32f).toInt()
        appBarSideButtonPx = dp(38f).toInt()
        edgeHandler = { event -> geometry.handleResizeTouch(event) }
        innerEdgeHitTest = { x, y -> geometry.hitTestResize(x, y) }
        innerEdgeStart = { edges, rawX, rawY -> geometry.beginResize(edges, rawX, rawY) }
        moveHandler = { event -> geometry.handleMoveTouch(event) }
        onOutside = { event -> handleOutsideTouch(event) }
        onBack = { if (open) content.sendBack() }
    }
    private val params = WindowManager.LayoutParams(
        1,
        1,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
            WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED or
            WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH,
        PixelFormat.TRANSLUCENT,
    ).apply {
        gravity = Gravity.TOP or Gravity.START
        softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING or
            WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
        preferredRefreshRate = maxRefreshRate()
    }

    private val geometry: PanelGeometry = PanelGeometry(
        service,
        windowManager,
        frame,
        ballParams,
        params,
    )
    private val content: PanelContent = PanelContent(
        service,
        windowManager,
        frame,
        params,
        { openMain() },
        { close() },
    )
    private var open = false
    private var ballPressed = false
    private var closeOnOutside = SettingsDb.get(service).getString(KEY_CLOSE_ON_OUTSIDE) != "0"
    private var lastOutsideCloseTimeMs = 0L
    private var progress = 0f
    private var velocity = 0f
    private var target = 0f
    private var animating = false
    private var frameScheduled = false
    private var startNanos = 0L
    private var lastNanos = 0L
    private var capMs = OverlayMotion.OPEN_MS
    private val frameCallback = Choreographer.FrameCallback { now -> step(now) }

    fun toggle() {
        if (open) close() else show()
    }

    /**
     * Called when [BallView] receives ACTION_DOWN. Returns true if the panel
     * was just closed by an ACTION_OUTSIDE from this exact same touch so
     * [BallView] suppresses its ACTION_UP toggle and doesn't immediately reopen.
     */
    fun onBallTouchDown(eventTimeMs: Long): Boolean {
        ballPressed = true
        val closedBySameTouch =
            lastOutsideCloseTimeMs > 0L && abs(eventTimeMs - lastOutsideCloseTimeMs) <= 150L
        if (closedBySameTouch) {
            lastOutsideCloseTimeMs = 0L
        }
        return closedBySameTouch
    }

    fun onBallTouchEnd() {
        ballPressed = false
    }

    private fun handleOutsideTouch(event: MotionEvent) {
        if (!closeOnOutside || !open || ballPressed) return
        val eventTimeMs = if (event.eventTime > 0L) event.eventTime else SystemClock.uptimeMillis()
        lastOutsideCloseTimeMs = eventTimeMs
        close()
    }

    private fun openMain() {
        val launch = service.packageManager.getLaunchIntentForPackage(service.packageName)
        if (launch == null) return
        launch.addFlags(
            android.content.Intent.FLAG_ACTIVITY_NEW_TASK or
                android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP,
        )
        service.startActivity(launch)
        close()
    }

    fun show() {
        if (open) return
        closeOnOutside = SettingsDb.get(service).getString(KEY_CLOSE_ON_OUTSIDE) != "0"
        content.ensure()
        geometry.layoutPanel()
        frame.normal(params.width, params.height)
        if (frame.parent == null) {
            windowManager.addView(frame, params)
        } else {
            windowManager.updateViewLayout(frame, params)
        }
        open = true
        frame.pivotX = params.width / 2f
        frame.pivotY = params.height / 2f
        progress = 0f
        velocity = 0f
        applyTransform()
        val fgAppJson = AppRulesHelper.getForegroundAppJson(service)
        if (fgAppJson.isNotEmpty()) {
            content.sendForegroundApp(fgAppJson)
        }
        content.sendVisible(true)
        animateTo(1f, OverlayMotion.OPEN_MS)
    }

    fun close() {
        if (!open) return
        if (geometry.resizing()) geometry.cancel()
        open = false
        content.setSearchFocus(false)
        content.sendVisible(false)
        animateTo(0f, OverlayMotion.CLOSE_MS)
    }

    fun notifySettingsChanged(key: String, value: String) {
        if (key == KEY_CLOSE_ON_OUTSIDE) {
            closeOnOutside = value != "0"
        }
        // Never push updates into a closed/detached NshView: reconciling <Image> views
        // while detached from WindowManager stalls the main app's UI thread and leaves
        // unmeasured blank tiles when the panel later reopens. `show()` syncs on open.
        if (open && frame.parent != null) {
            content.sendSettingsChanged(key, value)
        }
    }

    fun destroy() {
        open = false
        animating = false
        if (frameScheduled) {
            Choreographer.getInstance().removeFrameCallback(frameCallback)
            frameScheduled = false
        }
        if (frame.parent != null) {
            runCatching { windowManager.removeView(frame) }
        }
        content.destroy()
        frame.contentHost.removeAllViews()
    }

    /** The screen changed (rotation): keep the open panel inside the new safe area. */
    fun reflow() {
        if (!open) return
        if (geometry.resizing()) geometry.cancel()
        geometry.layoutPanel()
        frame.normal(params.width, params.height)
        frame.pivotX = params.width / 2f
        frame.pivotY = params.height / 2f
        if (frame.parent != null) {
            runCatching { windowManager.updateViewLayout(frame, params) }
        }
    }

    private fun applyTransform() {
        val p = progress.coerceIn(0f, 1f)
        val scale = OverlayMotion.SCALE_FROM + (1f - OverlayMotion.SCALE_FROM) * p
        frame.scaleX = scale
        frame.scaleY = scale
        frame.translationY = dp(OverlayMotion.RISE_DP) * (1f - p)
        frame.alpha = p
    }

    private fun animateTo(next: Float, cap: Long) {
        target = next
        capMs = cap
        startNanos = 0
        lastNanos = 0
        animating = true
        if (!frameScheduled) {
            frameScheduled = true
            Choreographer.getInstance().postFrameCallback(frameCallback)
        }
    }

    private fun step(now: Long) {
        frameScheduled = false
        if (!animating) return
        if (startNanos == 0L) startNanos = now
        val dt = if (lastNanos == 0L) 1f / 120f else min((now - lastNanos) / 1_000_000_000f, 0.05f)
        lastNanos = now
        val result = spring(progress.toDouble(), velocity.toDouble(), target.toDouble(), dt.toDouble())
        progress = result.first.toFloat()
        velocity = result.second.toFloat()
        val elapsed = (now - startNanos) / 1_000_000f
        if ((abs(target - progress) < 0.005f && abs(velocity) < 0.05f) || elapsed >= capMs) {
            progress = target
            velocity = 0f
            animating = false
        }
        applyTransform()
        if (animating) {
            frameScheduled = true
            Choreographer.getInstance().postFrameCallback(frameCallback)
        } else if (progress <= 0f && frame.parent != null) {
            runCatching { windowManager.removeView(frame) }
        }
    }

    private fun spring(position: Double, v: Double, goal: Double, dt: Double): Pair<Double, Double> {
        val k = OverlayMotion.STIFFNESS.toDouble()
        val damping = 2.0 * OverlayMotion.DAMPING * sqrt(k)
        val accel = k * (goal - position) - damping * v
        val nextV = v + accel * dt
        return position + nextV * dt to nextV
    }

    private fun dp(value: Float): Float = value * density

    @Suppress("DEPRECATION")
    private fun maxRefreshRate(): Float {
        val display = windowManager.defaultDisplay
        val max = display.supportedModes.maxOfOrNull { it.refreshRate } ?: display.refreshRate
        return if (max in 1f..240f) max else 60f
    }

    companion object {
        internal const val KEY_CLOSE_ON_OUTSIDE = "floating_close_on_outside"
    }
}
