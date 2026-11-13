package one.monero.moneroone.core.wallet

import android.content.Context
import android.content.SharedPreferences
import android.os.SystemClock
import android.provider.Settings

/** A moment on a clock the user cannot set: the boot it fell in, and the ms since that boot. */
data class LockStamp(val boot: Int, val sinceBootMs: Long)

/**
 * Times auto-lock and the PIN lockout (android-findings M3, M4). The phone's clock can be set, so it cannot
 * time a lock: set back, the app never locked; set forward, a lockout ended. SystemClock.elapsedRealtime
 * cannot be set, but it starts again at each boot, so each stamp keeps the boot count too.
 */
object LockClock {
    fun now(context: Context): LockStamp = LockStamp(bootCount(context), SystemClock.elapsedRealtime())

    /** Settings.Global.BOOT_COUNT, or -1 on a phone that has none. */
    private fun bootCount(context: Context): Int = try {
        Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1)
    } catch (e: Exception) {
        -1
    }

    /**
     * Ms from [then] to [now]. Null when the time is not known: another boot, or a clock that went back (a
     * reboot on a phone with no boot count).
     */
    fun elapsedMs(then: LockStamp, now: LockStamp): Long? =
        if (then.boot != now.boot || now.sinceBootMs < then.sinceBootMs) null else now.sinceBootMs - then.sinceBootMs

    /**
     * Ms left of a lockout of [delayMs] that began at [startedAt]. Null when the time served is not known (a
     * reboot since, or no stamp): the caller starts the lockout again, so a reboot never ends one early.
     */
    fun remainingMs(delayMs: Long, startedAt: LockStamp?, now: LockStamp): Long? {
        val elapsed = startedAt?.let { elapsedMs(it, now) } ?: return null
        return (delayMs - elapsed).coerceIn(0L, delayMs)
    }

    fun read(prefs: SharedPreferences, key: String): LockStamp? {
        if (!prefs.contains("$key.since_boot")) return null
        return LockStamp(prefs.getInt("$key.boot", -1), prefs.getLong("$key.since_boot", 0L))
    }

    fun write(editor: SharedPreferences.Editor, key: String, stamp: LockStamp): SharedPreferences.Editor =
        editor.putInt("$key.boot", stamp.boot).putLong("$key.since_boot", stamp.sinceBootMs)

    fun remove(editor: SharedPreferences.Editor, key: String): SharedPreferences.Editor =
        editor.remove("$key.boot").remove("$key.since_boot")
}

/** When the app locks as the user comes back to it (Settings > Security > Auto-Lock). */
object AutoLockRule {
    /** When the app went to the background (plain prefs "monero_wallet"; written by MoneroOneApp). */
    const val BACKGROUND_STAMP_KEY = "background_stamp"

    /**
     * The add-wallet flow keeps the app unlocked for a limited time away only (to a password manager, or
     * to write down the words, which can take a while for 25): up to 15 minutes, as iOS caps its Add Wallet
     * hold. After that the usual Auto-Lock time applies, so a new seed left on screen locks like any other
     * screen.
     */
    const val ADD_WALLET_PAUSE_MS = 15 * 60_000L

    /** [timeoutSeconds]: 0 at once, -1 never, else the seconds away. [awayMs] null: not known, so it locks. */
    fun shouldLock(timeoutSeconds: Int, awayMs: Long?, addWalletFlowOpen: Boolean): Boolean = when {
        timeoutSeconds == -1 -> false
        awayMs == null -> true
        addWalletFlowOpen && awayMs < ADD_WALLET_PAUSE_MS -> false
        timeoutSeconds == 0 -> true
        else -> awayMs >= timeoutSeconds * 1000L
    }
}

/** The two wrong-PIN counts. A right PIN sets both to 0; a fingerprint unlock changes neither. */
data class PinFailCounts(
    /** Every wrong PIN, on the unlock screen and at a gate inside the app: it sets the waits and the lock. */
    val lockout: Int,
    /** Wrong PINs on the unlock screen only: the count the wipe reads. */
    val wipe: Int,
)

/**
 * Wrong PINs (android-findings M3; audit 2, UB1). Each one adds to the waits. Only one on the unlock screen
 * counts toward the wipe, as in 1.1.0: a user who opens the app by fingerprint and types wrong PINs at
 * Backup Seed, Change PIN, the send approval or the Biometrics switch never loses the wallets for it.
 */
object PinFailureRule {
    const val SHORT_WAIT_AT = 5
    const val LONG_WAIT_AT = 10
    const val WIPE_AT = 20
    const val SHORT_WAIT_MS = 30_000L
    const val LONG_WAIT_MS = 300_000L

    /** The counts after one more wrong PIN. [atUnlock]: it was typed on the unlock screen. */
    fun afterWrongPin(before: PinFailCounts, atUnlock: Boolean): PinFailCounts =
        PinFailCounts(lockout = before.lockout + 1, wipe = before.wipe + if (atUnlock) 1 else 0)

    /** The wait that follows the [lockoutCount]th wrong PIN, wherever it was typed. 0: none. */
    fun waitMs(lockoutCount: Int): Long = when {
        lockoutCount >= LONG_WAIT_AT -> LONG_WAIT_MS
        lockoutCount >= SHORT_WAIT_AT -> SHORT_WAIT_MS
        else -> 0L
    }

    /**
     * A wrong PIN at a gate inside the app (Backup Seed, Change PIN, send) that is the [lockAt]th in a row or
     * a later one locks the app, so the gates are no endless way to guess in an unlocked app: the next try
     * needs the unlock screen, where wrong PINs count toward the wipe and the warning shows.
     */
    fun locksApp(atUnlock: Boolean, lockoutCount: Int, lockAt: Int = LONG_WAIT_AT): Boolean =
        !atUnlock && lockoutCount >= lockAt

    /** The unlock screen removes every wallet at this count. */
    fun wipes(wipeCount: Int): Boolean = wipeCount >= WIPE_AT
}
