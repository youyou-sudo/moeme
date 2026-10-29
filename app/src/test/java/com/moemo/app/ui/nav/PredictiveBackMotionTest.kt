package com.moemo.app.ui.nav

import com.moemo.app.ui.theme.EmphasizedDecelerateEasing
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/**
 * 返回动效 — the shell's half of the transition, as arithmetic.
 *
 * The detail layer is the shell's to move now: the NavHost swaps its content and this maths places
 * the page, the tab layer, the bar and the rail on the same frame. The numbers here are what make
 * that possible without a device — how far the page travels, where it ends up, and how long the
 * rest of a return takes.
 *
 * The property that matters in each case is the same one: the return is the push's counterpart —
 * the same full-width travel, the same duration, the same fast-then-slow shape — and it is that
 * whichever way the return was asked for. A settled return, a return that interrupts a push, and
 * the arrow button all leave to the right, and the tab layer always comes back from the left.
 */
class PredictiveBackMotionTest {

    /** The layer at rest, covering the tabs: the page in place, opaque, the shell hidden. */
    private val covered = DetailVisuals(offset = 0f, alpha = 1f, reveal = 0f)

    /** The layer after a push that has not finished: the page still coming in, the shell still going. */
    private val midPush = DetailVisuals(offset = 0.25f, alpha = 0.5f, reveal = 0.6f)

    /**
     * While a detail covers the tabs, the layer sits pushed aside by the same third of the screen
     * the detail layer gives up — so the pair reads as one movement rather than two.
     */
    @Test
    fun `a covered layer is pushed aside by the shared-axis distance`() {
        val displaced = tabLayerOffsetFraction(reveal = 0f)
        assertEquals(-1f / SHARED_AXIS_EXIT_DIVISOR, displaced, 0.001f)
    }

    /**
     * The layer is displaced to the left while it is covered, and comes back from the left — the
     * direction the page above it leaves in.
     *
     * It used to be mirrored by the gesture's swipe edge, which put the layer on the right for a
     * right-edge return and made it jump across the moment such a gesture started, because a push
     * always leaves it on the left. The edge no longer decides anything, and this is the test that
     * pins the one direction down: the arrow button, a gesture that interrupts an animation and a
     * gesture that starts once the animation has finished all show the same move.
     */
    @Test
    fun `the layer always comes back from the same side`() {
        assertTrue(tabLayerOffsetFraction(0f) < 0f)
    }

    /**
     * The return's end state is the layer's resting place: nothing left of the travel.
     */
    @Test
    fun `the layer is in place once the return is over`() {
        assertEquals(0f, tabLayerOffsetFraction(1f), 0.001f)
    }

    /**
     * The layer follows the page's visible exit progress, not the raw timeline.
     *
     * The shell's leaving page runs on its own 200ms curve inside the 300ms timeline, so mapping
     * half of the timeline straight onto it would put the shell and the page in different places on
     * the same frame.
     */
    @Test
    fun `the layer follows the exit curve`() {
        val atRest = tabLayerOffsetFraction(0f)
        val halfExit = tabLayerOffsetFraction(shellReveal(0.5f))
        assertTrue(halfExit > atRest)
        assertTrue(halfExit < 0f)
    }

    /**
     * The exit finishes before the whole timeline does.
     *
     * The timeline is 300ms and the leaving page uses a 200ms exit, so the exit is already complete
     * at two thirds of it. The shell has to make the same conversion rather than treating the raw
     * value as the page's visible value.
     */
    @Test
    fun `the visible exit follows the exit duration`() {
        val exitComplete = SHARED_AXIS_EXIT_DURATION_MS.toFloat() / SHARED_AXIS_TOTAL_DURATION_MS
        assertEquals(1f, shellReveal(0f), 0.001f)
        assertEquals(0f, shellReveal(exitComplete), 0.001f)
        assertEquals(0f, shellReveal(1f), 0.001f)
    }

