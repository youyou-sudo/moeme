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
import androidx.compose.ui.graphics.graphicsLayer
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
 * here also keeps a sticker that has no poster yet (and so falls back to its full-size original)
 * from being decoded at full resolution.
 */
internal const val STICKER_DECODE_MAX = Thumbnailer.THUMB_MAX

/**
 * What a surface that draws one sticker large decodes at: the detail sheet, which can be most of a
 * screen wide. The poster is 256px, so upscaling it there is exactly the softness the long-press
 * preview already avoids by asking for the original.
 */
internal const val DETAIL_DECODE_MAX = 1024

/**
 * The poster file to show for a sticker: the generated thumbnail when it is on disk, otherwise the
 * original as a fallback. The existence check lives here, once per caller, rather than in the
 * composition body where it would stat the filesystem on every recomposition.
 */
internal fun stillFileKey(root: File, thumbnailKey: String?, storageKey: String?): String? {
    if (thumbnailKey != null && File(root, thumbnailKey).exists()) return thumbnailKey
    return storageKey
}

/** [stillFileKey] for a whole sticker row. */
internal fun stickerStillKey(
    imageStore: ImageStore,
    sticker: StickerEntity,
    preferOriginal: Boolean = false,
): String? {
    // The detail sheet wants the original: it draws the sticker large, and the poster is 256px.
    // WebM is not a still a decoder can read, so an animation keeps its playable file below.
    if (preferOriginal && sticker.storageKey != null && MimeTypes.isImage(sticker.mimeType)) {
        return sticker.storageKey
    }
    return stillFileKey(imageStore.root, sticker.thumbnailKey, sticker.storageKey)
}

/**
 * The file a tile plays when [animate] is on: the animated copy recorded on the row, else a copy just
 * built for it ([builtKey]), else the original when the original is a picture container the image
 * loader can play by itself — a GIF or an animated WebP.
 *
 * An animated import is stored as WebM, and nothing in this app decodes a WebM as an image, so a WebM
 * tile has nothing to play until a copy exists: that is why the two copy keys come before the
 * original, and why the original is only ever the last resort. Paused or selecting ([animate] off)
 * means a still poster, whatever the sticker is.
 *
 * Pure, so the rule is pinned by a unit test instead of by whatever a device happens to display.
 */
internal fun stickerAnimatedKey(
    sticker: StickerEntity,
    animate: Boolean,
    builtKey: String?,
): String? = when {
    !animate || !sticker.isAnimated -> null
    sticker.animatedKey != null -> sticker.animatedKey
    builtKey != null -> builtKey
    else -> sticker.storageKey?.takeIf { MimeTypes.isImage(sticker.mimeType) }
}

/**
 * The request for a sticker's poster. The grid tile and the look-ahead prefetch both build it
 * here, including an explicit memory-cache key, so the prefetch warms exactly the entry the tile
 * then reads instead of decoding the image a second time.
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
        // The size is part of the key: one file is decoded at 256 for a tile and at screen
        // resolution for the detail sheet, and neither entry may answer the other.
        .memoryCacheKey("moemo:still:$decodeMax:$key")
        .build()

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
 * The request for a category avatar's animation.
 *
 * Separate from [categoryAvatarRequest] because the two decode different things from the same file:
 * that one forces the still decoder so the avatar has a poster, and this one wants the registry's
 * animated decoder, which is what makes a GIF move. They also must not share a memory-cache key, or
 * a running animation and a poster would evict each other.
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
 * Sticker artwork. Animations only play while the grid is resting, and only from the downscaled
 * copy the background pass produces; the poster backs the animated layer until it has decoded, so
 * starting playback never blanks the tile.
 *
 * The animated frame is a separate layer rather than a swapped painter/model: while Coil decodes
 * the animation the top layer draws nothing, so the poster underneath stays visible instead of
 * flashing. The poster is the animation's *first* frame, though, so it is hidden the moment the
 * animation is ready: left visible, every transparent pixel would show frame 0 through it.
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

    // An animation is played from the small animated WebP beside the original (see
    // AnimatedDisplayCopies). The row often has no key for it yet — a WebM sticker imported a moment
    // ago, or one the idle sweep has not reached — so the tile asks for the copy itself rather than
    // sitting on its poster until a background pass happens to run.
    var builtKey by remember(sticker.id) { mutableStateOf<String?>(null) }
    LaunchedEffect(sticker.id, animate) {
        if (animate && sticker.isAnimated && sticker.animatedKey == null) {
            builtKey = AnimatedDisplayCopies.ensure(imageStore, sticker)
        }
    }

    // A large surface prefers the original even for an animation: a GIF or animated WebP can be
    // played by the image loader directly, and its copy exists to keep grid tiles small. WebM has
    // no image decoder, so it still goes through the copy.
    val animatedKey = if (
        animate &&
        preferOriginal &&
        sticker.isAnimated &&
        sticker.storageKey != null &&
        MimeTypes.isImage(sticker.mimeType)
    ) {
        sticker.storageKey
    } else {
        stickerAnimatedKey(sticker, animate, builtKey)
    }

    if (animatedKey == null) {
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

    // Reset per playback session: a new key (selecting, or a copy that has just been built) covers
    // its decode gap with the poster again.
    var animatedReady by remember(animatedKey) { mutableStateOf(false) }
    val animatedRequest = remember(animatedKey, imageStore, context) {
        ImageRequest.Builder(context)
            .data(File(imageStore.root, animatedKey))
            .size(decodeMax)
            .precision(Precision.INEXACT)
            // Size in the key for the same reason as the poster above.
            .memoryCacheKey("moemo:anim:$decodeMax:$animatedKey")
            .build()
    }

    Box(modifier) {
        // The poster holds the tile from the first frame until the animation has decoded, so the
        // tile never blanks while Coil loads the GIF.
        if (stillPainter != null) {
            Image(
                painter = stillPainter,
                contentDescription = null,
                contentScale = contentScale,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer { alpha = if (animatedReady) 0f else 1f },
            )
        }
        // Drawn over the poster: transparent until it has loaded, and the poster is hidden the
        // moment it has, so the poster's first frame cannot show through the animation's
        // transparent pixels. Capped to the tile size so a full-size GIF is never decoded at its
        // original resolution.
        AsyncImage(
            model = animatedRequest,
            contentDescription = contentDescription,
            contentScale = contentScale,
            modifier = Modifier.fillMaxSize(),
            onSuccess = { animatedReady = true },
        )
    }
}