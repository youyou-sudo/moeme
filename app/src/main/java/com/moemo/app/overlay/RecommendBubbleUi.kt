package com.moemo.app.overlay

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.moemo.app.AppContainer
import com.moemo.app.data.db.StickerEntity
import com.moemo.app.ui.components.StickerTile
import com.moemo.app.ui.theme.expressiveSpatialSpring
import com.moemo.app.ui.theme.whenMotionEnabled
import kotlin.math.roundToInt

private val CARD_WIDTH = 288.dp
private val CARD_GRID_HEIGHT = 216.dp
private val TAIL_SIZE = 12.dp
private val CARD_GAP = 8.dp
private const val COLUMNS = 4
private const val MAX_RECOMMEND = 8

/**
 * The long-press popup: a speech bubble that points at the floating ball and offers stickers whose
 * text matches whatever the user is currently typing. Tapping a sticker saves it through the same
 * path as tapping an image on the main page; tapping anywhere else dismisses the bubble.
 *
 * It renders inside a full-screen transparent system window, so the card can sit at the ball's real
 * screen coordinates while the empty area around it still catches (and dismisses) outside touches.
 */
@Composable
fun RecommendBubbleContent(
    container: AppContainer,
    state: RecommendBubbleState,
    onDismiss: () -> Unit,
    onPick: (StickerEntity) -> Unit,
    onEnableCapture: () -> Unit,
) {
    val density = LocalDensity.current

    val recommendations by remember(state.query) {
        container.stickers.observeRecommendations(state.query, MAX_RECOMMEND)
    }.collectAsStateWithLifecycle(initialValue = emptyList())

    // The bubble pops in from the edge that touches the ball. The spec is built in composition so
    // the accessibility "remove animations" flag is read there, where it is observable.
    val appear = remember { Animatable(0f) }
    val appearSpec = expressiveSpatialSpring<Float>().whenMotionEnabled()
    LaunchedEffect(state.query) {
        appear.snapTo(0f)
        // A scale, so it takes the M3 expressive spatial spring.
        appear.animateTo(1f, appearSpec)
    }

    // Height is unknown until the card has been measured; once known the card re-centres on the ball.
    var cardHeightPx by remember { mutableFloatStateOf(0f) }

    Box(
        Modifier
            .fillMaxSize()
            // Transparent full-screen layer: a miss dismisses the bubble instead of reaching the app
            // underneath. A tap on the card itself is consumed by the card's own click modifier.
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onDismiss,
            ),
    ) {
        val ballSizePx = state.ballSize
        if (ballSizePx <= 0f) return@Box

        val cardWidthPx = with(density) { CARD_WIDTH.toPx() }
        val gapPx = with(density) { CARD_GAP.toPx() }
        val screenWidth = state.screenWidth.toFloat()
        val screenHeight = state.screenHeight.toFloat()
        val openRight = state.tailOnLeft

        val rawX = if (openRight) {
            state.ballLeft + ballSizePx + gapPx
        } else {
            state.ballLeft - cardWidthPx - gapPx
        }
        val cardX = rawX.coerceIn(gapPx, (screenWidth - cardWidthPx - gapPx).coerceAtLeast(gapPx))

        val desiredY = state.ballTop + ballSizePx / 2f - cardHeightPx / 2f
        val cardY = desiredY.coerceIn(gapPx, (screenHeight - cardHeightPx - gapPx).coerceAtLeast(gapPx))

        val minTailY = with(density) { 20.dp.toPx() }
        val tailCenterY = (state.ballTop + ballSizePx / 2f - cardY)
            .coerceIn(minTailY, (cardHeightPx - minTailY).coerceAtLeast(minTailY))

        Column(
            modifier = Modifier
                .offset { IntOffset(cardX.roundToInt(), cardY.roundToInt()) }
                .width(CARD_WIDTH)
                .graphicsLayer {
                    val progress = appear.value
                    alpha = progress
                    scaleX = 0.85f + 0.15f * progress
                    scaleY = 0.85f + 0.15f * progress
                    transformOrigin = TransformOrigin(
                        pivotFractionX = if (openRight) 0f else 1f,
                        pivotFractionY = 0.5f,
                    )
                }
                // No-op click so taps on the card never fall through to the dismiss layer.
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {},
                )
                .onSizeChanged { cardHeightPx = it.height.toFloat() },
        ) {
            Surface(
                shape = MaterialTheme.shapes.large,
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                shadowElevation = 8.dp,
            ) {
                Column(Modifier.padding(12.dp)) {
                    Text(
                        text = when {
                            !state.captureEnabled -> "未开启输入读取"
                            state.inputMissing -> "没有检测到输入"
                            else -> "推荐表情"
                        },
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(8.dp))
                    if (!state.captureEnabled || recommendations.isEmpty()) {
                        Column {
                            Text(
                                text = when {
                                    !state.captureEnabled -> "长按推荐需要开启「输入读取」权限"
                                    state.inputMissing -> "长按悬浮球前，请先在其他应用里输入文字"
                                    else -> "没有找到合适的表情"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(vertical = 16.dp),
                            )
                            if (!state.captureEnabled) {
                                TextButton(onClick = onEnableCapture) { Text("去开启") }
                            }
                        }
                    } else {
                        LazyVerticalGrid(
                            columns = GridCells.Fixed(COLUMNS),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.height(CARD_GRID_HEIGHT),
                        ) {
                            items(recommendations, key = { it.id }) { sticker ->
                                StickerTile(
                                    sticker = sticker,
                                    imageStore = container.images,
                                    selected = false,
                                    animate = false,
                                    saved = false,
                                    onClick = { onPick(sticker) },
                                    onLongPress = {},
                                )
                            }
                        }
                    }
                }
            }
        }

        // Speech-bubble tail, drawn just outside the card edge facing the ball.
        val tailSizePx = with(density) { TAIL_SIZE.toPx() }
        val tailColor = MaterialTheme.colorScheme.surfaceContainerHigh
        Canvas(
            modifier = Modifier
                .size(TAIL_SIZE)
                .offset {
                    val x = if (openRight) cardX - tailSizePx / 2f else cardX + cardWidthPx - tailSizePx / 2f
                    IntOffset(x.roundToInt(), (cardY + tailCenterY - tailSizePx / 2f).roundToInt())
                },
        ) {
            val path = Path().apply {
                if (openRight) {
                    moveTo(0f, 0f)
                    lineTo(size.width, size.height / 2f)
                    lineTo(0f, size.height)
                } else {
                    moveTo(size.width, 0f)
                    lineTo(0f, size.height / 2f)
                    lineTo(size.width, size.height)
                }
                close()
            }
            drawPath(path, color = tailColor)
        }
    }
}
