package one.monero.moneroone.ui.components

import android.view.MotionEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Overlays on Send and Receive (android-findings M1). */
class BlockOverlaysTest {

    @Test
    fun `a Send button drops a touch an overlay covered in whole or in part`() {
        assertFalse(touchObscured(0))
        assertTrue(touchObscured(MotionEvent.FLAG_WINDOW_IS_OBSCURED))
        assertTrue(touchObscured(MotionEvent.FLAG_WINDOW_IS_PARTIALLY_OBSCURED))
        assertTrue(touchObscured(MotionEvent.FLAG_WINDOW_IS_OBSCURED or MotionEvent.FLAG_WINDOW_IS_PARTIALLY_OBSCURED))
    }

    @Test
    fun `overlays stay hidden until the last guarded screen leaves`() {
        val log = mutableListOf<String>()
        val holds = WindowHolds<String>(on = { log += "on $it" }, off = { log += "off $it" })
        // Send pushes over Main, and Receive opens while Send's exit runs: two holders at once.
        holds.acquire("window")
        holds.acquire("window")
        assertEquals(listOf("on window"), log)
        holds.release("window")
        assertEquals("one screen still holds it", listOf("on window"), log)
        holds.release("window")
        assertEquals(listOf("on window", "off window"), log)
        // A release with no holder changes nothing.
        holds.release("window")
        assertEquals(2, log.size)
    }

    @Test
    fun `a dropped touch tells only while a screen holds the guard`() {
        val holds = WindowHolds<String>(on = {}, off = {})
        assertFalse(holds.isHeld("window"))
        holds.acquire("window")
        assertTrue(holds.isHeld("window"))
        holds.release("window")
        assertFalse("Main after Send: no message", holds.isHeld("window"))
    }

    @Test
    fun `one message per burst of dropped touches`() {
        val notice = DroppedTouchNotice(intervalMs = 4_000L)
        assertTrue(notice.claim(10_000L))
        assertFalse("the first message still shows", notice.claim(10_500L))
        assertFalse(notice.claim(13_999L))
        assertTrue("the first one is gone", notice.claim(14_000L))
        assertFalse(notice.claim(14_001L))
    }
}
