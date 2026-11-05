package com.moemo.app.overlay

/**
 * 悬浮球的圆角，单位 dp。
 *
 * [cornerPercent] 是球半径的百分比：0 是直角，100 是正圆（半径正好是半个球边长）。因为存的是
 * 比例而不是固定的 dp，同一个值在任何尺寸下形状都相同——在最小的球上拖出来的圆形，把球放大
 * 之后仍然是圆形。
 */
internal fun ballCornerRadiusDp(ballSizeDp: Float, cornerPercent: Float): Float =
    ballSizeDp * cornerPercent.coerceIn(0f, 100f) / 200f

// I have nothing but my burger and I want nothing more
