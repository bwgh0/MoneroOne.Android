package one.monero.moneroone.core.wallet.seed

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import one.monero.moneroone.core.wallet.seed.SeedTestSupport.hex
import one.monero.moneroone.core.wallet.seed.SeedTestSupport.unhex
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

/**
 * polyseed_crypt (Polyseed's own passphrase, as Cake uses it). Goldens: the
 * iOS kit's SeedPassphraseTests (`polyseed_crypt(ref_en1, "password")`) and
 * the C library's `encrypted_en` vector (polyseed-vectors.json).
 */
class PolyseedCryptTest {

    private val en1 = "raven tail swear infant grief assist regular lamp duck valid someone little harsh puppy airport language"

    /** iOS golden: polyseed_crypt(ref_en1, "password"). */
    private val en1Encrypted = "soup festival edge attend unusual hawk slush grocery lady still knock way bubble shallow receive admit"

    private val vectors: List<JsonObject> by lazy {
        val text = checkNotNull(javaClass.classLoader?.getResourceAsStream("polyseed-vectors.json")).bufferedReader().readText()
        Json.parseToJsonElement(text).jsonArray.map { it.jsonObject }
    }

    private fun JsonObject.str(key: String) = getValue(key).jsonPrimitive.content

    @Before
    fun setUp() = SeedTestSupport.init()

    private val english get() = SeedWordLists.polyseed.first { it.spec.englishName == "English" }

    private fun data(phrase: String): Polyseed.Data {
        val decoded = Polyseed.decode(phrase)
        assertEquals(Polyseed.Status.OK, decoded.status)
        return checkNotNull(decoded.data)
    }

    @Test
    fun `encrypting ref_en1 with password gives the iOS golden, and decrypting gives it back`() {
        val plain = data(en1)
        val encrypted = Polyseed.crypt(plain, "password")
        assertTrue(encrypted.isEncrypted)
        assertEquals(plain.birthday, encrypted.birthday)
        assertEquals(en1Encrypted, Polyseed.encode(encrypted, english))
        // The input is not changed.
        assertFalse(plain.isEncrypted)
        assertEquals(en1, Polyseed.encode(plain, english))

        val decrypted = Polyseed.crypt(data(en1Encrypted), "password")
        assertFalse(decrypted.isEncrypted)
        assertEquals(en1, Polyseed.encode(decrypted, english))
        assertEquals(hex(plain.secret), hex(decrypted.secret))
        assertEquals(plain.checksum, decrypted.checksum)
    }

    @Test
    fun `the C library's encrypted vector decrypts to its random secret`() {
        val vector = vectors.single { it.str("name") == "encrypted_en" }
        val encrypted = data(vector.str("phrase"))
        assertTrue(encrypted.isEncrypted)
        assertEquals(vector.str("secretHex"), hex(encrypted.secret))

        val plain = Polyseed.crypt(encrypted, "password")
        assertFalse(plain.isEncrypted)
        assertEquals(0, plain.features)
        assertEquals(encrypted.birthday, plain.birthday)
        // polyseed_create's secret: the 19 random bytes, the 2 unused high bits cleared.
        val random = unhex(vector.str("randHex"))
        random[18] = (random[18].toInt() and 0x3F).toByte()
        assertEquals(hex(random.copyOf(32)), hex(plain.secret))
        // The plain phrase decodes, and encrypting it again gives the vector's phrase.
        val plainPhrase = Polyseed.encode(plain, english)
        assertEquals(Polyseed.Status.OK, Polyseed.decode(plainPhrase).status)
        assertEquals(vector.str("phrase"), Polyseed.encode(Polyseed.crypt(data(plainPhrase), "password"), english))
    }

    @Test
    fun `a wrong passphrase gives another valid plain Polyseed`() {
        // Polyseed has no check on the passphrase: a wrong one opens an empty wallet.
        val wrong = Polyseed.crypt(data(en1Encrypted), "Password")
        assertFalse(wrong.isEncrypted)
        val phrase = Polyseed.encode(wrong, english)
        assertNotEquals(en1, phrase)
        assertEquals(Polyseed.Status.OK, Polyseed.decode(phrase).status)
    }

    @Test
    fun `the passphrase is read in its NFKD form`() {
        val plain = data(en1)
        val nfc = Polyseed.encode(Polyseed.crypt(plain, "Grüße ﬁ"), english)
        val nfd = Polyseed.encode(Polyseed.crypt(plain, "Grüße ﬁ"), english)
        val nfkd = Polyseed.encode(Polyseed.crypt(plain, "Grüße fi"), english)
        assertEquals(nfc, nfd)
        assertEquals(nfc, nfkd)
        assertNotEquals(nfc, en1Encrypted)
    }

    @Test
    fun `an empty passphrase is refused`() {
        try {
            Polyseed.crypt(data(en1), "")
            fail("crypt took an empty passphrase")
        } catch (_: IllegalArgumentException) {
        }
    }
}
