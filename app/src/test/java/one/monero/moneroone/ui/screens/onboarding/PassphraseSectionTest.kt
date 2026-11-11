package one.monero.moneroone.ui.screens.onboarding

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The passphrase section's rules (iOS PassphraseSection) without the UI. */
class PassphraseSectionTest {

    private val tooLong = "é".repeat(129) // 258 bytes in UTF-8, 129 characters

    @Test
    fun `restore shows no error for a passphrase under the cap`() {
        assertNull(passphraseError("password", null))
        assertNull(passphraseError("", null))
        assertNull(passphraseError("a".repeat(256), null))
    }

    @Test
    fun `the cap counts bytes, not characters`() {
        assertEquals("The passphrase is too long. Use 256 bytes or fewer.", passphraseError(tooLong, null))
        assertEquals("The passphrase is too long. Use 256 bytes or fewer.", passphraseError("a".repeat(257), "a"))
    }

    @Test
    fun `a mismatch shows only once the confirmation goes wrong`() {
        assertNull(passphraseError("password", ""))
        assertNull(passphraseError("password", "pass"))
        assertNull(passphraseError("password", "password"))
        assertEquals("Passphrases don't match", passphraseError("password", "pasx"))
        assertEquals("Passphrases don't match", passphraseError("password", "password1"))
        assertEquals("Passphrases don't match", passphraseError("password", "Password"))
    }

    @Test
    fun `continue needs a passphrase typed the same twice and under the cap`() {
        assertTrue(canUsePassphrase("password", "password"))
        assertTrue(canUsePassphrase("password", null))
        assertFalse(canUsePassphrase("", ""))
        assertFalse(canUsePassphrase("", null))
        assertFalse(canUsePassphrase("password", "pass"))
        assertFalse(canUsePassphrase(tooLong, tooLong))
    }
}
