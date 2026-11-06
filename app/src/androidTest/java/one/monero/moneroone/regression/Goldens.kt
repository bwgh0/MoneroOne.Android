package one.monero.moneroone.regression

import io.horizontalsystems.monerokit.Seed
import io.horizontalsystems.monerokit.toElectrum
import one.monero.moneroone.core.wallet.SeedValidation
import one.monero.moneroone.core.wallet.seed.Ed25519Scalar
import org.json.JSONArray

/**
 * Golden seeds with known answers (public test seeds, no funds): legacy-vectors.json (every wallet2
 * language), the BIP39 "abandon x23 art" and English "velvet" goldens of NativeWalletCreationTest, and
 * the valid entries of polyseed-vectors.json (spend key from the Polyseed reference vectors).
 * [words] is what the app hands wallet2's recovery (BIP39 and Polyseed already converted, as the app does).
 */
object Goldens {

    class Golden(val name: String, val words: List<String>, val address: String?, val spendKey: String?, val birthdayUnix: Long? = null)

    private fun resource(name: String): JSONArray {
        val stream = checkNotNull(javaClass.classLoader?.getResourceAsStream(name)) { "$name is missing from the test APK" }
        return JSONArray(stream.bufferedReader().readText())
    }

    private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it) }

    private fun unhex(s: String) = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }

    fun legacy(): List<Golden> {
        val array = resource("legacy-vectors.json")
        return (0 until array.length()).map { i ->
            val o = array.getJSONObject(i)
            Golden(
                "legacy ${o.getString("lang")} (${o.getString("source")}) #$i",
                o.getString("phrase").split(" ").filter { it.isNotBlank() },
                o.getString("address"),
                hex(Ed25519Scalar.reduce32(unhex(o.getString("keyHex"))))
            )
        }
    }

    fun bip39(): List<Golden> = listOf(
        Golden(
            "BIP39 abandon x23 art",
            (Seed.Bip39(List(23) { "abandon" } + "art", "").toElectrum() as Seed.Electrum).mnemonic,
            "43Xuqb8woKbELkxbc4U8ZEMk87rx8VingbtWmxXpFiJK6mKHJuK8bGGTrndC4y6DmGPdwQDyJaWgu6ZXCKNfeoRSVMTUBCX",
            "4fe2e8fa6ad56846a4b70b5cf85a8a5ff310d8eb5daaf5b11af9591d79fc0a02"
        ),
        Golden(
            "English velvet",
            ("velvet lymph giddy number token physics poetry unquoted nibs useful sabotage limits benches " +
                "lifestyle eden nitrogen anvil fewest avoid batch vials washing fences goat unquoted").split(" "),
            "42ey1afDFnn4886T7196doS9GPMzexD9gXpsZJDwVjeRVdFCSoHnv7KPbBeGpzJBzHRCAs9UxqeoyFQMYbqSWYTfJJQAWDm",
            "148d78d2aba7dbca5cd8f6abcfb0b3c009ffbdbea1ff373d50ed94d78286640e"
        )
    )

    fun polyseed(): List<Golden> {
        val array = resource("polyseed-vectors.json")
        return (0 until array.length()).mapNotNull { i ->
            val o = array.getJSONObject(i)
            if (o.optInt("status", -1) != 0 || o.optBoolean("encrypted", false) || o.optInt("coin", -1) != 0) return@mapNotNull null
            val phrase = o.getString("phrase")
            Golden(
                "polyseed ${o.getString("name")}",
                SeedValidation.polyseedLegacyWords(phrase.split(" ").filter { it.isNotBlank() }),
                null,
                o.getString("spendKeyHex"),
                o.optLong("birthdayUnix")
            )
        }
    }

    fun all(): List<Golden> = legacy() + bip39() + polyseed()
}