    /**
     * The push brings the page in over the full width, from gone to covering.
     */
    @Test
    fun `the push brings the page in over the full width`() {
        val gone = detailVisuals(0f)
        val arrived = detailVisuals(1f)
        assertEquals(1f, gone.offset, 0.001f)
        assertEquals(0f, gone.alpha, 0.001f)
        assertEquals(1f, gone.reveal, 0.001f)
        assertEquals(0f, arrived.offset, 0.001f)
        assertEquals(1f, arrived.alpha, 0.001f)
        assertEquals(0f, arrived.reveal, 0.001f)
    }

    /**
     * The return gives the page back the whole width the push gave it.
     *
     * This is the complaint the model answers: the old return gave up only a third of the screen
     * and then faded, which read as a different, slower move than the push. Its counterpart has to
     * travel the same distance.
     */
    @Test
    fun `the return travels the full width the push travelled`() {
        val pushTravel = abs(detailVisuals(1f).offset - detailVisuals(0f).offset)
        val returnTravel = abs(blendReturn(covered, 1f).offset - blendReturn(covered, 0f).offset)
        assertEquals(1f, pushTravel, 0.001f)
        assertEquals(pushTravel, returnTravel, 0.001f)
    }

    /**
     * A return that interrupts a push carries on from where the page is, and still leaves to the
     * right.
     *
     * This is the case that made the shell take the layer over: Compose used to finish the push it
     * had interrupted, which on a right-edge swipe travels with the finger. Blending from the
     * interrupted position is what makes the motion continuous *and* in the app's one direction.
     */
    @Test
    fun `a return that interrupts a push starts where the page is`() {
        assertEquals(midPush, blendReturn(midPush, 0f))
        assertEquals(1f, blendReturn(midPush, 1f).offset, 0.001f)
        assertEquals(0f, blendReturn(midPush, 1f).alpha, 0.001f)
        assertEquals(1f, blendReturn(midPush, 1f).reveal, 0.001f)

        var previous = blendReturn(midPush, 0f).offset
        for (step in 1..20) {
            val offset = blendReturn(midPush, step / 20f).offset
            assertTrue("the offset went backwards at step $step", offset >= previous)
            previous = offset
        }
    }

    /**
     * However the return started, it ends in the same place: the page a full width out,
     * transparent, the shell fully back.
     */
    @Test
    fun `every return ends in the same place`() {
        val settled = blendReturn(covered, 1f)
        val interrupted = blendReturn(midPush, 1f)
        assertEquals(settled.offset, interrupted.offset, 0.001f)
        assertEquals(settled.alpha, interrupted.alpha, 0.001f)
        assertEquals(settled.reveal, interrupted.reveal, 0.001f)
        assertEquals(1f, settled.offset, 0.001f)
    }

    /**
     * The return's curve is the enter's, not its mirror: fast out, then settling.
     *
     * A literal reverse would hang and then rush, which is what made the old return read as a
     * different move. This pins the shape down: at a quarter and a half of the way through, the
     * return is already ahead of linear, exactly as the push is when it comes in.
     */
    @Test
    fun `the return leaves fast and settles`() {
        assertTrue(returnEasing.transform(0.25f) > 0.25f)
        assertTrue(returnEasing.transform(0.5f) > 0.5f)
        assertEquals(EmphasizedDecelerateEasing.transform(0.5f), returnEasing.transform(0.5f), 0.001f)
    }

    /**
     * A return takes as long as the push it answers.
     *
     * The return travels the push's whole width in the push's whole duration, so a return with the
     * whole width left takes the whole push duration, and one released half way through takes half.
     */
    @Test
    fun `a return takes as long as the push it answers`() {
        assertEquals(SHARED_AXIS_TOTAL_DURATION_MS, settleDurationMillis(1f))
        assertEquals(SHARED_AXIS_TOTAL_DURATION_MS / 2, settleDurationMillis(0.5f))
    }

    /** A fraction outside the range is clamped rather than played out as a negative or endless wait. */
    @Test
    fun `the settle duration is clamped to the range of a transition`() {
        assertEquals(0, settleDurationMillis(-0.5f))
        assertEquals(SHARED_AXIS_TOTAL_DURATION_MS, settleDurationMillis(1.5f))
    }

    /** Nothing is left to play at the end of the return. */
    @Test
    fun `the rest of the return is over once the width is used up`() {
        assertEquals(0, settleDurationMillis(0f))
    }
}
