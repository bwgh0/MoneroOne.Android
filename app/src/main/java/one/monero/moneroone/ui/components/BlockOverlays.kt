package one.monero.moneroone.ui.components

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.os.Build
import android.os.SystemClock
import android.view.MotionEvent
import android.view.Window
import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.input.pointer.pointerInteropFilter
import androidx.compose.ui.platform.LocalContext
import one.monero.moneroone.core.locale.tr
import java.util.WeakHashMap

/**
 * Keeps other apps' overlays ("Display over other apps") off Send and Receive (android-findings M1). An
 * overlay could draw a fake address over the Review row, or a fake QR code over Receive, while the user
 * taps the real Send button or the payer scans the screen.
 *
 * - Android 12 and later: the system hides those overlays while this window holds the guard
 *   (Window.setHideOverlayWindows, permission HIDE_OVERLAY_WINDOWS).
 * - Every version: a touch that passes through an overlay is dropped (View.filterTouchesWhenObscured).
 * - Android 11 and older: the Send buttons also drop a touch while an overlay covers any part of the
 *   window ([touchObscured]).
 *
 * Android 11 and older cannot hide overlays, so a screen filter app (a blue-light filter) makes Send and
 * Receive drop every touch. A dropped touch shows a short message that another app covers the screen
 * ([touchDropped]), so the user knows what to turn off. Other screens keep overlays (a screen filter app,
 * a chat bubble).
 */
object OverlayGuard {
    // Screens overlap during navigation transitions (Send over Main, Receive back to Main), so each
    // window counts its holders, as SecureScreens does.
    internal val holds = WindowHolds<Window>(on = { block(it, true) }, off = { block(it, false) })

    private val notice = DroppedTouchNotice()

    /**
     * Call from the activity's dispatchTouchEvent, before the window sees the touch. A touch that an overlay
     * covers at its point ([MotionEvent.FLAG_WINDOW_IS_OBSCURED]) on a guarded window is dropped by the
     * decor view (filterTouchesWhenObscured): show the message.
     */
    fun touchArrived(window: Window, event: MotionEvent) {
        if (event.actionMasked == MotionEvent.ACTION_DOWN &&
            (event.flags and MotionEvent.FLAG_WINDOW_IS_OBSCURED) != 0 &&
            holds.isHeld(window)
        ) {
            touchDropped(window.context)
        }
    }

    /** A guarded screen dropped a touch because of an overlay: say so, at most once per message. */
    fun touchDropped(context: Context) {
        if (!notice.claim(SystemClock.uptimeMillis())) return
        val message = tr("Another app is covering the screen. Turn it off, then try again.")
        Toast.makeText(context.applicationContext, message, Toast.LENGTH_LONG).show()
    }

    private fun block(window: Window, on: Boolean) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) window.setHideOverlayWindows(on)
        // The decor view is the first to see each touch of the window.
        window.decorView.filterTouchesWhenObscured = on
    }
}

/** Counts the holders of each key; [on] runs for the first, [off] after the last one leaves. */
internal class WindowHolds<K : Any>(private val on: (K) -> Unit, private val off: (K) -> Unit) {
    private val counts = WeakHashMap<K, Int>()

    fun acquire(key: K) {
        val count = (counts[key] ?: 0) + 1
        counts[key] = count
        if (count == 1) on(key)
    }

    fun isHeld(key: K): Boolean = counts.containsKey(key)

    fun release(key: K) {
        val count = (counts[key] ?: return) - 1
        if (count > 0) {
            counts[key] = count
        } else {
            counts.remove(key)
            off(key)
        }
    }
}

/**
 * True for a touch a Send button drops.
 *
 * - Android 12 and later: a touch that a window of another app covers at its own point. The system hides
 *   app overlays there, so a window that covers another part of the screen is no overlay: a
 *   picture-in-picture video or call, a pop-up window, a toast, a phone maker's edge handle. Those set
 *   FLAG_WINDOW_IS_PARTIALLY_OBSCURED on every touch and must not stop Send (audit 2, UB3).
 * - Android 11 and older: also a touch while an overlay covers any other part of the window, because
 *   nothing hides overlays there. FLAG_WINDOW_IS_PARTIALLY_OBSCURED is public from Android 10; older
 *   versions never set it.
 */
@SuppressLint("InlinedApi")
internal fun touchObscured(flags: Int, sdk: Int = Build.VERSION.SDK_INT): Boolean {
    val covered = if (sdk >= Build.VERSION_CODES.S) {
        MotionEvent.FLAG_WINDOW_IS_OBSCURED
    } else {
        MotionEvent.FLAG_WINDOW_IS_OBSCURED or MotionEvent.FLAG_WINDOW_IS_PARTIALLY_OBSCURED
    }
    return (flags and covered) != 0
}

/**
 * One message per dropped touch burst: a long Toast shows for about 3.5 s, and a toast on Android 11 and
 * older covers part of the window too, so the next tap while it shows is dropped as well. No second
 * message until the first one is gone.
 */
internal class DroppedTouchNotice(private val intervalMs: Long = 4_000L) {
    private var lastMs: Long? = null

    fun claim(nowMs: Long): Boolean {
        val last = lastMs
        if (last != null && nowMs - last in 0 until intervalMs) return false
        lastMs = nowMs
        return true
    }
}

/**
 * For a Send button: drops a touch that another app's window covers ([touchObscured]: at the touch point,
 * and on Android 11 and older anywhere on the window) and shows the message ([OverlayGuard.touchDropped]).
 */
@OptIn(ExperimentalComposeUiApi::class)
fun Modifier.dropObscuredTouches(): Modifier = composed {
    val context = LocalContext.current
    pointerInteropFilter { event ->
        touchObscured(event.flags).also { dropped ->
            if (dropped && event.actionMasked == MotionEvent.ACTION_DOWN) OverlayGuard.touchDropped(context)
        }
    }
}

/** Call first in Send and Receive. The guard stays until the last such screen leaves. */
@Composable
fun BlockOverlays() {
    val window = LocalContext.current.findActivity()?.window ?: return
    DisposableEffect(window) {
        OverlayGuard.holds.acquire(window)
        onDispose { OverlayGuard.holds.release(window) }
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
