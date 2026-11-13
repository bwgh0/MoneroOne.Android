package one.monero.moneroone.ui.screens.onboarding

import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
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

    @Test
    fun `continue stays off for a passphrase with a character nobody can see (DA7)`() {
        // The field drops these; this is the guard behind it.
        assertFalse(canUsePassphrase("a\tb", "a\tb"))
        assertFalse(canUsePassphrase("a\n", "a\n"))
        assertFalse(canUsePassphrase("a\r\n", "a\r\n"))
        assertFalse(canUsePassphrase("a\u2028", "a\u2028"))
        assertFalse(canUsePassphrase("a\u0085", "a\u0085"))
        // Spaces are part of a passphrase.
        assertTrue(canUsePassphrase("a b", "a b"))
        assertTrue(canUsePassphrase(" a ", " a "))
        assertTrue(canUsePassphrase("a b", "a b"))
    }

    @Test
    fun `create keeps the switch and both fields across a rebuild and wipes them at the end`() {
        // The flow's nav entry owns the store; a rotation or theme change keeps it.
        val store = ViewModelStore()
        val first = ViewModelProvider(store, ViewModelProvider.NewInstanceFactory())[CreatePassphraseViewModel::class.java]
        first.usePassphrase = true
        first.passphrase = "pass phrase 1"
        first.confirmation = "pass phrase 1"

        val rebuilt = ViewModelProvider(store, ViewModelProvider.NewInstanceFactory())[CreatePassphraseViewModel::class.java]
        assertSame(first, rebuilt)
        assertTrue(rebuilt.usePassphrase)
        assertEquals("pass phrase 1", rebuilt.passphrase)
        assertEquals("pass phrase 1", rebuilt.confirmation)
        assertTrue(rebuilt.isReady)

        // The entry leaves the back stack: nothing stays in memory.
        store.clear()
        assertFalse(first.usePassphrase)
        assertEquals("", first.passphrase)
        assertEquals("", first.confirmation)
    }

    @Test
    fun `create is not ready with the switch on and no matching passphrase`() {
        val state = CreatePassphraseViewModel()
        assertTrue(state.isReady)
        state.usePassphrase = true
        assertFalse(state.isReady)
        state.passphrase = "password"
        state.confirmation = "passwor"
        assertFalse(state.isReady)
        state.confirmation = "password"
        assertTrue(state.isReady)
    }
}
