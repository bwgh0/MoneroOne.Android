package one.monero.moneroone.ui.components

import android.view.MotionEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Overlays on Send and Receive (android-findings M1). */
class BlockOverlaysTest {

    private val atPoint = MotionEvent.FLAG_WINDOW_IS_OBSCURED
    private val elsewhere = MotionEvent.FLAG_WINDOW_IS_PARTIALLY_OBSCURED

    @Test
    fun `Android 12 and later - a Send button drops only a touch covered at its own point`() {
        // The system hides app overlays there (setHideOverlayWindows). What stays on screen is a window of
        // another app that is no overlay: picture-in-picture, a pop-up window, a toast, an edge handle. It
        // must not stop Send unless it covers the button's touch point (audit 2, UB3).
        for (sdk in 31..36) {
            assertFalse("API $sdk", touchObscured(0, sdk))
            assertFalse("API $sdk: a window elsewhere on screen", touchObscured(elsewhere, sdk))
            assertTrue("API $sdk: covered at the touch point", touchObscured(atPoint, sdk))
            assertTrue("API $sdk", touchObscured(atPoint or elsewhere, sdk))
        }
    }

    @Test
    fun `Android 11 and older - a Send button drops a touch an overlay covered in whole or in part`() {
        // No way to hide overlays there: one over the address row could show a fake address.
        for (sdk in 27..30) {
            assertFalse("API $sdk", touchObscured(0, sdk))
            assertTrue("API $sdk", touchObscured(atPoint, sdk))
            assertTrue("API $sdk", touchObscured(elsewhere, sdk))
            assertTrue("API $sdk", touchObscured(atPoint or elsewhere, sdk))
        }
    }

    @Test
    fun `other touch flags never count as covered`() {
        val others = (atPoint or elsewhere).inv()
        for (sdk in listOf(27, 30, 31, 36)) assertFalse("API $sdk", touchObscured(others, sdk))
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
