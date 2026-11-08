package com.moemo.app.ui.components

import android.content.Context
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import coil3.compose.AsyncImage
import coil3.compose.rememberAsyncImagePainter
import coil3.decode.BitmapFactoryDecoder
import coil3.request.ImageRequest
import coil3.size.Precision
import com.moemo.app.data.db.StickerEntity
import com.moemo.app.media.AnimatedDisplayCopies
import com.moemo.app.media.ImageStore
import com.moemo.app.media.MimeTypes
import com.moemo.app.media.Thumbnailer
import java.io.File

/**
 * Posters are at most [Thumbnailer.THUMB_MAX] wide, so a tile never needs a bigger decode. Capping
 * here also keeps a sticker that has no poster yet from being decoded at full resolution.
 *
 * This is the ceiling, not the size a tile usually asks for: a grid tile passes its own measured
 * width through [tileDecodeMax], because a 9-column tile is a sixth of the screen wide and decoding
 * a 256px bitmap for it is memory and decode time nothing on screen can show.
 */
internal const val STICKER_DECODE_MAX = Thumbnailer.THUMB_MAX

/**
 * The decode size for a tile of [widthPx]: the tile's own width rounded to a 32px step, capped at
 * [STICKER_DECODE_MAX].
 *
 * Rounding to a step keeps the number of Coil memory-cache entries small — the size is part of the
 * key ([stickerStillRequest]), so a continuous size would give every window resize its own entry and
 * make a pinch re-decode the visible screen. 16 is fine enough that the bitmap is within 8px of what
 * the tile can show at every column count (96 for this screen's 9-column tile, 112 at 8, 128 at 7,
 * 160 at 6), and coarse enough that only the handful of sizes a phone actually lands on exist.
 */
private const val TILE_DECODE_QUANTUM = 16

internal fun tileDecodeMax(widthPx: Int): Int {
    val wanted = widthPx.coerceIn(1, STICKER_DECODE_MAX)
    val stepped =
        ((wanted + TILE_DECODE_QUANTUM / 2) / TILE_DECODE_QUANTUM) * TILE_DECODE_QUANTUM
    return stepped.coerceIn(TILE_DECODE_QUANTUM, STICKER_DECODE_MAX)
}

/**
 * What a surface that draws one sticker large decodes at: the detail sheet, which can be most of a
 * screen wide. The poster is 256px, so upscaling it there is exactly the softness the long-press
 * preview already avoids by asking for the original.
 */
internal const val DETAIL_DECODE_MAX = 1024

/**
 * The poster file to show for a sticker: the generated thumbnail when it is on disk, otherwise the
 * original when that is a picture a still decoder can read.
 *
 * **A WebM original is never the answer.** No still decoder here can read one; a WebM's picture is
 * its animation, which the tile decodes itself (see [WebmSticker]) and which fills the tile's first
 * frame before the poster would have appeared anyway. Handing the WebM itself to Coil draws nothing
 * at all — that was the blank tile in a selection, and the folder glyph on a category whose newest
 * sticker is an animation.
 *
 * A GIF or animated WebP with no poster on disk is a picture: the still decoder takes its first
 * frame, which is what [stickerStillRequest] pins it for.
 *
 * The existence check lives here, once per caller, rather than in the composition body where it would
 * stat the filesystem on every recomposition.
 */
internal fun stillFileKey(
    root: File,
    thumbnailKey: String?,
    storageKey: String?,
    originalIsStill: Boolean,
): String? {
    if (thumbnailKey != null && File(root, thumbnailKey).isReadablePicture()) return thumbnailKey
    return if (originalIsStill) storageKey else null
}

/**
 * Whether [file] is a picture a decoder can open. A failed poster write leaves a zero-byte file
 * behind, which `exists()` would happily offer as the poster — and every tile reading it would draw
 * nothing.
 */
private fun File.isReadablePicture(): Boolean = exists() && length() > 0L

/**
 * [stillFileKey] for a whole sticker row.
 *
 * [preferOriginal] is the detail sheet: it draws the sticker large, so it wants the stored picture
 * rather than the 256px poster.
 */
internal fun stickerStillKey(
    imageStore: ImageStore,
    sticker: StickerEntity,
    preferOriginal: Boolean = false,
): String? {
    if (preferOriginal && sticker.storageKey != null && MimeTypes.isImage(sticker.mimeType)) {
        return sticker.storageKey
    }
    return stillFileKey(
        root = imageStore.root,
        thumbnailKey = sticker.thumbnailKey,
        storageKey = sticker.storageKey,
        originalIsStill = MimeTypes.isImage(sticker.mimeType),
    )
}

