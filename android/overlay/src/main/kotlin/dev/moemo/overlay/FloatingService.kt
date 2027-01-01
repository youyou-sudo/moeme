package dev.moemo.overlay

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout

/**
 * Owns the overlay window. The service is foreground so Android keeps the
 * ball alive while the app is in the background; the notification opens the
 * app and shows how to stop it.
 */
class FloatingService : Service() {
    private lateinit var windowManager: WindowManager
    private lateinit var params: WindowManager.LayoutParams
    private lateinit var root: FrameLayout
    private lateinit var ball: BallView
    private lateinit var panel: PanelController

    private val mainHandler = Handler(Looper.getMainLooper())
    private var appearanceSizeDp = BallMetrics.DEFAULT_SIZE_DP
    private var appearanceRadiusPct = DEFAULT_RADIUS_PCT
    private var appearanceIconPath = ""

    /** Coalesces preview bursts to at most one pending main-thread apply. */
    private val previewLock = Any()
    private var previewScheduled = false
    private var pendingPreviewSizeDp: Float? = null
    private var pendingPreviewRadiusPct = DEFAULT_RADIUS_PCT

    private val applyPreviewFrame = Runnable {
        val size = synchronized(previewLock) {
            previewScheduled = false
            val pending = pendingPreviewSizeDp
            pendingPreviewSizeDp = null
            pending
        } ?: return@Runnable
        val radius = synchronized(previewLock) { pendingPreviewRadiusPct }
        applyPreview(size, radius)
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
        MoemoFloating.markRunning(true)
        createChannel()
        startAsForeground()
        addBall()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startAsForeground()
        return START_STICKY
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (::ball.isInitialized) ball.onOrientationChanged()
        if (::panel.isInitialized) panel.reflow()
    }

    override fun onDestroy() {
        if (::panel.isInitialized) panel.destroy()
        if (::root.isInitialized) {
            runCatching { windowManager.removeView(root) }
                .onFailure { Log.w(TAG, "removeView: ${it.message}") }
        }
        MoemoFloating.markRunning(false)
        if (instance === this) instance = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }

    private fun addBall() {
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val prefs: SharedPreferences = getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        appearanceSizeDp = prefs.getFloat(KEY_SIZE_DP, BallMetrics.DEFAULT_SIZE_DP)
        appearanceRadiusPct = prefs.getFloat(KEY_RADIUS_PCT, DEFAULT_RADIUS_PCT)
        appearanceIconPath = prefs.getString(KEY_ICON_PATH, "") ?: ""
        val metrics = BallMetrics(resources.displayMetrics.density, appearanceSizeDp)
        appearanceSizeDp = metrics.sizeDp

        params = WindowManager.LayoutParams(
            metrics.windowPx,
            metrics.windowPx,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
            preferredRefreshRate = maxRefreshRate()
        }

        root = FrameLayout(this).apply {
            clipChildren = false
            clipToPadding = false
            setBackgroundColor(0x00000000)
        }
        ball = BallView(this, metrics, prefs, { screenSize() }) { x, y ->
            params.x = x
            params.y = y
            runCatching { windowManager.updateViewLayout(root, params) }
                .onFailure { Log.w(TAG, "updateViewLayout: ${it.message}") }
        }
        root.addView(ball, FrameLayout.LayoutParams(metrics.windowPx, metrics.windowPx))
        ball.applyLook(appearanceRadiusPct, appearanceIconPath)
        val settingsDb = SettingsDb.get(this)
        val autoSnapEdge = settingsDb.getString(KEY_AUTO_SNAP_EDGE) != "0"
        val autoHalfHide = settingsDb.getString(KEY_AUTO_HALF_HIDE) != "0"
        ball.applyBehavior(autoSnapEdge, autoHalfHide)
        windowManager.addView(root, params)
        ball.restoreInitial()
        panel = PanelController(this, windowManager, params)
        ball.onTouchDown = { downTime -> panel.onBallTouchDown(downTime) }
        ball.onTouchEnd = { panel.onBallTouchEnd() }
        ball.onDragStart = { panel.close() }
        ball.onClick = { panel.toggle() }
    }

    /** Applies a look that [MoemoFloating.configure] has already persisted.
     *  Updates size, corner roundness and icon in place so an open panel is
     *  never destroyed and the ball window never flickers or resets. */
    internal fun applyAppearance(sizeDp: Float, radiusPct: Float, iconPath: String) {
        synchronized(previewLock) {
            pendingPreviewSizeDp = null
            previewScheduled = false
        }
        mainHandler.removeCallbacks(applyPreviewFrame)
        mainHandler.post {
            if (!::ball.isInitialized || !::root.isInitialized || !::params.isInitialized) return@post
            val metrics = BallMetrics(resources.displayMetrics.density, sizeDp)
            appearanceSizeDp = metrics.sizeDp
            appearanceRadiusPct = radiusPct
            appearanceIconPath = iconPath
            if (params.width != metrics.windowPx || params.height != metrics.windowPx) {
                params.width = metrics.windowPx
                params.height = metrics.windowPx
                (ball.layoutParams as? FrameLayout.LayoutParams)?.let { lp ->
                    lp.width = metrics.windowPx
                    lp.height = metrics.windowPx
                    ball.layoutParams = lp
                } ?: run {
                    ball.layoutParams = FrameLayout.LayoutParams(metrics.windowPx, metrics.windowPx)
                }
                runCatching { windowManager.updateViewLayout(root, params) }
                    .onFailure { Log.w(TAG, "updateViewLayout (configure): ${it.message}") }
            }
            ball.applyCommittedAppearance(metrics, radiusPct, iconPath)
        }
    }

