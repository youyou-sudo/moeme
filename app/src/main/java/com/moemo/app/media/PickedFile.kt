package com.moemo.app.media

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns

/** One picked or scanned file, before it becomes a sticker. */
data class PickedFile(
    val uri: Uri,
    val name: String,
    val mimeType: String?,
)

suspend fun resolvePickedFile(context: Context, uri: Uri): PickedFile? {
    val resolver = context.contentResolver
    var name: String? = null
    runCatching {
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) name = cursor.getString(0)
        }
    }
    val resolvedName = name ?: uri.lastPathSegment?.substringAfterLast('/') ?: return null
    val mimeType = resolver.getType(uri) ?: MimeTypes.fromExtension(resolvedName)
    return PickedFile(uri = uri, name = resolvedName, mimeType = mimeType)
}
