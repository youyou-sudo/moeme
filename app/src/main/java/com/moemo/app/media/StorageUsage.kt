package com.moemo.app.media

import android.content.Context
import com.moemo.app.media.ocr.OcrModelStore
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * One named part of the app's private storage, and how many bytes it holds.
 *
 * The label is set here rather than in the screen so the breakdown and the total are read off the
 * same measurement: a row the UI invented would be a part nobody counted.
 */
data class StoragePart(val label: String, val bytes: Long)

/**
 * What moemo is taking up on this phone: the itemised parts, and the whole of its data directory.
 *
 * [total] is the directory itself rather than the sum of [parts], because bytes that landed outside
 * any named directory — a half-copied import, the settings DataStore, a database journal, a poster
 * from an earlier build — still occupy the phone, and a total that ignored them would answer "how
 * much is moemo using" with a number smaller than the one the system reports. Whatever the parts do
 * not account for is 其他.
 */
data class StorageUsage(val parts: List<StoragePart>, val total: Long)

/**
 * Measures the app's private storage for `设置 → 存储使用量`.
 *
 * Everything moemo writes lives under [Context.getDataDir], so that directory is the whole of what
 * it occupies. Exported copies (装填 / 下载) deliberately are not counted: they are written to the
 * user's gallery or a folder the user chose, belong to those places, and survive the app being
 * uninstalled. The walk touches every file, so it runs on the IO dispatcher.
 */
suspend fun measureStorageUsage(context: Context): StorageUsage = withContext(Dispatchers.IO) {
    val app = context.applicationContext
    measureStorage(
        dataRoot = app.dataDir,
        filesRoot = app.filesDir,
        cacheRoot = app.cacheDir,
        databasesRoot = File(app.dataDir, "databases"),
        ocrModelsRoot = OcrModelStore(app).root,
    )
}

/**
 * The classification itself, with every root passed in so a test can build a throw-away layout.
 *
 * 表情原图 counts only the files directly under `stickers/`: posters and display copies have
 * directories of their own below it, and counting the tree recursively would count them twice.
 */
internal fun measureStorage(
    dataRoot: File,
    filesRoot: File,
    cacheRoot: File,
    databasesRoot: File,
    ocrModelsRoot: File,
): StorageUsage {
    val stickers = File(filesRoot, ImageStore.STICKER_DIR)
    val parts = listOf(
        StoragePart("表情原图", directBytes(stickers)),
        StoragePart("缩略图", totalBytes(File(filesRoot, ImageStore.THUMB_DIR))),
        StoragePart("动图小副本", totalBytes(File(filesRoot, ImageStore.DISPLAY_DIR))),
        // Pending 图片优化 results are real bytes the user can still discard, so hiding them in 其他
        // would make the page claim the feature never costs anything. Saving one moves its bytes
        // into 表情原图, which is why the number drops when the scratch directory is emptied.
        StoragePart("图片优化暂存", totalBytes(File(filesRoot, ImageStore.OPTIMIZE_DIR))),
        StoragePart("缓存", totalBytes(cacheRoot)),
        StoragePart("文字识别模型", totalBytes(ocrModelsRoot)),
        StoragePart("数据库", totalBytes(databasesRoot)),
    )
    val total = totalBytes(dataRoot)
    // Clamped rather than trusted: a file deleted between the two walks must not make the remainder
    // negative, and a missing directory is a zero, not an error.
    val other = (total - parts.sumOf { it.bytes }).coerceAtLeast(0L)
    return StorageUsage(parts + StoragePart("其他", other), total)
}

/** Bytes of the files directly inside [dir]; its subdirectories are itemised as parts of their own. */
internal fun directBytes(dir: File): Long =
    dir.listFiles()?.filter { it.isFile }?.sumOf { it.length() } ?: 0L

/** Bytes of every file under [dir] at any depth; a directory that is not there is 0. */
internal fun totalBytes(dir: File): Long = dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }

// I have nothing but my burger and I want nothing more
