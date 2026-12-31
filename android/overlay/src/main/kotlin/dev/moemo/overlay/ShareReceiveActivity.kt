package dev.moemo.overlay

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Outline
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import android.util.Log
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.View
import android.view.ViewOutlineProvider
import android.view.WindowInsets
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.webkit.MimeTypeMap
import android.widget.FrameLayout
import android.widget.Toast
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import com.longbridge.nsh.NshView
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.File
import java.io.InputStream
import java.util.UUID
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Transparent receiver activity registered for Android's Share Sheet (`ACTION_SEND`,
 * `ACTION_SEND_MULTIPLE`) and Open-With (`ACTION_VIEW` for `content` and `file` URIs).
 *
 * - For shared images: validates headers, stages files into `<cacheDir>/shared_import/<uuid>/`,
 *   enqueues paths, and opens the main app for import.
 * - For shared links/text (e.g. X / Twitter post URLs): stays right on top of the source app as
 *   a floating rounded window hosting the matching plugin sub-page (`surface = "share_plugin"`),
 *   so users can preview/save/import media without leaving the original app.
 */
class ShareReceiveActivity : Activity() {
    private var backdrop: FrameLayout? = null
    private var cardShell: FrameLayout? = null
    private var cardBackground: GradientDrawable? = null
    private var nshView: NshView? = null
    private var currentSharedText: String? = null
    private var activeSurfaceMode: String? = null
    private var backInvokedCallback: Any? = null
    private var dismissing = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        handleIncomingIntent(intent, isNewIntent = false)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent, isNewIntent = true)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        updateFloatingCardLayout()
    }

    @Deprecated("Deprecated in Java")
    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        val view = nshView
        if (view != null) {
            view.send("panel_back", true)
        } else {
            dismissFloating()
        }
    }

    override fun onDestroy() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val cb = backInvokedCallback as? OnBackInvokedCallback
            if (cb != null) {
                runCatching { onBackInvokedDispatcher.unregisterOnBackInvokedCallback(cb) }
                backInvokedCallback = null
            }
        }
        nshView?.destroy()
        nshView = null
        backdrop = null
        cardShell = null
        cardBackground = null
        activeSurfaceMode = null
        super.onDestroy()
    }

    private fun handleIncomingIntent(incoming: Intent?, isNewIntent: Boolean) {
        try {
            val uris = extractUris(incoming)
            val staged = if (uris.isNotEmpty()) stageImagesToCache(this, uris) else emptyList()
            if (staged.isNotEmpty()) {
                enqueuePaths(this, staged)
                val existing = nshView
                if (isNewIntent && existing != null && activeSurfaceMode == SURFACE_SHARE_IMAGES) {
                    existing.send("share_images", true)
                } else {
                    showFloatingShareImages()
                }
                return
            }

            val sharedText = extractSharedText(incoming)
            if (!sharedText.isNullOrBlank()) {
                currentSharedText = sharedText
                val existing = nshView
                if (isNewIntent && existing != null && activeSurfaceMode == SURFACE_SHARE_PLUGIN) {
                    existing.send("share_text", sharedText)
                } else {
                    showFloatingPlugin(sharedText)
                }
                return
            }

            Toast.makeText(applicationContext, "仅支持导入图片或链接", Toast.LENGTH_SHORT).show()
            finish()
        } catch (t: Throwable) {
            Log.w(TAG, "handleIncomingIntent failed: ${t.message}", t)
            finish()
        }
    }

    private fun resetActiveView() {
        nshView?.destroy()
        nshView = null
        backdrop = null
        cardShell = null
        cardBackground = null
        dismissing = false
    }

    private fun registerBackCallbackIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && backInvokedCallback == null) {
            val cb = OnBackInvokedCallback {
                val currentView = nshView
                if (currentView != null) {
                    currentView.send("panel_back", true)
                } else {
                    dismissFloating()
                }
            }
            backInvokedCallback = cb
            onBackInvokedDispatcher.registerOnBackInvokedCallback(
                OnBackInvokedDispatcher.PRIORITY_DEFAULT,
                cb,
            )
        }
    }

    /**
     * Borderless, fully transparent host for shared image category picking:
     * renders ONLY the Material 3 `ImportCategoryDialog` directly over the source app
     * with no floating window frame or border.
     */
    private fun showFloatingShareImages() {
        resetActiveView()
        activeSurfaceMode = SURFACE_SHARE_IMAGES

        window.setBackgroundDrawableResource(android.R.color.transparent)
        window.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
        @Suppress("DEPRECATION")
        window.statusBarColor = Color.TRANSPARENT
        @Suppress("DEPRECATION")
        window.navigationBarColor = Color.TRANSPARENT
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)

        val root = FrameLayout(this).apply {
            setBackgroundColor(Color.TRANSPARENT)
        }

        val themed = ContextThemeWrapper(
            this,
            android.R.style.Theme_DeviceDefault_NoActionBar,
        )
        val view = NshView(themed).apply {
            setBackgroundColor(Color.TRANSPARENT)
        }
        view.setStorageDirectory(File(filesDir, "nsh"))
        view.setErrorListener { Log.e(TAG, "share images nsh error: $it") }
        view.handle("panel_close") { data, _ ->
            runOnUiThread {
                val msg = (data as? String)?.trim()
                if (!msg.isNullOrEmpty()) {
                    Toast.makeText(applicationContext, msg, Toast.LENGTH_SHORT).show()
                }
                finish()
                @Suppress("DEPRECATION")
                overridePendingTransition(0, 0)
            }
        }
        if (!view.setParams(mapOf("surface" to SURFACE_SHARE_IMAGES))) {
            Log.e(TAG, "setParams(surface=share_images) failed")
        }
        if (!view.loadAssetBundle("nsh")) {
            Log.e(TAG, "loadAssetBundle(nsh) failed")
        }

        root.addView(
            view,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            ),
        )

        nshView = view
        setContentView(root)
        registerBackCallbackIfNeeded()
    }

    private fun showFloatingPlugin(sharedText: String) {
        resetActiveView()
        activeSurfaceMode = SURFACE_SHARE_PLUGIN
        window.setBackgroundDrawableResource(android.R.color.transparent)
        window.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
        @Suppress("DEPRECATION")
        window.statusBarColor = Color.TRANSPARENT
        @Suppress("DEPRECATION")
        window.navigationBarColor = Color.TRANSPARENT
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)

        val isNight =
            (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
                Configuration.UI_MODE_NIGHT_YES
        val initialBg = if (isNight) 0xFF1D1B20.toInt() else 0xFFF7F2FA.toInt()
        val initialBorder = if (isNight) 0x8849454F.toInt() else 0x88CAC4D0.toInt()
        val cornerPx = dp(OverlayMotion.CORNER_DP)
        val borderPx = max(1, dp(1f).roundToInt())

        val rootBackdrop = FrameLayout(this).apply {
            setBackgroundColor(Color.argb(96, 0, 0, 0))
            isClickable = true
            setOnClickListener { dismissFloating() }
        }

        val bgDrawable = GradientDrawable().apply {
            setColor(initialBg)
            cornerRadius = cornerPx
            setStroke(borderPx, initialBorder)
        }

        val shell = FrameLayout(this).apply {
            background = bgDrawable
            elevation = dp(16f)
            isClickable = true
            clipChildren = true
            clipToPadding = true
            setPadding(borderPx, borderPx, borderPx, borderPx)
        }

        val contentHost = FrameLayout(this).apply {
            clipChildren = true
            clipToPadding = true
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    val innerRadius = max(0f, cornerPx - borderPx)
                    outline.setRoundRect(0, 0, view.width, view.height, innerRadius)
                }
            }
            clipToOutline = true
        }

        shell.addView(
            contentHost,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            ),
        )

        val (cardW, cardH) = computeFloatingCardSize()
        rootBackdrop.addView(
            shell,
            FrameLayout.LayoutParams(cardW, cardH, Gravity.CENTER),
        )

        val themed = ContextThemeWrapper(
            this,
            android.R.style.Theme_DeviceDefault_NoActionBar,
        )
        val view = NshView(themed)
        view.setStorageDirectory(File(filesDir, "nsh"))
        view.setErrorListener { Log.e(TAG, "share plugin nsh error: $it") }
        view.handle("panel_close") { _, _ ->
            runOnUiThread { dismissFloating() }
        }
        view.handle("open_main") { data, _ ->
            runOnUiThread {
                val text = (data as? String)?.takeIf { it.isNotBlank() } ?: currentSharedText
                if (!text.isNullOrBlank()) {
                    enqueueSharedText(this, text)
                }
                launchMainApp()
                finish()
            }
        }
        view.handle("panel_theme") { data, _ ->
            applyThemePayload(data)
        }
        if (!view.setParams(mapOf("surface" to "share_plugin", "sharedText" to sharedText))) {
            Log.e(TAG, "setParams(surface=share_plugin) failed")
        }
        if (!view.loadAssetBundle("nsh")) {
            Log.e(TAG, "loadAssetBundle(nsh) failed")
        }

        contentHost.addView(
            view,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            ),
        )

        backdrop = rootBackdrop
        cardShell = shell
        cardBackground = bgDrawable
        nshView = view

        setContentView(rootBackdrop)
        registerBackCallbackIfNeeded()

        // Smooth floating window entrance animation
        rootBackdrop.alpha = 0f
        shell.alpha = 0f
        shell.scaleX = OverlayMotion.SCALE_FROM
        shell.scaleY = OverlayMotion.SCALE_FROM
        shell.translationY = dp(OverlayMotion.RISE_DP)

        val interp = DecelerateInterpolator(2f)
        rootBackdrop.animate()
            .alpha(1f)
            .setDuration(OverlayMotion.OPEN_MS)
            .setInterpolator(interp)
            .start()
        shell.animate()
            .alpha(1f)
            .scaleX(1f)
            .scaleY(1f)
            .translationY(0f)
            .setDuration(OverlayMotion.OPEN_MS)
            .setInterpolator(interp)
            .start()
    }

    private fun dismissFloating() {
        if (dismissing) return
        dismissing = true
        val rootBackdrop = backdrop
        val shell = cardShell
        if (rootBackdrop == null || shell == null) {
            finish()
            return
        }
        val interp = DecelerateInterpolator(1.6f)
        rootBackdrop.animate()
            .alpha(0f)
            .setDuration(OverlayMotion.CLOSE_MS)
            .setInterpolator(interp)
            .start()
        shell.animate()
            .alpha(0f)
            .scaleX(OverlayMotion.SCALE_FROM)
            .scaleY(OverlayMotion.SCALE_FROM)
            .translationY(dp(OverlayMotion.RISE_DP))
            .setDuration(OverlayMotion.CLOSE_MS)
            .setInterpolator(interp)
            .withEndAction {
                finish()
                @Suppress("DEPRECATION")
                overridePendingTransition(0, 0)
            }
            .start()
    }

    private fun updateFloatingCardLayout() {
        val shell = cardShell ?: return
        val (cardW, cardH) = computeFloatingCardSize()
        val lp = (shell.layoutParams as? FrameLayout.LayoutParams)
            ?: FrameLayout.LayoutParams(cardW, cardH, Gravity.CENTER)
        lp.width = cardW
        lp.height = cardH
        lp.gravity = Gravity.CENTER
        shell.layoutParams = lp
    }

    private fun computeFloatingCardSize(): Pair<Int, Int> {
        val (screenW, screenH) = screenSize()
        val safe = safeInsets()
        val usableW = max(1, screenW - safe[0] - safe[2])
        val usableH = max(1, screenH - safe[1] - safe[3])
        val hMargin = dp(14f).roundToInt() * 2
        val vMargin = dp(28f).roundToInt() * 2
        val maxW = min(dp(420f).roundToInt(), max(1, usableW - hMargin))
        val targetH = min(dp(680f).roundToInt(), (usableH * 0.82f).roundToInt())
        val maxH = min(targetH, max(1, usableH - vMargin))
        return maxW to maxH
    }

    @Suppress("DEPRECATION")
    private fun screenSize(): Pair<Int, Int> {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = windowManager.currentWindowMetrics.bounds
            return bounds.width() to bounds.height()
        }
        val dm = resources.displayMetrics
        return dm.widthPixels to dm.heightPixels
    }

    private fun safeInsets(): IntArray {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val insets = windowManager.currentWindowMetrics.windowInsets
                .getInsets(WindowInsets.Type.systemBars())
            return intArrayOf(insets.left, insets.top, insets.right, insets.bottom)
        }
        val statusId = resources.getIdentifier("status_bar_height", "dimen", "android")
        val navId = resources.getIdentifier("navigation_bar_height", "dimen", "android")
        val top = if (statusId > 0) resources.getDimensionPixelSize(statusId) else 0
        val bottom = if (navId > 0) resources.getDimensionPixelSize(navId) else 0
        return intArrayOf(0, top, 0, bottom)
    }

    private fun applyThemePayload(data: Any?) {
        val bg: Int?
        val divider: Int?
        when (data) {
            is Map<*, *> -> {
                bg = parseColor(data["bg"])
                divider = parseColor(data["divider"])
            }
            is JSONObject -> {
                bg = parseColor(data.opt("bg"))
                divider = parseColor(data.opt("divider"))
            }
            is String -> {
                val obj = runCatching { JSONObject(data) }.getOrNull()
                bg = parseColor(obj?.opt("bg"))
                divider = parseColor(obj?.opt("divider"))
            }
            else -> {
                bg = null
                divider = null
            }
        }
        if (bg == null && divider == null) return
        runOnUiThread {
            val drawable = cardBackground ?: return@runOnUiThread
            if (bg != null) {
                drawable.setColor(bg or (0xFF shl 24))
            }
            if (divider != null) {
                val stroke = (divider and 0x00FFFFFF) or (0x88 shl 24)
                drawable.setStroke(max(1, dp(1f).roundToInt()), stroke)
            }
            cardShell?.invalidate()
        }
    }

    private fun parseColor(raw: Any?): Int? {
        return when (raw) {
            is Number -> raw.toInt()
            is String -> {
                val s = raw.trim()
                if (s.isEmpty() || s == "null") return null
                parseCssHex(s) ?: runCatching { Color.parseColor(s) }.getOrNull()
            }
            else -> null
        }
    }

    private fun parseCssHex(value: String): Int? {
        if (!value.startsWith("#")) return null
        val hex = value.substring(1)
        return when (hex.length) {
            6 -> {
                val r = hex.substring(0, 2).toIntOrNull(16) ?: return null
                val g = hex.substring(2, 4).toIntOrNull(16) ?: return null
                val b = hex.substring(4, 6).toIntOrNull(16) ?: return null
                Color.rgb(r, g, b)
            }
            8 -> {
                val r = hex.substring(0, 2).toIntOrNull(16) ?: return null
                val g = hex.substring(2, 4).toIntOrNull(16) ?: return null
                val b = hex.substring(4, 6).toIntOrNull(16) ?: return null
                val a = hex.substring(6, 8).toIntOrNull(16) ?: return null
                Color.argb(a, r, g, b)
            }
            else -> null
        }
    }

    private fun dp(value: Float): Float = value * resources.displayMetrics.density

    private fun launchMainApp() {
        val launch = packageManager.getLaunchIntentForPackage(packageName) ?: return
        launch.addFlags(
            Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_SINGLE_TOP or
                Intent.FLAG_ACTIVITY_CLEAR_TOP,
        )
        startActivity(launch)
    }

    private fun extractSharedText(intent: Intent?): String? {
        if (intent == null) return null
        val candidates = ArrayList<String>(4)
        intent.getStringExtra(Intent.EXTRA_TEXT)?.trim()?.takeIf { it.isNotEmpty() }?.let {
            candidates.add(it)
        }
        intent.getStringExtra(Intent.EXTRA_HTML_TEXT)?.trim()?.takeIf { it.isNotEmpty() }?.let {
            candidates.add(it)
        }
        val clip = intent.clipData
        if (clip != null) {
            for (i in 0 until clip.itemCount) {
                val item = clip.getItemAt(i) ?: continue
                val text = item.text?.toString()?.trim()
                if (!text.isNullOrEmpty()) {
                    candidates.add(text)
                }
            }
        }
        val dataStr = intent.dataString?.trim()
        if (!dataStr.isNullOrEmpty() &&
            (dataStr.startsWith("http://", ignoreCase = true) ||
                dataStr.startsWith("https://", ignoreCase = true))
        ) {
            candidates.add(dataStr)
        }
        if (candidates.isEmpty()) return null
        // Prefer any candidate containing an HTTP(S) URL.
        val withUrl = candidates.firstOrNull {
            it.contains("http://", ignoreCase = true) || it.contains("https://", ignoreCase = true)
        }
        return withUrl ?: candidates.first()
    }

    private fun extractUris(intent: Intent?): List<Uri> {
        if (intent == null) return emptyList()
        val ordered = LinkedHashSet<Uri>()

        when (intent.action) {
            Intent.ACTION_VIEW -> {
                intent.data?.let { ordered.add(it) }
            }
            Intent.ACTION_SEND -> {
                getParcelableUri(intent, Intent.EXTRA_STREAM)?.let { ordered.add(it) }
                intent.data?.let { ordered.add(it) }
            }
            Intent.ACTION_SEND_MULTIPLE -> {
                val list = getParcelableUriList(intent, Intent.EXTRA_STREAM)
                if (list != null) {
                    for (u in list) {
                        if (u != null) ordered.add(u)
                    }
                }
            }
        }

        val clip = intent.clipData
        if (clip != null) {
            for (i in 0 until clip.itemCount) {
                val u = clip.getItemAt(i)?.uri
                if (u != null) ordered.add(u)
            }
        }

        return ordered.toList()
    }

    @Suppress("DEPRECATION")
    private fun getParcelableUri(intent: Intent, key: String): Uri? {
        return if (Build.VERSION.SDK_INT >= 33) {
            intent.getParcelableExtra(key, Uri::class.java)
        } else {
            intent.getParcelableExtra(key)
        }
    }

    @Suppress("DEPRECATION")
    private fun getParcelableUriList(intent: Intent, key: String): ArrayList<Uri>? {
        return if (Build.VERSION.SDK_INT >= 33) {
            intent.getParcelableArrayListExtra(key, Uri::class.java)
        } else {
            intent.getParcelableArrayListExtra(key)
        }
    }

    private fun openUriStream(context: Context, uri: Uri): InputStream? {
        return try {
            context.contentResolver.openInputStream(uri)
        } catch (t: Throwable) {
            if (uri.scheme.equals("file", ignoreCase = true)) {
                val path = uri.path
                if (!path.isNullOrEmpty()) File(path).takeIf { it.isFile }?.inputStream() else null
            } else {
                throw t
            }
        }
    }

    private fun stageImagesToCache(context: Context, uris: List<Uri>): List<String> {
        val batchDir = File(File(context.cacheDir, "shared_import"), UUID.randomUUID().toString())
        batchDir.mkdirs()

        val resolver = context.contentResolver
        val out = ArrayList<String>(uris.size)

        uris.forEachIndexed { index, uri ->
            try {
                openUriStream(context, uri)?.use { rawInput ->
                    val buffered = BufferedInputStream(rawInput, 8192)
                    buffered.mark(32)
                    val header = ByteArray(16)
                    val headerLen = readHeader(buffered, header)
                    if (headerLen <= 0) return@use
                    buffered.reset()

                    val detectedExt = detectImageExtension(header, headerLen)
                    val mime = runCatching { resolver.getType(uri) }.getOrNull()
                    if (detectedExt == null && !isImageMime(mime)) {
                        Log.d(TAG, "skip non-image uri=$uri mime=$mime")
                        return@use
                    }

                    val displayName = queryDisplayName(context, uri)
                    val finalExt = detectedExt ?: extensionForMime(mime)
                    val fileName = buildSafeFileName(index, displayName, finalExt)
                    val dest = File(batchDir, fileName)
                    dest.outputStream().use { output ->
                        buffered.copyTo(output)
                    }
                    if (dest.isFile && dest.length() > 0L) {
                        out.add(dest.absolutePath)
                    } else {
                        dest.delete()
                    }
                }
            } catch (t: Throwable) {
                Log.w(TAG, "stage uri failed ($uri): ${t.message}")
            }
        }

        if (out.isEmpty()) {
            batchDir.delete()
        }
        return out
    }

    private fun readHeader(input: InputStream, buf: ByteArray): Int {
        var total = 0
        while (total < buf.size) {
            val n = input.read(buf, total, buf.size - total)
            if (n <= 0) break
            total += n
        }
        return total
    }

    private fun detectImageExtension(b: ByteArray, len: Int): String? {
        if (len >= 8 &&
            b[0] == 0x89.toByte() &&
            b[1] == 0x50.toByte() &&
            b[2] == 0x4E.toByte() &&
            b[3] == 0x47.toByte() &&
            b[4] == 0x0D.toByte() &&
            b[5] == 0x0A.toByte() &&
            b[6] == 0x1A.toByte() &&
            b[7] == 0x0A.toByte()
        ) {
            return "png"
        }
        if (len >= 3 &&
            b[0] == 0xFF.toByte() &&
            b[1] == 0xD8.toByte() &&
            b[2] == 0xFF.toByte()
        ) {
            return "jpg"
        }
        if (len >= 6 &&
            b[0] == 0x47.toByte() &&
            b[1] == 0x49.toByte() &&
            b[2] == 0x46.toByte() &&
            b[3] == 0x38.toByte() &&
            (b[4] == 0x37.toByte() || b[4] == 0x39.toByte()) &&
            b[5] == 0x61.toByte()
        ) {
            return "gif"
        }
        if (len >= 12 &&
            b[0] == 0x52.toByte() &&
            b[1] == 0x49.toByte() &&
            b[2] == 0x46.toByte() &&
            b[3] == 0x46.toByte() &&
            b[8] == 0x57.toByte() &&
            b[9] == 0x45.toByte() &&
            b[10] == 0x42.toByte() &&
            b[11] == 0x50.toByte()
        ) {
            return "webp"
        }
        if (len >= 2 && b[0] == 0x42.toByte() && b[1] == 0x4D.toByte()) {
            return "bmp"
        }
        if (len >= 12 &&
            b[4] == 0x66.toByte() &&
            b[5] == 0x74.toByte() &&
            b[6] == 0x79.toByte() &&
            b[7] == 0x70.toByte()
        ) {
            val brand = String(b, 8, 4, Charsets.US_ASCII)
            return when (brand) {
                "avif", "avis" -> "avif"
                "heic", "heix", "hevc", "hevx", "mif1", "msf1" -> "heic"
                else -> null
            }
        }
        return null
    }

    private fun isImageMime(mime: String?): Boolean {
        val lower = mime?.trim()?.lowercase() ?: return false
        return lower.startsWith("image/") && lower != "image/*"
    }

    private fun queryDisplayName(context: Context, uri: Uri): String? {
        if (uri.scheme.equals("file", ignoreCase = true)) {
            return uri.lastPathSegment
        }
        return try {
            context.contentResolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME),
                null,
                null,
                null,
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) cursor.getString(idx) else null
                } else {
                    null
                }
            }
        } catch (_: Throwable) {
            uri.lastPathSegment
        }
    }

    private fun buildSafeFileName(index: Int, rawName: String?, ext: String): String {
        val cleaned = rawName
            ?.trim()
            ?.replace(Regex("[\\\\/:*?\"<>|]"), "_")
            ?.takeIf { it.isNotEmpty() }

        val dotIdx = cleaned?.lastIndexOf('.') ?: -1
        val currentExt = if (cleaned != null && dotIdx in 1 until (cleaned.length - 1)) {
            cleaned.substring(dotIdx + 1).lowercase()
        } else {
            ""
        }

        val knownImageExts = setOf("png", "jpg", "jpeg", "gif", "webp", "bmp", "avif", "heic", "heif")
        val finalName = when {
            cleaned == null -> "shared_image.$ext"
            currentExt in knownImageExts -> cleaned
            dotIdx in 1 until (cleaned.length - 1) -> cleaned.substring(0, dotIdx) + "." + ext
            else -> "$cleaned.$ext"
        }

        val prefix = String.format("%03d_", index + 1)
        return prefix + finalName
    }

    private fun extensionForMime(mime: String?): String {
        val lower = mime?.trim()?.lowercase() ?: ""
        return when (lower) {
            "image/webp" -> "webp"
            "image/gif" -> "gif"
            "image/png" -> "png"
            "image/jpeg", "image/jpg" -> "jpg"
            "image/avif" -> "avif"
            "image/bmp" -> "bmp"
            else -> MimeTypeMap.getSingleton().getExtensionFromMimeType(lower)
                ?.takeIf { it.isNotBlank() }
                ?: "png"
        }
    }

    companion object {
        private const val TAG = "ShareReceiveActivity"
        private const val SURFACE_SHARE_PLUGIN = "share_plugin"
        private const val SURFACE_SHARE_IMAGES = "share_images"
        private const val QUEUE_FILE = "shared_import_queue.json"
        private const val TEXT_QUEUE_FILE = "shared_text_queue.json"
        private val lock = Any()

        private fun queueFile(context: Context): File =
            File(context.applicationContext.cacheDir, QUEUE_FILE)

        private fun textQueueFile(context: Context): File =
            File(context.applicationContext.cacheDir, TEXT_QUEUE_FILE)

        private fun enqueuePaths(context: Context, paths: List<String>) {
            synchronized(lock) {
                val file = queueFile(context)
                val arr = if (file.isFile) {
                    try {
                        JSONArray(file.readText())
                    } catch (_: Throwable) {
                        JSONArray()
                    }
                } else {
                    JSONArray()
                }
                for (p in paths) {
                    arr.put(p)
                }
                file.writeText(arr.toString())
            }
        }

        private fun enqueueSharedText(context: Context, text: String) {
            synchronized(lock) {
                val file = textQueueFile(context)
                val arr = if (file.isFile) {
                    try {
                        JSONArray(file.readText())
                    } catch (_: Throwable) {
                        JSONArray()
                    }
                } else {
                    JSONArray()
                }
                arr.put(text)
                file.writeText(arr.toString())
            }
        }

        /**
         * Returns a JSON array string of staged shared image paths and clears the pending queue,
         * or `""` when no shared images are waiting.
         */
        @JvmStatic
        fun takePendingJson(context: Context): String {
            synchronized(lock) {
                val file = queueFile(context)
                if (!file.isFile) return ""
                val text = try {
                    file.readText().trim()
                } catch (_: Throwable) {
                    ""
                }
                file.delete()
                return if (text.startsWith("[") && text != "[]") text else ""
            }
        }

        /**
         * Returns a JSON array string of shared text/link payloads and clears the pending queue,
         * or `""` when no shared text is waiting.
         */
        @JvmStatic
        fun takePendingTextJson(context: Context): String {
            synchronized(lock) {
                val file = textQueueFile(context)
                if (!file.isFile) return ""
                val text = try {
                    file.readText().trim()
                } catch (_: Throwable) {
                    ""
                }
                file.delete()
                return if (text.startsWith("[") && text != "[]") text else ""
            }
        }
    }
}
