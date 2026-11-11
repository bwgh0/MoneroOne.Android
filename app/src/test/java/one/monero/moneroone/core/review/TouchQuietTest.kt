package one.monero.moneroone.core.review

import android.view.MotionEvent
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The rating ask waits for a quiet second with no finger down (E3a: it opened under a tap and took it). */
class TouchQuietTest {
    private val touches = TouchQuiet()

    @Test
    fun `quiet before the first touch`() {
        assertTrue(touches.isQuiet(nowMs = 5_000))
    }

    @Test
    fun `a tap keeps it busy for one second after the finger lifts`() {
        touches.touched(MotionEvent.ACTION_DOWN, 10_000)
        touches.touched(MotionEvent.ACTION_UP, 10_080)
        assertFalse(touches.isQuiet(10_500))
        assertFalse(touches.isQuiet(11_079))
        assertTrue(touches.isQuiet(11_080))
    }

    @Test
    fun `a finger that stays down is never quiet`() {
        touches.touched(MotionEvent.ACTION_DOWN, 10_000)
        assertFalse(touches.isQuiet(60_000))
        touches.touched(MotionEvent.ACTION_MOVE, 60_100)
        assertFalse(touches.isQuiet(90_000))
    }

    @Test
    fun `a second finger lifted leaves the first one down`() {
        touches.touched(MotionEvent.ACTION_DOWN, 10_000)
        touches.touched(MotionEvent.ACTION_POINTER_DOWN, 10_100)
        touches.touched(MotionEvent.ACTION_POINTER_UP, 10_200)
        assertFalse(touches.isQuiet(20_000))
        touches.touched(MotionEvent.ACTION_UP, 20_100)
        assertTrue(touches.isQuiet(21_100))
    }

    @Test
    fun `a cancelled touch ends like a lifted finger`() {
        touches.touched(MotionEvent.ACTION_DOWN, 10_000)
        touches.touched(MotionEvent.ACTION_CANCEL, 10_050)
        assertTrue(touches.isQuiet(11_050))
    }
}