/**
 * The file a tile plays when [animate] is on, or null when there is nothing for the image loader to
 * play.
 *
 * A WebM answers null on purpose: it is decoded by [WebmSticker] from the stored file, and handing it
 * to Coil would draw nothing. A GIF or animated WebP is a picture container the image loader can run
 * by itself, and the stored file is exactly what should be shown — the library deliberately keeps one
 * file per sticker.
 *
 * Pure, so the rule is pinned by a unit test instead of by whatever a device happens to display.
 */
internal fun stickerAnimatedKey(
    sticker: StickerEntity,
    animate: Boolean,
): String? = when {
    !animate || !sticker.isAnimated -> null
    MimeTypes.isWebm(sticker.mimeType) -> null
    else -> sticker.storageKey
}

/**
 * The request for a sticker's poster. The grid tile and the look-ahead prefetch both build it
 * here, including an explicit memory-cache key, so the prefetch warms exactly the entry the tile
 * then reads instead of decoding the image a second time.
 *
 * The decoder is pinned to the still one for the reason [categoryAvatarRequest] pins it: the file
 * can be an animated GIF or WebP, and the registry's decoder would hand back a running animation for
 * a surface that is paused or selecting.
 *
 */
internal fun stickerStillRequest(
    context: Context,
    imageStore: ImageStore,
    key: String,
    decodeMax: Int = STICKER_DECODE_MAX,
): ImageRequest =
    ImageRequest.Builder(context)
        .data(File(imageStore.root, key))
        .size(decodeMax)
        .precision(Precision.INEXACT)
        .decoderFactory(BitmapFactoryDecoder.Factory())
        // The size is part of the key: one file is decoded at 256 for a tile and at screen
        // resolution for the detail sheet, and neither entry may answer the other. The file's
        // version is part of it because 图片优化 can replace the bytes under the same key; a
        // request built before that save would otherwise keep answering the old bitmap.
        .memoryCacheKey("moemo:still:$decodeMax:$key:" + stickerFileVersion(imageStore, key))
        .build()

/**
 * The on-disk version of a sticker file, folded into its memory-cache key.
 *
 * A sticker's key does not change when 图片优化 saves a result over the original — a GIF optimized
 * to GIF stays `stickers/<id>.gif` — so Coil would hand every later request the bitmap it decoded
 * before the save. Length and mtime are the cheap pair that changes exactly when the bytes did; a
 * missing file gets its own marker instead of the previous file's version. The long-press overlay
 * preview uses the same pair, so it cannot show the pre-save artwork either.
 */
internal fun stickerFileVersion(imageStore: ImageStore, key: String): String {
    val file = File(imageStore.root, key)
    return if (file.isFile) file.length().toString() + "-" + file.lastModified() else "missing"
}

/** How big a category avatar is decoded, at 4x the 40dp icon so it survives any screen density. */
internal const val CATEGORY_AVATAR_DECODE_MAX = 160

/**
 * The request for a category's avatar, which is a still of the sticker even when that sticker is an
 * animation: decoding goes through `BitmapFactory` (which yields the first frame and nothing more)
 * rather than through the Coil registry, whose decoders hand back a running animation. Alpha is
 * kept, so a transparent sticker sits straight on the row instead of on a coloured plate.
 *
 * The memory-cache key is its own because the decoded value differs from the tile's — a tile may
 * legitimately be holding the animated original under `moemo:still:` for the very same file.
 */
internal fun categoryAvatarRequest(context: Context, imageStore: ImageStore, key: String): ImageRequest =
    ImageRequest.Builder(context)
        .data(File(imageStore.root, key))
        .size(CATEGORY_AVATAR_DECODE_MAX)
        .precision(Precision.INEXACT)
        .decoderFactory(BitmapFactoryDecoder.Factory())
        .memoryCacheKey("moemo:avatar:$key")
        .build()

/**
 * The request for a category avatar's animation: a GIF or animated WebP, played by the registry's
 * animated decoder. Separate from [categoryAvatarRequest] because the two decode different things
 * from the same file, and they must not share a memory-cache key or a running animation and a poster
 * would evict each other.
 */
internal fun categoryAvatarAnimatedRequest(
    context: Context,
    imageStore: ImageStore,
    key: String,
): ImageRequest =
    ImageRequest.Builder(context)
        .data(File(imageStore.root, key))
        .size(CATEGORY_AVATAR_DECODE_MAX)
        .precision(Precision.INEXACT)
        .memoryCacheKey("moemo:avatar-anim:$key")
        .build()