    /** Pushes a persisted setting update to the live overlay NshView so theme & columns stay synced. */
    internal fun notifySettingsChanged(key: String, value: String) {
        mainHandler.post {
            if (::ball.isInitialized && (key == KEY_AUTO_SNAP_EDGE || key == KEY_AUTO_HALF_HIDE)) {
                val settingsDb = SettingsDb.get(this)
                val autoSnapEdge = if (key == KEY_AUTO_SNAP_EDGE) value != "0" else settingsDb.getString(KEY_AUTO_SNAP_EDGE) != "0"
                val autoHalfHide = if (key == KEY_AUTO_HALF_HIDE) value != "0" else settingsDb.getString(KEY_AUTO_HALF_HIDE) != "0"
                ball.applyBehavior(autoSnapEdge, autoHalfHide)
            }
            if (::panel.isInitialized) {
                panel.notifySettingsChanged(key, value)
            }
        }
    }

    /**
     * Non-persisting size/roundness preview for a running ball. The window is
     * resized in place; the persisted appearance is untouched, so the release's
     * [applyAppearance] still rebuilds exactly as before. Returns false when no
     * live ball exists.
     */
    internal fun previewAppearance(sizeDp: Float, radiusPct: Float): Boolean {
        if (!::ball.isInitialized || !::root.isInitialized) return false
        synchronized(previewLock) {
            pendingPreviewSizeDp = sizeDp
            pendingPreviewRadiusPct = radiusPct
            if (previewScheduled) return true
            previewScheduled = true
        }
        mainHandler.post(applyPreviewFrame)
        return true
    }

    /**
     * In-place resize for [previewAppearance]. params.x/y are deliberately left
     * alone and the gravity stays TOP|START, so the window's top-left anchor is
     * unchanged and the ball does not jump; only its extent grows or shrinks
     * around that anchor.
     */
    private fun applyPreview(sizeDp: Float, radiusPct: Float) {
        if (!::ball.isInitialized || !::root.isInitialized || !::params.isInitialized) return
        val metrics = BallMetrics(resources.displayMetrics.density, sizeDp)
        if (params.width != metrics.windowPx || params.height != metrics.windowPx) {
            params.width = metrics.windowPx
            params.height = metrics.windowPx
            (ball.layoutParams as? FrameLayout.LayoutParams)?.let { lp ->
                lp.width = metrics.windowPx
                lp.height = metrics.windowPx
                ball.layoutParams = lp
            } ?: run {
                ball.layoutParams = FrameLayout.LayoutParams(metrics.windowPx, metrics.windowPx)
            }
            runCatching { windowManager.updateViewLayout(root, params) }
                .onFailure { Log.w(TAG, "updateViewLayout (preview): " + it.message) }
        }
        ball.applyPreviewLayout(metrics, radiusPct)
    }

    private fun rebuildBall() {
        if (::panel.isInitialized) panel.destroy()
        if (::root.isInitialized) {
            runCatching { windowManager.removeView(root) }
                .onFailure { Log.w(TAG, "removeView (resize): ${it.message}") }
        }
        addBall()
    }

    @Suppress("DEPRECATION")
    private fun screenSize(): Pair<Int, Int> {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = windowManager.currentWindowMetrics.bounds
            return bounds.width() to bounds.height()
        }
        val dm = android.util.DisplayMetrics()
        windowManager.defaultDisplay.getRealMetrics(dm)
        return dm.widthPixels to dm.heightPixels
    }

    @Suppress("DEPRECATION")
    private fun maxRefreshRate(): Float {
        val display = windowManager.defaultDisplay
        val modes = display.supportedModes
        val max = modes.maxOfOrNull { it.refreshRate } ?: display.refreshRate
        return if (max in 1f..240f) max else 60f
    }

    private fun createChannel() {
        val manager = getSystemService(NotificationManager::class.java)
        val channel = NotificationChannel(
            CHANNEL,
            "悬浮球",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "悬浮球的常驻通知"
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    private fun startAsForeground() {
        val launch = packageManager.getLaunchIntentForPackage(packageName)
        val pending = if (launch != null) {
            PendingIntent.getActivity(
                this,
                0,
                launch,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        } else {
            null
        }
        val builder = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_moemo_overlay)
            .setContentTitle("moemo 悬浮球")
            .setContentText("点按回到 app；在设置里可关闭悬浮球")
            .setOngoing(true)
            .setCategory(Notification.CATEGORY_SERVICE)
        if (pending != null) builder.setContentIntent(pending)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION_ID,
                builder.build(),
                android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
            )
        } else {
            startForeground(NOTIFICATION_ID, builder.build())
        }
    }

    companion object {
        const val PREFS = "moemo_floating"
        const val KEY_SIZE_DP = "ball_size_dp"
        const val KEY_RADIUS_PCT = "ball_radius_pct"
        const val KEY_ICON_PATH = "ball_icon_path"
        const val KEY_AUTO_SNAP_EDGE = "floating_auto_snap_edge"
        const val KEY_AUTO_HALF_HIDE = "floating_auto_half_hide"
        const val DEFAULT_RADIUS_PCT = 100f

        /** The live service, so configure can repaint a running ball. */
        @Volatile
        internal var instance: FloatingService? = null

        private const val CHANNEL = "moemo_floating"
        private const val NOTIFICATION_ID = 7301
        private const val TAG = "MoemoFloating"
    }
}
