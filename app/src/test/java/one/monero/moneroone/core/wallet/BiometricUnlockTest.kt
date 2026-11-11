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

        override fun cipher(): BiometricKeys.KeyCipher = when (state) {
            "ready" -> BiometricKeys.KeyCipher.Ready(liveCipher())
            "invalidated" -> BiometricKeys.KeyCipher.Invalidated
            else -> BiometricKeys.KeyCipher.Missing
        }

        override fun create(): Boolean {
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

    @Test
    fun `upgrade from 1_1_0 - no prompt until the PIN, then the key is made`() {
        upgradeFrom110WithBiometricsOn()
        // First unlock after the update: the PIN pad, nobody locked out.
        assertNull(biometrics.promptCipher(deviceReady = true))
        assertTrue("biometrics stay on", biometrics.isEnabled)
        assertEquals(0, keys.deletes)
        // The PIN that unlocks makes the key; the next unlock prompts.
        biometrics.pinVerified()
        assertEquals(1, keys.creates)
        assertNotNull(biometrics.promptCipher(deviceReady = true))
        // A later PIN entry does not make it again.
        biometrics.pinVerified()
        assertEquals(1, keys.creates)
    }

    @Test
    fun `upgrade on a phone whose Keystore refuses the key keeps the PIN working`() {
        upgradeFrom110WithBiometricsOn()
        keys.createWorks = false
        biometrics.pinVerified()
        assertNull(biometrics.promptCipher(deviceReady = true))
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
