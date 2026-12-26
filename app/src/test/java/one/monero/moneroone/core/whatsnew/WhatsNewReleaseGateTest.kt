package one.monero.moneroone.core.whatsnew

import one.monero.moneroone.BuildConfig
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The release gate: a release never ships without What's New notes, unless it is a listed hotfix.
 * CI runs it after it stamps the versionName from the tag; scripts/release.sh checks the same lists.
 */
class WhatsNewReleaseGateTest {
    @Test
    fun `the app version has What's New notes or is a listed hotfix`() {
        val name = BuildConfig.VERSION_NAME
        val app = NotesVersion.parse(name)
        assertNotNull("versionName $name is not a version", app)
        val hasNotes = WhatsNewNotes.entries.any { it.version == app }
        assertTrue(
            "versionName $name has no What's New entry. Add its notes to WhatsNewNotes.entries, " +
                "or add it to WhatsNewNotes.hotfixes when it ships with none.",
            hasNotes || app in WhatsNewNotes.hotfixes
        )
    }

    @Test
    fun `a hotfix has no notes of its own`() {
        WhatsNewNotes.hotfixes.forEach { hotfix ->
            assertFalse("$hotfix is a hotfix and has notes", WhatsNewNotes.entries.any { it.version == hotfix })
        }
    }
}
