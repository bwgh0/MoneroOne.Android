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
}
