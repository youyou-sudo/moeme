package com.moemo.app.ui.nav

import androidx.compose.runtime.MonotonicFrameClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What a return does when something else takes over the layer, as the state machine that owns it.
 *
 * The rule these tests pin is the one the shell cannot afford to get wrong: a return ends by
 * popping the screen it is playing out, and a pop takes whatever is on top of the stack. A menu row
 * tapped while the page above it is still on its way back out therefore has to *call the return
 * off* — left running, it pops the entry that tap just pushed and leaves the layer parked in its
 * revealed position with a covering destination still current. The shell then believes the tabs are
 * covered while the page that would justify it is not drawn at all: the bottom bar is gone, every
 * grid is inert, and every menu row pushes a page nobody can see. That is the reported "所有菜单列表
 * 无法点击", and it is a dead end — not even the back gesture can leave it, because the layer
 * reports itself revealed.
 *
 * The animation itself is not the subject, so it is driven by hand: [TestFrameClock] hands out one
 * frame per [drive], which is what lets the tests stop in the middle of a return instead of racing
 * a real clock.
 */
class DetailMotionReturnTest {

    /**
     * A frame clock the test hands frames to, one [drive] at a time.
     *
     * Every suspension inside an animation waits here, so a test decides exactly when the motion is
     * allowed to move — which is the only way to ask "what happens if a navigation arrives *now*".
     */
    private class TestFrameClock : MonotonicFrameClock {
        private var timeNanos = 0L
        private val frames = Channel<Unit>(Channel.UNLIMITED)

        override suspend fun <R> withFrameNanos(onFrame: (Long) -> R): R {
            frames.receive()
            timeNanos += FRAME_NANOS
            return onFrame(timeNanos)
        }

        fun frame() {
            frames.trySend(Unit)
        }
    }

    private companion object {
        const val FRAME_NANOS = 16_000_000L

        /** Long enough for the longest animation the layer runs to have finished. */
        const val ENOUGH_FRAMES = 60
    }

    private suspend fun drive(clock: TestFrameClock, frames: Int = ENOUGH_FRAMES) {
        repeat(frames) {
            clock.frame()
            yield()
        }
    }

    /**
     * A row tapped while the page is leaving must not have its page popped from under it.
     *
     * This is the reported failure: 进入子页面 → 返回 → 动画没完成时再点菜单. The back arrow starts
     * the same return the system's gesture does, so either way of leaving is covered here; the tap
     * has to win, and the layer has to end up covering the screen that is still on the stack
     * instead of claiming the tabs are back.
     */
    @Test(timeout = 10_000)
    fun `a navigation during the return calls the pop off`() = runBlocking {
        val clock = TestFrameClock()
        var pops = 0
        val motion = DetailMotion(CoroutineScope(coroutineContext + clock)) { pops++ }
        motion.reset(detailPushed = true)

        motion.requestBack()
        drive(clock, frames = 3)
        assertTrue("the return should be part way out", motion.offset.floatValue > 0f)

        motion.cancelReturn()
        drive(clock)

        assertEquals("the return popped the page the tap pushed", 0, pops)
        assertEquals(0f, motion.offset.floatValue, 0.001f)
        assertEquals(1f, motion.alpha.floatValue, 0.001f)
        assertEquals(0f, motion.reveal.floatValue, 0.001f)
    }

    /**
     * The same hold for a gesture that is still under the finger.
     *
     * A predictive back drag owns the layer until it is released; a tap that navigates mid-drag is
     * the tap winning, so the drag's own commit must not pop anything afterwards.
     */
    @Test(timeout = 10_000)
    fun `a navigation while the gesture is dragged calls the pop off too`() = runBlocking {
        val clock = TestFrameClock()
        var pops = 0
        val motion = DetailMotion(CoroutineScope(coroutineContext + clock)) { pops++ }
        motion.reset(detailPushed = true)

        motion.gestureStarted()
        motion.gestureProgressed(0.5f)
        assertEquals("the page should follow the finger", 0.5f, motion.offset.floatValue, 0.01f)

        motion.cancelReturn()
        // The system still reports the release it saw; it must not undo the call-off.
        motion.gestureCommitted()
        drive(clock)

        assertEquals(0, pops)
        // Back over the tabs, not revealed: the shell stays covered by the page that is still on
        // the stack, and that is exactly what the tap asked for.
        assertEquals(0f, motion.offset.floatValue, 0.001f)
        assertEquals(1f, motion.alpha.floatValue, 0.001f)
        assertEquals(0f, motion.reveal.floatValue, 0.001f)
    }

    /**
     * A return nothing interrupts still leaves and still pops — the fix must not turn backing out
     * into a no-op.
     */
    @Test(timeout = 10_000)
    fun `a return nothing interrupts still pops`() = runBlocking {
        val clock = TestFrameClock()
        var pops = 0
        val motion = DetailMotion(CoroutineScope(coroutineContext + clock)) { pops++ }
        motion.reset(detailPushed = true)

        motion.requestBack()
        drive(clock)

        assertEquals(1, pops)
        assertEquals(1f, motion.offset.floatValue, 0.001f)
        assertEquals(0f, motion.alpha.floatValue, 0.001f)
        assertEquals(1f, motion.reveal.floatValue, 0.001f)
    }
}

// I have nothing but my burger and I want nothing more
