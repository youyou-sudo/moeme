package dev.moemo.overlay

import android.content.ClipData
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileNotFoundException
import java.util.UUID

/**
 * Zero-dependency read-only ContentProvider for sharing sticker/image files out of `moemo`
 * via Android's system Share Sheet (`ACTION_SEND` / `ACTION_SEND_MULTIPLE`).
 *
 * Files are staged into `<cacheDir>/shared_out/<batchId>/<filename>` and exposed at
 * `content://<packageName>.moemo.share/<batchId>/<filename>` with `FLAG_GRANT_READ_URI_PERMISSION`.
 */
class MoemoShareProvider : ContentProvider() {

    override fun onCreate(): Boolean = true

    override fun getType(uri: Uri): String {
        val file = resolveStagedFile(uri) ?: return "image/*"
        return mimeForName(file.name)
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor? {
        val file = resolveStagedFile(uri) ?: return null
        val cols = projection ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        val cursor = MatrixCursor(cols, 1)
        val row = Array<Any?>(cols.size) { idx ->
            when (cols[idx]) {
                OpenableColumns.DISPLAY_NAME -> file.name
                OpenableColumns.SIZE -> file.length()
                else -> null
            }
        }
        cursor.addRow(row)
        return cursor
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r") {
            throw SecurityException("MoemoShareProvider is read-only")
        }
        val file = resolveStagedFile(uri)
            ?: throw FileNotFoundException("Shared file not found: $uri")
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int = 0

    private fun resolveStagedFile(uri: Uri): File? {
        val ctx = context ?: return null
        val segments = uri.pathSegments ?: return null
        if (segments.size != 2) return null
        val batch = segments[0]
        val name = segments[1]
        if (batch.contains("..") || name.contains("..") || batch.contains('/') || name.contains('/')) {
            return null
        }
        val root = File(ctx.cacheDir, SHARE_DIR).canonicalFile
        val target = File(File(root, batch), name).canonicalFile
        if (!target.path.startsWith(root.path + File.separator)) return null
        return if (target.isFile && target.canRead()) target else null
    }

    companion object {
        private const val TAG = "MoemoShareProvider"
        private const val SHARE_DIR = "shared_out"
        private const val CLEANUP_MAX_AGE_MS = 60L * 60L * 1000L

        private fun mimeForName(name: String): String {
            val lower = name.lowercase()
            return when {
                lower.endsWith(".gif") -> "image/gif"
                lower.endsWith(".webp") -> "image/webp"
                lower.endsWith(".png") -> "image/png"
                lower.endsWith(".jpg") || lower.endsWith(".jpeg") -> "image/jpeg"
                lower.endsWith(".avif") -> "image/avif"
                lower.endsWith(".mp4") -> "video/mp4"
                else -> "image/*"
            }
        }

        private fun sanitizeFileName(raw: String, index: Int): String {
            val trimmed = raw.trim().replace(Regex("""[\\/:*?"<>|]+"""), "_")
            if (trimmed.isNotEmpty() && trimmed != "." && trimmed != "..") return trimmed
            return "moemo_${index + 1}.png"
        }

        private fun cleanupOldBatches(root: File) {
            val cutoff = System.currentTimeMillis() - CLEANUP_MAX_AGE_MS
            root.listFiles()?.forEach { child ->
                if (child.lastModified() < cutoff) {
                    runCatching { child.deleteRecursively() }
                }
            }
        }

        fun shareFiles(context: Context, pathsJson: String): String {
            val appCtx = context.applicationContext
            val arr = runCatching { JSONArray(pathsJson) }.getOrNull()
                ?: return JSONObject().put("status", "error").put("error", "invalid paths JSON").toString()
            if (arr.length() == 0) {
                return JSONObject().put("status", "error").put("error", "no files to share").toString()
            }

            val root = File(appCtx.cacheDir, SHARE_DIR)
            root.mkdirs()
            cleanupOldBatches(root)

            val batchId = UUID.randomUUID().toString()
            val batchDir = File(root, batchId)
            batchDir.mkdirs()

            val authority = "${appCtx.packageName}.moemo.share"
            val uris = ArrayList<Uri>(arr.length())
            val mimes = HashSet<String>()

            for (i in 0 until arr.length()) {
                val srcPath = arr.optString(i, "").trim()
                if (srcPath.isEmpty()) continue
                val srcFile = File(srcPath)
                if (!srcFile.isFile || !srcFile.canRead()) continue
                var destName = sanitizeFileName(srcFile.name, i)
                var dest = File(batchDir, destName)
                if (dest.exists()) {
                    val dot = destName.lastIndexOf('.')
                    destName = if (dot > 0) {
                        "${destName.substring(0, dot)}_${i + 1}${destName.substring(dot)}"
                    } else {
                        "${destName}_${i + 1}"
                    }
                    dest = File(batchDir, destName)
                }
                try {
                    srcFile.copyTo(dest, overwrite = true)
                    val uri = Uri.Builder()
                        .scheme("content")
                        .authority(authority)
                        .appendPath(batchId)
                        .appendPath(dest.name)
                        .build()
                    uris.add(uri)
                    mimes.add(mimeForName(dest.name))
                } catch (e: Throwable) {
                    Log.w(TAG, "copyTo share cache failed for $srcPath: ${e.message}")
                }
            }

            if (uris.isEmpty()) {
                runCatching { batchDir.deleteRecursively() }
                return JSONObject().put("status", "error").put("error", "no readable files to share").toString()
            }

            val mimeType = if (mimes.size == 1) mimes.first() else "image/*"
            val shareIntent = if (uris.size == 1) {
                Intent(Intent.ACTION_SEND).apply {
                    type = mimeType
                    putExtra(Intent.EXTRA_STREAM, uris[0])
                    clipData = ClipData.newRawUri("moemo", uris[0])
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
            } else {
                Intent(Intent.ACTION_SEND_MULTIPLE).apply {
                    type = mimeType
                    putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
                    val clip = ClipData.newRawUri("moemo", uris[0])
                    for (idx in 1 until uris.size) {
                        clip.addItem(ClipData.Item(uris[idx]))
                    }
                    clipData = clip
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
            }

            val chooser = Intent.createChooser(shareIntent, null).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }

            Handler(Looper.getMainLooper()).post {
                runCatching {
                    appCtx.startActivity(chooser)
                }.onFailure { err ->
                    Log.e(TAG, "startActivity(chooser) failed: ${err.message}")
                }
            }

            return JSONObject()
                .put("status", "ok")
                .put("count", uris.size)
                .toString()
        }
    }
}
