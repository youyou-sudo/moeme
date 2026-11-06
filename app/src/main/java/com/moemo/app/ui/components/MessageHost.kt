package com.moemo.app.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.moemo.app.ui.theme.DURATION_MEDIUM2_MS
import com.moemo.app.ui.theme.DURATION_SHORT4_MS
import com.moemo.app.ui.theme.EmphasizedAccelerateEasing
import com.moemo.app.ui.theme.EmphasizedDecelerateEasing
import com.moemo.app.ui.theme.TOP_LEVEL_ENTER_DELAY_MS
import com.moemo.app.ui.theme.TOP_LEVEL_ENTER_MS
import com.moemo.app.ui.theme.TOP_LEVEL_EXIT_MS
import com.moemo.app.ui.theme.motionTween
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * How a notice reads: a confirmation, a neutral remark, or a failure.
 *
 * The tone is what keeps a failure from looking like a success — a saved sticker and a refused save
 * are both "something happened after a tap", and the colour and the icon are the only things on
 * screen that can tell them apart once the word 失败 is inside a sentence.
 */
enum class MessageKind { SUCCESS, INFO, ERROR }

/**
 * One notice and the tone it speaks in.
 *
 * [actionLabel] and [onAction] go together and are opt-in: a notice that offers a way somewhere
 * ("去设置") fills them in, everything else leaves them null and stays non-interactive, so a tap on
 * an ordinary notice still reaches whatever is beneath the pill.
 */
data class Message(
    val text: String,
    val kind: MessageKind,
    val actionLabel: String? = null,
    val onAction: (() -> Unit)? = null,
)

/**
 * App-wide transient notices — the successor to the toast layer, and no longer a `Snackbar`.
 *
 * It is a **pill, not a snackbar**, because the two components answer different questions. M3's
 * snackbar is a bar: on a compact window it spans the layout's width, stands 48dp tall and sits
 * above the bottom bar, which put it directly over the last row of stickers — the row a thumb is
 * reaching for when it taps 收藏. The reports here are one short clause each ("已收藏", "已归类"),
 * so a bar spends most of its area on nothing and covers content it has no business covering.
 *
 * The pill is [NOTICE_MAX_WIDTH_DP] at most and wraps its text, so a confirmation is roughly a
 * third of the width it used to be, and at 38dp tall it covers neither the corner action below it
 * nor a whole row of stickers. The visual language is the floating window's own notice pill, so the
 * app says things the same way wherever it says them.
 *
 * A new notice **replaces** the one on screen instead of queueing behind it. M3 allows only one
 * snackbar at a time, and `SnackbarHostState.showSnackbar` suspends until the current one is
 * dismissed, which turned a burst of taps — favorite five stickers — into twenty seconds of
 * notices taken one after another. Replacing keeps the total dwell at one notice long no matter
 * how fast the user taps.
 */
class MessageHost(private val scope: CoroutineScope) {
    /** The notice on screen; kept after it hides so the exit animation still has content. */
    var current: Message? by mutableStateOf(null)
        private set

    /** Whether the pill is out. The host animates out on false rather than removing the content. */
    var visible: Boolean by mutableStateOf(false)
        private set

    /**
     * How many notices have been shown. Two identical notices are still two events, and a swap
     * animation keyed on the message alone would treat the second one as a no-op.
     */
    var sequence: Long by mutableStateOf(0L)
        private set

    private var timer: Job? = null

    /** Hides the pill immediately — used when the user taps its action, before the action runs. */
    fun dismiss() {
        timer?.cancel()
        visible = false
    }

    fun show(message: Message) {
        current = message
        sequence += 1
        visible = true
        timer?.cancel()
        timer = scope.launch {
            delay(MESSAGE_VISIBLE_MS)
            visible = false
        }
    }
}

val LocalMessages = staticCompositionLocalOf<MessageHost> {
    error("MessageHost is not available outside AppRoot")
}

/**
 * Draws the host's current notice.
 *
 * Placed in the [androidx.compose.material3.Scaffold]'s `snackbarHost` slot, which is what puts it
 * above the bottom bar and centres it: the slot is measured loosely and placed on top of the bar, so
 * the pill keeps its own width instead of being stretched like the snackbar was.
 */
