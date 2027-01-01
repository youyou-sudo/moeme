package dev.moemo.overlay

import android.content.Context
import android.content.SharedPreferences
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.os.SystemClock
import android.util.Log
import android.view.Choreographer
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import java.io.File
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/** The ball's measurements: the ball, the transparent ring around it and
 *  the window that holds both. */
internal class BallMetrics(density: Float, requestedSizeDp: Float) {
    companion object {
        const val MIN_SIZE_DP = 44f
        const val MAX_SIZE_DP = 96f
        const val DEFAULT_SIZE_DP = 56f
    }

    /** The configured size in dp, clamped to the 44–96dp range. */
    val sizeDp: Float =
        if (requestedSizeDp.isFinite()) {
            requestedSizeDp.coerceIn(MIN_SIZE_DP, MAX_SIZE_DP)
        } else {
            DEFAULT_SIZE_DP
        }
    val ballPx: Float = sizeDp * density
    val marginPx: Int = ceil(ballPx * 0.25f + 3f * density).toInt()
    val windowPx: Int = ceil(ballPx).toInt() + marginPx * 2
    val touchPx: Float = max(ballPx, 48f * density)
}

/**
 * The ball itself: drawing, gestures, the per-frame spring and the frame
 * statistics. It lives in a window larger than the ball so nothing clips
 * while it scales up or overshoots.
 */
