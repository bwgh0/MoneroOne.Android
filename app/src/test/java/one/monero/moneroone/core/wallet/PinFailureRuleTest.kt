package one.monero.moneroone.core.wallet

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Wrong PINs: which ones count toward the wipe (audit 2, UB1). Only a wrong PIN on the unlock screen does,
 * as in 1.1.0. A wrong PIN at a gate inside the app (Backup Seed, Change PIN, the send approval, the
 * Biometrics switch) adds the waits and locks the app from the 10th, but a user who opens the app by
 * fingerprint and types wrong PINs there must never lose the wallets for it.
 */
class PinFailureRuleTest {

    /** The part of the app the rule drives: the two stored counts, and whether the app is locked. */
    private class App(var counts: PinFailCounts = PinFailCounts(lockout = 0, wipe = 0)) {
        var locked = false

        /** WalletViewModel.verifyPinForAction with a wrong PIN. */
        fun wrongPinInApp() {
            check(!locked) { "a gate inside the app needs an unlocked app" }
            counts = PinFailureRule.afterWrongPin(counts, atUnlock = false)
            if (PinFailureRule.locksApp(false, counts.lockout)) locked = true
        }

        /** WalletViewModel.verifyPin with a wrong PIN. */
        fun wrongPinAtUnlock() {
            check(locked) { "the unlock screen shows on a locked app" }
            counts = PinFailureRule.afterWrongPin(counts, atUnlock = true)
            assertFalse(PinFailureRule.locksApp(true, counts.lockout))
        }

        /** WalletViewModel.unlockWithBiometrics: it opens the app and changes no count. */
        fun fingerprintUnlock() {
            locked = false
        }

        /** The unlock screen asks this each time it shows and after each try (shouldWipeWallet). */
        val wipes: Boolean get() = PinFailureRule.wipes(counts.wipe)
    }

    @Test
    fun `wrong PINs inside the app with fingerprint unlocks between them never reach the wipe`() {
        val app = App()
        repeat(100) { i ->
            app.wrongPinInApp()
            assertEquals("try ${i + 1}", 0, app.counts.wipe)
            assertFalse("try ${i + 1}", app.wipes)
            if (app.locked) app.fingerprintUnlock()
        }
        assertEquals(100, app.counts.lockout)
    }

    @Test
    fun `a wipe count carried over from 1_1_0 stays where it is at in-app gates`() {
        // 19 wrong PINs on the unlock screen in 1.1.0, then months of fingerprint unlocks.
        val app = App(PinFailCounts(lockout = 19, wipe = 19))
        repeat(30) {
            app.wrongPinInApp()
            assertTrue("19 or more wrong PINs in a row: each one at a gate locks the app", app.locked)
            assertFalse(app.wipes)
            app.fingerprintUnlock()
        }
        assertEquals(19, app.counts.wipe)
    }

    @Test
    fun `only the wrong PINs on the unlock screen count toward the wipe`() {
        val app = App()
        repeat(10) { app.wrongPinInApp() }
        assertTrue("the 10th wrong PIN at a gate locks the app", app.locked)
        repeat(19) {
            app.wrongPinAtUnlock()
            assertFalse(app.wipes)
        }
        // Back in by fingerprint: more wrong PINs at a gate do not finish the count.
        app.fingerprintUnlock()
        repeat(5) {
            app.wrongPinInApp()
            assertFalse(app.wipes)
            app.fingerprintUnlock()
        }
        assertEquals(PinFailCounts(lockout = 34, wipe = 19), app.counts)
        app.locked = true
        app.wrongPinAtUnlock()
        assertTrue("the 20th wrong PIN on the unlock screen wipes", app.wipes)
    }

    @Test
    fun `20 wrong PINs on the unlock screen still wipe`() {
        val app = App().apply { locked = true }
        repeat(19) {
            app.wrongPinAtUnlock()
            assertFalse(app.wipes)
        }
        app.wrongPinAtUnlock()
        assertTrue(app.wipes)
        assertEquals(PinFailCounts(lockout = 20, wipe = 20), app.counts)
    }

    @Test
    fun `wrong PINs inside the app still add the waits`() {
        val app = App()
        val waits = (1..12).map {
            app.wrongPinInApp()
            if (app.locked) app.fingerprintUnlock()
            PinFailureRule.waitMs(app.counts.lockout)
        }
        assertEquals(
            listOf(0L, 0L, 0L, 0L) + List(5) { 30_000L } + List(3) { 300_000L },
            waits,
        )
    }

    @Test
    fun `the waits count wrong PINs on the unlock screen and inside the app together`() {
        val app = App()
        repeat(3) { app.wrongPinInApp() }
        app.locked = true
        app.wrongPinAtUnlock()
        assertEquals(0L, PinFailureRule.waitMs(app.counts.lockout))
        app.wrongPinAtUnlock()
        assertEquals(30_000L, PinFailureRule.waitMs(app.counts.lockout))
        assertEquals(PinFailCounts(lockout = 5, wipe = 2), app.counts)
    }

    @Test
    fun `the 10th wrong PIN in a row locks the app at an in-app gate`() {
        assertFalse(PinFailureRule.locksApp(false, 9))
        assertTrue(PinFailureRule.locksApp(false, 10))
        assertTrue(PinFailureRule.locksApp(false, 15))
        // On the unlock screen the app is locked already.
        assertFalse(PinFailureRule.locksApp(true, 15))
    }
}
