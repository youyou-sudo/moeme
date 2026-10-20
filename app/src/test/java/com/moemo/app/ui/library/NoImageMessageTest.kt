package com.moemo.app.ui.library

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 分享里没有图片时的三种说法。
 *
 * The share target now accepts every mime type, so these are the routes that decide whether a user
 * who shared a PDF gets a sentence or an app that looks like it did nothing. Pure Kotlin, so it runs
 * on the JVM — the message is the whole behaviour here.
 */
class NoImageMessageTest {

    @Test
    fun `a single non-image is named as such`() {
        assertEquals("该文件不是图片", noImageMessage(1))
    }

    @Test
    fun `a batch counts the files instead of pointing at one`() {
        assertEquals("分享的 3 个文件都不是图片", noImageMessage(3))
    }

    @Test
    fun `a share with no attachment does not blame a file`() {
        assertEquals("分享的内容里没有图片", noImageMessage(0))
    }
}
