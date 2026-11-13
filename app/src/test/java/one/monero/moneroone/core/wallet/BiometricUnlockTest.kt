package one.monero.moneroone.core.wallet

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import javax.crypto.Cipher
import javax.crypto.KeyGenerator

/**
 * Biometric unlock and send approval bound to a Keystore key (android-findings H1). The fake key stands
 * in for the AndroidKeyStore: Ready, killed by a new enrollment, or missing (1.1.0).
 */
class BiometricUnlockTest {

    private class FakeKeys : BiometricKeys {
        var state: String = "missing" // "ready", "invalidated", "missing"
        var creates = 0
        var deletes = 0
        var createWorks = true
        var beforeCreate: () -> Unit = {}

        override fun cipher(): BiometricKeys.KeyCipher = when (state) {
            "ready" -> BiometricKeys.KeyCipher.Ready(liveCipher())
            "invalidated" -> BiometricKeys.KeyCipher.Invalidated
            else -> BiometricKeys.KeyCipher.Missing
        }

        override fun create(): Boolean {
            beforeCreate()
            creates++
            if (createWorks) state = "ready"
            return createWorks
        }

        override fun delete() {
            deletes++
            state = "missing"
        }
    }

    private val prefs = FakeSharedPreferences()
    private val keys = FakeKeys()
    private val biometrics = BiometricUnlock(prefs, keys)

    private fun upgradeFrom110WithBiometricsOn() {
        prefs.edit().putBoolean(BiometricUnlock.ENABLED_KEY, true).apply()
    }

    private val upgradeStepDone: Boolean get() = prefs.getBoolean(BiometricUnlock.KEY_UPGRADE_DONE_KEY, false)

    @Test
    fun `off by default and no prompt`() {
        assertFalse(biometrics.isEnabled)
        assertNull(biometrics.promptCipher(deviceReady = true))
    }

    @Test
    fun `turning on makes the key and the prompt gets its cipher`() {
        assertTrue(biometrics.enable())
        assertTrue(biometrics.isEnabled)
        assertEquals(1, keys.creates)
        assertNotNull(biometrics.promptCipher(deviceReady = true))
    }

    @Test
    fun `a phone with no strong biometric gets no prompt`() {
        biometrics.enable()
        assertNull(biometrics.promptCipher(deviceReady = false))
        assertTrue("the switch stays as the user set it", biometrics.isEnabled)
    }

    @Test
    fun `a new enrollment kills the bound credential - biometrics turn off`() {
        biometrics.enable()
        keys.state = "invalidated"
        assertNull(biometrics.promptCipher(deviceReady = true))
        assertFalse(biometrics.isEnabled)
        assertEquals(1, keys.deletes)
        // The next PIN does not bring them back: only the switch (with the PIN) does.
        biometrics.pinVerified()
        assertFalse(biometrics.isEnabled)
        assertEquals(1, keys.creates)
        assertNull(biometrics.promptCipher(deviceReady = true))
    }

    // --- The update from 1.1.0 with Biometrics on (audit 2, UB2) ---

    @Test
    fun `upgrade from 1_1_0 - the first prompt makes the key for the enrolled biometrics`() {
        upgradeFrom110WithBiometricsOn()
        var flagSavedBeforeTheKey = false
        keys.beforeCreate = { flagSavedBeforeTheKey = upgradeStepDone }
        // First unlock after the update: the fingerprint still opens the app (and approves a send).
        val cipher = biometrics.promptCipher(deviceReady = true)
        assertNotNull("switch on + no key + no flag gives a prompt", cipher)
        assertTrue(biometrics.confirms(cipher))
        assertTrue("biometrics stay on", biometrics.isEnabled)
        assertEquals(1, keys.creates)
        assertTrue(upgradeStepDone)
        assertTrue("the flag is saved before the key is made", flagSavedBeforeTheKey)
        // The next prompts use that key.
        assertNotNull(biometrics.promptCipher(deviceReady = true))
        biometrics.pinVerified()
        assertEquals(1, keys.creates)
    }

    @Test
    fun `upgrade step done and no key - the PIN only`() {
        upgradeFrom110WithBiometricsOn()
        prefs.edit().putBoolean(BiometricUnlock.KEY_UPGRADE_DONE_KEY, true).apply()
        assertNull("switch on + no key + flag gives the PIN only", biometrics.promptCipher(deviceReady = true))
        assertNull(biometrics.promptCipher(deviceReady = true))
        assertEquals("no key is made at a prompt once the step ran", 0, keys.creates)
        // The right PIN still makes the key, as before.
        biometrics.pinVerified()
        assertEquals(1, keys.creates)
        assertNotNull(biometrics.promptCipher(deviceReady = true))
    }

    @Test
    fun `upgrade step done and the key killed by a new enrollment - the PIN only`() {
        upgradeFrom110WithBiometricsOn()
        assertNotNull(biometrics.promptCipher(deviceReady = true))
        // A thief who knows the screen lock adds a finger.
        keys.state = "invalidated"
        assertNull(biometrics.promptCipher(deviceReady = true))
        assertFalse("biometrics turn off", biometrics.isEnabled)
        assertNull(biometrics.promptCipher(deviceReady = true))
        assertEquals("the step never makes a second key", 1, keys.creates)
        // Even with the switch on again and no key (which the app never writes), the step stays done.
        prefs.edit().putBoolean(BiometricUnlock.ENABLED_KEY, true).apply()
        assertNull(biometrics.promptCipher(deviceReady = true))
        assertEquals(1, keys.creates)
    }

