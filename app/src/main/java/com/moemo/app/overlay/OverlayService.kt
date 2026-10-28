package com.moemo.app.overlay

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.Settings
import android.service.quicksettings.TileService
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Toast
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import com.moemo.app.MainActivity
import com.moemo.app.MoemoApp
import com.moemo.app.R
import com.moemo.app.accessibility.CurrentInput
import com.moemo.app.accessibility.InputCaptureStatus
import com.moemo.app.data.db.StickerEntity
import com.moemo.app.data.repo.OverlaySettings
import com.moemo.app.data.repo.WindowBounds
import com.moemo.app.media.SaveMode
import com.moemo.app.tile.MoemoTileService
import com.petterp.floatingx.compose.compose
import com.petterp.floatingx.core.FloatingX
import com.petterp.floatingx.core.FxControl
import com.petterp.floatingx.core.FxListener
import com.petterp.floatingx.core.gesture.FxChildPriority
import com.petterp.floatingx.core.gesture.FxDrag
import com.petterp.floatingx.core.gesture.FxGesture
import com.petterp.floatingx.core.gesture.FxRegion
import com.petterp.floatingx.core.layout.FxAdsorb
import com.petterp.floatingx.core.layout.FxGravity
import com.petterp.floatingx.core.layout.FxRect
import com.petterp.floatingx.core.storage.FxSpStorage
import com.petterp.floatingx.core.update
import com.petterp.floatingx.system.permission.FxPermissionStrategy
import com.petterp.floatingx.system.systemHost
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * Foreground service that hosts the floating ball and the floating sticker window.
 *
 * Both surfaces are [FloatingX] system windows with Compose content. The library owns the
 * `WindowManager` plumbing: it drags in screen space (so the window can move under the finger
 * without the coordinate feedback that made a hand-rolled drag jitter) and remembers the anchor
 * across restarts through [FxSpStorage].
 */
class OverlayService : LifecycleService() {

    private var ballControl: FxControl? = null
    private var windowControl: FxControl? = null
    private var bubbleControl: FxControl? = null
    private var previewControl: FxControl? = null

    private var settings = OverlaySettings()
    private var windowVisible = false
    private var bubbleVisible = false

    /** True while the ball is docked half off a screen edge and drawn at reduced opacity. */
    private var ballCollapsed = false

    /** The "window closed and ball untouched" countdown that docks the ball. */
    private var ballDockJob: Job? = null

    /**
     * Work to run once the window has finished its exit animation. The minimize path passes null;
     * "open the app" passes the activity launch so the window is not still on screen when it starts.
     */
    private var pendingHideAction: (() -> Unit)? = null

    private val container by lazy { (application as MoemoApp).container }

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        Log.i(TAG, "service created")
        startForeground(NOTIFICATION_ID, buildNotification())
        notifyTileState(this)

