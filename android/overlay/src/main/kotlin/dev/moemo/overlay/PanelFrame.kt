package dev.moemo.overlay

import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.SystemClock
import android.util.TypedValue
import android.view.Choreographer
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import com.longbridge.nsh.NshView
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The panel's native chrome: a header bar above the NshView content host.
 * Both always fill the window's actual bounds (0, 0, w, h) so resizing the
 * window via WindowManager stays atomically synchronized with layout and
 * never jumps or stretches.
 */
internal class PanelFrame(
    context: Context,
    private val headerPx: Int,
    private val onMain: () -> Unit,
    private val onClose: () -> Unit,
) : FrameLayout(context) {
    /** Transparent outer ring around the visible panel border dedicated to resize drags. */
    val resizeInsetPx: Int = if (headerPx <= 0) dp(OverlayMotion.RESIZE_OUTER_BAND_DP).toInt() else 0
    val contentHost = FrameLayout(context).apply { clipChildren = true }
    val dragHandle: View

    private val isNightDefault =
        (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
    private var headerBgColor = if (isNightDefault) 0xFF1D1B20.toInt() else 0xFFF7F2FA.toInt()
    private var headerFgColor = if (isNightDefault) 0xFFE6E0E9.toInt() else 0xFF1D1B20.toInt()
    private var headerDividerColor = if (isNightDefault) 0xFF49454F.toInt() else 0xFFCAC4D0.toInt()
    private var accentColor = if (isNightDefault) 0xFFD0BCFF.toInt() else 0xFF6750A4.toInt()
    private var draggingBorder = false

    private val headerBackground = GradientDrawable().apply {
        setColor(headerBgColor)
        cornerRadii = floatArrayOf(dp(18f), dp(18f), dp(18f), dp(18f), 0f, 0f, 0f, 0f)
    }

    private val header = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(8f).toInt(), 0, dp(8f).toInt(), 0)
        background = headerBackground
    }
    private val headerDivider = View(context).apply {
        setBackgroundColor(headerDividerColor)
    }
    private val borderStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1f)
        color = (headerDividerColor and 0x00FFFFFF) or (0x88 shl 24)
    }
    private val activeBorderStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(2.5f)
        color = accentColor
    }
    private val fullscreenIcon: HeaderIconView
    private val closeIcon: HeaderIconView
    private var nsh: NshView? = null
    private var activeGesture = ActiveGesture.NONE
    private val touchSlop: Float = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private var pendingMove = false
    private var pendingMoveDownRawX = 0f
    private var pendingMoveDownRawY = 0f
    private var pendingResizeEdges: PanelGeometry.ResizeEdges? = null
    private var pendingResizeDownRawX = 0f
    private var pendingResizeDownRawY = 0f
    private var moveDragging = false
    private var dragScale = 1f
    private var dragScaleTarget = 1f
    private var dragScaleVelocity = 0f
    private var dragScaleLastNanos = 0L
    private var dragScaleRunning = false
    private val dragScaleCallback = Choreographer.FrameCallback { now -> stepDragScale(now) }

    private enum class ActiveGesture {
        NONE,
        RESIZE,
        MOVE,
    }

    /** Top AppBar band height used to intercept drag-to-move gestures when native header is disabled. */
    var appBarDragHeightPx: Int = 0
    /** Horizontal margin reserved on each side of the AppBar for the fullscreen and close buttons. */
    var appBarSideButtonPx: Int = 0

    /** Edge/corner touches; true when the panel starts/continues a resize. */
    var edgeHandler: ((MotionEvent) -> Boolean)? = null
    /** Hit-test for slight inner-border resize touches that defer intercept until drag. */
    var innerEdgeHitTest: ((Float, Float) -> PanelGeometry.ResizeEdges?)? = null
    /** Starts a resize from a deferred inner-border drag once directional slop is crossed. */
    var innerEdgeStart: ((PanelGeometry.ResizeEdges, Float, Float) -> Boolean)? = null
    /** Center AppBar drag touches; true when the panel starts/continues moving. */
    var moveHandler: ((MotionEvent) -> Boolean)? = null
    var onOutside: ((MotionEvent) -> Unit)? = null
    /** System back gesture or hardware back button while the overlay panel is open. */
    var onBack: (() -> Unit)? = null
    private var backInvokedCallback: Any? = null
    private var lastBackEventMs = 0L

    init {
        if (headerPx <= 0) {
            setWillNotDraw(false)
            clipChildren = false
            clipToPadding = false
            contentHost.clipToPadding = true
            contentHost.outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, dp(OverlayMotion.CORNER_DP))
                }
            }
            contentHost.clipToOutline = true
        } else {
            clipChildren = false
            clipToPadding = false
        }
        fullscreenIcon = HeaderIconView(context, HeaderIconKind.FULLSCREEN, headerFgColor).apply {
            contentDescription = "全屏"
            isClickable = true
            setOnClickListener { onMain() }
        }
        closeIcon = HeaderIconView(context, HeaderIconKind.CLOSE, headerFgColor).apply {
            contentDescription = "关闭"
            isClickable = true
            setOnClickListener { onClose() }
        }
        dragHandle = TextView(context).apply {
            text = "moemo"
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(headerFgColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            gravity = Gravity.CENTER
            isClickable = true
        }
        val iconSize = dp(32f).toInt()
        header.addView(fullscreenIcon, LinearLayout.LayoutParams(iconSize, iconSize))
        header.addView(
            dragHandle,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f),
        )
        header.addView(closeIcon, LinearLayout.LayoutParams(iconSize, iconSize))
        if (headerPx <= 0) {
            header.visibility = View.GONE
            headerDivider.visibility = View.GONE
        }
        addView(header, LayoutParams(LayoutParams.MATCH_PARENT, max(0, headerPx)))
        addView(headerDivider, LayoutParams(LayoutParams.MATCH_PARENT, if (headerPx > 0) max(1, dp(0.75f).toInt()) else 0))
        addView(contentHost, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    /** Updates the native top bar and border colors to match the active Material 3 theme.
     *  Forces opaque alpha and ensures the title and icons always have strong contrast against [bg]. */
    fun applyTheme(bg: Int, fg: Int? = null, divider: Int? = null, accent: Int? = null) {
        val opaqueBg = bg or (0xFF shl 24)
        headerBgColor = opaqueBg
        val isDarkBg = luminance(opaqueBg) < 0.5
        val fallbackFg = if (isDarkBg) 0xFFE6E0E9.toInt() else 0xFF1D1B20.toInt()
        val opaqueFg = fg?.let { it or (0xFF shl 24) }
        val resolvedFg = if (opaqueFg != null && (luminance(opaqueFg) < 0.5) != isDarkBg) {
            opaqueFg
        } else {
            fallbackFg
        }
        headerFgColor = resolvedFg
        headerDividerColor = (divider?.let { it or (0xFF shl 24) })
            ?: if (isDarkBg) 0xFF49454F.toInt() else 0xFFCAC4D0.toInt()
        if (accent != null) {
            accentColor = accent or (0xFF shl 24)
        }
        headerBackground.setColor(headerBgColor)
        header.invalidate()
        (dragHandle as? TextView)?.setTextColor(headerFgColor)
        fullscreenIcon.setTint(headerFgColor)
        closeIcon.setTint(headerFgColor)
        headerDivider.setBackgroundColor(headerDividerColor)
        borderStrokePaint.color = (headerDividerColor and 0x00FFFFFF) or (0x88 shl 24)
        activeBorderStrokePaint.color = accentColor
        invalidate()
    }

    /** Highlights the outer panel border with the active theme primary color while dragging or resizing. */
    fun setDraggingBorder(active: Boolean) {
        if (draggingBorder != active) {
            draggingBorder = active
            invalidate()
        }
    }

    /** Activates the same spring lift + breathing scale animation as the floating ball while moving the panel. */
    fun setMoveDragging(active: Boolean) {
        moveDragging = active
        if (active) {
            val contentMax = max(1, max(width - resizeInsetPx * 2, height - resizeInsetPx * 2)).toFloat()
            val safeHeadroom = max(0f, resizeInsetPx - dp(3f)) * 2f / contentMax
            dragScaleTarget = 1f + min(0.032f, safeHeadroom * 0.72f)
        } else {
            dragScaleTarget = 1f
        }
        ensureDragScaleLoop()
    }

    private fun ensureDragScaleLoop() {
        if (dragScaleRunning) return
        dragScaleRunning = true
        dragScaleLastNanos = 0L
        Choreographer.getInstance().postFrameCallback(dragScaleCallback)
    }

    private fun stopDragScale() {
        moveDragging = false
        dragScaleTarget = 1f
        dragScale = 1f
        dragScaleVelocity = 0f
        dragScaleLastNanos = 0L
        if (dragScaleRunning) {
            Choreographer.getInstance().removeFrameCallback(dragScaleCallback)
            dragScaleRunning = false
        }
        scaleX = 1f
        scaleY = 1f
    }

    private fun stepDragScale(now: Long) {
        if (!dragScaleRunning) return
        val dt = if (dragScaleLastNanos == 0L) 1f / 120f
        else min((now - dragScaleLastNanos) / 1_000_000_000f, 0.05f)
        dragScaleLastNanos = now

        val stiffness = 380.0
        val damping = 2.0 * 0.8 * sqrt(stiffness)
        val accel = -stiffness * (dragScale - dragScaleTarget) - damping * dragScaleVelocity
        dragScaleVelocity += (accel * dt).toFloat()
        dragScale += dragScaleVelocity * dt

        val breathe = if (moveDragging) {
            1f + 0.008f * sin((SystemClock.uptimeMillis() % 1800L) / 1800f * 6.2831855f)
        } else {
            1f
        }
        val drawnScale = max(1f, dragScale * breathe)
        if (width > 0 && height > 0) {
            pivotX = width / 2f
            pivotY = height / 2f
        }
        scaleX = drawnScale
        scaleY = drawnScale

        val settled = !moveDragging &&
            abs(dragScale - dragScaleTarget) < 0.0005f &&
            abs(dragScaleVelocity) < 0.005f
        if (settled) {
            dragScale = 1f
            dragScaleVelocity = 0f
            dragScaleLastNanos = 0L
            dragScaleRunning = false
            scaleX = 1f
            scaleY = 1f
        } else {
            Choreographer.getInstance().postFrameCallback(dragScaleCallback)
        }
    }

    private fun luminance(color: Int): Double {
        val r = Color.red(color) / 255.0
        val g = Color.green(color) / 255.0
        val b = Color.blue(color) / 255.0
        return 0.2126 * r + 0.7152 * g + 0.0722 * b
    }

    fun attachNsh(view: NshView) {
        nsh = view
        contentHost.addView(
            view,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            ),
        )
    }

    /** Ensures the NshView has identity transform and fills [contentHost]. */
    @Suppress("UNUSED_PARAMETER")
    fun normal(width: Int, height: Int) {
        stopDragScale()
        resetTransform()
        requestLayout()
    }

    private fun triggerBack() {
        val now = SystemClock.uptimeMillis()
        if (now - lastBackEventMs < 150L) return
        lastBackEventMs = now
        onBack?.invoke()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val cb = OnBackInvokedCallback { triggerBack() }
            backInvokedCallback = cb
            findOnBackInvokedDispatcher()?.registerOnBackInvokedCallback(
                OnBackInvokedDispatcher.PRIORITY_DEFAULT,
                cb,
            )
        }
    }

    override fun onDetachedFromWindow() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val cb = backInvokedCallback as? OnBackInvokedCallback
            if (cb != null) {
                runCatching { findOnBackInvokedDispatcher()?.unregisterOnBackInvokedCallback(cb) }
                backInvokedCallback = null
            }
        }
        stopDragScale()
        super.onDetachedFromWindow()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode == KeyEvent.KEYCODE_BACK) {
            if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) {
                triggerBack()
            }
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    private fun resetTransform() {
        val view = nsh ?: return
        view.scaleX = 1f
        view.scaleY = 1f
        view.translationX = 0f
        view.translationY = 0f
        view.pivotX = 0f
        view.pivotY = 0f
        val lp = view.layoutParams as? FrameLayout.LayoutParams
        if (lp != null && (lp.width != FrameLayout.LayoutParams.MATCH_PARENT ||
                lp.height != FrameLayout.LayoutParams.MATCH_PARENT)
        ) {
            lp.width = FrameLayout.LayoutParams.MATCH_PARENT
            lp.height = FrameLayout.LayoutParams.MATCH_PARENT
            view.layoutParams = lp
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        pivotX = w / 2f
        pivotY = h / 2f
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = max(1, MeasureSpec.getSize(widthMeasureSpec))
        val h = max(1, MeasureSpec.getSize(heightMeasureSpec))
        setMeasuredDimension(w, h)
        if (headerPx <= 0) {
            header.measure(
                MeasureSpec.makeMeasureSpec(0, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(0, MeasureSpec.EXACTLY),
            )
            headerDivider.measure(
                MeasureSpec.makeMeasureSpec(0, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(0, MeasureSpec.EXACTLY),
            )
            val contentW = max(1, w - resizeInsetPx * 2)
            val contentH = max(1, h - resizeInsetPx * 2)
            contentHost.measure(
                MeasureSpec.makeMeasureSpec(contentW, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(contentH, MeasureSpec.EXACTLY),
            )
            return
        }
        val dividerPx = max(1, dp(0.75f).toInt())
        header.measure(
            MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(headerPx, MeasureSpec.EXACTLY),
        )
        headerDivider.measure(
            MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(dividerPx, MeasureSpec.EXACTLY),
        )
        contentHost.measure(
            MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(max(0, h - headerPx), MeasureSpec.EXACTLY),
        )
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        val w = max(1, right - left)
        val h = max(1, bottom - top)
        if (headerPx <= 0) {
            header.layout(0, 0, 0, 0)
            headerDivider.layout(0, 0, 0, 0)
            val inset = resizeInsetPx
            contentHost.layout(inset, inset, max(inset + 1, w - inset), max(inset + 1, h - inset))
            return
        }
        val dividerPx = max(1, dp(0.75f).toInt())
        header.layout(0, 0, w, headerPx)
        headerDivider.layout(0, max(0, headerPx - dividerPx), w, headerPx)
        contentHost.layout(0, headerPx, w, h)
    }

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        if (headerPx <= 0 && resizeInsetPx > 0 && width > resizeInsetPx * 2 && height > resizeInsetPx * 2) {
            val paint = if (draggingBorder) activeBorderStrokePaint else borderStrokePaint
            val halfStroke = paint.strokeWidth * 0.5f
            val inset = resizeInsetPx.toFloat() - halfStroke
            val radius = dp(OverlayMotion.CORNER_DP) + halfStroke
            canvas.drawRoundRect(
                inset,
                inset,
                width.toFloat() - inset,
                height.toFloat() - inset,
                radius,
                radius,
                paint,
            )
        }
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                pendingMove = false
                pendingResizeEdges = null
                if (edgeHandler?.invoke(ev) == true) {
                    activeGesture = ActiveGesture.RESIZE
                    return true
                }
                val inset = resizeInsetPx
                if (headerPx <= 0 && inset > 0 && ev.y < inset) {
                    if (moveHandler?.invoke(ev) == true) {
                        activeGesture = ActiveGesture.MOVE
                        return true
                    }
                }
                val innerEdges = innerEdgeHitTest?.invoke(ev.x, ev.y)
                if (innerEdges != null && !innerEdges.isOuter) {
                    // Defer intercepting inner-border touches until the finger drags past
                    // touchSlop in the edge's resize direction so taps and orthogonal scrolls work.
                    pendingResizeEdges = innerEdges
                    pendingResizeDownRawX = ev.rawX
                    pendingResizeDownRawY = ev.rawY
                    activeGesture = ActiveGesture.NONE
                    return false
                }
                if (
                    headerPx <= 0 &&
                    appBarDragHeightPx > 0 &&
                    ev.y >= inset &&
                    ev.y <= inset + appBarDragHeightPx &&
                    ev.x > inset + appBarSideButtonPx &&
                    ev.x < width - inset - appBarSideButtonPx
                ) {
                    // Defer intercepting until drag distance exceeds touchSlop so taps on the
                    // center top-bar format dropdown menu pass cleanly to NshView.
                    pendingMove = true
                    pendingMoveDownRawX = ev.rawX
                    pendingMoveDownRawY = ev.rawY
                    activeGesture = ActiveGesture.NONE
                    return false
                }
                activeGesture = ActiveGesture.NONE
                return false
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                pendingMove = false
                pendingResizeEdges = null
                return activeGesture != ActiveGesture.NONE
            }
            MotionEvent.ACTION_MOVE -> {
                val resizeEdges = pendingResizeEdges
                if (resizeEdges != null) {
                    val dx = ev.rawX - pendingResizeDownRawX
                    val dy = ev.rawY - pendingResizeDownRawY
                    val dist = hypot(dx.toDouble(), dy.toDouble())
                    if (dist > touchSlop) {
                        pendingResizeEdges = null
                        val matchesDirection = when {
                            resizeEdges.isCorner -> true
                            resizeEdges.bottom -> abs(dy) >= abs(dx) * 0.75f
                            else -> abs(dx) >= abs(dy) * 0.75f
                        }
                        if (matchesDirection && innerEdgeStart?.invoke(resizeEdges, ev.rawX, ev.rawY) == true) {
                            activeGesture = ActiveGesture.RESIZE
                            return true
                        }
                    }
                }
                if (pendingMove) {
                    val dist = hypot(
                        (ev.rawX - pendingMoveDownRawX).toDouble(),
                        (ev.rawY - pendingMoveDownRawY).toDouble(),
                    )
                    if (dist > touchSlop) {
                        pendingMove = false
                        val downEv = MotionEvent.obtain(ev)
                        downEv.action = MotionEvent.ACTION_DOWN
                        val started = try {
                            moveHandler?.invoke(downEv) == true
                        } finally {
                            downEv.recycle()
                        }
                        if (started) {
                            activeGesture = ActiveGesture.MOVE
                            return true
                        }
                    }
                }
                return activeGesture != ActiveGesture.NONE
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                pendingMove = false
                pendingResizeEdges = null
                return activeGesture != ActiveGesture.NONE
            }
        }
        return activeGesture != ActiveGesture.NONE
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_OUTSIDE) {
            onOutside?.invoke(event)
            return true
        }
        if (event.actionMasked == MotionEvent.ACTION_DOWN && pendingResizeEdges != null) {
            // No child consumed ACTION_DOWN along the inner border band, so claim resize immediately.
            val edges = pendingResizeEdges!!
            pendingResizeEdges = null
            if (innerEdgeStart?.invoke(edges, event.rawX, event.rawY) == true) {
                activeGesture = ActiveGesture.RESIZE
                return true
            }
        }
        if (event.actionMasked == MotionEvent.ACTION_DOWN && pendingMove) {
            // No child (e.g. the center format switcher) consumed ACTION_DOWN on the AppBar,
            // so claim the gesture immediately to move the window from anywhere on the AppBar.
            pendingMove = false
            if (moveHandler?.invoke(event) == true) {
                activeGesture = ActiveGesture.MOVE
                return true
            }
        }
        val gesture = activeGesture
        if (gesture != ActiveGesture.NONE) {
            val handled = when (gesture) {
                ActiveGesture.RESIZE -> edgeHandler?.invoke(event) == true
                ActiveGesture.MOVE -> moveHandler?.invoke(event) == true
                ActiveGesture.NONE -> false
            }
            if (event.actionMasked == MotionEvent.ACTION_UP ||
                event.actionMasked == MotionEvent.ACTION_CANCEL
            ) {
                activeGesture = ActiveGesture.NONE
            }
            return handled
        }
        return super.onTouchEvent(event)
    }

    private fun dp(value: Float): Float = value * resources.displayMetrics.density

    private enum class HeaderIconKind {
        FULLSCREEN,
        CLOSE,
    }

    /** Crisp compact vector icons (Lucide maximize-2 / x style) tinted to theme foreground. */
    private class HeaderIconView(
        context: Context,
        private val kind: HeaderIconKind,
        tintColor: Int,
    ) : View(context) {
        private val density = resources.displayMetrics.density
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = tintColor
            style = Paint.Style.STROKE
            strokeWidth = 1.6f * density
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }

        fun setTint(color: Int) {
            if (paint.color != color) {
                paint.color = color
                invalidate()
            }
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val cx = width / 2f
            val cy = height / 2f
            val half = min(width, height) * 0.16f
            when (kind) {
                HeaderIconKind.CLOSE -> {
                    canvas.drawLine(cx - half, cy - half, cx + half, cy + half, paint)
                    canvas.drawLine(cx + half, cy - half, cx - half, cy + half, paint)
                }
                HeaderIconKind.FULLSCREEN -> {
                    val l = cx - half
                    val t = cy - half
                    val r = cx + half
                    val b = cy + half
                    val arm = half * 0.72f
                    // Top-left corner
                    canvas.drawLine(l, t + arm, l, t, paint)
                    canvas.drawLine(l, t, l + arm, t, paint)
                    // Top-right corner
                    canvas.drawLine(r - arm, t, r, t, paint)
                    canvas.drawLine(r, t, r, t + arm, paint)
                    // Bottom-left corner
                    canvas.drawLine(l, b - arm, l, b, paint)
                    canvas.drawLine(l, b, l + arm, b, paint)
                    // Bottom-right corner
                    canvas.drawLine(r - arm, b, r, b, paint)
                    canvas.drawLine(r, b, r, b - arm, paint)
                }
            }
        }
    }
}
