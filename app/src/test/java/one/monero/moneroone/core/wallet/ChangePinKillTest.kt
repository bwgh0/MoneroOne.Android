package one.monero.moneroone.core.wallet

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Change PIN cut off by a process kill (iOS IG4, IG5). Each write to the store is a point where the
 * process can die, and the next launch reads what the store holds then. The lock screen and each in-app
 * PIN check read the active wallet's entry, so every wallet must be on one PIN (the old or the new) at
 * each of those points. The seed entries do not depend on the PIN and must not change.
 */
class ChangePinKillTest {

    private val ids = listOf("wallet-a", "wallet-b", "wallet-c")
    private val prefs = FakeSharedPreferences()
    private val secrets = WalletSecrets(prefs)

    private fun words(id: String) = List(25) { "$id-word$it" }

    private fun threeWalletsOnTheOldPin() {
        ids.forEach {
            secrets.saveSeed(it, words(it), SeedType.ELECTRUM_25)
            secrets.savePinHash(it, OLD)
        }
    }

    @Test
    fun aKillAtAnyWriteLeavesEveryWalletOnOnePin() {
        threeWalletsOnTheOldPin()
        val afterEachWrite = mutableListOf<List<String?>>()
        prefs.afterWrite = { afterEachWrite += ids.map { secrets.pinHash(it) } }

        assertTrue(secrets.savePinHashes(ids, NEW))

        assertTrue(afterEachWrite.isNotEmpty())
        afterEachWrite.forEachIndexed { write, entries ->
            assertEquals("after write ${write + 1} the wallets are on different PINs", 1, entries.toSet().size)
        }
        assertEquals(ids.map { NEW }, afterEachWrite.last())
        ids.forEach { assertEquals(words(it) to SeedType.ELECTRUM_25, secrets.loadSeed(it)) }
    }

    @Test
    fun aWriteThatFailsKeepsEveryWalletOnTheOldPin() {
        threeWalletsOnTheOldPin()
        prefs.commitWorks = false
        prefs.failedCommitChangesMemory = true

        assertFalse(secrets.savePinHashes(ids, NEW))

        ids.forEach {
            assertEquals(OLD, secrets.pinHash(it))
            assertEquals(words(it) to SeedType.ELECTRUM_25, secrets.loadSeed(it))
        }
    }

    private companion object {
        const val OLD = "600000:aa:bb"
        const val NEW = "600000:cc:dd"
    }
}
