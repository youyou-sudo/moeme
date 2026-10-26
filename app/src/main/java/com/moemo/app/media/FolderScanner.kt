package com.moemo.app.media

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Walks a SAF tree (the result of `ACTION_OPEN_DOCUMENT_TREE`) and returns every image inside.
 * Ported from the previous `ImportPlugin.pickFolder` scan.
 *
 * WebM counts as an image here: the library stores animated stickers as `video/webm`, so a folder
 * of exported animations has to come back with them in it, not just the still pictures.
 */
class FolderScanner(private val context: Context) {

    suspend fun scan(treeUri: Uri): List<PickedFile> = withContext(Dispatchers.IO) {
        val collected = mutableListOf<PickedFile>()
        val visited = mutableSetOf<String>()
        walk(treeUri, visited, collected)
        collected
    }

    /**
     * The picked folder's own display name, so a folder import can be filed under a category of the
     * same name. The provider is asked first: that is the name the user sees, and it stays correct
     * when the folder has been renamed. The tree document id is only parsed when the provider will
     * not answer.
     */
    suspend fun displayName(treeUri: Uri): String? = withContext(Dispatchers.IO) {
        queryDisplayName(treeUri)?.takeIf { it.isNotBlank() }
            ?: folderNameFromTreeDocumentId(treeDocumentId(treeUri))
    }

    private fun queryDisplayName(treeUri: Uri): String? {
        val documentId = treeDocumentId(treeUri) ?: return null
        val documentUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, documentId)
        return runCatching {
            context.contentResolver.query(
                documentUri,
                arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME),
                null,
                null,
                null,
            )?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
        }.getOrNull()
    }

    private fun treeDocumentId(treeUri: Uri): String? =
        runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull()

    private fun walk(treeUri: Uri, visited: MutableSet<String>, collected: MutableList<PickedFile>) {
        val stack = ArrayDeque<Pair<Uri, Int>>()
        stack.addLast(treeUri to 0)
        while (stack.isNotEmpty()) {
            val (currentUri, depth) = stack.removeLast()
            if (depth > MAX_DEPTH) continue
            val resolver = context.contentResolver
            val childrenUri = runCatching {
                DocumentsContract.buildChildDocumentsUriUsingTree(currentUri, DocumentsContract.getTreeDocumentId(currentUri))
            }.getOrNull() ?: continue

            runCatching {
                resolver.query(
                    childrenUri,
                    arrayOf(
                        DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                        DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                        DocumentsContract.Document.COLUMN_MIME_TYPE,
                    ),
                    null,
                    null,
                    null,
                )?.use { cursor ->
                    val dirs = mutableListOf<Pair<Uri, Int>>()
                    while (cursor.moveToNext()) {
                        val documentId = cursor.getString(0) ?: continue
                        val name = cursor.getString(1).orEmpty()
                        val mimeType = resolveMimeType(name, cursor.getString(2))
                        if (!visited.add(documentId)) continue

                        if (mimeType == DocumentsContract.Document.MIME_TYPE_DIR) {
                            val childTreeUri = DocumentsContract.buildChildDocumentsUriUsingTree(currentUri, documentId)
                            dirs += childTreeUri to (depth + 1)
                        } else if (MimeTypes.isStickerSource(mimeType)) {
                            collected += PickedFile(
                                uri = DocumentsContract.buildDocumentUriUsingTree(currentUri, documentId),
                                name = name,
                                mimeType = mimeType,
                            )
                        }
                    }
                    // Push directories in reverse so traversal order stays close to recursive.
                    for (i in dirs.indices.reversed()) stack.addLast(dirs[i])
                }
            }
        }
    }

    private fun resolveMimeType(name: String, reported: String?): String? {
        if (!reported.isNullOrBlank() && reported != "application/octet-stream") return reported
        return MimeTypes.fromExtension(name) ?: reported
    }

    private companion object {
        const val MAX_DEPTH = 16
    }
}

/**
 * The folder name a SAF tree document id points at, used when the provider will not answer a
 * display-name query. Ids look like `primary:DCIM/moemo` or `raw:/sdcard/Pictures/faces`, so the
 * name is the last non-blank segment after either separator. Ids that stop at the volume itself
 * (`primary:`) name no folder, so they yield null rather than a category called "primary".
 */
fun folderNameFromTreeDocumentId(documentId: String?): String? {
    // Providers may leave the folder's trailing slash on the id (`raw:/sdcard/moemo/`).
    val normalized = documentId?.trim()?.trimEnd('/').orEmpty()
    if (normalized.isEmpty() || normalized.endsWith(':')) return null
    return normalized.split(':', '/').lastOrNull { it.isNotBlank() }
}
