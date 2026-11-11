package one.monero.moneroone.ui.components

import io.horizontalsystems.monerokit.SyncState
import one.monero.moneroone.core.locale.localizedStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The sync ladder's text goes through the translations with its number as an argument (EXTRAS-2 E3c):
 * "Scanning 42%..." used to be built in English first, so no language had a key for it.
 */
class SyncLadderTextTest {

    @Test
    fun `each ladder text comes from a translated key`() {
        // Unit tests have no app context, so tr() gives the English source with its arguments filled in.
        val cases = listOf(
            SyncState.NotSynced(Exception("down")) to Triple(0, "Not connected", "Not connected"),
            SyncState.Connecting(waiting = false) to Triple(1, "Reaching node...", "Reaching node..."),
            SyncState.Connecting(waiting = true) to Triple(2, "Connecting...", "Connecting..."),
            SyncState.Syncing(progress = 0.01) to Triple(3, "Loading blocks...", "Loading blocks..."),
            SyncState.Syncing(progress = 0.42) to Triple(4, "Scanning %s%%...", "Scanning 42%..."),
            SyncState.Synced to Triple(5, "Synced", "Synced"),
        )
        for ((state, expected) in cases) {
            val (stage, key, english) = expected
            assertEquals(stage to english, syncStateToStage(state))
            assertTrue("no translation key for \"$key\"", key in localizedStrings)
        }
    }
}
