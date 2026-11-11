package one.monero.moneroone.core.wallet

import io.horizontalsystems.hdwalletkit.Mnemonic
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

/**
 * B2 (AUDIT-FIXES.md): Create and Restore never make a wallet from an empty or bad word list. Every add
 * (createWallet and restoreWallet) runs SeedValidation.validate before anything is saved; these lists fail
 * it before any native key derivation.
 */
class EmptySeedGuardTest {

    private val bip39 = Mnemonic().generate(Mnemonic.EntropyStrength.VeryHigh)

    @Test
    fun `the generator makes 24 list words with a good checksum`() {
        assertEquals(24, bip39.size)
        Mnemonic().validate(bip39)
    }

    @Test
    fun `an empty list is refused for every seed type`() {
        for (type in SeedType.values()) {
            assertThrows(type.name, InvalidSeedException::class.java) { SeedValidation.validate(emptyList(), type) }
            assertThrows(type.name, InvalidSeedException::class.java) { SeedValidation.validate(listOf(""), type) }
            assertThrows(type.name, InvalidSeedException::class.java) { SeedValidation.validate(List(24) { "" }, type) }
        }
    }

    @Test
    fun `a bad BIP39 list is refused`() {
        // A word not in the list.
        assertThrows(InvalidSeedException::class.java) { SeedValidation.validate(bip39.dropLast(1) + "notaword", SeedType.BIP39_24) }
        // Too short, too long.
        assertThrows(InvalidSeedException::class.java) { SeedValidation.validate(bip39.dropLast(1), SeedType.BIP39_24) }
        assertThrows(InvalidSeedException::class.java) { SeedValidation.validate(bip39 + bip39.first(), SeedType.BIP39_24) }
        // A bad checksum: "zoo" x24 (the good 24th word is "vote"). The BIP39 check itself refuses it,
        // before any native step.
        assertThrows(Exception::class.java) { Mnemonic().validate(List(24) { "zoo" }) }
        assertThrows(InvalidSeedException::class.java) { SeedValidation.validate(List(24) { "zoo" }, SeedType.BIP39_24) }
    }
}
