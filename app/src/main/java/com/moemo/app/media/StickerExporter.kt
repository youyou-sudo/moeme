package com.moemo.app.media

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.provider.MediaStore
import androidx.core.content.ContextCompat
import com.moemo.app.data.db.StickerEntity
import com.moemo.app.data.repo.SaveSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Writes stickers to the user's gallery. Two targets are supported:
 *
 * - MediaStore (default `DCIM/moemo`): no permission needed on Android 10+, visible in the gallery
 *   immediately, and re-saving only refreshes timestamps instead of writing a second copy.
 * - A SAF tree the user picked, with a persisted read/write grant.
 */
class StickerExporter(
    private val context: Context,
    private val images: ImageStore,
) {

    private val fillConverter = FillConverter(context)

    sealed interface Result {
        /** [ref] identifies the written file so a later save can delete it. */
        data class Saved(val ref: String?) : Result
        data class AlreadyCurrent(val ref: String?) : Result
        data class Failed(val message: String) : Result
    }

    suspend fun export(
        sticker: StickerEntity,
        target: SaveSettings,
        mode: SaveMode,
    ): Result =
        withContext(Dispatchers.IO) {
            val original = sticker.storageKey?.let { images.file(it) }
            if (original == null || !original.exists()) return@withContext Result.Failed("文件不存在")

            // Fill (装填) writes the format chosen in the window's caption bar; download keeps the
            // sticker's own bytes, so a GIF stays byte-identical when it is archived.
            val prepared = try {
                when (mode) {
                    SaveMode.LOAD -> fillConverter.prepare(
                        sticker = sticker,
                        source = original,
                        format = target.fillFormat,
                    )
                    SaveMode.DOWNLOAD -> FillConverter.Prepared(
                        file = original,
                        mimeType = sticker.mimeType,
                        extension = sticker.fileExt,
                    )
                }
            } catch (error: Throwable) {
                return@withContext Result.Failed(error.message ?: "保存失败")
            }

            val base = sticker.title.ifBlank { sticker.id }
            val fileName = "$base.${prepared.extension}"
            try {
                runCatching {
                    if (target.treeUri != null) {
                        exportToTree(Uri.parse(target.treeUri), prepared, fileName, mode.folder)
                    } else {
                        exportToMediaStore(prepared, fileName, saveRelativeDir(target.relativeDir, mode))
                    }
                }.getOrElse { error -> Result.Failed(error.message ?: "保存失败") }
            } finally {
                // PNG/JPEG fills are not cached; the copy is written by now, so drop the scratch file.
                if (prepared.ephemeral) runCatching { prepared.file.delete() }
            }
        }

    /** Deletes files written by an earlier save, identified by the refs [export] returned. */
    suspend fun delete(refs: Collection<String>) = withContext(Dispatchers.IO) {
        val resolver = context.contentResolver
        refs.forEach { ref ->
            val separator = ref.indexOf(':')
            if (separator <= 0) return@forEach
            val kind = ref.substring(0, separator)
            val uri = runCatching { Uri.parse(ref.substring(separator + 1)) }.getOrNull() ?: return@forEach
            runCatching {
                when (kind) {
                    REF_MEDIA -> resolver.delete(uri, null, null)
                    REF_TREE -> DocumentsContract.deleteDocument(resolver, uri)
                    else -> Unit
                }
            }
        }
    }

    private fun exportToMediaStore(
        prepared: FillConverter.Prepared,
        fileName: String,
        relativeDir: String,
    ): Result {
        val source = prepared.file
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q && !hasLegacyWritePermission()) {
            return Result.Failed("需要存储权限")
        }

        val resolver = context.contentResolver
        // The collection follows what was prepared, not a fixed Images table: the canonical animated
        // sticker is a WebM video, and a gallery only lists it (and MediaStore only keeps it) under
        // Video. Everything else is still an image, exactly as before.
        val video = MimeTypes.isWebm(prepared.mimeType)
        val collection = if (video) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            } else {
                MediaStore.Video.Media.EXTERNAL_CONTENT_URI
            }
        } else {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            } else {
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI
            }
        }
        val directory = relativeDir.trim('/') + "/"

        val existing = resolver.query(
            collection,
            arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.SIZE),
            "${MediaStore.MediaColumns.RELATIVE_PATH}=? AND ${MediaStore.MediaColumns.DISPLAY_NAME}=?",
            arrayOf(directory, fileName),
            null,
        )?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getLong(0) to cursor.getLong(1) else null
        }

        if (existing != null) {
            val (id, size) = existing
            val uri = android.content.ContentUris.withAppendedId(collection, id)
            if (size != source.length()) {
                resolver.openOutputStream(uri, "rwt")?.use { sink -> source.inputStream().use { it.copyTo(sink) } }
                    ?: return Result.Failed("无法写入相册")
                touch(resolver, uri, video)
                return Result.Saved("$REF_MEDIA:$uri")
            }
            touch(resolver, uri, video)
            return Result.AlreadyCurrent("$REF_MEDIA:$uri")
        }

        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
            put(MediaStore.MediaColumns.MIME_TYPE, prepared.mimeType)
            put(MediaStore.MediaColumns.RELATIVE_PATH, directory)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
        }
        val uri = resolver.insert(collection, values) ?: return Result.Failed("无法写入相册")
        val written = runCatching {
            resolver.openOutputStream(uri)?.use { sink -> source.inputStream().use { it.copyTo(sink) } }
                ?: error("无法写入相册")
        }
        if (written.isFailure) {
            runCatching { resolver.delete(uri, null, null) }
            return Result.Failed(written.exceptionOrNull()?.message ?: "无法写入相册")
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        }
        touch(resolver, uri, video)
        return Result.Saved("$REF_MEDIA:$uri")
    }

    private fun touch(resolver: android.content.ContentResolver, uri: Uri, video: Boolean) {
        val now = System.currentTimeMillis()
        val seconds = now / 1000
        runCatching {
            resolver.update(
                uri,
                ContentValues().apply {
                    put(MediaStore.MediaColumns.DATE_ADDED, seconds)
                    put(MediaStore.MediaColumns.DATE_MODIFIED, seconds)
                    // DATE_TAKEN lives on each table separately; the other table's column is
                    // silently dropped, so the collection decides which one is refreshed.
                    put(
                        if (video) MediaStore.Video.Media.DATE_TAKEN else MediaStore.Images.Media.DATE_TAKEN,
                        now,
                    )
                },
                null,
                null,
            )
        }
    }

    private fun exportToTree(
        treeUri: Uri,
        prepared: FillConverter.Prepared,
        fileName: String,
        folder: String,
    ): Result {
        val resolver = context.contentResolver
        val source = prepared.file
        val parentUri = resolveChildDir(resolver, treeUri, folder) ?: return Result.Failed("无法写入所选目录")
        val existing = findChild(resolver, treeUri, parentUri, fileName)
        if (existing != null) {
            val size = querySize(resolver, existing)
            if (size == source.length()) return Result.AlreadyCurrent("$REF_TREE:$existing")
            val written = runCatching {
                resolver.openOutputStream(existing, "wt")?.use { sink -> source.inputStream().use { it.copyTo(sink) } }
                    ?: error("无法写入所选目录")
            }
            return if (written.isSuccess) {
                Result.Saved("$REF_TREE:$existing")
            } else {
                Result.Failed(written.exceptionOrNull()?.message ?: "无法写入所选目录")
            }
        }

        val created = DocumentsContract.createDocument(resolver, parentUri, prepared.mimeType, fileName)
            ?: return Result.Failed("无法写入所选目录")
        val written = runCatching {
            resolver.openOutputStream(created)?.use { sink -> source.inputStream().use { it.copyTo(sink) } }
                ?: error("无法写入所选目录")
        }
        if (written.isFailure) {
            runCatching { DocumentsContract.deleteDocument(resolver, created) }
            return Result.Failed(written.exceptionOrNull()?.message ?: "无法写入所选目录")
        }
        return Result.Saved("$REF_TREE:$created")
    }

    /** The document for the [folder] sub-directory of [treeUri], creating it when missing. */
    private fun resolveChildDir(
        resolver: android.content.ContentResolver,
        treeUri: Uri,
        folder: String,
    ): Uri? {
        val rootUri = DocumentsContract.buildDocumentUriUsingTree(
            treeUri,
            DocumentsContract.getTreeDocumentId(treeUri),
        )
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(
            treeUri,
            DocumentsContract.getTreeDocumentId(treeUri),
        )
        val existingId = resolver.query(
            childrenUri,
            arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME),
            null,
            null,
            null,
        )?.use { cursor ->
            var id: String? = null
            while (cursor.moveToNext()) {
                if (cursor.getString(1) == folder) {
                    id = cursor.getString(0)
                    break
                }
            }
            id
        }
        if (existingId != null) return DocumentsContract.buildDocumentUriUsingTree(treeUri, existingId)
        return runCatching {
            DocumentsContract.createDocument(resolver, rootUri, DocumentsContract.Document.MIME_TYPE_DIR, folder)
        }.getOrNull()
    }

    private fun findChild(
        resolver: android.content.ContentResolver,
        treeUri: Uri,
        parentUri: Uri,
        fileName: String,
    ): Uri? {
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(
            treeUri,
            DocumentsContract.getDocumentId(parentUri),
        )
        return resolver.query(
            childrenUri,
            arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME),
            null,
            null,
            null,
        )?.use { cursor ->
            while (cursor.moveToNext()) {
                if (cursor.getString(1) == fileName) {
                    return DocumentsContract.buildDocumentUriUsingTree(treeUri, cursor.getString(0))
                }
            }
            null
        }
    }

    private fun querySize(resolver: android.content.ContentResolver, uri: Uri): Long? =
        resolver.query(uri, arrayOf(DocumentsContract.Document.COLUMN_SIZE), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getLong(0) else null
        }

    private fun hasLegacyWritePermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_EXTERNAL_STORAGE) ==
            PackageManager.PERMISSION_GRANTED

    /** True while shared storage still needs the legacy write permission on this device. */
    fun needsLegacyWritePermission(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.Q && !hasLegacyWritePermission()

    companion object {
        private const val REF_MEDIA = "media"
        private const val REF_TREE = "tree"
    }
}
