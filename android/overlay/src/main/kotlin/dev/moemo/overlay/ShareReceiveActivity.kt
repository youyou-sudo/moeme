package dev.moemo.overlay

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import android.util.Log
import android.webkit.MimeTypeMap
import android.widget.Toast
import org.json.JSONArray
import java.io.BufferedInputStream
import java.io.File
import java.io.InputStream
import java.util.UUID

/**
 * Transparent receiver activity registered for Android's Share Sheet (`ACTION_SEND`,
 * `ACTION_SEND_MULTIPLE`) and Open-With (`ACTION_VIEW` for `content` and `file` URIs) with
 * wildcard MIME matching so apps that share images using generic MIME types still list `moemo`.
 *
 * Inspects file headers (magic bytes) to keep only real image files and normalize missing or
 * generic extensions, copies streams into `<cacheDir>/shared_import/<uuid>/` before finishing
 * (because temporary URI read grants expire once this activity exits), enqueues the staged file
 * paths for the Rust/JS layer, and brings the main `moemo` activity to the foreground.
 */
class ShareReceiveActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        try {
            val uris = extractUris(intent)
            val staged = if (uris.isNotEmpty()) stageImagesToCache(this, uris) else emptyList()
            if (staged.isNotEmpty()) {
                enqueuePaths(this, staged)
                launchMainApp()
            } else {
                val sharedText = extractSharedText(intent)
                if (!sharedText.isNullOrBlank()) {
                    enqueueSharedText(this, sharedText)
                    launchMainApp()
                } else {
                    Toast.makeText(applicationContext, "仅支持导入图片或链接", Toast.LENGTH_SHORT).show()
                }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "onCreate failed: ${t.message}", t)
        } finally {
            finish()
        }
    }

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