@Composable
fun MessagePillHost(host: MessageHost) {
    // The swap specs are built here, not inside transitionSpec: motionTween reads the reduced-motion
    // flag, so it is a @Composable call and cannot be made from a transition lambda.
    val swapEnter = motionTween<Float>(
        durationMillis = TOP_LEVEL_ENTER_MS,
        delayMillis = TOP_LEVEL_ENTER_DELAY_MS,
        easing = EmphasizedDecelerateEasing,
    )
    val swapExit = motionTween<Float>(
        durationMillis = TOP_LEVEL_EXIT_MS,
        easing = EmphasizedAccelerateEasing,
    )
    AnimatedVisibility(
        visible = host.visible,
        enter = fadeIn(
            motionTween<Float>(
                durationMillis = DURATION_SHORT4_MS,
                easing = EmphasizedDecelerateEasing,
            ),
        ) + slideInVertically(
            motionTween(durationMillis = DURATION_MEDIUM2_MS, easing = EmphasizedDecelerateEasing),
        ) { height -> height / 2 },
        exit = fadeOut(
            motionTween<Float>(
                durationMillis = DURATION_SHORT4_MS,
                easing = EmphasizedAccelerateEasing,
            ),
        ) + slideOutVertically(
            motionTween(durationMillis = DURATION_SHORT4_MS, easing = EmphasizedAccelerateEasing),
        ) { height -> height / 2 },
    ) {
        // A burst of notices replaces the pill several times in a row — favourite five stickers and
        // the text changes five times with no visual cue. The leaving notice now clears first
        // (TOP_LEVEL_EXIT_MS) and the arriving one waits exactly that long before it fades in, so
        // the change reads as "that was the old notice, this is a new one".
        AnimatedContent(
            // The content is also nulled while the pill is out, so a notice that arrives after the
            // previous one has been dismissed cannot flash the stale text while the pill slides in:
            // with a null initial state there is nothing to fade out, and only the pill animates.
            targetState = if (host.visible) host.current?.let { Notice(it, host.sequence) } else null,
            transitionSpec = {
                if (initialState == null) {
                    EnterTransition.None togetherWith ExitTransition.None
                } else {
                    fadeIn(swapEnter) togetherWith fadeOut(swapExit) using SizeTransform(clip = false)
                }
            },
            modifier = Modifier.padding(
                start = 16.dp,
                end = 16.dp,
                // Above the corner action rather than beside it. Every screen that shows a
                // notice also puts an extended FAB in its bottom-trailing corner, and a pill
                // wide enough to hold a sentence cannot be centred without running into it:
                // in front of the FAB would hide the message's own tail, behind it would hide
                // the button. M3's rule is the third option — the notice goes above the FAB.
                bottom = CORNER_ACTION_BAND_DP + NOTICE_GAP_DP,
            ),
            contentAlignment = Alignment.BottomCenter,
            label = "notice-swap",
        ) { notice ->
            notice?.let {
                MessagePill(
                    message = it.message,
                    onAction = {
                        host.dismiss()
                        it.message.onAction?.invoke()
                    },
                )
            }
        }
    }
}

/**
 * A notice plus the ordinal of the `show()` that produced it.
 *
 * The ordinal is what makes an identical second notice animate: [Message] equality alone would make
 * `AnimatedContent` treat 「已收藏」 twice as one unchanged state.
 */
private data class Notice(val message: Message, val sequence: Long)

/**
 * The notice itself: one line of text, an icon and a tone, on a full-corner pill.
 *
 * It has no click target of its own, which is the point: taps inside its bounds reach the sticker
 * underneath it, so a notice that happens to sit over the grid never makes a tile untappable. The
 * one exception is a notice that offers somewhere to go — only its trailing action word is a target,
 * so the rest of the pill still passes taps through.
 */
@Composable
private fun MessagePill(
    message: Message,
    onAction: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val container: Color
    val content: Color
    val icon: ImageVector
    when (message.kind) {
        MessageKind.SUCCESS -> {
            container = MaterialTheme.colorScheme.primaryContainer
            content = MaterialTheme.colorScheme.onPrimaryContainer
            icon = Icons.Filled.CheckCircle
        }

        MessageKind.INFO -> {
            container = MaterialTheme.colorScheme.secondaryContainer
            content = MaterialTheme.colorScheme.onSecondaryContainer
            icon = Icons.Outlined.Info
        }

        MessageKind.ERROR -> {
            container = MaterialTheme.colorScheme.errorContainer
            content = MaterialTheme.colorScheme.onErrorContainer
            icon = Icons.Filled.Warning
        }
    }

    Surface(
        // Polite rather than assertive: a confirmation must not interrupt what the screen reader is
        // already saying, but a failure still needs to be announced.
        modifier = modifier
            .widthIn(max = NOTICE_MAX_WIDTH_DP)
            .semantics { liveRegion = LiveRegionMode.Polite },
        shape = RoundedCornerShape(50),
        color = container,
        contentColor = content,
        tonalElevation = 3.dp,
        shadowElevation = 6.dp,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
            Text(
                text = message.text,
                // Two lines, not one: an import report can name a folder or a skipped count, and an
                // ellipsis there would hide the number the notice exists to deliver.
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Medium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            val actionLabel = message.actionLabel
            if (actionLabel != null && message.onAction != null) {
                Text(
                    text = actionLabel,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                    color = content,
                    modifier = Modifier
                        .padding(start = 2.dp)
                        // Only this word is a target; the rest of the pill still lets taps through.
                        .clickable(role = Role.Button, onClick = onAction),
                )
            }
        }
    }
}

/** How long a notice stays before it slides away. M3's short snackbar duration, unchanged. */
private const val MESSAGE_VISIBLE_MS = 4000L

/** Air between the pill and what sits under it, so it reads as floating rather than attached. */
private val NOTICE_GAP_DP = 8.dp

/**
 * The band the bottom-trailing corner action occupies: an extended FAB (56dp) sitting 16dp off the
 * content edge, as 首页 / 分类 / 分类详情 all place theirs.
 */
private val CORNER_ACTION_BAND_DP = 72.dp

/**
 * The widest a notice may grow. Narrower than a compact window (and wide enough for the import
 * report), so a notice never becomes the full-width bar this replaced.
 */
private val NOTICE_MAX_WIDTH_DP = 280.dp

// I have nothing but my burger and I want nothing more
