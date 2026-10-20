package com.moemo.app.overlay

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * What the recommendation bubble should show. Owned by the app container so the bubble window —
 * installed once and reused — can be re-pointed on every long-press of the ball.
 */
class RecommendBubbleState {

    /** The input captured when the ball was long-pressed; drives the recommendation query. */
    var query: String by mutableStateOf("")

    /** True when the captured input was empty, i.e. there was nothing to recommend from. */
    var inputMissing: Boolean by mutableStateOf(false)

    /** True when the accessibility input-reading service is on; off means nothing can be captured. */
    var captureEnabled: Boolean by mutableStateOf(true)

    /** Screen-space rect of the ball at long-press time, in pixels; the bubble points at it. */
    var ballLeft: Float by mutableFloatStateOf(0f)
    var ballTop: Float by mutableFloatStateOf(0f)
    var ballSize: Float by mutableFloatStateOf(0f)

    /** True when the ball is in the left half of the screen, so the bubble opens to its right. */
    val tailOnLeft: Boolean get() = ballLeft + ballSize / 2f < screenWidth / 2f

    var screenWidth: Int by mutableIntStateOf(0)
    var screenHeight: Int by mutableIntStateOf(0)
}
