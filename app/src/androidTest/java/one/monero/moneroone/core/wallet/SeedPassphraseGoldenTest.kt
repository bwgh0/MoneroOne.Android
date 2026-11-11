package one.monero.moneroone.core.wallet

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import one.monero.moneroone.core.wallet.seed.SeedWordLists
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * On a device: a seed and passphrase restore through the app's whole chain
 * (SeedPassphraseDerivation, then SeedValidation.validate, the kit handoff
 * the add runs: kitSeed, key checks and the primary address from the real
 * wallet2) to the iOS goldens, so the same seed and passphrase open the same
 * funds on both apps. The primary address here is the one the kit derives
 * from the stored seed (seedPrimaryAddress), which Receive's VERIFIED check
 * compares with the wallet file (must-not-break item 7).
 *
 * Goldens: the iOS app's SeedPassphraseDerivationTests and the iOS kit's
 * SeedPassphraseTests (MoneroKit.Swift). Public test seeds with no funds.
 */
@RunWith(AndroidJUnit4::class)
class SeedPassphraseGoldenTest {

    private class Case(val name: String, val words: String, val passphrase: String, val effectiveWords: String?, val type: SeedType, val address: String)

    private val cases = listOf(
        Case(
            "25 words, wallet2 seed offset",
            LEGACY_WORDS, "password",
            "atom dual oneself aching rigid money dejected scamper navy axle acoustic much waist nobody fossil lectures below womanly aching jerseys cowl magically cuffs double acoustic",
            SeedType.ELECTRUM_25,
            "421Vsiy2LPfQ6ysDPS3vMyg5HTxDQvYjVKBmG4zVknn11Ah4TRuyqYrHLN1Y4x5ymM3UWzRBXamadcUwwM5ZRLpRR2Xf3US"
        ),
        Case(
            "25 words, unicode offset",
            LEGACY_WORDS, "Grüße, Zoë 🔑",
            "abbey speedy yoga degrees thirsty ungainly also gills wiggle sushi tossed gone fawns calamity adventure exult altitude answers haystack wobbly hoax afield rated return degrees",
            SeedType.ELECTRUM_25,
            "44brnfse17hd22wHkBmwXh7wBsXwGKV3y4FXgGCPkipADWbjEv4eQMpY3G7gYg7s1H6aAWdbTXJjR1yvUuHbk3uqLyd5rSw"
        ),
        Case(
            "16 words, plain Polyseed with a seed offset (Feather)",
            POLYSEED_WORDS, "password",
            "gauze problems online extra films zinger onward godfather faulty daytime weird gasp hiker exotic joking vowels rejoices saved input ugly waffle giddy hockey ivory ugly",
            SeedType.ELECTRUM_25,
            "49W8oi73Wh19bcrmXyunPeK4ynXcFjmsJdtRFBeTmMSwANiL2edNeyFDbe1iY48ZjCFLRRqs4tyb7U4FVKFk3G547D439DG"
        ),
        Case(
            "16 words, encrypted Polyseed (Cake)",
            POLYSEED_ENCRYPTED, "password",
            POLYSEED_WORDS,
            SeedType.POLYSEED_16,
            POLYSEED_ADDRESS
        ),
        Case(
            "24 words, BIP39 passphrase",
            (List(23) { "abandon" } + "art").joinToString(" "), "TREZOR",
            "orphans afar wonders suffice hectare because fossil earth copy mohawk hawk pyramid beer piloted aspire yellow adept liar tutor jolted quote irony kiosk meant kiosk",
            SeedType.ELECTRUM_25,
            "451xHkV2YE6F2bPjYrGXUDDBFPZ4WirAWSkAUp2ATCHA4FjZVQLUEUyctc2JCHMdMeiLpkSFqkmM6HrCpJSLGeC75EVqMiq"
        )
    )

    @Before
    fun setUp() = SeedWordLists.initialize(InstrumentationRegistry.getInstrumentation().targetContext)

    @Test
    fun everySeedTypeWithItsPassphraseOpensTheIosWallet() {
        for (case in cases) {
            val restored = SeedPassphraseDerivation.restore(case.words.split(" "), case.passphrase)
            assertEquals(case.name, case.effectiveWords, restored.words.joinToString(" "))
            assertEquals(case.name, case.type, restored.seedType)
            assertEquals(case.name, case.words, restored.displayWords.joinToString(" "))
            val validated = SeedValidation.validate(restored.words, restored.seedType)
            assertEquals(case.name, case.address, validated.primaryAddress)
            // The kit opens the stored words with no passphrase of its own.
            assertEquals(case.name, "", validated.electrum.passphrase)
        }
    }

    @Test
    fun theWordsWithoutThePassphraseStayTheirOwnWallet() {
        // Fund safety: a normal wallet's address is unchanged by this work.
        assertEquals(POLYSEED_ADDRESS, SeedValidation.validate(POLYSEED_WORDS.split(" "), SeedType.POLYSEED_16).primaryAddress)
        for (case in cases) {
            val restored = SeedPassphraseDerivation.restore(case.words.split(" "), case.passphrase)
            // The written-down words alone: another wallet, or (an encrypted Polyseed) no wallet.
            val plain = try {
                SeedValidation.validate(restored.displayWords, restored.displayType).primaryAddress
            } catch (_: InvalidSeedException) {
                null
            }
            assertNotEquals(case.name, case.address, plain)
            if (case.words == POLYSEED_ENCRYPTED) assertNull(case.name, plain)
        }
    }

    private companion object {
        const val LEGACY_WORDS = "sequence atlas unveil summon pebbles tuesday beer rudely snake rockets different fuselage woven tagged bested dented vegan hover rapid fawns obvious muppet randomly seasons randomly"
        const val POLYSEED_WORDS = "raven tail swear infant grief assist regular lamp duck valid someone little harsh puppy airport language"
        const val POLYSEED_ENCRYPTED = "soup festival edge attend unusual hawk slush grocery lady still knock way bubble shallow receive admit"
        const val POLYSEED_ADDRESS = "47AjPj7DVPQVGGXJXbbTMZWcKQDejGHYZChVkeujy8qPLjKkgdsxge4DzvkRMgU4sDUigGLuBN9stKBMowhuXH2HJHWAuRf"
    }
}
