package one.monero.moneroone.core.wallet

import android.content.SharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * The store of the wallet-file passwords (the `.keys` password of each wallet2 file). The Keystore is
 * replaced by a software AES-GCM key here; WalletFilePasswordsKeystoreTest runs the real one.
 */
class WalletFilePasswordsTest {

    /**
     * AES-256-GCM with a key in memory; [dropKey] stands for a Keystore key that is gone, [keyUnusable] for
     * one that the Keystore keeps and cannot use, [breakCreate] for a Keystore that makes no key.
     */
    private class SoftSealer : WalletFilePasswords.Sealer {
        var key: SecretKey? = null
        var keysCreated = 0
        var breakOpen = false
        var breakHasKey = false
        var keyUnusable = false
        var breakCreate = false

        override fun hasKey(): Boolean {
            check(!breakHasKey) { "Keystore failure" }
            return key != null
        }
        override fun createKey() {
            check(!breakCreate) { "Keystore failure" }
            key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
            keysCreated++
            keyUnusable = false
        }

        override fun seal(plain: ByteArray, aad: ByteArray): ByteArray {
            check(!keyUnusable) { "Keystore failure" }
            val iv = ByteArray(12).also { SecureRandom().nextBytes(it) }
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key!!, GCMParameterSpec(128, iv))
            cipher.updateAAD(aad)
            return iv + cipher.doFinal(plain)
        }

