package dev.moemo.overlay

import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.longbridge.nsh.NshView
import kotlin.math.max
import kotlin.math.min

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
    val contentHost = FrameLayout(context).apply { clipChildren = true }
    val dragHandle: View

    private val isNightDefault =
        (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
    private var headerBgColor = if (isNightDefault) 0xFF1D1B20.toInt() else 0xFFF7F2FA.toInt()
    private var headerFgColor = if (isNightDefault) 0xFFE6E0E9.toInt() else 0xFF1D1B20.toInt()
    private var headerDividerColor = if (isNightDefault) 0xFF49454F.toInt() else 0xFFCAC4D0.toInt()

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
    private val fullscreenIcon: HeaderIconView
    private val closeIcon: HeaderIconView
    private var nsh: NshView? = null
    private var activeGesture = ActiveGesture.NONE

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
    /** Center AppBar drag touches; true when the panel starts/continues moving. */
    var moveHandler: ((MotionEvent) -> Boolean)? = null
    var onOutside: ((MotionEvent) -> Unit)? = null

    init {
        if (headerPx <= 0) {
            clipChildren = true
            clipToPadding = true
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, dp(18f))
                }
            }
            clipToOutline = true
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

    /** Updates the native top bar colors to match the active Material 3 theme.
     *  Forces opaque alpha and ensures the title and icons always have strong contrast against [bg]. */
    fun applyTheme(bg: Int, fg: Int? = null, divider: Int? = null) {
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
        headerBackground.setColor(headerBgColor)
        header.invalidate()
        (dragHandle as? TextView)?.setTextColor(headerFgColor)
        fullscreenIcon.setTint(headerFgColor)
        closeIcon.setTint(headerFgColor)
        headerDivider.setBackgroundColor(headerDividerColor)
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
        resetTransform()
        requestLayout()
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
            contentHost.measure(
                MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY),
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
            contentHost.layout(0, 0, w, h)
            return
        }
        val dividerPx = max(1, dp(0.75f).toInt())
        header.layout(0, 0, w, headerPx)
        headerDivider.layout(0, max(0, headerPx - dividerPx), w, headerPx)
        contentHost.layout(0, headerPx, w, h)
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
            if (edgeHandler?.invoke(ev) == true) {
                activeGesture = ActiveGesture.RESIZE
                return true
            }
            if (
                headerPx <= 0 &&
                appBarDragHeightPx > 0 &&
                ev.y <= appBarDragHeightPx &&
                ev.x > appBarSideButtonPx &&
                ev.x < width - appBarSideButtonPx &&
                moveHandler?.invoke(ev) == true
            ) {
                activeGesture = ActiveGesture.MOVE
                return true
            }
            activeGesture = ActiveGesture.NONE
            return false
        }
        return activeGesture != ActiveGesture.NONE
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_OUTSIDE) {
            onOutside?.invoke(event)
            return true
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
