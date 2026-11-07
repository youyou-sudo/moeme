package com.moemo.app.overlay

import android.content.Context
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import coil3.compose.rememberAsyncImagePainter
import coil3.request.ImageRequest
import coil3.size.Precision
import com.moemo.app.AppContainer
import com.moemo.app.data.db.StickerEntity
import com.moemo.app.media.ImageStore
import com.moemo.app.media.MimeTypes
import com.moemo.app.ui.components.WebmSticker
import com.moemo.app.ui.components.stickerStillKey
import com.moemo.app.ui.components.stickerFileVersion
import com.moemo.app.ui.components.stickerStillRequest
import com.moemo.app.ui.theme.DURATION_SHORT4_MS
import com.moemo.app.ui.theme.EmphasizedAccelerateEasing
import com.moemo.app.ui.theme.MotionSpeed
import com.moemo.app.ui.theme.effects
import com.moemo.app.ui.theme.motionTween
import com.moemo.app.ui.theme.spatial
import java.io.File
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

/** The preview takes the width a phone sticker picker gives it: most of it, but not all of it. */
private const val PREVIEW_WIDTH_RATIO = 0.62f

/** ...and never more than this share of the height, so a tall sticker cannot meet the caption row. */
private const val PREVIEW_HEIGHT_RATIO = 0.6f

/** Size used until the window has been measured, so the first frame has something to draw. */
private val PREVIEW_FALLBACK_DP = 240.dp

/**
 * How dark the app behind the peek goes. The scrim is what separates the sticker from the other
 * app's content; the sticker itself is then drawn at full opacity on top of it.
 */
private const val PREVIEW_SCRIM_ALPHA = 0.5f

/** Where the artwork starts growing from and shrinks back to, so the peek reads as a pop. */
private const val PREVIEW_SCALE_FROM = 0.9f

/**
 * How big the artwork is decoded. A preview is far larger than a tile, so it takes the original
 * rather than the 256px poster; 1024 is enough for any phone's 62%-of-screen preview and bounds what
 * a single long press allocates.
 */
private const val PREVIEW_DECODE_MAX = 1024

/**
 * The picture the preview draws, which is deliberately not the tile's file.
 *
 * A grid tile is happy with the poster ([StickerEntity.thumbnailKey], 256px): it is drawn smaller
 * than that. The preview is drawn several times larger, so it wants [StickerEntity.storageKey] — the
 * full-resolution original — and would look soft if it settled for the poster. A GIF or animated
 * WebP is therefore the stored file itself; a WebM is not an image at all, so it is decoded by the
 * preview's own player ([WebmSticker]) and this key only names the poster that stands in until the
 * first frame is ready.
 */
internal fun previewImageKey(sticker: StickerEntity): String? = when {
    !MimeTypes.isWebm(sticker.mimeType) && sticker.storageKey != null -> sticker.storageKey
    sticker.thumbnailKey != null -> sticker.thumbnailKey
    else -> null
}

/** The request for the preview artwork, in its own memory-cache entry so it cannot evict posters. */
private fun previewRequest(context: Context, imageStore: ImageStore, key: String): ImageRequest =
    ImageRequest.Builder(context)
        .data(File(imageStore.root, key))
        .size(PREVIEW_DECODE_MAX)
        .precision(Precision.INEXACT)
        .memoryCacheKey("moemo:preview:" + key + ":" + stickerFileVersion(imageStore, key))
        .build()

/**
 * The long-press preview: the sticker the finger is holding, drawn large in the middle of the screen
 * over whatever is underneath — the way a chat app enlarges a sticker you press and hold.
 *
 * The preview itself stays put: dragging the held finger does not move it, it *re-points* it at the
 * sticker under the finger (the container state changes, the artwork swaps to the new sticker, which
 * appears without animating again). The backdrop is black at half opacity, and the sticker is drawn
 * on top of it at full opacity.
 *
 * Opening and closing animate the way a chat app's preview does: the scrim fades in while the artwork
 * pops up from [PREVIEW_SCALE_FROM] to full size under a spatial spring, and both fade out together
 * when the finger lifts — the window is only hidden once that exit has played, which is what lets
 * the peek leave instead of vanishing.
 *
 * It lives in a transparent, touchable (but gesture-less) full-screen window of its own, installed
 * by [OverlayService] — see there for why it cannot be display-only.
 */