        lifecycleScope.launch {
            container.settings.overlay.collect { update ->
                // Only appearance is taken from settings: starting and stopping is driven by
                // explicit actions, so a stale first read can never tear the overlay down.
                val previous = settings
                settings = update
                applySettings(previous)
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        Log.i(TAG, "onStartCommand action=${intent?.action}")
        if (intent == null) {
            // A START_STICKY restart arrives with no action: replaying "show" here would open the
            // wrong surface, so put back whatever the user actually had on. Without this the
            // service sits in the foreground with no window at all, and the tile stays lit.
            restoreAfterRestart()
        } else {
            when (intent.action) {
                ACTION_SHOW_BALL -> lifecycleScope.launch {
                    settings = container.settings.overlay.first()
                    persistEnabled(true)
                    showBall()
                }

                ACTION_SHOW_WINDOW -> lifecycleScope.launch {
                    settings = container.settings.overlay.first()
                    persistEnabled(true)
                    showBall()
                    showWindow()
                }

                ACTION_HIDE -> hideAll()

                ACTION_APPLY_SETTINGS -> applySettings()
            }
        }
        // The service (and therefore the surface the tile represents) is up now; have the system
        // refresh the tile even when the change came from the app or the notification.
        notifyTileState(this)
        return START_STICKY
    }

    override fun onDestroy() {
        isRunning = false
        Log.i(TAG, "service destroyed")
        FloatingX.uninstall(TAG_WINDOW)
        FloatingX.uninstall(TAG_BUBBLE)
        FloatingX.uninstall(TAG_PREVIEW)
        FloatingX.uninstall(TAG_BALL)
        windowControl = null
        ballControl = null
        bubbleControl = null
        previewControl = null
        container.stickerPreview.visible = false
        windowVisible = false
        bubbleVisible = false
        pendingHideAction = null
        cancelBallDock()
        ballCollapsed = false
        container.overlayBall.collapsed = false
        container.overlayWindow.open.value = false
        notifyTileState(this)
        super.onDestroy()
    }

    /**
     * Repaints the overlay after Android restarted the service without an intent.
     *
     * [START_STICKY] restarts a service the system killed, and that restart carries no action. The
     * user's last state is in the settings store, so it — not a guess — decides whether the ball
     * comes back or the service gives up and stops.
     */
    private fun restoreAfterRestart() {
        lifecycleScope.launch {
            settings = container.settings.overlay.first()
            if (settings.enabled && Settings.canDrawOverlays(this@OverlayService)) {
                showBall()
            } else {
                hideAll()
            }
        }
    }

    // region ball

    /** How big the ball is drawn, in pixels. It may be smaller than what the finger has to hit. */
    private fun ballVisualSizePx(): Float =
        (settings.ballSizeDp * resources.displayMetrics.density).roundToInt().toFloat()

    /**
     * The ball window's side in pixels. The window is what takes the touch, so it never shrinks
     * below Material's 48dp target no matter how small the ball inside it is drawn.
     */
    private fun ballTouchTargetPx(): Int =
        (ballTouchTargetDp(settings.ballSizeDp) * resources.displayMetrics.density).roundToInt()

    /** The transparent ring between the drawn ball and its window, per side, in pixels. */
    private fun ballInsetPx(windowWidth: Float): Float =
        ballTouchInsetPx(ballVisualSizePx(), windowWidth)

    /**
     * The ball's current width in pixels, taken from the window's content — the thing the library
     * actually positions. The setting is only a fallback for the first moments before measurement.
     */
    private fun ballWidthPx(): Float =
        ballControl?.contentView?.width?.toFloat()?.takeIf { it > 0f } ?: ballTouchTargetPx().toFloat()

    private fun edgeTolerancePx(): Float = BALL_EDGE_TOLERANCE_DP * resources.displayMetrics.density

    private fun screenArea(): FxRect? =
        ballControl?.host?.bounds()?.rect?.takeIf { it.width > 0f && it.height > 0f }

    /** The ball appears top-end by default; later drags are restored from the library's storage. */
    private fun showBall() {
        if (ballControl == null) {
            val metrics = resources.displayMetrics
            val size = ballTouchTargetPx()
            val inset = ballInsetPx(size.toFloat())
            val margin = (16 * metrics.density).roundToInt()
            val edgeHalfHide = settings.edgeHalfHide
            ballControl = FloatingX.install(TAG_BALL) {
                compose { _ ->
                    OverlayTheme(container) { OverlayBallContent(container = container) }
                }
                // The library clamps against the usable area; disabling the safe area keeps the whole
                // screen reachable, matching how the ball behaved before.
                safeArea = false
                // Docking leaves half the ball outside the screen, which is only a legal position if
                // the library lets the left and right edges overflow. With edge docking off, the old
                // clamped-to-the-screen positioning is restored.
                overflow(left = edgeHalfHide, right = edgeHalfHide)
                // A drag always finishes flush against the nearer side, so the idle timer has a
                // stable edge to dock to instead of a ball parked somewhere in the middle.
                adsorb(if (edgeHalfHide) FxAdsorb.horizontal() else FxAdsorb.none())
                // Anchor the drawn ball 16dp inside the edge, not the window around it: the margin is
                // what the eye sees, and the window's transparent ring eats into it from behind.
                anchor(
                    FxGravity.TOP_START,
                    dx = initialBallWindowLeft(metrics.widthPixels, size, inset, margin),
                    dy = (metrics.heightPixels / 6f),
                )
                persist(FxSpStorage(applicationContext))
                systemHost(applicationContext) {
                    // The app gates SYSTEM_ALERT_WINDOW itself before starting the overlay, so the
                    // library must not launch its own permission page from a background service.
                    permission(FxPermissionStrategy.skip())
                    layoutParams { params -> params.hardwareAccelerated() }
                }
            }.also { control ->
                control.addListener(object : FxListener {
                    override fun onClick(control: FxControl, view: View) {
                        // Tapping a docked ball first brings it fully back on screen; the tap
                        // otherwise does exactly what it did before.
                        expandBall(animate = true)
                        if (bubbleVisible) {
                            hideBubble()
                        } else if (windowVisible) {
                            hideWindow()
                        } else {
                            showWindow()
                        }
                    }

                    override fun onLongClick(control: FxControl, view: View) {
                        vibrate()
                        // Expand without animating first: the bubble is anchored to the ball's
                        // position right now, so a move still in flight would point it at the old
                        // half-hidden spot.
                        expandBall(animate = false)
                        // Long press recommends stickers for the current input, in a bubble beside the
                        // ball. Pressing again (or tapping elsewhere) dismisses it.
                        if (bubbleVisible) hideBubble() else showBubble(control)
                    }

                    override fun onDragStart(control: FxControl) {
                        cancelBallDock()
                        // A finger on the ball is an interaction: reveal it for the duration of the
                        // drag. If it is released near a side, onDragEnd starts the countdown again.
                        ballCollapsed = false
                        container.overlayBall.collapsed = false
                    }

                    override fun onDragEnd(control: FxControl, x: Float, y: Float) {
                        armBallDock()
                    }
                })
            }
        }
        normalizeBallAnchor()
        ballControl?.show()
        if (windowVisible) {
            cancelBallDock()
            if (settings.hideBallOnWindowOpen) ballControl?.hide() else expandBall(animate = false)
        } else {
            armBallDock()
        }
    }

    /**
     * A ball that was docked when the service went away left an anchor half a window outside the
     * screen. It has to come back fully visible — and dock again on its own countdown — instead of
     * starting life half hidden.
     *
     * Fully visible is about the drawn ball: a restored flush ball leaves only its transparent ring
     * past the edge, so anything further out is a dock that outlived the service.
     */
    private fun normalizeBallAnchor() {
        val ball = ballControl ?: return
        val current = ball.anchor
        val inset = ballInsetPx(ballTouchTargetPx().toFloat())
        if (current.dx < -inset - BALL_EDGE_EPSILON_PX) {
            ball.update { anchor(current.gravity, dx = -inset, dy = current.dy) }
        }
        ballCollapsed = false
        container.overlayBall.collapsed = false
    }

    /**
     * Restarts the countdown that docks the ball. It only ever runs while the window is closed and
     * no bubble is open: an overlay in use is never being "put away".
     */
    private fun armBallDock() {
        cancelBallDock()
        if (!settings.edgeHalfHide || windowVisible || bubbleVisible) return
        ballDockJob = lifecycleScope.launch {
            delay(BALL_DOCK_DELAY_MS)
            dockBallToEdge()
        }
    }

    private fun cancelBallDock() {
        ballDockJob?.cancel()
        ballDockJob = null
    }

    /**
     * Docks the ball half off the side it is resting against. Re-checks everything at fire time:
     * the two seconds may have been interrupted by the switch, by opening the floating window, or by
     * a drag that carried the ball away from the edge.
     */
    private fun dockBallToEdge() {
        ballDockJob = null
        if (!settings.edgeHalfHide || windowVisible || bubbleVisible) return
        val ball = ballControl ?: return
        if (!ball.isShowing) return
        val area = screenArea() ?: return
        val width = ballWidthPx()
        val inset = ballInsetPx(width)
        // Which edge the ball is near is a question about the drawn ball; the window around it can
        // reach further than the screen, exactly as a half-hidden ball is meant to.
        val edge = ballEdgeAt(
            ball.position.x + inset,
            width - inset * 2f,
            area.left,
            area.right,
            edgeTolerancePx(),
        ) ?: return
        ballCollapsed = true
        container.overlayBall.collapsed = true
        ball.moveTo(
            halfHiddenBallLeft(edge, width, area.left, area.right),
            ball.position.y,
            animate = true,
        )
    }

    /** Brings a docked ball back on screen, flush against the edge it was hanging off. */
    private fun expandBall(animate: Boolean) {
        val ball = ballControl
        ballCollapsed = false
        container.overlayBall.collapsed = false
        ball ?: return
        val area = screenArea() ?: return
        val width = ballWidthPx()
        val inset = ballInsetPx(width)
        val ballWidth = width - inset * 2f
        val position = ball.position
        // Off screen means the drawn ball is off screen. A restored ball sits flush with its edge,
        // so its window already reaches past the edge; that is the resting state, not an overshoot.
        val ballLeft = position.x + inset
        val offLeft = ballLeft < area.left - BALL_EDGE_EPSILON_PX
        val offRight = ballLeft + ballWidth > area.right + BALL_EDGE_EPSILON_PX
        if (!offLeft && !offRight) return
        val edge = if (offLeft) BallEdge.LEFT else BallEdge.RIGHT
        ball.moveTo(
            fullyVisibleBallLeft(edge, ballWidth, area.left, area.right) - inset,
            position.y,
            animate = animate,
        )
    }

    /** Applies the edge-docking switch to the ball window itself, beyond the timer's own checks. */
    private fun applyBallEdgeConfig() {
        val ball = ballControl ?: return
        val enabled = settings.edgeHalfHide
        ball.update {
            overflow(left = enabled, right = enabled)
            adsorb(if (enabled) FxAdsorb.horizontal() else FxAdsorb.none())
        }
    }

    // endregion

    // region window

    private fun windowSizePx(): WindowBounds {
        val metrics = resources.displayMetrics
        val stored = settings.windowBounds
        val width = stored?.width?.takeIf { it > 0 } ?: (320 * metrics.density).roundToInt()
        val height = stored?.height?.takeIf { it > 0 } ?: (420 * metrics.density).roundToInt()
        return WindowBounds(x = 0, y = 0, width = width, height = height)
    }

    private fun showWindow() {
        // Opening is also two-phase: mark the content open before the library makes the window
        // visible, so its first frame starts the enter animation rather than flashing in place.
        val state = container.overlayWindow
        pendingHideAction = null
        state.open.value = true

        if (windowControl == null) {
            val metrics = resources.displayMetrics
            val size = windowSizePx()
            val keyboard = KeyboardFocusFeature()
            windowControl = FloatingX.install(TAG_WINDOW) {
                compose { control ->
                    OverlayTheme(container) {
                        OverlayWindowContent(
                            container = container,
                            control = control,
                            keyboard = keyboard,
                            windowState = container.overlayWindow,
                            initialSize = size,
                            onSizeCommitted = ::persistWindowSize,
                            onClose = { hideWindow() },
                            onOpenApp = ::openApp,
                            onPreviewStart = ::showPreview,
                            onPreviewChange = ::changePreview,
                            onPreviewEnd = ::hidePreview,
                            onExitFinished = ::completeHide,
                        )
                    }
                }
                safeArea = false
                anchor(
                    FxGravity.TOP_START,
                    dx = ((metrics.widthPixels - size.width) / 2f),
                    dy = (metrics.heightPixels / 4f),
                )
                // The header drags the window, but the top corners resize it: keep those two bands
                // out of the drag region so a corner drag is not stolen by the move. The grid, the
                // search field and the other resize zones keep the gestures they need.
                gesture {
                    val cornerPx = CORNER_TOUCH_DP * metrics.density
                    val headerPx = HEADER_ZONE_DP * metrics.density
                    dragRegion = FxRegion { x, y, content ->
                        val inTopCorner = content.width > 0 &&
                            (x <= cornerPx || x >= content.width - cornerPx)
                        y <= headerPx && !inTopCorner
                    }
                    childPriority = FxChildPriority.AUTO
                    // The library fires a LONG_PRESS haptic on its own long-press, and its
                    // move-cancel never runs once Compose takes over the gesture — so any scroll
                    // longer than the long-press timeout would buzz. This window does not use the
                    // library's long-press (the grid answers a hold with a preview in Compose).
                    longPress = false
                }
                persist(FxSpStorage(applicationContext))
                addFeature(keyboard)
                systemHost(applicationContext) {
                    permission(FxPermissionStrategy.skip())
                    layoutParams { params -> params.hardwareAccelerated() }
                }
            }
        }
        // The preview layer comes up with the window, hidden, so a peek never has to add a window
        // while a finger is already down on the grid.
        installPreview()
        windowVisible = true
        // An open window is not the "closed and idle" state a docked ball represents.
        cancelBallDock()
        expandBall(animate = true)
        windowControl?.show()
        if (settings.hideBallOnWindowOpen) ballControl?.hide()
    }

    private fun persistWindowSize(bounds: WindowBounds) {
        settings = settings.copy(windowBounds = bounds)
        lifecycleScope.launch { container.settings.setWindowBounds(bounds) }
    }

    /**
     * Starts the close transition. The library is not told to hide yet: the content fades and
     * shrinks first, then calls [completeHide]. Hide instead of uninstall keeps the Compose
     * composition alive, so the search query, selection and grid scroll survive until the window is
     * opened again; uninstalling would dispose it and drop all of that.
     *
     * [onHidden] runs after the animation (or immediately if the window is already closed), which
     * is what lets "open the app" wait for the window to leave the screen first.
     */
    private fun hideWindow(onHidden: (() -> Unit)? = null) {
        // A peek belongs to the window's grid: when the window goes, so does the layer over it,
        // without waiting for an exit animation.
        hidePreviewNow()
        if (!windowVisible) {
            onHidden?.invoke()
            return
        }
        pendingHideAction = onHidden
        windowVisible = false
        container.overlayWindow.open.value = false
    }

    /** The content's exit animation is done: actually hide the system window and restore the ball. */
    private fun completeHide() {
        // A tap that reopens the window during the exit animation cancels the hide.
        if (container.overlayWindow.open.value) return
        windowControl?.hide()
        ballControl?.show()
        // The window has just closed: the countdown to tuck the ball into the edge starts now.
        expandBall(animate = true)
        armBallDock()
        val action = pendingHideAction
        pendingHideAction = null
        action?.invoke()
    }

    /**
     * "Maximize" the window: collapse the floating window back into the ball, then bring the main
     * app to the front. The activity launch waits for the window's exit animation, so the small
     * window is not left floating over the app while it opens. Starting from a service needs
     * NEW_TASK, and SINGLE_TOP reuses an existing activity instead of stacking a new one.
     */
    private fun openApp() {
        hideWindow {
            val intent = Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            runCatching { startActivity(intent) }
        }
    }

    // endregion

    // region preview

    /**
     * Shows the long-press preview: the sticker under the finger, drawn large in a transparent
     * full-screen layer above everything the overlay owns — the way a chat app enlarges a sticker
     * you press and hold.
     *
     * The gesture that opened it is still held by the window's grid, and that same gesture is what
     * closes it on release ([hidePreview]). The layer is installed once and then only shown/hidden,
     * so the second peek costs no window setup.
     */
    private fun showPreview(sticker: StickerEntity) {
        container.stickerPreview.sticker = sticker
        installPreview()
        container.stickerPreview.visible = true
        previewControl?.show()
    }

    /** The finger dragged onto another sticker: the same layer just swaps what it draws. */
    private fun changePreview(sticker: StickerEntity) {
        container.stickerPreview.sticker = sticker
    }

    /** Creates the preview layer hidden. Separate from [showPreview] so it can run before a touch. */
    private fun installPreview() {
        if (previewControl != null) return
        previewControl = FloatingX.install(TAG_PREVIEW) {
            compose {
                OverlayTheme(container) {
                    StickerPreviewContent(
                        container = container,
                        state = container.stickerPreview,
                        onExitFinished = ::completeHidePreview,
                    )
                }
            }
            safeArea = false
            // Touchable on purpose, even though it answers nothing. This platform composites a
            // display-only (FLAG_NOT_TOUCHABLE) overlay window at 0.8 alpha — the whole preview, dim
            // and sticker alike, came out see-through. A window that can take touches is left at
            // full opacity. The gesture this layer is shown for is already owned by the window
            // below, so taking touches here cannot steal it back.
            gesture {
                click = false
                longPress = false
                drag = FxDrag.DISABLED
                touchable = true
            }
            anchor(FxGravity.TOP_START, dx = 0f, dy = 0f)
            systemHost(applicationContext) {
                layoutParams { params ->
                    params.width = ViewGroup.LayoutParams.MATCH_PARENT
                    params.height = ViewGroup.LayoutParams.MATCH_PARENT
                    // The sticker sits at full opacity on top of the scrim, so the window itself
                    // must never be faded: say so explicitly instead of trusting a default.
                    params.alpha = 1f
                    params.hardwareAccelerated()
                }
                permission(FxPermissionStrategy.skip())
            }
        }
        // showPreview is what makes it visible; until then the layer only exists.
        previewControl?.hide()
    }

    /**
     * Starts the preview's exit. The window is not hidden here: the content fades and shrinks first
     * and calls [completeHidePreview], so the peek leaves the screen instead of blinking out.
     */
    private fun hidePreview() {
        container.stickerPreview.visible = false
    }

    /** The content's exit animation has played: hide the window, unless a new peek already reopened it. */
    private fun completeHidePreview() {
        if (!container.stickerPreview.visible) previewControl?.hide()
    }

    /** Hides the preview without its exit animation, for teardown where the window is going anyway. */
    private fun hidePreviewNow() {
        container.stickerPreview.visible = false
        previewControl?.hide()
    }

    // endregion

    // region recommendation bubble

    /**
     * Shows the long-press recommendation bubble: a transparent full-screen window whose card points
     * at the ball and lists stickers matching the text captured from the current input. The window is
     * created once and only re-anchored on later long-presses, so it opens instantly.
     */
    private fun showBubble(ball: FxControl) {
        // A bubble is being read, not the window: do not tuck the ball away underneath it.
        cancelBallDock()
        val metrics = resources.displayMetrics
        val width = ballWidthPx()
        val inset = ballInsetPx(width)
        val size = width - inset * 2f
        val position = ball.position
        val state = container.recommendBubble
        // The bubble points at the drawn ball, not at the transparent ring around it.
        state.ballLeft = position.x + inset
        state.ballTop = position.y + inset
        state.ballSize = size
        state.screenWidth = metrics.widthPixels
        state.screenHeight = metrics.heightPixels
        state.query = CurrentInput.text.value
        state.inputMissing = state.query.isBlank()
        state.captureEnabled = InputCaptureStatus.isEnabled(this)

        if (bubbleControl == null) {
            bubbleControl = FloatingX.install(TAG_BUBBLE) {
                compose {
                    OverlayTheme(container) {
                        RecommendBubbleContent(
                            container = container,
                            state = state,
                            onDismiss = ::hideBubble,
                            onPick = ::pickRecommendation,
                            onEnableCapture = {
                                hideBubble()
                                InputCaptureStatus.openSettings(this@OverlayService)
                            },
                        )
                    }
                }
                safeArea = false
                // Full-screen transparent layer: its empty area catches the outside tap that dismisses
                // the bubble, while the card itself stays put at the ball's coordinates.
                gesture {
                    // The layer is not a movable floating window: no drag, only taps inside.
                    drag = FxDrag.DISABLED
                    childPriority = FxChildPriority.CHILD
                    // Long-press is unused here too; leaving it on makes the library buzz on any
                    // press longer than the long-press timeout.
                    longPress = false
                }
                anchor(FxGravity.TOP_START, dx = 0f, dy = 0f)
                systemHost(applicationContext) {
                    layoutParams { params ->
                        params.width = ViewGroup.LayoutParams.MATCH_PARENT
                        params.height = ViewGroup.LayoutParams.MATCH_PARENT
                        params.hardwareAccelerated()
                    }
                    permission(FxPermissionStrategy.skip())
                }
            }
        }
        bubbleVisible = true
        bubbleControl?.show()
    }

    private fun hideBubble() {
        bubbleControl?.hide()
        bubbleVisible = false
        armBallDock()
    }

    /** Loads a recommended sticker through the same path as tapping an image on the main page. */
    private fun pickRecommendation(sticker: StickerEntity) {
        hideBubble()
        lifecycleScope.launch {
            val outcome = saveStickers(container, listOf(sticker), SaveMode.LOAD)
            toast(
                when {
                    outcome.total == 0 -> outcome.message ?: "保存失败"
                    outcome.saved == 0 && outcome.current > 0 -> "已在装填目录中"
                    else -> "已装填"
                },
            )
        }
    }

    private fun toast(message: String) {
        runCatching { Toast.makeText(this, message, Toast.LENGTH_SHORT).show() }
    }

    // endregion

    private fun applySettings(previous: OverlaySettings = settings) {
        val ball = ballControl ?: return
        if (previous.edgeHalfHide != settings.edgeHalfHide) {
            // Switching edge docking off gives the ball back its old behaviour: fully on screen,
            // no snapping, no countdown. Switching it on only arms the countdown; the ball docks
            // when it next stands still against an edge.
            if (!settings.edgeHalfHide) {
                cancelBallDock()
                expandBall(animate = false)
            }
            applyBallEdgeConfig()
            if (settings.edgeHalfHide) armBallDock()
        }
        if (windowVisible && settings.hideBallOnWindowOpen) {
            ball.hide()
            cancelBallDock()
        } else {
            // The content reads its own size from settings; a changed size relayouts through the
            // container's layout listener, so only visibility needs driving here.
            ball.show()
            // A resized ball must not keep the old half-width hidden. Reveal it now and let the
            // countdown dock it again at the size it actually has.
            if (ballCollapsed && previous.ballSizeDp != settings.ballSizeDp) {
                expandBall(animate = true)
                armBallDock()
            }
        }
    }

    private fun hideAll() {
        persistEnabled(false)
        FloatingX.uninstall(TAG_WINDOW)
        FloatingX.uninstall(TAG_BUBBLE)
        FloatingX.uninstall(TAG_PREVIEW)
        FloatingX.uninstall(TAG_BALL)
        windowControl = null
        ballControl = null
        bubbleControl = null
        previewControl = null
        container.stickerPreview.visible = false
        windowVisible = false
        bubbleVisible = false
        pendingHideAction = null
        cancelBallDock()
        ballCollapsed = false
        container.overlayBall.collapsed = false
        container.overlayWindow.open.value = false
        // Flip the flag before asking the tile to repaint: requestListeningState binds the tile
        // service straight away, and it would otherwise still read the overlay as running while
        // this teardown is unwinding.
        isRunning = false
        notifyTileState(this)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun persistEnabled(enabled: Boolean) {
        // Written on the application scope, not the service's: hideAll() stops the service right
        // after this, and a lifecycle-scoped write would be cancelled halfway through — the overlay
        // would then reappear on the next launch even though it had just been switched off.
        container.applicationScope.launch { container.settings.setOverlayEnabled(enabled) }
        settings = settings.copy(enabled = enabled)
    }

    private fun vibrate() {
        val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val manager = getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager
            manager.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
        }
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                vibrator.vibrate(VibrationEffect.createOneShot(24, VibrationEffect.DEFAULT_AMPLITUDE))
            } else {
                @Suppress("DEPRECATION")
                vibrator.vibrate(24)
            }
        }
    }

    private fun buildNotification(): Notification {
        val manager = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.overlay_channel_name),
                NotificationManager.IMPORTANCE_LOW,
            )
            manager.createNotificationChannel(channel)
        }

        val contentIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, OverlayService::class.java).setAction(ACTION_HIDE),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        // The two-argument Builder is API 26+; minSdk is 24, so Android 7 needs the old one.
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        return builder
            .setContentTitle(getString(R.string.app_name))
            .setContentText(getString(R.string.overlay_notification_text))
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentIntent(contentIntent)
            .setOngoing(true)
            .addAction(
                Notification.Action.Builder(null, getString(R.string.overlay_notification_stop), stopIntent).build(),
            )
            .build()
    }

    companion object {
        const val ACTION_SHOW_BALL = "com.moemo.app.overlay.SHOW_BALL"
        const val ACTION_SHOW_WINDOW = "com.moemo.app.overlay.SHOW_WINDOW"
        const val ACTION_HIDE = "com.moemo.app.overlay.HIDE"
        const val ACTION_APPLY_SETTINGS = "com.moemo.app.overlay.APPLY_SETTINGS"

        private const val TAG = "OverlayService"
        private const val CHANNEL_ID = "overlay"
        private const val NOTIFICATION_ID = 1001

        private const val TAG_BALL = "moemo-ball"
        private const val TAG_WINDOW = "moemo-window"
        private const val TAG_BUBBLE = "moemo-bubble"
        private const val TAG_PREVIEW = "moemo-preview"

        @Volatile
        var isRunning: Boolean = false
            internal set

        /**
         * Asks the system UI to rebind the Quick Settings tile so it re-reads [isRunning].
         *
         * The overlay also changes from places the tile never sees — the app's own switch, the
         * notification's 关闭 action, or a sticky restart — and a tile that only refreshed when its
         * panel opened was left showing the previous state until then.
         */
        fun notifyTileState(context: Context) {
            runCatching {
                TileService.requestListeningState(
                    context,
                    ComponentName(context, MoemoTileService::class.java),
                )
            }
        }
    }
}

/**
 * Asks Android to draw this window through a [android.graphics.HardwareRenderer].
 *
 * An Activity's window is flagged for hardware acceleration by the framework; a window a service
 * adds through [android.view.WindowManager] is not, and a view root without this flag records and
 * rasterizes every frame on the UI thread — no RenderThread, no frame pipelining, and Compose's
 * layers degrade to bitmaps. On a wall of sticker bitmaps that means any main-thread work (a tab
 * tap rebuilds the grid) turns straight into dropped frames, which is what the floating window's
 * animations were fighting. The flag is applied by FloatingX after its own defaults, so it also
 * survives the library's updates of the window's layout params.
 */
private fun WindowManager.LayoutParams.hardwareAccelerated(): WindowManager.LayoutParams = apply {
    flags = flags or WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED
}
