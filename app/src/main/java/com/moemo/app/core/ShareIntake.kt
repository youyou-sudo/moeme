package com.moemo.app.core

import android.content.Intent
import android.net.Uri
import android.os.Build
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow

/**
 * Files another app shared into moemo, waiting for the library to pick them up.
 *
 * Owned by [com.moemo.app.AppContainer] rather than by the activity, because the two ends of the
 * hand-off sit in different places: a share is *delivered* to the activity (onCreate for the one that
 * starts the process, onNewIntent for every later one), but *importing* it needs the import engine,
 * the message host and the library screen — none of which exists yet when the intent that launched
 * the app is first read. Parking the payload here bridges that gap: the intent is read the moment it
 * arrives, and the screen composed a moment later is the one that drains it.
 *
 * A channel rather than a `StateFlow` because a share is a one-off event that must be acted on exactly
 * once. A latest-value state would either replay a share the screen has already imported (every time
 * a collector is recreated) or fold two shares that arrived before the first was read into one.
 */
class ShareIntake {

    private val queued = Channel<List<Uri>>(Channel.UNLIMITED)

    /** Shared files in arrival order, each one delivered to the single collector. */
    val shared: Flow<List<Uri>> = queued.receiveAsFlow()

    /**
     * Queues one share. An *empty* list is queued too, and that is not an oversight: a share can
     * legitimately carry nothing but text (a chat app's 分享 to a link), and the user who picked
     * moemo in that sheet still deserves an answer rather than an app that opens onto a library and
     * says nothing. Callers screen out non-share intents with [isShare] first, so "empty" here always
     * means "a share with no file", never "the launcher started the app".
     */
    fun offer(uris: List<Uri>) {
        queued.trySend(uris)
    }
}

/**
 * Whether this intent is another app's share, whatever it happens to carry.
 *
 * Separate from [sharedUris] because "not a share at all" and "a share with no files" both read as an
 * empty uri list, and the two must behave differently: the launcher's intent has to be ignored
 * silently, while an empty share has to be answered. See [ShareIntake.offer].
 */
fun isShare(intent: Intent?): Boolean =
    intent?.action == Intent.ACTION_SEND || intent?.action == Intent.ACTION_SEND_MULTIPLE

/**
 * The files a share intent carries, in the order the sender listed them and without repeats.
 *
 * `ACTION_SEND` packs one file into `EXTRA_STREAM` as a `Uri` and `ACTION_SEND_MULTIPLE` packs a
 * list, while anything built on `IntentBuilder` — which is most senders on Android 13 and later —
 * may put the payload in [Intent.getClipData] instead. All three are therefore read, and the two
 * shapes of the extra are both tried regardless of which action arrived: apps do send the list shape
 * under the single action, and a share sheet that silently imports nothing is a worse failure than
 * one extra read. An intent that is not a share of these two actions answers with an empty list, and
 * so does a share that carries no file — [isShare] is what tells the two apart.
 */
fun sharedUris(intent: Intent?): List<Uri> {
    val share = intent?.takeIf(::isShare) ?: return emptyList()

    val uris = mutableListOf<Uri>()
    uris += share.streamExtras()
    share.clipData?.let { clip ->
        for (index in 0 until clip.itemCount) clip.getItemAt(index).uri?.let(uris::add)
    }
    return uris.distinct()
}

/**
 * `EXTRA_STREAM` in whichever of its two parcelable shapes the sender used.
 *
 * The reads are wrapped in `runCatching` on purpose: on API 33 a typed `getParcelableExtra` for a
 * class the extra does not actually hold throws instead of returning null (that platform bug is the
 * reason androidx's own `IntentCompat` special-cases API 34), and "this shape is not present" is
 * exactly what a failed read means here.
 */
private fun Intent.streamExtras(): List<Uri> {
    val single = runCatching { singleStream() }.getOrNull()
    if (single != null) return listOf(single)
    return runCatching { listStream() }.getOrDefault(emptyList())
}

private fun Intent.singleStream(): Uri? =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
    } else {
        @Suppress("DEPRECATION")
        getParcelableExtra<Uri>(Intent.EXTRA_STREAM)
    }

private fun Intent.listStream(): List<Uri> =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
    } else {
        @Suppress("DEPRECATION")
        getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM).orEmpty()
    }
