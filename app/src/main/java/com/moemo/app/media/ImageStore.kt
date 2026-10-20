package com.moemo.app.media

import android.content.Context
import java.io.File

/**
 * Owns the on-device file layout. The layout mirrors the previous implementation so existing
 * libraries keep working without moving any bytes:
 *
 * ```
 * files/stickers/<id>.<ext>
 * files/stickers/thumb/<id>.webp
 * files/stickers/anim/<id>.webp
 * files/overlay/ball.<ext>
 * ```
 *
 * [root] defaults to the app's private files directory; tests point it at a throw-away directory so
 * an import under test cannot touch the real library.
 */
class ImageStore(context: Context, val root: File = context.filesDir) {

    fun file(key: String): File = File(root, key)

    fun stickerKey(id: String, ext: String): String = "$STICKER_DIR/$id.$ext"

    fun thumbnailKey(id: String): String = "$THUMB_DIR/$id.webp"

    fun animatedKey(id: String): String = "$ANIMATED_DIR/$id.webp"

    fun overlayBallFile(ext: String): File = File(root, "overlay/ball.$ext")

    fun overlayBallDir(): File = File(root, "overlay")

    fun deleteFile(keys: Iterable<String?>) {
        keys.filterNotNull().forEach { key ->
            runCatching { file(key).delete() }
        }
    }

    /** Deletes the original, thumbnail and animated copies of a sticker. */
    fun deleteStickerFiles(storageKey: String?, thumbnailKey: String?, animatedKey: String?) {
        deleteFile(listOf(storageKey, thumbnailKey, animatedKey))
    }

    companion object {
        const val STICKER_DIR = "stickers"
        const val THUMB_DIR = "stickers/thumb"
        const val ANIMATED_DIR = "stickers/anim"
    }
}