internal class BallView(
    context: Context,
    initialMetrics: BallMetrics,
    private val prefs: SharedPreferences,
    private val screenSizeProvider: () -> Pair<Int, Int>,
    private val moveWindow: (Int, Int) -> Unit,
) : View(context), Choreographer.FrameCallback {

    /** A tap (not a drag): the service toggles the panel. */
    var onClick: (() -> Unit)? = null

    /** A new drag starts: the service closes an open panel. */
    var onDragStart: (() -> Unit)? = null

    /** Called on ACTION_DOWN inside the ball; return true to suppress onClick on release. */
    var onTouchDown: ((Long) -> Boolean)? = null

    /** Called when a ball touch gesture ends (ACTION_UP / ACTION_CANCEL / watchdog). */
    var onTouchEnd: (() -> Unit)? = null

    private val choreographer = Choreographer.getInstance()
    private val handler = android.os.Handler(android.os.Looper.getMainLooper())
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private val hideDelayMs = 2_500L
    private val fadeMs = 160f
    private val idleAlpha = 0.7f

    private var autoSnapEdge = true
    private var autoHalfHide = true
    private var halfHidden = false
    private var halfHideAnimating = false
    private var halfHideTargetX = 0f
    private var halfHideVelocityX = 0f
    private var halfHideEdgeLeft = false
    private var wokeFromHalfHide = false

    private var paramsX = 0
    private var paramsY = 0
    private var orientation = orientationKey()
    private var targetX = 0f
    private var targetY = 0f
    private var frameScheduled = false
    private var lastFrameNanos = 0L
    private var hideScheduled = false

    private var dragging = false
    private var pressed = false
    private var moved = false
    private var suppressClick = false
    private var springing = false
    private var fading = false
    private var scale = 1f
    private var scaleTarget = 1f
    private var scaleVelocity = 0f
    private var alpha = 1f

    private var downRawX = 0f
    private var downRawY = 0f
    private var lastRawX = 0f
    private var lastRawY = 0f
    private var startWindowX = 0f
    private var startWindowY = 0f
    private var lastTouchNanos = 0L
    private var lastMoveNanos = 0L
    private var velocity: VelocityTracker? = null
    private var springVelocityX = 0f
    private var springVelocityY = 0f
    private var springTargetX = 0f
    private var springTargetY = 0f
    private var fadeStart = 0L

    private val stats = FrameStats()
    private val density = resources.displayMetrics.density
    private var metrics = initialMetrics
    private var radius = metrics.ballPx / 2f

    /** 0 = square, 100 = circle; the corner radius is radius * pct / 100. */
    private var radiusPct = 100f
    private var cornerPx = radius
    private val shapePath = Path()
    private var iconPath = ""
    private var iconBitmap: Bitmap? = null
    private val imagePaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

    private val bodyPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val customBackdropPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFF4EFFA.toInt()
        style = Paint.Style.FILL
    }
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val highlightPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.25f * density
        color = 0x66FFFFFF
    }
    private val defaultEmblem: Drawable? = runCatching {
        context.getDrawable(R.drawable.ic_floating_ball_emblem)?.mutate()
    }.getOrNull()
    private val hideRunnable = Runnable { beginFade() }
    private val endSpring = Runnable {
        if (springing) {
            applyPosition(springTargetX.roundToInt(), springTargetY.roundToInt())
            springing = false
            savePosition()
            if (atEdge()) scheduleHide() else cancelHide()
        }
    }

    init {
        isClickable = true
        setLayerType(LAYER_TYPE_HARDWARE, null)
        rebuildShaders()
        glowPaint.color = 0x33000000
    }

    /** The body/highlight gradients are sized from the ball radius, so a
     *  preview resize has to rebuild them. */
    private fun rebuildShaders() {
        bodyPaint.shader = LinearGradient(
            -radius,
            -radius,
            radius,
            radius,
            intArrayOf(0xFFFF85B8.toInt(), 0xFFA78BFA.toInt(), 0xFF6366F1.toInt()),
            floatArrayOf(0f, 0.52f, 1f),
            Shader.TileMode.CLAMP,
        )
        highlightPaint.shader = RadialGradient(
            -radius * 0.36f,
            -radius * 0.44f,
            radius * 1.15f,
            intArrayOf(0x55FFFFFF, 0x00FFFFFF),
            floatArrayOf(0f, 1f),
            Shader.TileMode.CLAMP,
        )
    }

    /**
     * Applies a preview size/roundness in place. The service has already
     * resized the window to newMetrics.windowPx; only the drawing geometry
     * (radius, touch size, gradients, shape path) changes here,
     * which also keeps the window position untouched.
     */
    internal fun applyPreviewLayout(newMetrics: BallMetrics, newRadiusPct: Float) {
        val pct = if (newRadiusPct.isFinite()) newRadiusPct.coerceIn(0f, 100f) else radiusPct
        if (newMetrics.windowPx != metrics.windowPx) {
            metrics = newMetrics
            radius = newMetrics.ballPx / 2f
            rebuildShaders()
            rebuildShape()
        }
        if (pct != radiusPct) {
            radiusPct = pct
            rebuildShape()
        }
        invalidate()
    }

    /**
     * Applies a committed size/roundness/icon update in place without rebuilding
     * the window or tearing down an open panel. Keeps the ball clamped inside
     * the screen (preserving right-edge docking if it was docked on the right).
     */
    internal fun applyCommittedAppearance(
        newMetrics: BallMetrics,
        newRadiusPct: Float,
        newIconPath: String,
    ) {
        val oldMaxX = max(0, screenSize().first - metrics.windowPx)
        val wasDockedRight = paramsX >= oldMaxX - 1 && oldMaxX > 0
        val sizeChanged = newMetrics.windowPx != metrics.windowPx
        if (sizeChanged) {
            metrics = newMetrics
            radius = newMetrics.ballPx / 2f
            rebuildShaders()
        }
        val pct = if (newRadiusPct.isFinite()) newRadiusPct.coerceIn(0f, 100f) else 100f
        radiusPct = pct
        if (newIconPath != iconPath || (sizeChanged && newIconPath.isNotEmpty())) {
            iconPath = newIconPath
            iconBitmap = loadIcon(newIconPath)
        }
        rebuildShape()
        if (sizeChanged) {
            val screen = screenSize()
            val newMaxX = max(0, screen.first - metrics.windowPx)
            val targetPosX = if (wasDockedRight) newMaxX.toFloat() else paramsX.toFloat()
            val (clampedX, clampedY) = clamp(targetPosX, paramsY.toFloat())
            if (clampedX != paramsX || clampedY != paramsY) {
                applyPosition(clampedX, clampedY)
                savePosition()
            }
        }
        invalidate()
    }

    /** Updates edge-snapping and edge auto-half-hide behavior live. */
    internal fun applyBehavior(snapEdge: Boolean, halfHide: Boolean) {
        autoSnapEdge = snapEdge
        autoHalfHide = halfHide
        if (!autoHalfHide && (halfHidden || halfHideAnimating)) {
            halfHidden = false
            halfHideAnimating = false
            beginUnhideSpring()
        } else if (autoHalfHide && atEdge() && !dragging && !pressed && !springing && !halfHidden) {
            scheduleHide()
        }
    }

    private fun beginUnhideSpring() {
        val screen = screenSize()
        val maxX = max(0, screen.first - metrics.windowPx).toFloat()
        springTargetX = if (halfHideEdgeLeft || paramsX < screen.first / 2) 0f else maxX
        springTargetY = paramsY.toFloat().coerceIn(
            min(topInset().toFloat(), max(0, screen.second - metrics.windowPx).toFloat()),
            max(0, screen.second - metrics.windowPx).toFloat(),
        )
        springVelocityX = 0f
        springVelocityY = 0f
        springing = true
        alpha = 1f
        fading = false
        handler.removeCallbacks(endSpring)
        handler.postDelayed(endSpring, 800)
        scheduleFrame()
    }

    /** Repaints with a new corner roundness and/or a new custom icon. */
    internal fun applyLook(newRadiusPct: Float, newIconPath: String) {
        val pct = if (newRadiusPct.isFinite()) newRadiusPct.coerceIn(0f, 100f) else 100f
        if (pct != radiusPct) {
            radiusPct = pct
            rebuildShape()
        }
        if (newIconPath != iconPath) {
            iconPath = newIconPath
            iconBitmap = loadIcon(newIconPath)
        }
        invalidate()
    }

    /** The rounded square every layer is clipped to, centred on the ball. */
    private fun rebuildShape() {
        cornerPx = radius * (radiusPct / 100f)
        if (width <= 0 || height <= 0) return
        val cx = width / 2f
        val cy = height / 2f
        shapePath.reset()
        shapePath.addRoundRect(
            cx - radius,
            cy - radius,
            cx + radius,
            cy + radius,
            cornerPx,
            cornerPx,
            Path.Direction.CW,
        )
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        rebuildShape()
    }

    /** Decodes the custom icon, tolerating a missing or broken file. */
    private fun loadIcon(path: String): Bitmap? {
        if (path.isEmpty()) return null
        return try {
            val file = File(path)
            if (!file.isFile || !file.canRead()) return null
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(path, bounds)
            val longest = max(bounds.outWidth, bounds.outHeight)
            if (longest <= 0) return null
            val target = max(1, ceil(radius * 4f).toInt())
            var sample = 1
            while (longest / (sample * 2) >= target) sample *= 2
            val options = BitmapFactory.Options().apply { inSampleSize = sample }
            BitmapFactory.decodeFile(path, options)
        } catch (t: Throwable) {
            Log.w("MoemoFloating", "icon decode failed: ${t.message}")
            null
        }
    }

    /** Call after the window is attached: restores the saved place for this
     *  orientation, or the default on the right at a third of the height. */
    fun restoreInitial() {
        restoreFor(orientationKey())
        applyPosition(paramsX, paramsY)
        if (atEdge()) scheduleHide()
    }

    fun onOrientationChanged() {
        savePosition()
        orientation = orientationKey()
        restoreFor(orientation)
        applyPosition(paramsX, paramsY)
        if (atEdge()) scheduleHide()
        scheduleFrame()
    }

    private fun orientationKey(): String =
        if (resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE) {
            "landscape"
        } else {
            "portrait"
        }

    private fun restoreFor(key: String) {
        val screen = screenSize()
        val defaultX = screen.first - metrics.windowPx
        val defaultY = (screen.second * 0.32f).roundToInt()
        val maxX = max(0, screen.first - metrics.windowPx)
        val maxY = max(0, screen.second - metrics.windowPx)
        val minY = min(topInset(), maxY)
        paramsX = prefs.getInt("x_$key", defaultX).coerceIn(0, maxX)
        paramsY = prefs.getInt("y_$key", defaultY).coerceIn(minY, maxY)
    }

    private fun savePosition() {
        val maxX = max(0, screenSize().first - metrics.windowPx)
        val clampedX = paramsX.coerceIn(0, maxX)
        prefs.edit().putInt("x_$orientation", clampedX).putInt("y_$orientation", paramsY).apply()
    }

    private fun screenSize(): Pair<Int, Int> = screenSizeProvider()

    private val statusBarPx: Int by lazy {
        val id = resources.getIdentifier("status_bar_height", "dimen", "android")
        if (id > 0) resources.getDimensionPixelSize(id) else (24f * density).toInt()
    }

    private fun topInset(): Int = statusBarPx + (4f * density).toInt()

    private fun clamp(x: Float, y: Float): Pair<Int, Int> {
        val screen = screenSize()
        val maxX = max(0, screen.first - metrics.windowPx).toFloat()
        val maxY = max(0, screen.second - metrics.windowPx).toFloat()
        val minY = min(topInset().toFloat(), maxY)
        return x.coerceIn(0f, maxX).roundToInt() to y.coerceIn(minY, maxY).roundToInt()
    }

    private fun applyPosition(x: Int, y: Int) {
        paramsX = x
        paramsY = y
        moveWindow(x, y)
        val maxX = max(0, screenSize().first - metrics.windowPx)
        if (x <= 1 || x >= maxX - 1) {
            Log.i("MoemoFloating", "pos x=$x y=$y win=${metrics.windowPx} maxX=$maxX")
        }
    }

    private fun atEdge(x: Int = paramsX): Boolean {
        val maxX = max(0, screenSize().first - metrics.windowPx)
        return x <= 1 || x >= maxX - 1
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f
        val cy = height / 2f
        val breathe = if (pressed) 1f + 0.008f * sin((SystemClock.uptimeMillis() % 1800L) / 1800f * 6.2831855f) else 1f
        val drawnScale = max(1f, scale * breathe)
        val r = radius * drawnScale

        glowPaint.alpha = (alpha * 52).toInt()
        val glowR = r * 1.10f
        val glowCorner = cornerPx * drawnScale * 1.10f
        canvas.drawRoundRect(
            cx - glowR,
            cy - glowR,
            cx + glowR,
            cy + glowR,
            glowCorner,
            glowCorner,
            glowPaint,
        )

        canvas.save()
        canvas.scale(drawnScale, drawnScale, cx, cy)
        canvas.save()
        canvas.clipPath(shapePath)

        val icon = iconBitmap
        if (icon != null) {
            // Soft frosted neutral backdrop so transparent PNG stickers look crisp
            // while opaque photos cleanly cover the clipped shape.
            customBackdropPaint.alpha = (alpha * 235).toInt()
            canvas.drawRoundRect(
                cx - radius,
                cy - radius,
                cx + radius,
                cy + radius,
                cornerPx,
                cornerPx,
                customBackdropPaint,
            )
            imagePaint.alpha = (alpha * 255).toInt()
            drawIconCover(canvas, icon, cx, cy)
        } else {
            bodyPaint.alpha = (alpha * 255).toInt()
            canvas.save()
            canvas.translate(cx, cy)
            canvas.drawRoundRect(
                -radius,
                -radius,
                radius,
                radius,
                cornerPx,
                cornerPx,
                bodyPaint,
            )
            highlightPaint.alpha = (alpha * 255).toInt()
            canvas.drawCircle(0f, 0f, radius, highlightPaint)
            canvas.restore()
            drawDefaultEmblem(canvas, cx, cy)
        }

        // Delicate inner glass rim for crisp edge separation on any wallpaper.
        rimPaint.alpha = (alpha * if (icon != null) 96 else 115).toInt()
        val rimInset = rimPaint.strokeWidth * 0.5f
        val rimCorner = max(0f, cornerPx - rimInset)
        canvas.drawRoundRect(
            cx - radius + rimInset,
            cy - radius + rimInset,
            cx + radius - rimInset,
            cy + radius - rimInset,
            rimCorner,
            rimCorner,
            rimPaint,
        )

        canvas.restore()
        canvas.restore()
    }

    private fun drawDefaultEmblem(canvas: Canvas, cx: Float, cy: Float) {
        val drawable = defaultEmblem ?: return
        val half = (radius * 0.86f).roundToInt()
        val left = (cx - half).roundToInt()
        val top = (cy - half).roundToInt()
        val right = (cx + half).roundToInt()
        val bottom = (cy + half).roundToInt()
        drawable.alpha = (alpha * 255).toInt()
        drawable.setBounds(left, top, right, bottom)
        drawable.draw(canvas)
    }

    /** Draws the custom image centre-cropped to the ball, "cover" style. */
    private fun drawIconCover(canvas: Canvas, bitmap: Bitmap, cx: Float, cy: Float) {
        val w = bitmap.width.toFloat()
        val h = bitmap.height.toFloat()
        if (w <= 0f || h <= 0f) return
        val side = min(w, h)
        val left = ((w - side) / 2f).toInt()
        val top = ((h - side) / 2f).toInt()
        val src = Rect(left, top, left + side.toInt(), top + side.toInt())
        val dst = RectF(cx - radius, cy - radius, cx + radius, cy + radius)
        canvas.drawBitmap(bitmap, src, dst, imagePaint)
    }

    /**
     * Feeds screen-space (`rawX`, `rawY`) coordinates into `VelocityTracker`.
     * Passing the unmodified local `MotionEvent` corrupts velocity because moving the
     * floating window shifts local `(event.x, event.y)` backward on every frame.
     */
    private fun addRawMovement(event: MotionEvent) {
        val tracker = velocity ?: return
        val copy = MotionEvent.obtain(event)
        try {
            copy.setLocation(event.rawX, event.rawY)
            tracker.addMovement(copy)
        } finally {
            copy.recycle()
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (!insideTarget(event)) return false
                val downTimeMs = if (event.downTime > 0L) event.downTime else SystemClock.uptimeMillis()
                suppressClick = onTouchDown?.invoke(downTimeMs) == true
                cancelHide()
                wokeFromHalfHide = halfHidden || halfHideAnimating
                halfHidden = false
                halfHideAnimating = false
                fading = false
                alpha = 1f
                dragging = true
                pressed = true
                moved = false
                springing = false
                handler.removeCallbacks(endSpring)
                scaleTarget = 1.14f
                downRawX = event.rawX
                downRawY = event.rawY
                lastRawX = event.rawX
                lastRawY = event.rawY
                val now = System.nanoTime()
                lastTouchNanos = now
                lastMoveNanos = now
                startWindowX = paramsX.toFloat()
                startWindowY = paramsY.toFloat()
                targetX = startWindowX
                targetY = startWindowY
                velocity?.recycle()
                velocity = VelocityTracker.obtain()
                addRawMovement(event)
                stats.start()
                scheduleFrame()
                invalidate()
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                if (!dragging) return false
                val now = System.nanoTime()
                lastTouchNanos = now
                if (hypot(event.rawX - lastRawX, event.rawY - lastRawY) > 1f) {
                    lastRawX = event.rawX
                    lastRawY = event.rawY
                    lastMoveNanos = now
                }
                addRawMovement(event)
                val dx = event.rawX - downRawX
                val dy = event.rawY - downRawY
                if (!moved && hypot(dx, dy) > touchSlop) {
                    moved = true
                    onDragStart?.invoke()
                }
                val (x, y) = clamp(startWindowX + dx, startWindowY + dy)
                targetX = x.toFloat()
                targetY = y.toFloat()
                scheduleFrame()
                return true
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (!dragging) return false
                addRawMovement(event)
                if (moved) {
                    val (finalX, finalY) = clamp(
                        startWindowX + (event.rawX - downRawX),
                        startWindowY + (event.rawY - downRawY),
                    )
                    targetX = finalX.toFloat()
                    targetY = finalY.toFloat()
                    applyPosition(finalX, finalY)
                }
                val tracker = velocity
                var vx = 0f
                var vy = 0f
                if (tracker != null) {
                    tracker.computeCurrentVelocity(1000, 2800f)
                    val pausedBeforeLift = (System.nanoTime() - lastMoveNanos) > 80_000_000L
                    if (!pausedBeforeLift) {
                        vx = tracker.xVelocity.coerceIn(-2800f, 2800f)
                        vy = tracker.yVelocity.coerceIn(-2800f, 2800f)
                    }
                    tracker.recycle()
                    velocity = null
                }
                finishDrag(vx, vy)
                return true
            }
        }
        return false
    }

    /** Ends the gesture from ACTION_UP, ACTION_CANCEL, or the watchdog when
     *  moving the window stopped the system's event stream. */
    private fun finishDrag(vx: Float, vy: Float) {
        if (!dragging) return
        dragging = false
        pressed = false
        scaleTarget = 1f
        onTouchEnd?.invoke()
        val shouldSuppressClick = suppressClick
        suppressClick = false
        stats.finish()
        if (moved) {
            wokeFromHalfHide = false
            beginSpring(vx, vy)
        } else {
            alpha = 1f
            if (wokeFromHalfHide) {
                wokeFromHalfHide = false
                beginUnhideSpring()
            } else if (atEdge()) {
                scheduleHide()
            } else {
                cancelHide()
            }
            if (!shouldSuppressClick) {
                onClick?.invoke()
            }
        }
        scheduleFrame()
        invalidate()
    }

    private fun insideTarget(event: MotionEvent): Boolean {
        val cx = paramsX + metrics.windowPx / 2f
        val cy = paramsY + metrics.windowPx / 2f
        val reach = max(metrics.touchPx / 2f, radius * 1.15f)
        return hypot(event.rawX - cx, event.rawY - cy) <= reach
    }

    private fun beginSpring(vx: Float, vy: Float) {
        val screen = screenSize()
        val maxX = max(0, screen.first - metrics.windowPx).toFloat()
        val maxY = max(0, screen.second - metrics.windowPx).toFloat()
        val minY = min(topInset().toFloat(), maxY)
        if (autoSnapEdge) {
            val centerX = paramsX + metrics.windowPx / 2f
            val projectedX = centerX + vx * 0.12f
            springTargetX = if (projectedX < screen.first / 2f) 0f else maxX
            springTargetY = (paramsY + vy * 0.10f).coerceIn(minY, maxY)
            springVelocityX = vx * 0.45f
            springVelocityY = vy * 0.45f
        } else {
            if (abs(vx) < 220f && abs(vy) < 220f) {
                springing = false
                savePosition()
                if (atEdge()) scheduleHide() else cancelHide()
                return
            }
            springTargetX = (paramsX + vx * 0.04f).coerceIn(0f, maxX)
            springTargetY = (paramsY + vy * 0.04f).coerceIn(minY, maxY)
            springVelocityX = vx * 0.30f
            springVelocityY = vy * 0.30f
        }
        springing = true
        Log.i(
            "MoemoFloating",
            "release x=$paramsX y=$paramsY targetX=${springTargetX.roundToInt()} vx=${vx.roundToInt()} snap=$autoSnapEdge",
        )
        handler.removeCallbacks(endSpring)
        handler.postDelayed(endSpring, 800)
    }

    private fun scheduleFrame() {
        if (frameScheduled) return
        frameScheduled = true
        choreographer.postFrameCallback(this)
    }

    override fun doFrame(frameTimeNanos: Long) {
        frameScheduled = false
        val now = frameTimeNanos
        val dt = if (lastFrameNanos == 0L) 1f / 120f else min((now - lastFrameNanos) / 1_000_000_000f, 0.05f)
        lastFrameNanos = now

        if (dragging && moved && lastTouchNanos > 0 && now - lastTouchNanos > 500_000_000L) {
            Log.i("MoemoFloating", "drag watchdog")
            finishDrag(0f, 0f)
        }

        if (dragging) {
            stats.frame(now)
            applyPosition(targetX.roundToInt(), targetY.roundToInt())
        }

        if (springing) {
            val (x, vx) = springStep(paramsX.toDouble(), springVelocityX.toDouble(), springTargetX.toDouble(), dt.toDouble())
            val (y, vy) = springStep(paramsY.toDouble(), springVelocityY.toDouble(), springTargetY.toDouble(), dt.toDouble())
            springVelocityX = vx.toFloat()
            springVelocityY = vy.toFloat()
            applyPosition(x.roundToInt(), y.roundToInt())
            if (abs(springTargetX - x) < 0.5 && abs(springVelocityX) < 6f &&
                abs(springTargetY - y) < 0.5 && abs(springVelocityY) < 6f
            ) {
                applyPosition(springTargetX.roundToInt(), springTargetY.roundToInt())
                springing = false
                savePosition()
                if (atEdge()) scheduleHide() else cancelHide()
            }
        }

        if (halfHideAnimating) {
            val (hx, hvx) = springStep(
                paramsX.toDouble(),
                halfHideVelocityX.toDouble(),
                halfHideTargetX.toDouble(),
                dt.toDouble(),
            )
            halfHideVelocityX = hvx.toFloat()
            applyPosition(hx.roundToInt(), paramsY)
            if (abs(halfHideTargetX - hx) < 0.5 && abs(halfHideVelocityX) < 6f) {
                applyPosition(halfHideTargetX.roundToInt(), paramsY)
                halfHideVelocityX = 0f
                halfHideAnimating = false
            }
        }

        val (nextScale, nextScaleVelocity) = springStep(
            scale.toDouble(),
            scaleVelocity.toDouble(),
            scaleTarget.toDouble(),
            dt.toDouble(),
        )
        scale = max(1f, nextScale.toFloat())
        scaleVelocity = nextScaleVelocity.toFloat()
        if (abs(scaleTarget - scale) < 0.001f && abs(scaleVelocity) < 0.01f) {
            scale = scaleTarget
            scaleVelocity = 0f
        }

        if (fading) {
            val t = ((now - fadeStart) / 1_000_000f / fadeMs).coerceIn(0f, 1f)
            alpha = 1f - (1f - idleAlpha) * t
            if (t >= 1f) {
                fading = false
                alpha = idleAlpha
                Log.i("MoemoFloating", "fade end alpha=$alpha")
            }
        }

        invalidate()
        lastFrameNanos = now
        if (dragging || pressed || springing || halfHideAnimating || fading ||
            abs(scaleTarget - scale) > 0.001f || abs(scaleVelocity) > 0.01f
        ) {
            scheduleFrame()
        } else {
            lastFrameNanos = 0L
        }
    }

    private fun beginFade() {
        hideScheduled = false
        Log.i("MoemoFloating", "fade start drag=$dragging pressed=$pressed springing=$springing x=$paramsX")
        if (dragging || pressed || springing) {
            scheduleHide()
            return
        }
        if (!atEdge()) {
            alpha = 1f
            Log.i("MoemoFloating", "fade blocked x=$paramsX")
            return
        }
        fading = true
        fadeStart = System.nanoTime()
        if (autoHalfHide) {
            val screen = screenSize()
            halfHideEdgeLeft = paramsX <= 1
            halfHideTargetX = if (halfHideEdgeLeft) {
                -(metrics.windowPx / 2f)
            } else {
                screen.first - (metrics.windowPx / 2f)
            }
            halfHideVelocityX = 0f
            halfHideAnimating = true
            halfHidden = true
        }
        scheduleFrame()
    }

    private fun scheduleHide() {
        if (hideScheduled) return
        hideScheduled = true
        Log.i("MoemoFloating", "hide scheduled")
        handler.postDelayed(hideRunnable, hideDelayMs)
    }

    private fun cancelHide() {
        hideScheduled = false
        handler.removeCallbacks(hideRunnable)
    }

    override fun onDetachedFromWindow() {
        savePosition()
        choreographer.removeFrameCallback(this)
        handler.removeCallbacks(hideRunnable)
        handler.removeCallbacks(endSpring)
        velocity?.recycle()
        velocity = null
        super.onDetachedFromWindow()
    }

    private fun springStep(position: Double, velocity: Double, target: Double, dt: Double): Pair<Double, Double> {
        val stiffness = 380.0
        val damping = 2.0 * 0.8 * sqrt(stiffness)
        val acceleration = stiffness * (target - position) - damping * velocity
        val nextVelocity = velocity + acceleration * dt
        return position + nextVelocity * dt to nextVelocity
    }

    /** Frame timings of one drag, logged once when the finger lifts. */
    private class FrameStats {
        private val samples = ArrayList<Long>(256)
        private var last = 0L

        fun start() {
            samples.clear()
            last = 0L
        }

        fun frame(now: Long) {
            if (last != 0L) samples.add(now - last)
            last = now
        }

        fun finish() {
            if (samples.size < 2) return
            val sorted = samples.sorted()
            val avg = samples.average() / 1_000_000.0
            val p95 = sorted[((sorted.size - 1) * 0.95).toInt()] / 1_000_000.0
            val jank = samples.count { it > 16_666_666L }
            Log.i(
                "MoemoFrame",
                String.format(
                    Locale.US,
                    "drag frames=%d avgMs=%.2f p95Ms=%.2f jank=%d",
                    samples.size,
                    avg,
                    p95,
                    jank,
                ),
            )
        }
    }
}