/**
 * The request for a tile's display copy: the small animated WebP [AnimatedDisplayCopies] generates
 * next to a stored animation.
 *
 * Its own memory-cache prefix because the decoded value is a different picture from the stored file's
 * — [AnimatedDisplayCopies.MAX_SIDE] on the long side instead of the source's resolution — and the two
 * would otherwise be handed each other's bitmaps.
 */
internal fun displayCopyRequest(
    context: Context,
    imageStore: ImageStore,
    key: String,
    decodeMax: Int = STICKER_DECODE_MAX,
): ImageRequest =
    ImageRequest.Builder(context)
        .data(File(imageStore.root, key))
        .size(decodeMax)
        .precision(Precision.INEXACT)
        .memoryCacheKey("moemo:display:$decodeMax:$key")
        .build()

/**
 * Sticker artwork. An animation is played from the stored file — a GIF or animated WebP by the image
 * loader, a WebM by [WebmSticker] — and the poster backs it until the first frame is ready, so
 * starting playback never blanks the tile.
 *
 * The animated layer is separate rather than a swap of the poster: while the first frame decodes the
 * top layer draws nothing, so the poster underneath stays visible instead of flashing. It is hidden
 * the moment a frame exists, because the poster is that same first frame and leaving it visible would
 * show through every transparent pixel.
 */
