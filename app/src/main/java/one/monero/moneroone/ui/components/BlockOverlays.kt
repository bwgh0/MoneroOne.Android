package one.monero.moneroone.ui.components

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.os.Build
import android.view.MotionEvent
import android.view.Window
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalContext
import java.util.WeakHashMap

/**
 * Keeps other apps' overlays ("Display over other apps") off Send and Receive (android-findings M1). An
 * overlay could draw a fake address over the Review row, or a fake QR code over Receive, while the user
 * taps the real Send button or the payer scans the screen.
 *
 * - Android 12 and later: the system hides those overlays while this window holds the guard
 *   (Window.setHideOverlayWindows, permission HIDE_OVERLAY_WINDOWS).
 * - Every version: a touch that passes through an overlay is dropped (View.filterTouchesWhenObscured),
 *   and the Send buttons also drop a touch while an overlay covers any part of the window
 *   ([touchObscured]).
 *
 * No visible change. Other screens keep overlays (a screen filter app, a chat bubble).
 */
object OverlayGuard {
    // Screens overlap during navigation transitions (Send over Main, Receive back to Main), so each
    // window counts its holders, as SecureScreens does.
    internal val holds = WindowHolds<Window>(on = { block(it, true) }, off = { block(it, false) })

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
 * True for a touch that reached the window while an overlay covered it at the touch point or anywhere
 * else: a Send button drops it. FLAG_WINDOW_IS_PARTIALLY_OBSCURED is public from Android 10; older
 * versions never set it.
 */
@SuppressLint("InlinedApi")
internal fun touchObscured(flags: Int): Boolean =
    (flags and (MotionEvent.FLAG_WINDOW_IS_OBSCURED or MotionEvent.FLAG_WINDOW_IS_PARTIALLY_OBSCURED)) != 0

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
