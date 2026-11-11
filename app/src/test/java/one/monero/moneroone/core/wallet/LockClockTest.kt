package one.monero.moneroone.core.wallet

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Auto-lock and the PIN lockout on a clock the user cannot set (android-findings M3, M4). No wall-clock
 * time goes in, so setting the phone's clock back or forward changes nothing here.
 */
class LockClockTest {

    private fun at(sinceBootMs: Long, boot: Int = 7) = LockStamp(boot, sinceBootMs)

    @Test
    fun `time away is counted on the boot clock`() {
        assertEquals(90_000L, LockClock.elapsedMs(at(10_000), at(100_000)))
        assertEquals(0L, LockClock.elapsedMs(at(10_000), at(10_000)))
    }

    @Test
    fun `a reboot makes the time unknown`() {
        assertNull(LockClock.elapsedMs(at(10_000, boot = 7), at(500_000, boot = 8)))
        // A phone with no boot count: the boot clock went back, so it rebooted.
        assertNull(LockClock.elapsedMs(at(500_000, boot = -1), at(10_000, boot = -1)))
    }

    @Test
    fun `auto-lock follows the timeout`() {
        assertTrue(AutoLockRule.shouldLock(60, awayMs = 60_000, addWalletFlowOpen = false))
        assertFalse(AutoLockRule.shouldLock(60, awayMs = 59_999, addWalletFlowOpen = false))
        assertTrue("Immediately", AutoLockRule.shouldLock(0, awayMs = 1, addWalletFlowOpen = false))
        assertFalse("Never", AutoLockRule.shouldLock(-1, awayMs = 86_400_000, addWalletFlowOpen = false))
    }

    @Test
    fun `an unknown time away locks`() {
        assertTrue(AutoLockRule.shouldLock(300, awayMs = null, addWalletFlowOpen = false))
        assertTrue(AutoLockRule.shouldLock(300, awayMs = null, addWalletFlowOpen = true))
        assertFalse("Never stays never", AutoLockRule.shouldLock(-1, awayMs = null, addWalletFlowOpen = false))
    }

    @Test
    fun `the add-wallet flow pauses auto-lock for 15 minutes only`() {
        val limit = AutoLockRule.ADD_WALLET_PAUSE_MS
        assertEquals(900_000L, limit)
        assertFalse(AutoLockRule.shouldLock(0, awayMs = limit - 1, addWalletFlowOpen = true))
        assertFalse(AutoLockRule.shouldLock(60, awayMs = limit - 1, addWalletFlowOpen = true))
        // A seed left on screen for hours locks like any other screen.
        assertTrue(AutoLockRule.shouldLock(0, awayMs = limit, addWalletFlowOpen = true))
        assertTrue(AutoLockRule.shouldLock(60, awayMs = 3 * 3_600_000L, addWalletFlowOpen = true))
        // A longer Auto-Lock time still applies after the pause.
        assertFalse(AutoLockRule.shouldLock(3_600, awayMs = 1_200_000, addWalletFlowOpen = true))
    }

    @Test
    fun `a lockout runs out on the boot clock only`() {
        assertEquals(20_000L, LockClock.remainingMs(30_000, at(10_000), at(20_000)))
        assertEquals(0L, LockClock.remainingMs(30_000, at(10_000), at(45_000)))
        assertEquals(30_000L, LockClock.remainingMs(30_000, at(10_000), at(10_000)))
    }

    @Test
    fun `a reboot or a missing stamp starts the lockout again`() {
        assertNull(LockClock.remainingMs(300_000, at(10_000, boot = 7), at(900_000, boot = 8)))
        assertNull("1.1.0 kept a wall-clock time only", LockClock.remainingMs(30_000, null, at(5)))
    }

    @Test
    fun `wrong PINs at in-app gates lock the app at the wipe warning`() {
        assertFalse(PinFailureRule.locksApp(atUnlock = false, wipeCount = 9, lockAt = 10))
        assertTrue(PinFailureRule.locksApp(atUnlock = false, wipeCount = 10, lockAt = 10))
        assertTrue(PinFailureRule.locksApp(atUnlock = false, wipeCount = 15, lockAt = 10))
        // On the unlock screen the app is locked already.
        assertFalse(PinFailureRule.locksApp(atUnlock = true, wipeCount = 15, lockAt = 10))
    }
}
