package com.moemo.app.ui.components

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.findViewTreeLifecycleOwner
import com.moemo.app.media.WebmPlayback
import java.io.File
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * A stored animated WebM, played in place.
 *
 * The library's animations are WebM, which no image loader here can draw, so the frame loop lives in
 * [WebmPlayback] and this composable is only the surface: it keeps the frame the player last published
 * and draws it, scaled the way [contentScale] asks.
 *
 * The current frame is a plain state read *inside* the draw lambda, so a new frame invalidates one
 * draw pass instead of recomposing the tile — thirty frames a second of a composable whose only
 * content is one image is work worth skipping.
 *
 * Playback stops when the composition leaves the screen (a grid item scrolled away is disposed, which
 * cancels the loop) and when the window is no longer resumed. [animate] false still decodes the first
 * frame: a paused surface needs its picture, and a WebM has no poster file of its own unless the
 * thumbnail pass has run.
 */
@Composable
internal fun WebmSticker(
    file: File,
    animate: Boolean,
    contentDescription: String?,
    contentScale: ContentScale,
    modifier: Modifier = Modifier,
    onFirstFrame: () -> Unit = {},
) {
    val playback = remember(file) { WebmPlayback(file) }
    var frame by remember(file) { mutableStateOf<Bitmap?>(null) }
    val resumed = rememberResumed()
    val currentOnFirstFrame by rememberUpdatedState(onFirstFrame)

    DisposableEffect(playback) {
        onDispose { playback.close() }
    }

    LaunchedEffect(playback, animate, resumed) {
        if (!resumed) return@LaunchedEffect
        var announced = false
        playback.run(looping = animate, singleFrame = !animate) { decoded ->
            withContext(Dispatchers.Main) {
                frame = decoded
                if (!announced) {
                    announced = true
                    currentOnFirstFrame()
                }
            }
        }
    }

    Canvas(
        modifier
            .clipToBounds()
            .semantics {
                if (contentDescription != null) this.contentDescription = contentDescription
            },
    ) {
        val bitmap = frame ?: return@Canvas
        val source = IntSize(bitmap.width, bitmap.height)
        val bounds = IntSize(size.width.roundToInt(), size.height.roundToInt())
        if (bounds.width <= 0 || bounds.height <= 0) return@Canvas
        val scale = contentScale.computeScaleFactor(
            Size(source.width.toFloat(), source.height.toFloat()),
            Size(bounds.width.toFloat(), bounds.height.toFloat()),
        )
        val drawn = IntSize(
            (source.width * scale.scaleX).roundToInt(),
            (source.height * scale.scaleY).roundToInt(),
        )
        drawImage(
            image = bitmap.asImageBitmap(),
            srcOffset = IntOffset.Zero,
            srcSize = source,
            dstOffset = IntOffset((bounds.width - drawn.width) / 2, (bounds.height - drawn.height) / 2),
            dstSize = drawn,
            filterQuality = FilterQuality.Medium,
        )
    }
}

/**
 * Whether the view this composition belongs to is resumed.
 *
 * Decoding is a background loop rather than a drawable animation, so it does not stop by itself when
 * the app goes to the background the way a frame-callback animation does; without this, a library of
 * animations would keep decoding behind another app.
 *
 * A window that was never given a lifecycle owner (the floating window's ComposeView can be one) and
 * one whose owner is still INITIALIZED (a registry nothing drives) both report true: those windows
 * exist only while they are on screen, and treating them as paused would freeze every sticker in the
 * floating window. A real owner that has moved past its first resume reports its own state, so an
 * app in the background pauses.
 */
@Composable
internal fun rememberResumed(): Boolean {
    val view = LocalView.current
    val owner = remember(view) { view.findViewTreeLifecycleOwner() }
    var resumed by remember(owner) { mutableStateOf(owner.isRunning()) }
    DisposableEffect(owner) {
        if (owner == null) return@DisposableEffect onDispose {}
        val observer = LifecycleEventObserver { _, _ -> resumed = owner.isRunning() }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
    return resumed
}

/** See [rememberResumed] for why INITIALIZED counts as running. */
private fun LifecycleOwner?.isRunning(): Boolean {
    val state = this?.lifecycle?.currentState ?: return true
    return state == Lifecycle.State.INITIALIZED || state.isAtLeast(Lifecycle.State.RESUMED)
}
