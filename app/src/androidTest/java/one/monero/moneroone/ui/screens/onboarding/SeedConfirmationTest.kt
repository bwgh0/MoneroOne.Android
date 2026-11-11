package one.monero.moneroone.ui.screens.onboarding

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import one.monero.moneroone.core.locale.tr
import one.monero.moneroone.ui.theme.MoneroOneTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** B4 (AUDIT-FIXES.md): "I have written down my seed phrase" confirms the words on screen, never new ones. */
@RunWith(AndroidJUnit4::class)
class SeedConfirmationTest {
    @get:Rule val rule = createComposeRule()

    private val first = List(24) { "abandon" }
    private val second = List(24) { "zoo" }

    @Test fun newWordsStartUnchecked() {
        var words by mutableStateOf(first)
        var confirmed = 0
        rule.setContent { MoneroOneTheme { SeedConfirmation(seed = words, onConfirmed = { confirmed++ }) } }

        rule.onNodeWithText(tr("Create Wallet")).assertIsNotEnabled()
        rule.onNodeWithText(tr("I have written down my seed phrase")).performClick()
        rule.onNodeWithText(tr("Create Wallet")).assertIsEnabled()

        // New words (a restarted Create): the switch is off again.
        words = second
        rule.waitForIdle()
        rule.onNodeWithText(tr("Create Wallet")).assertIsNotEnabled()
        rule.onNodeWithText(tr("Create Wallet")).performClick()
        assertEquals(0, confirmed)

        // Checked for the new words, Create Wallet goes on.
        rule.onNodeWithText(tr("I have written down my seed phrase")).performClick()
        rule.onNodeWithText(tr("Create Wallet")).assertIsEnabled().performClick()
        assertEquals(1, confirmed)
    }
}
