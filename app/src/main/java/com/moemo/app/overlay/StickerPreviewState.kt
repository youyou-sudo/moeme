package com.moemo.app.overlay

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.moemo.app.data.db.StickerEntity

/**
 * What the long-press preview is showing. Owned by the app container so the preview layer — installed
 * once and hidden again on release — can be re-pointed at a different sticker on every long press,
 * and at every sticker the held finger drags onto.
 *
 * The sticker is not cleared when the layer hides: the content keeps drawing the last one for the
 * frame between "finger lifted" and "window hidden", which is what keeps the release from flashing
 * an empty screen.
 */
class StickerPreviewState {

    var sticker: StickerEntity? by mutableStateOf(null)
}
