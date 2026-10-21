package com.moemo.app.overlay

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.moemo.app.data.db.StickerEntity

/**
 * What the long-press preview is showing, and whether it is on its way in or out. Owned by the app
 * container so the preview layer — installed once and hidden again after every peek — can be
 * re-pointed at a different sticker on every long press, and at every sticker the held finger drags
 * onto.
 *
 * [visible] drives the layer's own animation: the content fades and scales in when it flips true,
 * and fades out (telling the service to hide the window once it has) when it flips false. The
 * sticker is not cleared on the way out, so the exit animation still has something to draw.
 */
class StickerPreviewState {

    var sticker: StickerEntity? by mutableStateOf(null)

    var visible: Boolean by mutableStateOf(false)
}