    @Test
    fun `upgrade step runs one time even when the Keystore refuses the key`() {
        upgradeFrom110WithBiometricsOn()
        keys.createWorks = false
        assertNull(biometrics.promptCipher(deviceReady = true))
        assertTrue(upgradeStepDone)
        keys.createWorks = true
        assertNull("no second try at a prompt", biometrics.promptCipher(deviceReady = true))
        assertEquals(1, keys.creates)
        // The PIN keeps working and makes the key.
        biometrics.pinVerified()
        assertNotNull(biometrics.promptCipher(deviceReady = true))
    }

    @Test
    fun `upgrade step makes no key when its flag cannot be saved`() {
        upgradeFrom110WithBiometricsOn()
        prefs.commitWorks = false
        assertNull(biometrics.promptCipher(deviceReady = true))
        assertEquals(0, keys.creates)
        assertFalse(upgradeStepDone)
    }

    @Test
    fun `upgrade on a phone with no biometric enrolled - the first right PIN ends the step`() {
        upgradeFrom110WithBiometricsOn()
        keys.createWorks = false // the Keystore makes no biometric key with nothing enrolled
        assertNull(biometrics.promptCipher(deviceReady = false))
        assertFalse(upgradeStepDone)
        assertEquals(0, keys.creates)
        // This user unlocks with the PIN. No key can be made, so the switch goes off (UA4).
        biometrics.pinVerified()
        assertTrue(upgradeStepDone)
        assertFalse(biometrics.isEnabled)
        // A fingerprint added after that gets the PIN pad, not a new key.
        keys.createWorks = true
        val createsBefore = keys.creates
        assertNull(biometrics.promptCipher(deviceReady = true))
        assertEquals(createsBefore, keys.creates)
        // The user turns biometrics on again in Settings, with the PIN: the key is for the user's fingerprint.
        assertTrue(biometrics.enable())
        assertNotNull(biometrics.promptCipher(deviceReady = true))
    }

    /** UB2 runs before UA4: a key that can be made is made, and the switch stays on. Only a failed try turns it off. */
    @Test
    fun `upgrade when the key can be made - biometrics stay on at the first prompt and at the PIN after it`() {
        upgradeFrom110WithBiometricsOn()
        // The first launch of this version: the prompt makes the key (UB2).
        assertNotNull(biometrics.promptCipher(deviceReady = true))
        // The PIN after it finds the key: nothing to make, nothing to turn off.
        biometrics.pinVerified()
        assertTrue(biometrics.isEnabled)
        assertEquals(1, keys.creates)
        assertEquals("the switch was turned off", 0, keys.deletes)
        assertNotNull(biometrics.promptCipher(deviceReady = true))
    }

    @Test
    fun `upgrade when the PIN comes before any prompt - the PIN makes the key and biometrics stay on`() {
        upgradeFrom110WithBiometricsOn()
        biometrics.pinVerified()
        assertTrue(biometrics.isEnabled)
        assertEquals(1, keys.creates)
        assertEquals("the switch was turned off", 0, keys.deletes)
        assertNotNull(biometrics.promptCipher(deviceReady = true))
    }

    /** UA4: the switch must not stay on with no prompt. */
    @Test
    fun `upgrade when the key cannot be made - the first right PIN turns the switch off`() {
        upgradeFrom110WithBiometricsOn()
        keys.createWorks = false
        assertNull(biometrics.promptCipher(deviceReady = true))
        assertTrue("the PIN has one more try", biometrics.isEnabled)
        biometrics.pinVerified()
        assertFalse("the switch stayed on with no prompt", biometrics.isEnabled)
        assertTrue(upgradeStepDone)
        // Off is off: a later right PIN makes no key. Settings turns them on again, with the PIN.
        keys.createWorks = true
        val createsBefore = keys.creates
        biometrics.pinVerified()
        assertEquals(createsBefore, keys.creates)
        assertNull(biometrics.promptCipher(deviceReady = true))
        assertTrue(biometrics.enable())
        assertNotNull(biometrics.promptCipher(deviceReady = true))
    }

    @Test
    fun `a fresh install never takes the upgrade step`() {
        // Biometrics off (the default): no prompt, no key.
        assertNull(biometrics.promptCipher(deviceReady = true))
        assertEquals(0, keys.creates)
        // Turned on with the PIN (onboarding or Settings): the step is marked done with the switch.
        assertTrue(biometrics.enable())
        assertTrue(upgradeStepDone)
        assertEquals(1, keys.creates)
        // A key that goes missing later gives the PIN only.
        keys.state = "missing"
        assertNull(biometrics.promptCipher(deviceReady = true))
        assertEquals(1, keys.creates)
    }

    @Test
    fun `turning on fails cleanly when the key cannot be made`() {
        keys.createWorks = false
        assertFalse(biometrics.enable())
        assertFalse(biometrics.isEnabled)
    }

    @Test
    fun `turning off deletes the key`() {
        biometrics.enable()
        biometrics.disable()
        assertFalse(biometrics.isEnabled)
        assertEquals(1, keys.deletes)
        assertNull(biometrics.promptCipher(deviceReady = true))
    }

    @Test
    fun `a success counts only when the prompt's cipher works`() {
        biometrics.enable()
        val cipher = biometrics.promptCipher(deviceReady = true)
        assertTrue(biometrics.confirms(cipher))
        // A callback with no crypto object, or with a cipher the Keystore refuses (a hook), is no success.
        assertFalse(biometrics.confirms(null))
        assertFalse(biometrics.confirms(Cipher.getInstance("AES/GCM/NoPadding")))
    }

    @Test
    fun `a success after biometrics turned off does not count`() {
        biometrics.enable()
        val cipher = biometrics.promptCipher(deviceReady = true)
        biometrics.disable()
        assertFalse(biometrics.confirms(cipher))
    }

    private companion object {
        fun liveCipher(): Cipher {
            val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
            return Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key) }
        }
    }
}
