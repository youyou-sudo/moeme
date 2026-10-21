package com.moemo.app.overlay

import android.content.Context
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.size.Precision
import com.moemo.app.AppContainer
import com.moemo.app.data.db.StickerEntity
import com.moemo.app.media.ImageStore
import com.moemo.app.media.MimeTypes
import java.io.File

/** The preview takes the width a phone sticker picker gives it: most of it, but not all of it. */
private const val PREVIEW_WIDTH_RATIO = 0.62f

/** ...and never more than this share of the height, so a tall sticker cannot meet the caption row. */
private const val PREVIEW_HEIGHT_RATIO = 0.6f

/** Size used until the window has been measured, so the first frame has something to draw. */
private val PREVIEW_FALLBACK_DP = 240.dp

/**
 * How big the artwork is decoded. A preview is far larger than a tile, so it takes the original
 * rather than the 256px poster; 1024 is enough for any phone's 62%-of-screen preview and bounds what
 * a single long press allocates.
 */
private const val PREVIEW_DECODE_MAX = 1024

/** Enter duration. A peek has to be there before the finger's own long press feels answered. */
private const val PREVIEW_POP_MS = 140

/**
 * The file the preview draws, which is deliberately not the tile's file.
 *
 * A grid tile is happy with the poster ([StickerEntity.thumbnailKey], 256px): it is drawn smaller
 * than that. The preview is drawn several times larger, so it wants [StickerEntity.storageKey] — the
 * full-resolution original — and would look soft if it settled for the poster. The one container
 * that cannot be handed to an image decoder is WebM, so an animation falls back to its playable
 * WebP copy, and only then to the poster.
 */
internal fun previewImageKey(sticker: StickerEntity): String? = when {
    !MimeTypes.isWebm(sticker.mimeType) && sticker.storageKey != null -> sticker.storageKey
    sticker.animatedKey != null -> sticker.animatedKey
    sticker.thumbnailKey != null -> sticker.thumbnailKey
    else -> sticker.storageKey
}

/** The request for the preview artwork, in its own memory-cache entry so it cannot evict posters. */
private fun previewRequest(context: Context, imageStore: ImageStore, key: String): ImageRequest =
    ImageRequest.Builder(context)
        .data(File(imageStore.root, key))
        .size(PREVIEW_DECODE_MAX)
        .precision(Precision.INEXACT)
        .memoryCacheKey("moemo:preview:" + key)
        .build()

/**
 * The long-press preview: the sticker the finger is holding, drawn large in the middle of the screen
 * over whatever is underneath — the same way a chat app enlarges a sticker you press and hold.
 *
 * It lives in a transparent, non-touchable full-screen window of its own (installed by
 * [OverlayService]): the floating window is only as wide as it is, so a preview at this size would
 * be clipped by it, and a layer that cannot take touches is what lets the finger that opened it keep
 * the gesture and close it on release.
 */
@Composable
fun StickerPreviewContent(container: AppContainer, state: StickerPreviewState) {
    val sticker = state.sticker ?: return
    val context = LocalContext.current
    val density = LocalDensity.current
    val containerSize = LocalWindowInfo.current.containerSize

    val side = remember(containerSize, density) {
        if (containerSize.width <= 0 || containerSize.height <= 0) {
            PREVIEW_FALLBACK_DP
        } else {
            with(density) {
                minOf(
                    containerSize.width * PREVIEW_WIDTH_RATIO,
                    containerSize.height * PREVIEW_HEIGHT_RATIO,
                ).toDp()
            }
        }
    }

    val key = remember(
        sticker.id,
        sticker.storageKey,
        sticker.animatedKey,
        sticker.thumbnailKey,
        sticker.mimeType,
    ) {
        previewImageKey(sticker)
    }
    val request = remember(key, container.images, context) {
        key?.let { previewRequest(context, container.images, it) }
    }

    // Every new sticker pops in. The layer itself is only shown while the finger is down, so there is
    // no exit animation to pair with it: the window disappears on release.
    val appear = remember { Animatable(0f) }
    LaunchedEffect(sticker.id) {
        appear.snapTo(0f)
        appear.animateTo(1f, tween(PREVIEW_POP_MS))
    }

    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        if (request != null) {
            AsyncImage(
                model = request,
                contentDescription = null,
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .size(side)
                    .graphicsLayer {
                        alpha = appear.value
                        val scale = 0.92f + 0.08f * appear.value
                        scaleX = scale
                        scaleY = scale
                    },
            )
        }
    }
}
