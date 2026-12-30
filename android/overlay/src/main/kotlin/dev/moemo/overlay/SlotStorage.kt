package dev.moemo.overlay

import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri
import android.provider.DocumentsContract
import android.util.Log
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.util.concurrent.ConcurrentHashMap

/**
 * Writes, replaces, and refreshes single-slot sticker images inside `<pickedTreeUri>/slot/`
 * via Android's Storage Access Framework (`DocumentsContract`) so files are written directly
 * to the user-chosen shared folder instead of app cache.
 */
object SlotStorage {
    private const val TAG = "SlotStorage"
    private const val SLOT_DIR_NAME = "slot"
    private val slotDocIdCache = ConcurrentHashMap<String, String>()

    private data class ChildEntry(
        val docId: String,
        val displayName: String,
        val mimeType: String,
    )

    fun saveToSlot(
        context: Context,
        treeUriStr: String,
        sourcePath: String,
        stickerKey: String,
    ): String {
        return try {
            val result = saveToSlotInternal(context, treeUriStr.trim(), sourcePath.trim(), stickerKey)
            result.toString()
        } catch (t: Throwable) {
            Log.w(TAG, "saveToSlot failed: ${t.message}", t)
            JSONObject().put("error", t.message ?: t.javaClass.simpleName).toString()
        }
    }

    private fun saveToSlotInternal(
        context: Context,
        treeUriStr: String,
        sourcePath: String,
        stickerKey: String,
    ): JSONObject {
        if (treeUriStr.isEmpty()) {
            throw IllegalArgumentException("请先在设置中选择图片保存目录")
        }
        if (treeUriStr.contains("/cache/nsh-picked-")) {
            throw IllegalArgumentException("当前目录为临时缓存路径，请在设置中重新选择文件夹")
        }
        if (!treeUriStr.startsWith("content://")) {
            throw IllegalArgumentException("无效的 Android 目录授权，请在设置中重新选择文件夹")
        }

        val srcFile = File(sourcePath)
        if (!srcFile.isFile) {
            throw IllegalArgumentException("源图片文件不存在")
        }

        val cr = context.contentResolver
        val treeUri = Uri.parse(treeUriStr)
        val rootDocId = DocumentsContract.getTreeDocumentId(treeUri)
        val rootDocUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, rootDocId)

