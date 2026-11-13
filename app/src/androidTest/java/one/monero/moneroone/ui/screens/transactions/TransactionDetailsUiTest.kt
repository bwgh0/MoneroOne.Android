package one.monero.moneroone.ui.screens.transactions

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.horizontalsystems.monerokit.model.TransactionInfo
import io.horizontalsystems.monerokit.model.Transfer
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import one.monero.moneroone.core.locale.tr
import one.monero.moneroone.core.network.TorConfig
import one.monero.moneroone.ui.theme.MoneroOneTheme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TransactionDetailsUiTest {
    @get:Rule val rule = createComposeRule()
    @Test fun displaysTheSameRecipientsAndFiatValuesThatCopyAllExports() {
        val tx = TransactionInfo(1, false, false, 1000000000000, 10000000, 3000000,
            "test-hash", 1790611200, "", 0, 0, 12, 0, "", listOf(Transfer(1000000000000, "test-recipient")))
        val fields = TransactionHistoryLogic.details(tx, emptyList(), "Sep 28, 2026", "$199.00", "$200.00", null)
        var copied: String? = null
        rule.setContent { MoneroOneTheme {
            TransactionDetailsContent(tx, fields, {}, {}, { copied = TransactionHistoryLogic.copyAll(fields) }, {}, false, false, {})
        } }
        rule.onNodeWithText("$199.00").assertExists()
        rule.onNodeWithText("$200.00").assertExists()
        rule.onNodeWithText("test-recipient").performScrollTo().assertIsDisplayed()
        rule.onNodeWithText(tr("Copy All Details")).performScrollTo().performClick()
        assertEquals(TransactionHistoryLogic.copyAll(fields), copied)
        // Only an incoming payment has a sender to hide.
        rule.onNodeWithText(tr("Sender address hidden by Monero privacy")).assertDoesNotExist()
    }

    @Test fun incomingPaymentSaysTheSenderIsHidden() {
        val tx = TransactionInfo(0, false, false, 1000000000000, 0, 3000000,
            "incoming-hash", 1790611200, "", 0, 1, 12, 0, "", emptyList())
        val fields = TransactionHistoryLogic.details(tx, emptyList(), "Sep 28, 2026", null, null, null)
        rule.setContent { MoneroOneTheme {
            TransactionDetailsContent(tx, fields, {}, {}, {}, {}, false, false, {})
        } }
        rule.onNodeWithText(tr("Sender address hidden by Monero privacy")).performScrollTo().assertIsDisplayed()
    }

    @Test fun unknownFeeIsOneTalkBackStopThatSaysNotAvailable() {
        // wallet2's fee for a pre-RingCT send with another wallet's inputs wraps negative.
        val tx = TransactionInfo(1, false, false, 1000000000000, -500000000000, 3000000,
            "v1-hash", 1790611200, "", 0, 0, 12, 0, "", emptyList())
        val fields = TransactionHistoryLogic.details(tx, emptyList(), "Sep 28, 2026", null, null, null)
        rule.setContent { MoneroOneTheme {
            TransactionDetailsContent(tx, fields, {}, {}, {}, {}, false, false, {})
        } }
        val row = rule.onNode(hasText(tr("Fee")) and hasText(tr("Not available"))).assertIsDisplayed().fetchSemanticsNode()
        assertEquals(listOf(tr("Fee"), tr("Not available")), row.config[SemanticsProperties.Text].map { it.text })
    }

    // DI6: with Use Tor on the screen gets no explorer action. The row is gone and the Transaction ID copy stays.
    @Test fun torOnShowsNoBlockExplorerRowAndKeepsTheTransactionIdCopy() {
        val tx = TransactionInfo(1, false, false, 1000000000000, 10000000, 3000000,
            "test-hash", 1790611200, "", 0, 0, 12, 0, "", listOf(Transfer(1000000000000, "test-recipient")))
        val fields = TransactionHistoryLogic.details(tx, emptyList(), "Sep 28, 2026", null, null, null)
        var torOn by mutableStateOf(false)
        var opened = 0
        var copied: TransactionDetailField? = null
        rule.setContent { MoneroOneTheme {
            val route = TorConfig(enabled = torOn)
            TransactionDetailsContent(tx, fields, {}, { copied = it }, {},
                if (TransactionHistoryLogic.offersExplorer(route)) { { opened++ } } else null, false, false, {})
        } }
        rule.onNodeWithText(tr("View in Block Explorer")).performScrollTo().performClick()
        assertEquals(1, opened)
        torOn = true
        rule.onNodeWithText(tr("View in Block Explorer")).assertDoesNotExist()
        rule.onNodeWithContentDescription(tr("Copy %s", tr("Transaction ID"))).performScrollTo().performClick()
        assertEquals("test-hash", copied?.value)
        rule.onNodeWithText(tr("Copy All Details")).performScrollTo().assertIsDisplayed()
        assertEquals(1, opened)
    }
}
