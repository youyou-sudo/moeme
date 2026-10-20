package com.moemo.app

import android.content.Intent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * moemo 出现在分享面板里 —— 对每一种发送方可能报的类型都是。
 *
 * The manifest accepts every mime type rather than only images, and this test is that decision
 * written down. The share sheet is filled from the type the *sender* declares, and senders disagree
 * about what a picture is: the system gallery declares the image wildcard, while QQ and the like hand
 * files over as application/octet-stream — or text/plain for a shared link, application/pdf for a
 * document. An image-only filter made moemo visible in the gallery and nowhere else, so sharing from
 * QQ was impossible; that is the bug this pins so it cannot come back.
 *
 * Uses the real PackageManager on the device: the resolution rules are exactly what a JVM test would
 * have to fake.
 */
@RunWith(AndroidJUnit4::class)
class ShareTargetTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun aSingleShareResolvesForEverySenderType() {
        val types = listOf(
            "image/*",
            "image/png",
            "image/gif",
            "application/pdf",
            "text/plain",
            "application/octet-stream",
            "*/*",
        )
        for (type in types) {
            assertTrue("moemo is not offered for a $type share", resolves(Intent.ACTION_SEND, type))
        }
    }

    @Test
    fun aBatchShareResolvesForEverySenderType() {
        val types = listOf("image/*", "application/pdf", "application/octet-stream", "*/*")
        for (type in types) {
            assertTrue(
                "moemo is not offered for a $type batch share",
                resolves(Intent.ACTION_SEND_MULTIPLE, type),
            )
        }
    }

    /**
     * Whether PackageManager offers one of moemo's share entry points for this intent.
     *
     * The share sheet entry is the `.ShareTarget` activity-alias (see the manifest: the alias is what
     * gives the sheet a label that says what it does), so matching on `MainActivity` would be
     * wrong — the resolver reports the alias's own component name.
     */
    private fun resolves(action: String, type: String): Boolean {
        val intent = Intent(action).setType(type)
        return context.packageManager
            .queryIntentActivities(intent, 0)
            .any { it.activityInfo?.packageName == context.packageName }
    }
}