        val (slotDocId, slotChildren) = resolveSlotDirAndChildren(
            context = context,
            treeUriStr = treeUriStr,
            treeUri = treeUri,
            rootDocId = rootDocId,
            rootDocUri = rootDocUri,
        )
        val slotDocUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, slotDocId)

        val ext = srcFile.extension
            .trim()
            .lowercase()
            .takeIf { it.isNotEmpty() && it.all { ch -> ch.isLetterOrDigit() } }
            ?: "webp"
        val mimeType = mimeTypeForExt(ext)
        val targetName = "${sanitizeKey(stickerKey)}.$ext"

        var existingTarget: ChildEntry? = null
        val scanPaths = mutableListOf<String>()

        for (child in slotChildren) {
            if (child.mimeType == DocumentsContract.Document.MIME_TYPE_DIR) continue
            if (existingTarget == null && child.displayName.equals(targetName, ignoreCase = true)) {
                existingTarget = child
            } else {
                val childUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, child.docId)
                try {
                    if (DocumentsContract.deleteDocument(cr, childUri)) {
                        resolvePrimaryRealPath(child.docId)?.let { scanPaths.add(it) }
                    }
                } catch (t: Throwable) {
                    Log.w(TAG, "Failed to delete old slot file ${child.displayName}: ${t.message}")
                }
            }
        }

        val status: String
        val finalDocId: String

        if (existingTarget != null) {
            // Re-tapping the same image: delete + recreate with the same filename so filesystem
            // mtime AND MediaStore DATE_ADDED/DATE_MODIFIED both refresh to now.
            val oldUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, existingTarget.docId)
            val deleted = try {
                DocumentsContract.deleteDocument(cr, oldUri)
            } catch (_: Throwable) {
                false
            }
            if (deleted) {
                resolvePrimaryRealPath(existingTarget.docId)?.let { scanPaths.add(it) }
                val recreatedUri = DocumentsContract.createDocument(cr, slotDocUri, mimeType, targetName)
                    ?: throw IllegalStateException("无法重新写入 slot 图片")
                copyIntoUri(context, srcFile, recreatedUri, "w")
                finalDocId = DocumentsContract.getDocumentId(recreatedUri)
            } else {
                // Fallback: overwrite in place to update mtime.
                copyIntoUri(context, srcFile, oldUri, "wt")
                finalDocId = existingTarget.docId
            }
            status = "touched"
        } else {
            val newDocUri = DocumentsContract.createDocument(cr, slotDocUri, mimeType, targetName)
                ?: throw IllegalStateException("无法创建 slot 图片文件")
            copyIntoUri(context, srcFile, newDocUri, "w")
            finalDocId = DocumentsContract.getDocumentId(newDocUri)
            status = "saved"
        }

        val finalRealPath = resolvePrimaryRealPath(finalDocId)
        if (finalRealPath != null) {
            scanPaths.add(finalRealPath)
        }
        if (scanPaths.isNotEmpty()) {
            try {
                MediaScannerConnection.scanFile(
                    context.applicationContext,
                    scanPaths.distinct().toTypedArray(),
                    null,
                    null,
                )
            } catch (t: Throwable) {
                Log.w(TAG, "scanFile failed: ${t.message}")
            }
        }

        return JSONObject()
            .put("status", status)
            .put("path", finalRealPath ?: finalDocId)
    }

    private fun resolveSlotDirAndChildren(
        context: Context,
        treeUriStr: String,
        treeUri: Uri,
        rootDocId: String,
        rootDocUri: Uri,
    ): Pair<String, List<ChildEntry>> {
        val cachedDocId = slotDocIdCache[treeUriStr]
        if (cachedDocId != null) {
            try {
                val children = listChildren(context, treeUri, cachedDocId)
                return cachedDocId to children
            } catch (t: Throwable) {
                Log.w(TAG, "Cached slotDocId invalidated, falling back to root scan: ${t.message}")
                slotDocIdCache.remove(treeUriStr, cachedDocId)
            }
        }

        // Find or create `<treeUri>/slot` directory and cache its document ID.
        val rootChildren = listChildren(context, treeUri, rootDocId)
        val existingSlotDir = rootChildren.firstOrNull {
            it.mimeType == DocumentsContract.Document.MIME_TYPE_DIR &&
                it.displayName.equals(SLOT_DIR_NAME, ignoreCase = true)
        }
        val slotDocId = if (existingSlotDir != null) {
            existingSlotDir.docId
        } else {
            val createdUri = DocumentsContract.createDocument(
                context.contentResolver,
                rootDocUri,
                DocumentsContract.Document.MIME_TYPE_DIR,
                SLOT_DIR_NAME,
            ) ?: throw IllegalStateException("无法在所选目录中创建 slot 文件夹（请检查目录写入权限）")
            DocumentsContract.getDocumentId(createdUri)
        }
        slotDocIdCache[treeUriStr] = slotDocId
        return slotDocId to listChildren(context, treeUri, slotDocId)
    }

    private fun listChildren(context: Context, treeUri: Uri, parentDocId: String): List<ChildEntry> {
        val out = mutableListOf<ChildEntry>()
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
        )
        context.contentResolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
            while (cursor.moveToNext()) {
                val docId = cursor.getString(0) ?: continue
                val name = cursor.getString(1) ?: ""
                val mime = cursor.getString(2) ?: ""
                out.add(ChildEntry(docId, name, mime))
            }
        }
        return out
    }

    private fun copyIntoUri(context: Context, srcFile: File, destUri: Uri, mode: String) {
        context.contentResolver.openOutputStream(destUri, mode)?.use { out ->
            FileInputStream(srcFile).use { input ->
                input.copyTo(out, bufferSize = 64 * 1024)
            }
            out.flush()
        } ?: throw IllegalStateException("无法打开目标文件输出流")
    }

    private fun sanitizeKey(raw: String): String {
        val cleaned = buildString {
            for (ch in raw.trim()) {
                if (ch.isLetterOrDigit() || ch == '_' || ch == '-') {
                    append(ch)
                }
                if (length >= 48) break
            }
        }
        return cleaned.ifEmpty { "sticker" }
    }

    private fun mimeTypeForExt(ext: String): String = when (ext) {
        "gif" -> "image/gif"
        "png" -> "image/png"
        "jpg", "jpeg", "jpge" -> "image/jpeg"
        "webp" -> "image/webp"
        "avif" -> "image/avif"
        "webm" -> "video/webm"
        else -> "application/octet-stream"
    }

    /** Converts `primary:Pictures/moemo/slot/abc.gif` into `/storage/emulated/0/Pictures/moemo/slot/abc.gif`. */
    private fun resolvePrimaryRealPath(docId: String): String? {
        if (!docId.startsWith("primary:")) return null
        val rel = docId.removePrefix("primary:").trimStart('/')
        return if (rel.isEmpty()) "/storage/emulated/0" else "/storage/emulated/0/$rel"
    }
}
