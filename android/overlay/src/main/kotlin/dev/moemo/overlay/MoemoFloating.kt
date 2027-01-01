package dev.moemo.overlay

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.util.Log

/**
 * The only entry point the Rust side calls: start, stop, query and permission
 * guidance for the floating ball. The service owns the window and the BallView
 * owns the drawing and gestures.
 */
object MoemoFloating {
    @Volatile
    private var running = false

    @JvmStatic
    fun start(context: Context): Boolean {
        if (!Settings.canDrawOverlays(context)) return false
        if (!running) {
            context.startForegroundService(Intent(context, FloatingService::class.java))
            running = true
        }
        return true
    }

    @JvmStatic
    fun stop(context: Context): Boolean {
        context.stopService(Intent(context, FloatingService::class.java))
        running = false
        return true
    }

    @JvmStatic
    fun isRunning(): Boolean = running

    @JvmStatic
    fun canDraw(context: Context): Boolean = Settings.canDrawOverlays(context)

    /** Opens this app's "display over other apps" page. */
    @JvmStatic
    fun requestPermission(context: Context): Boolean {
        val intent = Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:${context.packageName}"),
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try {
            context.startActivity(intent)
            true
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Size (dp, 44–96), corner radius (0–100% of half the side) and icon path
     * (`""` for the default face). Persisted so it survives restarts, then
     * pushed to a running ball when there is one.
     */
    @JvmStatic
    fun configure(context: Context, sizeDp: Float, radiusPct: Float, iconPath: String): Boolean {
        return try {
            val size = if (sizeDp.isFinite()) {
                sizeDp.coerceIn(BallMetrics.MIN_SIZE_DP, BallMetrics.MAX_SIZE_DP)
            } else {
                BallMetrics.DEFAULT_SIZE_DP
            }
            val radius = if (radiusPct.isFinite()) radiusPct.coerceIn(0f, 100f) else FloatingService.DEFAULT_RADIUS_PCT
            val icon = iconPath
            context.applicationContext
                .getSharedPreferences(FloatingService.PREFS, Context.MODE_PRIVATE)
                .edit()
                .putFloat(FloatingService.KEY_SIZE_DP, size)
                .putFloat(FloatingService.KEY_RADIUS_PCT, radius)
                .putString(FloatingService.KEY_ICON_PATH, icon)
                .apply()
            FloatingService.instance?.applyAppearance(size, radius, icon)
            true
        } catch (t: Throwable) {
            Log.w("MoemoFloating", "configure: ${t.message}")
            false
        }
    }

    /**
     * Non-persisting preview of size (dp, 44-96) and corner radius (0-100% of
     * half the side) for a live ball. Called while a slider is dragged; the
     * release still goes through [configure] so only that path writes prefs
     * and rebuilds the window. Returns false when no ball is running.
     */
    @JvmStatic
    @Suppress("UNUSED_PARAMETER")
    fun preview(context: Context, sizeDp: Float, radiusPct: Float): Boolean {
        return try {
            val size = if (sizeDp.isFinite()) {
                sizeDp.coerceIn(BallMetrics.MIN_SIZE_DP, BallMetrics.MAX_SIZE_DP)
            } else {
                BallMetrics.DEFAULT_SIZE_DP
            }
            val radius = if (radiusPct.isFinite()) radiusPct.coerceIn(0f, 100f) else FloatingService.DEFAULT_RADIUS_PCT
            val service = FloatingService.instance ?: return false
            service.previewAppearance(size, radius)
        } catch (t: Throwable) {
            Log.w("MoemoFloating", "preview: " + t.message)
            false
        }
    }

    /** Size-only callers keep working; it routes through [configure]. */
    @JvmStatic
    fun setSizeDp(context: Context, sizeDp: Float) {
        val prefs = context.getSharedPreferences(FloatingService.PREFS, Context.MODE_PRIVATE)
        configure(
            context,
            sizeDp,
            prefs.getFloat(FloatingService.KEY_RADIUS_PCT, FloatingService.DEFAULT_RADIUS_PCT),
            prefs.getString(FloatingService.KEY_ICON_PATH, "") ?: "",
        )
    }

    private val settingsRev = java.util.concurrent.atomic.AtomicLong(0L)

    /** Monotonic revision incremented on every [settingsSet] call for zero-I/O change checks. */
    @JvmStatic
    fun settingsVersion(): Long = settingsRev.get()

    /** Reads all persisted app settings from `<filesDir>/moemo_settings.db` as a JSON object string. */
    @JvmStatic
    fun settingsGetAll(context: Context): String {
        return SettingsDb.get(context).getAllJson()
    }

    /** Persists one setting key/value into `<filesDir>/moemo_settings.db` and notifies any live overlay panel. */
    @JvmStatic
    fun settingsSet(context: Context, key: String, value: String): Boolean {
        val ok = SettingsDb.get(context).put(key, value)
        if (ok) {
            settingsRev.incrementAndGet()
            FloatingService.instance?.notifySettingsChanged(key, value)
        }
        return ok
    }

    /** Launches Android's SAF `ACTION_OPEN_DOCUMENT_TREE` picker and returns a persisted tree URI (or `""`). */
    @JvmStatic
    fun pickSlotFolder(context: Context): String {
        return SlotFolderPickerActivity.pick(context)
    }

    /** Writes/replaces/refreshes a sticker image inside `<treeUriStr>/slot/` via SAF. */
    @JvmStatic
    fun saveToSlot(
        context: Context,
        treeUriStr: String,
        sourcePath: String,
        stickerKey: String,
    ): String {
        return SlotStorage.saveToSlot(context, treeUriStr, sourcePath, stickerKey)
    }

    /** Returns and clears staged image paths shared from external apps (`JSON array` or `""`). */
    @JvmStatic
    fun takePendingSharedImages(context: Context): String {
        return ShareReceiveActivity.takePendingJson(context)
    }

    /** Returns and clears shared non-media text/link payloads (`JSON array` or `""`). */
    @JvmStatic
    fun takePendingSharedText(context: Context): String {
        return ShareReceiveActivity.takePendingTextJson(context)
    }

    /** Extracts sampled PNG frames from a local MP4 file (e.g. X/Twitter GIF) for GIF/WebP import. */
    @JvmStatic
    fun extractVideoFrames(
        videoPath: String,
        outDir: String,
        maxSide: Int,
        maxFrames: Int,
        targetFps: Int,
    ): String {
        return VideoFrameExtractor.extractFrames(videoPath, outDir, maxSide, maxFrames, targetFps)
    }

    /** Opens the Android system Share Sheet (`ACTION_SEND` / `ACTION_SEND_MULTIPLE`) for local files. */
    @JvmStatic
    fun shareFiles(context: Context, pathsJson: String): String {
        return MoemoShareProvider.shareFiles(context, pathsJson)
    }

    /** Whether Usage Access permission (`PACKAGE_USAGE_STATS`) is granted. */
    @JvmStatic
    fun canReadUsageStats(context: Context): Boolean {
        return AppRulesHelper.canReadUsageStats(context)
    }

    /** Opens Android Usage Access settings screen. */
    @JvmStatic
    fun requestUsageStatsPermission(context: Context): Boolean {
        return AppRulesHelper.requestUsageStatsPermission(context)
    }

    /** Detects the current foreground app package & label as JSON (`""` if unavailable). */
    @JvmStatic
    fun getForegroundApp(context: Context): String {
        return AppRulesHelper.getForegroundAppJson(context)
    }

    /** Lists installed launchable apps as a JSON array of `{ packageName, label }`. */
    @JvmStatic
    fun listInstalledApps(context: Context): String {
        return AppRulesHelper.listInstalledAppsJson(context)
    }

    /**
     * Streams a remote `http(s)://` media URL directly to `destPath` on disk in native Kotlin
     * (bypassing JS `ArrayBuffer` + QuickJS Base64 string encoding + multi-MB JSON IPC).
     * Returns total bytes written, or throws an exception on HTTP/network failure.
     */
    @JvmStatic
    fun downloadUrlToFile(urlStr: String, destPath: String): Long {
        var currentUrl = urlStr.trim()
        if (!currentUrl.startsWith("https://", ignoreCase = true) &&
            !currentUrl.startsWith("http://", ignoreCase = true)
        ) {
            throw IllegalArgumentException("Unsupported URL scheme")
        }

        var redirects = 0
        while (redirects <= 5) {
            val conn = (java.net.URL(currentUrl).openConnection() as java.net.HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = 15_000
                readTimeout = 45_000
                requestMethod = "GET"
                setRequestProperty(
                    "User-Agent",
                    "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36",
                )
                setRequestProperty("Accept", "*/*")
            }
            try {
                val code = conn.responseCode
                if (code in 300..399) {
                    val loc = conn.getHeaderField("Location")
                        ?: throw java.io.IOException("HTTP $code without Location")
                    currentUrl = java.net.URL(java.net.URL(currentUrl), loc).toString()
                    redirects++
                    continue
                }
                if (code !in 200..299) {
                    throw java.io.IOException("HTTP $code")
                }

                val dstFile = java.io.File(destPath)
                dstFile.parentFile?.mkdirs()
                var total = 0L
                conn.inputStream.use { input ->
                    java.io.BufferedOutputStream(java.io.FileOutputStream(dstFile), 131_072).use { out ->
                        val buf = ByteArray(65_536)
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            if (n > 0) {
                                out.write(buf, 0, n)
                                total += n
                            }
                        }
                    }
                }
                if (total <= 0L) {
                    runCatching { dstFile.delete() }
                    throw java.io.IOException("Empty HTTP response body")
                }
                return total
            } finally {
                runCatching { conn.disconnect() }
            }
        }
        throw java.io.IOException("Too many redirects")
    }

    internal fun markRunning(value: Boolean) {
        running = value
    }
}