@Composable
fun StickerPreviewContent(
    container: AppContainer,
    state: StickerPreviewState,
    onExitFinished: () -> Unit,
) {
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
        sticker.thumbnailKey,
        sticker.mimeType,
    ) {
        previewImageKey(sticker)
    }
    val request = remember(key, container.images, context) {
        key?.let { previewRequest(context, container.images, it) }
    }

    // While the original decodes, the tile's own poster stands in for it. It is already in the image
    // loader's memory (the tile the finger is on is on screen), so a drag across the grid swaps
    // pictures without a blank frame between them.
    val posterKey = remember(sticker.id, sticker.thumbnailKey, sticker.storageKey, container.images) {
        stickerStillKey(container.images, sticker)
    }
    val poster = posterKey?.let {
        rememberAsyncImagePainter(stickerStillRequest(context, container.images, it))
    }
    // A WebM is not a picture any image loader here can open, so the preview plays the stored file
    // itself, exactly like the tile the finger came from.
    val webmFile = remember(sticker.id, sticker.storageKey, sticker.mimeType, sticker.isAnimated, container.images) {
        if (sticker.isAnimated && MimeTypes.isWebm(sticker.mimeType)) {
            sticker.storageKey?.let { container.images.file(it) }
        } else {
            null
        }
    }

    // One value for the dim, one for the artwork: the scrim only fades, the sticker fades *and*
    // scales, and the two share the enter/exit so the peek reads as one object arriving.
    val fade = remember { Animatable(0f) }
    val scale = remember { Animatable(PREVIEW_SCALE_FROM) }
    var hasShown by remember { mutableStateOf(false) }

    val enterFade = effects<Float>(MotionSpeed.Fast)
    // Fast, not the default spatial spring: a peek is a tooltip that has to be there while the
    // finger is still down, not a screen settling into place.
    val enterScale = spatial<Float>(MotionSpeed.Fast)
    val exitSpec = motionTween<Float>(DURATION_SHORT4_MS, easing = EmphasizedAccelerateEasing)

    val visible = state.visible
    LaunchedEffect(visible) {
        if (visible) {
            hasShown = true
            coroutineScope {
                launch { fade.animateTo(1f, enterFade) }
                launch { scale.animateTo(1f, enterScale) }
            }
        } else if (hasShown) {
            // The service hides the window when this finishes, so the peek leaves instead of
            // blinking out. A peek that starts mid-exit cancels this effect, which is fine: the
            // enter animation picks up from wherever the values are.
            coroutineScope {
                launch { fade.animateTo(0f, exitSpec) }
                launch { scale.animateTo(PREVIEW_SCALE_FROM, exitSpec) }
            }
            onExitFinished()
        }
    }

    Box(Modifier.fillMaxSize()) {
        // Translucent black over the whole screen: the app underneath is still readable, but it is
        // no longer competing with the artwork for attention.
        Box(
            Modifier
                .fillMaxSize()
                // The layer must wrap the background: modifiers earlier in the chain draw outside
                // it, so `.background(...).graphicsLayer {...}` would leave the black at full
                // opacity and never fade.
                .graphicsLayer { alpha = PREVIEW_SCRIM_ALPHA * fade.value }
                .background(Color.Black),
        )
        if (webmFile != null) {
            var frameReady by remember(webmFile) { mutableStateOf(false) }
            Box(
                Modifier
                    .align(Alignment.Center)
                    .size(side)
                    .graphicsLayer {
                        alpha = fade.value
                        scaleX = scale.value
                        scaleY = scale.value
                    },
            ) {
                // The poster holds the peek until the first frame is decoded, so a long press never
                // opens on an empty square.
                if (poster != null) {
                    Image(
                        painter = poster,
                        contentDescription = null,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer { alpha = if (frameReady) 0f else 1f },
                    )
                }
                // Playback follows the peek's own visibility: while the window is hidden there is
                // nothing to animate, and the still frame is all the exit transition needs.
                WebmSticker(
                    file = webmFile,
                    animate = state.visible,
                    contentDescription = null,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize(),
                    onFirstFrame = { frameReady = true },
                )
            }
        } else if (request != null) {
            AsyncImage(
                model = request,
                contentDescription = null,
                contentScale = ContentScale.Fit,
                placeholder = poster,
                modifier = Modifier
                    .align(Alignment.Center)
                    .size(side)
                    // Read in the draw phase: the peek's in/out only moves and fades the layer, it
                    // never recomposes the artwork.
                    .graphicsLayer {
                        alpha = fade.value
                        scaleX = scale.value
                        scaleY = scale.value
                    },
            )
        }
    }
}