@Composable
fun StickerImage(
    sticker: StickerEntity,
    imageStore: ImageStore,
    animate: Boolean,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Crop,
    decodeMax: Int = STICKER_DECODE_MAX,
    // The detail sheet draws one sticker large, so it wants the original rather than the poster.
    preferOriginal: Boolean = false,
) {
    val context = LocalContext.current

    // Keyed on the sticker's file fields, not the entity instance: Room re-emits equal rows and the
    // poster should keep the same object (and the same no-restart request) across those emissions.
    val stillRequest = remember(
        sticker.id,
        sticker.thumbnailKey,
        sticker.storageKey,
        sticker.mimeType,
        sticker.fileSize,
        sticker.updatedAt,
        imageStore,
        context,
        decodeMax,
        preferOriginal,
    ) {
        stickerStillKey(imageStore, sticker, preferOriginal)
            ?.let { stickerStillRequest(context, imageStore, it, decodeMax) }
    }
    val stillPainter = if (stillRequest != null) {
        rememberAsyncImagePainter(stillRequest)
    } else {
        null
    }

    // A WebM has no image decoder, so the tile plays the stored file itself. Remembered so the
    // composable gets the same File (and the same playback session) across recompositions.
    val webmFile = remember(sticker.id, sticker.storageKey, sticker.mimeType, sticker.isAnimated, imageStore) {
        if (sticker.isAnimated && MimeTypes.isWebm(sticker.mimeType)) {
            sticker.storageKey?.let { imageStore.file(it) }
        } else {
            null
        }
    }
    val animatedKey = stickerAnimatedKey(sticker, animate)

    // A WebM tile plays the generated display copy when there is one, because the stored file is
    // decoded at its own resolution: a 512px sticker costs ~3 MiB of bitmaps per tile, the copy
    // ~0.19 MiB. Only where the tile is what the user is watching, so a paused grid and the detail
    // sheet (which draws one sticker large and wants the original) are left alone.
    val wantsDisplayCopy = webmFile != null && animate && !preferOriginal &&
        AnimatedDisplayCopies.isPlayable
    // Probed once rather than per recomposition; the stat is cheap but a composable body runs far
    // more often than the answer changes. Kept beside the state below because it also says whether
    // the tile may skip the stored file from the very first frame.
    val cachedCopy = remember(sticker.id, sticker.storageKey, wantsDisplayCopy, imageStore) {
        if (wantsDisplayCopy) AnimatedDisplayCopies.cachedKey(imageStore, sticker.id) else null
    }
    var displayKey by remember(sticker.id, sticker.storageKey, wantsDisplayCopy) {
        mutableStateOf(cachedCopy)
    }
    var displayReady by remember(sticker.id, sticker.storageKey) { mutableStateOf(false) }
    // Set when the copy on disk turns out not to draw. Without it the tile would keep trusting a copy
    // it has already dropped and sit on the poster with nothing moving underneath.
    var copyBroken by remember(sticker.id, sticker.storageKey) { mutableStateOf(false) }
    LaunchedEffect(sticker.id, sticker.storageKey, wantsDisplayCopy) {
        if (!wantsDisplayCopy || displayKey != null) return@LaunchedEffect
        // Suspends until the copy is on disk; a failure answers null and the tile keeps the stored
        // file, which is exactly what it plays today.
        AnimatedDisplayCopies.ensure(imageStore, sticker).let { built -> if (built != null) displayKey = built }
    }

    if (webmFile == null && animatedKey == null) {
        if (stillPainter != null) {
            Image(
                painter = stillPainter,
                contentDescription = contentDescription,
                contentScale = contentScale,
                modifier = modifier,
            )
        }
        return
    }

    // Reset per playback session: a new file, or an animation that has just been re-enabled, covers
    // its decode gap with the poster again.
    var animatedReady by remember(sticker.id, sticker.storageKey, animatedKey) { mutableStateOf(false) }

    Box(modifier) {
        // The poster holds the tile until the first frame is ready, so it never blanks. Once a frame
        // exists it leaves the composition instead of staying at alpha 0: a transparent image is
        // still a graphics layer in the draw tree, and a dense grid was carrying one of those per
        // animated tile — a layer the render thread replays every frame for a picture that is not
        // visible under the animation.
        if (stillPainter != null && !animatedReady) {
            Image(
                painter = stillPainter,
                contentDescription = null,
                contentScale = contentScale,
                modifier = Modifier.fillMaxSize(),
            )
        }
        if (webmFile != null) {
            val copyKey = displayKey
            // A copy that was already on disk when the tile composed is enough to skip the stored
            // file from the start, provided there is a poster to cover the decode of its first frame:
            // the tile then never allocates the ~3 MiB of bitmaps the copy exists to avoid. With no
            // copy yet the stored file keeps playing — that is the state this tile has always had —
            // and it stays mounted until the copy has actually drawn a frame, so the handover is one
            // picture replacing an identical one and never a white or black tile.
            val copyCovers = displayReady || (cachedCopy != null && !copyBroken && stillPainter != null)
            if (copyKey == null || !copyCovers) {
                WebmSticker(
                    file = webmFile,
                    animate = animate,
                    contentDescription = contentDescription,
                    contentScale = contentScale,
                    modifier = Modifier.fillMaxSize(),
                    onFirstFrame = { animatedReady = true },
                )
            }
            if (copyKey != null) {
                val copyRequest = remember(copyKey, imageStore, context, decodeMax) {
                    displayCopyRequest(context, imageStore, copyKey, decodeMax)
                }
                // Drawn over the stored file for the same reason the poster sits under an animation:
                // while the copy decodes this draws nothing and the layer beneath stays visible.
                AsyncImage(
                    model = copyRequest,
                    contentDescription = contentDescription,
                    contentScale = contentScale,
                    modifier = Modifier.fillMaxSize(),
                    onSuccess = {
                        displayReady = true
                        animatedReady = true
                    },
                    onError = {
                        // A copy that cannot be decoded (a truncated file, a broken encoder) would
                        // otherwise hold the tile on its poster for good. Dropping it puts the stored
                        // file back, and marking the sticker keeps the next recomposition from asking
                        // for a copy that would fail the same way.
                        copyBroken = true
                        displayReady = false
                        displayKey = null
                        AnimatedDisplayCopies.discard(imageStore, sticker.id)
                    },
                )
            }
        } else if (animatedKey != null) {
            // updatedAt/fileSize are remember keys for the same reason as on the poster: a save
            // can put new bytes at the same key, and the request has to be rebuilt for the new
            // version to enter the cache key.
            val animatedRequest = remember(
                animatedKey,
                sticker.fileSize,
                sticker.updatedAt,
                imageStore,
                context,
            ) {
                ImageRequest.Builder(context)
                    .data(File(imageStore.root, animatedKey))
                    .size(decodeMax)
                    .precision(Precision.INEXACT)
                    // Size in the key for the same reason as the poster above.
                    .memoryCacheKey(
                        "moemo:anim:$decodeMax:$animatedKey:" +
                            stickerFileVersion(imageStore, animatedKey),
                    )
                    .build()
            }
            // Drawn over the poster: transparent until it has loaded, and the poster is hidden the
            // moment it has, so the poster's first frame cannot show through transparent pixels.
            AsyncImage(
                model = animatedRequest,
                contentDescription = contentDescription,
                contentScale = contentScale,
                modifier = Modifier.fillMaxSize(),
                onSuccess = { animatedReady = true },
            )
        }
    }
}
