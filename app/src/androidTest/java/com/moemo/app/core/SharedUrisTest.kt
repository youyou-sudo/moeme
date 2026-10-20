package com.moemo.app.core

import android.content.ClipData
import android.content.Intent
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * What a share intent actually carries, read the way senders really pack it.
 *
 * The three shapes exercised below are the ones in the wild: one file in `EXTRA_STREAM`, a list of
 * them under the multiple action, and the same payload as `ClipData` (which is what `IntentBuilder`
 * produces and therefore most of Android 13+). The list shape under the *single* action is not a
 * mistake in the test — senders ship it, and dropping those shares is the failure this guards.
 *
 * A real `Intent` on a real device rather than a JVM test: reading the extras is all parcelables and
 * `ClipData`, and the `android.jar` stubs used by JVM tests throw on every one of those calls.
 */
@RunWith(AndroidJUnit4::class)
class SharedUrisTest {

    private val one: Uri = Uri.parse("content://media/external/images/media/1")
    private val two: Uri = Uri.parse("content://media/external/images/media/2")

    @Test
    fun singleShareIsTheStreamExtra() {
        val intent = Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, one)
        assertEquals(listOf(one), sharedUris(intent))
    }

    @Test
    fun multiShareKeepsTheSenderOrder() {
        val intent = Intent(Intent.ACTION_SEND_MULTIPLE)
            .putParcelableArrayListExtra(Intent.EXTRA_STREAM, arrayListOf(one, two))
        assertEquals(listOf(one, two), sharedUris(intent))
    }

    @Test
    fun aRepeatedFileIsListedOnce() {
        val intent = Intent(Intent.ACTION_SEND_MULTIPLE)
            .putParcelableArrayListExtra(Intent.EXTRA_STREAM, arrayListOf(one, two, one))
        assertEquals(listOf(one, two), sharedUris(intent))
    }

    @Test
    fun clipDataIsReadAsWell() {
        val intent = Intent(Intent.ACTION_SEND)
        intent.clipData = ClipData.newRawUri("share", one).apply { addItem(ClipData.Item(two)) }
        assertEquals(listOf(one, two), sharedUris(intent))
    }

    @Test
    fun theListShapeUnderTheSingleActionIsStillRead() {
        val intent = Intent(Intent.ACTION_SEND)
            .putParcelableArrayListExtra(Intent.EXTRA_STREAM, arrayListOf(one))
        assertEquals(listOf(one), sharedUris(intent))
    }

    @Test
    fun otherActionsAndNoIntentCarryNothing() {
        assertEquals(emptyList<Uri>(), sharedUris(Intent(Intent.ACTION_MAIN)))
        assertEquals(emptyList<Uri>(), sharedUris(null))
    }

    @Test
    fun aShareWithNoAttachmentCarriesNothing() {
        assertEquals(emptyList<Uri>(), sharedUris(Intent(Intent.ACTION_SEND).setType("image/png")))
    }

    /**
     * The hand-off itself: two shares offered before anything is listening must both survive, in
     * order, and each be delivered once. A `StateFlow` would have dropped or merged them here — which
     * is why [ShareIntake] queues instead.
     */
    @Test
    fun intakeDeliversEveryShareOnceInOrder() = runTest {
        val intake = ShareIntake()
        intake.offer(listOf(one))
        intake.offer(listOf(two))

        assertEquals(listOf(one), intake.shared.first())
        assertEquals(listOf(two), intake.shared.first())
    }

    /**
     * An empty share is an event, not a no-op: a text-only share (a link handed over from a chat app)
     * is one the user can now pick moemo for, and it reaches the screen that answers 该文件不是图片
     * through exactly this path. Dropping it here would leave the app looking like it ignored the
     * share entirely.
     */
    @Test
    fun anEmptyShareIsDeliveredToo() = runTest {
        val intake = ShareIntake()
        intake.offer(emptyList())
        assertEquals(emptyList<Uri>(), intake.shared.first())
    }

    /**
     * "Not a share at all" and "a share with nothing in it" both produce an empty uri list, so the
     * distinction lives in [isShare]: the launcher's intent has to be ignored quietly while the empty
     * share has to be answered.
     */
    @Test
    fun onlyShareActionsCountAsShares() {
        assertTrue(isShare(Intent(Intent.ACTION_SEND)))
        assertTrue(isShare(Intent(Intent.ACTION_SEND_MULTIPLE)))
        assertFalse(isShare(Intent(Intent.ACTION_MAIN)))
        assertFalse(isShare(null))
    }
}