        override fun open(sealed: ByteArray, aad: ByteArray): ByteArray {
            check(!breakOpen && !keyUnusable) { "Keystore failure" }
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key!!, GCMParameterSpec(128, sealed, 0, 12))
            cipher.updateAAD(aad)
            return cipher.doFinal(sealed, 12, sealed.size - 12)
        }

        fun dropKey() {
            key = null
        }
    }

    /** Prefs whose commit fails and writes nothing, as on a full disk. */
    private class NoCommitPrefs(private val inner: SharedPreferences) : SharedPreferences by inner {
        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            override fun putString(key: String, value: String?) = this
            override fun putStringSet(key: String, values: MutableSet<String>?) = this
            override fun putInt(key: String, value: Int) = this
            override fun putLong(key: String, value: Long) = this
            override fun putFloat(key: String, value: Float) = this
            override fun putBoolean(key: String, value: Boolean) = this
            override fun remove(key: String) = this
            override fun clear() = this
            override fun commit() = false
            override fun apply() = Unit
        }
    }

    private val prefs = FakeSharedPreferences()
    private val sealer = SoftSealer()
    private val store = WalletFilePasswords(prefs, sealer)

    private val newFile = { fail("a file that is not on disk needs no legacy check"); false }

    private fun entries() = prefs.all.filterKeys { it.startsWith("pw.") }

    @Test
    fun aNewWalletGets32RandomBytesAsHexAndKeepsThem() {
        val password = store.passwordFor("cache-a", fileExists = false, opensWithLegacyPassword = newFile)
        assertTrue(Regex("[0-9a-f]{64}").matches(password))
        assertEquals(password, store.passwordFor("cache-a", fileExists = true) { fail("an entry needs no legacy check"); false })
        // A second process reads the same entry.
        assertEquals(password, WalletFilePasswords(prefs, sealer).passwordFor("cache-a", true) { false })
        // The entry is not the password in the clear.
        assertFalse(entries().values.any { (it as String).contains(password) })
    }

    @Test
    fun eachWalletGetsItsOwnPassword() {
        val a = store.passwordFor("cache-a", false, newFile)
        val b = store.passwordFor("cache-b", false, newFile)
        val envelope = store.passwordFor(WalletFilePasswords.envelopeName("link1"), false, newFile)
        assertEquals(3, setOf(a, b, envelope).size)
        assertEquals(1, sealer.keysCreated)
    }

    @Test
    fun aLegacyFileGetsANewPassword() {
        var checked = false
        val password = store.passwordFor("cache-a", fileExists = true) { checked = true; true }
        assertTrue(checked)
        assertEquals(64, password.length)
        assertTrue(store.has("cache-a"))
    }

    @Test
    fun aMissingPasswordIsNeverReplaced() {
        try {
            store.passwordFor("cache-a", fileExists = true) { false }
            fail("a re-keyed file with no stored password got a new one")
        } catch (_: WalletFilePasswordException.Missing) {
        }
        assertTrue("something was written", entries().isEmpty())
        assertEquals(0, sealer.keysCreated)
    }

    /**
     * F2 (android-funds.md): an entry that can never decrypt again does not lock its wallet. It is set
     * aside, never replaced. A re-keyed file then reads as Missing (the app rebuilds it from the seed
     * and keeps the old files); a file that still opens with the empty password, or no file at all,
     * gets a new password.
     */
    @Test
    fun aDamagedEntryIsSetAsideAndNeverReplaced() {
        store.passwordFor("cache-a", false, newFile)
        prefs.edit().putString("pw.cache-a", "v1:AAAA").commit()
        assertMissing { store.passwordFor("cache-a", fileExists = true) { false } }
        assertNull("the damaged entry is still read", prefs.getString("pw.cache-a", null))
        assertEquals("the damaged entry was not kept", "v1:AAAA", prefs.getString("lost.pw.cache-a", null))
        assertEquals(1, sealer.keysCreated)

        // The same name damaged again keeps the first entry it set aside.
        prefs.edit().putString("pw.cache-a", "garbage").commit()
        // No file uses it (the envelope case: its files were deleted to restore it from its words).
        val fresh = store.passwordFor("cache-a", fileExists = false, opensWithLegacyPassword = newFile)
        assertEquals(64, fresh.length)
        assertEquals(fresh, store.passwordFor("cache-a", true) { false })
        assertEquals("v1:AAAA", prefs.getString("lost.pw.cache-a", null))

        // A file that still opens with the empty password of older builds was never re-keyed: it gets a new one.
        store.passwordFor("cache-b", false, newFile)
        prefs.edit().putString("pw.cache-b", "v1:" + "A".repeat(80)).commit()
        assertEquals(64, store.passwordFor("cache-b", fileExists = true) { true }.length)
    }

    @Test
    fun anEntryCopiedToAnotherNameDoesNotDecrypt() {
        val a = store.passwordFor("cache-a", false, newFile)
        val entry = prefs.getString("pw.cache-a", null)
        prefs.edit().putString("pw.cache-b", entry).commit()
        assertMissing { store.passwordFor("cache-b", true) { false } }
        assertEquals(entry, prefs.getString("lost.pw.cache-b", null))
        assertEquals(a, store.passwordFor("cache-a", true) { false })
    }

    /**
     * F2: a lost Keystore key leaves every entry unreadable for good. They are all set aside at once and
     * kept; each re-keyed file reads as Missing and is rebuilt from its seed under a new cache id, whose
     * password (and Add Wallet's) comes from a new key.
     */
    @Test
    fun aLostKeySetsEveryEntryAsideAndLetsWalletsRebuild() {
        store.passwordFor("cache-a", false, newFile)
        store.passwordFor("cache-b", false, newFile)
        val before = entries()
        sealer.dropKey()

        assertMissing { store.passwordFor("cache-a", true) { false } }
        assertTrue("an entry of the lost key is still read", entries().isEmpty())
        assertEquals(before.mapKeys { "lost." + it.key }, prefs.all.filterKeys { it.startsWith("lost.") })
        assertEquals(1, sealer.keysCreated)
        assertMissing { store.passwordFor("cache-b", true) { false } }

        // The rebuilt cache (a new id, no file yet) and a new wallet get passwords under a new key.
        val rebuilt = store.passwordFor("cache-a-2", false, newFile)
        assertEquals(2, sealer.keysCreated)
        assertEquals(rebuilt, WalletFilePasswords(prefs, sealer).passwordFor("cache-a-2", true) { false })
        assertEquals(64, store.passwordFor("cache-c", false, newFile).length)
        assertEquals(2, sealer.keysCreated)
        assertEquals("a set-aside entry was replaced", before.size, prefs.all.keys.count { it.startsWith("lost.") })
    }

    @Test
    fun aKeystoreThatDoesNotAnswerSetsNothingAside() {
        store.passwordFor("cache-a", false, newFile)
        val before = prefs.all.toMap()
        sealer.breakHasKey = true
        assertUnreadable { store.passwordFor("cache-a", true) { fail("a stored entry is never re-created"); true } }
        assertUnreadable { store.passwordFor("cache-b", false, newFile) }
        assertEquals(before, prefs.all)
        sealer.breakHasKey = false
        assertEquals(64, store.passwordFor("cache-a", true) { false }.length)
    }

    @Test
    fun anEntryThatCannotBeSetAsideStays() {
        store.passwordFor("cache-a", false, newFile)
        prefs.edit().putString("pw.cache-a", "garbage").commit()
        val failing = WalletFilePasswords(NoCommitPrefs(prefs), sealer)
        assertUnreadable { failing.passwordFor("cache-a", true) { false } }
        assertEquals("garbage", prefs.getString("pw.cache-a", null))
    }

    @Test
    fun aKeystoreFailureIsNotAMissingPassword() {
        store.passwordFor("cache-a", false, newFile)
        sealer.breakOpen = true
        assertUnreadable { store.passwordFor("cache-a", true) { fail("a stored entry is never re-created"); true } }
        sealer.breakOpen = false
        assertEquals(64, store.passwordFor("cache-a", true) { false }.length)
    }

    /** UA2: the Keystore keeps the alias and cannot use the key. Three failed reads in a row, then as a lost key. */
    @Test
    fun aKeyThatIsThereAndUnusableIsTreatedAsLostAfterThreeFailedReads() {
        store.passwordFor("cache-a", false, newFile)
        store.passwordFor("cache-b", false, newFile)
        val before = entries()
        sealer.keyUnusable = true

        // Each read is a new instance: the count outlives the process.
        repeat(2) {
            assertUnreadable { WalletFilePasswords(prefs, sealer).passwordFor("cache-a", true) { fail("a stored entry is never re-created"); true } }
        }
        assertEquals("an entry was set aside before the third failed read", before, entries())
        assertEquals(1, sealer.keysCreated)

        assertMissing { WalletFilePasswords(prefs, sealer).passwordFor("cache-a", true) { false } }
        assertTrue("an entry of the unusable key is still read", entries().isEmpty())
        assertEquals(before.mapKeys { "lost." + it.key }, prefs.all.filterKeys { it.startsWith("lost.") })
        assertEquals("the unusable key was not replaced", 2, sealer.keysCreated)
        assertMissing { store.passwordFor("cache-b", true) { false } }

        // The rebuilt cache (a new id, no file yet) gets a password under the new key, and reads it again.
        val rebuilt = store.passwordFor("cache-a-2", false, newFile)
        assertEquals(rebuilt, WalletFilePasswords(prefs, sealer).passwordFor("cache-a-2", true) { false })
        assertEquals(2, sealer.keysCreated)
    }

    @Test
    fun aReadThatWorksStartsTheCountAgain() {
        store.passwordFor("cache-a", false, newFile)
        val before = entries()
        repeat(2) {
            sealer.keyUnusable = true
            repeat(2) { assertUnreadable { store.passwordFor("cache-a", true) { false } } }
            sealer.keyUnusable = false
            assertEquals(64, store.passwordFor("cache-a", true) { false }.length)
        }
        assertEquals(before, entries())
        assertEquals(1, sealer.keysCreated)
        assertTrue("the count stayed in the prefs", prefs.all.keys.all { it.startsWith("pw.") })
    }

    @Test
    fun aKeyThatStillSealsIsNeverTreatedAsLost() {
        store.passwordFor("cache-a", false, newFile)
        val before = entries()
        sealer.breakOpen = true
        repeat(5) { assertUnreadable { store.passwordFor("cache-a", true) { false } } }
        assertEquals(before, entries())
        assertEquals(1, sealer.keysCreated)
        sealer.breakOpen = false
        assertEquals(64, store.passwordFor("cache-a", true) { false }.length)
    }

    @Test
    fun aKeystoreThatMakesNoKeySetsNothingAside() {
        store.passwordFor("cache-a", false, newFile)
        val before = entries()
        sealer.keyUnusable = true
        sealer.breakCreate = true
        repeat(4) { assertUnreadable { store.passwordFor("cache-a", true) { false } } }
        assertEquals(before, entries())
        assertTrue(prefs.all.keys.none { it.startsWith("lost.") })
        // The Keystore works again and the key is still unusable: the next read treats it as lost.
        sealer.breakCreate = false
        assertMissing { store.passwordFor("cache-a", true) { false } }
        assertEquals(before.mapKeys { "lost." + it.key }, prefs.all.filterKeys { it.startsWith("lost.") })
    }

    /** UA2: "also after the user removes and adds the wallet". No entry needs the old key then. */
    @Test
    fun anUnusableKeyThatNoEntryNeedsIsReplacedAtOnce() {
        store.passwordFor("cache-a", false, newFile)
        store.delete("cache-a")
        sealer.keyUnusable = true
        val password = store.passwordFor("cache-a", false, newFile)
        assertEquals(2, sealer.keysCreated)
        assertEquals(password, WalletFilePasswords(prefs, sealer).passwordFor("cache-a", true) { false })
    }

    @Test
    fun anUnusableKeyThatAnEntryNeedsIsNotReplacedByANewWallet() {
        store.passwordFor("cache-a", false, newFile)
        val before = entries()
        sealer.keyUnusable = true
        repeat(4) { assertUnreadable { store.passwordFor("cache-b", false, newFile) } }
        assertEquals(before, entries())
        assertEquals(1, sealer.keysCreated)
    }

    @Test
    fun anEntryThatDoesNotReadBackIsNotUsed() {
        sealer.createKey()
        sealer.breakOpen = true
        assertUnreadable { store.passwordFor("cache-a", false, newFile) }
        assertTrue("an unconfirmed entry stayed", entries().isEmpty())
    }

    @Test
    fun anEntryThatIsNotSavedIsNotUsed() {
        val failing = WalletFilePasswords(NoCommitPrefs(prefs), sealer)
        assertUnreadable { failing.passwordFor("cache-a", false, newFile) }
        assertTrue(entries().isEmpty())
    }

    @Test
    fun deleteRemovesOnlyThatEntry() {
        val a = store.passwordFor("cache-a", false, newFile)
        store.passwordFor("cache-b", false, newFile)
        store.delete("cache-b")
        assertFalse(store.has("cache-b"))
        // A set-aside entry goes with its files too.
        prefs.edit().putString("pw.cache-c", "garbage").commit()
        assertMissing { store.passwordFor("cache-c", true) { false } }
        store.delete("cache-c")
        assertFalse(prefs.all.keys.any { it.endsWith("cache-c") })
        assertEquals(a, store.passwordFor("cache-a", true) { false })
    }

    @Test
    fun throwawayPasswordsAreRandomAndNeverStored() {
        val a = WalletFilePasswords.throwaway()
        val b = WalletFilePasswords.throwaway()
        assertTrue(Regex("[0-9a-f]{64}").matches(a))
        assertNotEquals(a, b)
        assertTrue(entries().isEmpty())
    }

    private fun assertMissing(block: () -> Unit) {
        try {
            block()
            fail("expected a missing password")
        } catch (_: WalletFilePasswordException.Missing) {
        }
    }

    private fun assertUnreadable(block: () -> Unit) {
        try {
            block()
            fail("expected an unreadable password")
        } catch (_: WalletFilePasswordException.Unreadable) {
        }
    }
}
