package one.monero.moneroone.core.wallet

import io.horizontalsystems.monerokit.BroadcastOutcomeUnknownException
import io.horizontalsystems.monerokit.PartialBroadcastException
import io.horizontalsystems.monerokit.TransactionNotSentException
import io.horizontalsystems.monerokit.TransactionRejectedException
import one.monero.moneroone.core.locale.localizedStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SendCoordinatorTest {
    @Test
    fun `leaving sending screen suppresses its late success without allowing another broadcast`() {
        val coordinator = SendCoordinator()
        val paymentA = SendFlow("wallet-a")
        val operation = coordinator.begin(paymentA, "wallet-a", true)!!
        coordinator.dismiss(paymentA)

        val paymentB = SendFlow("wallet-a")
        assertNull(coordinator.begin(paymentB, "wallet-a", true))
        val blocked = coordinator.state.value
        assertTrue(blocked is SendState.Error)
        assertEquals(paymentB, blocked.flow)

        coordinator.finish(operation)
        assertEquals(blocked, coordinator.state.value)
        assertNotNull(coordinator.begin(paymentB, "wallet-a", true))
    }

    @Test
    fun `completion while no send screen is open cannot prepopulate the next payment`() {
        val coordinator = SendCoordinator()
        val flow = SendFlow("wallet-a")
        val operation = coordinator.begin(flow, "wallet-a", true)!!
        coordinator.dismiss(flow)
        coordinator.finish(operation)
        assertEquals(SendState.Idle, coordinator.state.value)
    }

    @Test
    fun `confirmation collected for another wallet is rejected`() {
        val coordinator = SendCoordinator()
        assertNull(coordinator.begin(SendFlow("wallet-a"), "wallet-b", true))
        assertTrue(coordinator.state.value is SendState.Error)
        assertNotNull(coordinator.begin(SendFlow("wallet-b"), "wallet-b", true))
    }

    @Test
    fun `duplicate confirmations and stale completions cannot release a newer operation`() {
        val coordinator = SendCoordinator()
        val flow = SendFlow("wallet-a")
        val first = coordinator.begin(flow, "wallet-a", true)!!
        assertNull(coordinator.begin(flow, "wallet-a", true))
        assertEquals(SendState.Sending(flow), coordinator.state.value)
        coordinator.finish(first, "failed")
        val second = coordinator.begin(flow, "wallet-a", true)!!
        coordinator.finish(first)
        assertEquals(SendState.Sending(flow), coordinator.state.value)
        assertNull(coordinator.begin(flow, "wallet-a", true))
        coordinator.finish(second)
        assertEquals(SendState.Success(flow, ""), coordinator.state.value)
    }

    @Test
    fun `disposing an older screen cannot dismiss a new screens result`() {
        val coordinator = SendCoordinator()
        val old = SendFlow("wallet-a")
        val current = SendFlow("wallet-b")
        val operation = coordinator.begin(current, "wallet-b", true)!!
        coordinator.finish(operation)
        coordinator.dismiss(old)
        assertEquals(SendState.Success(current, ""), coordinator.state.value)
    }

    @Test
    fun `missing wallet and invalid amount do not acquire broadcast gate`() {
        val coordinator = SendCoordinator()
        assertNull(coordinator.begin(SendFlow(null), null, true))
        assertNull(coordinator.begin(SendFlow("wallet-a"), "wallet-a", false))
        assertNotNull(coordinator.begin(SendFlow("wallet-a"), "wallet-a", true))
    }

    @Test
    fun `success carries the txid for the Sent screen`() {
        val coordinator = SendCoordinator()
        val flow = SendFlow("wallet-a")
        val operation = coordinator.begin(flow, "wallet-a", true)!!
        coordinator.finish(operation, txHash = "abc123")
        assertEquals(SendState.Success(flow, "abc123"), coordinator.state.value)
    }

    @Test
    fun `a broadcast with no answer ends as unconfirmed, not failed`() {
        val coordinator = SendCoordinator()
        val flow = SendFlow("wallet-a")
        val operation = coordinator.begin(flow, "wallet-a", true)!!
        coordinator.finish(operation, "Send Transaction failed: no connection to daemon.", unconfirmed = true)
        assertEquals(SendState.Error(flow, "Send Transaction failed: no connection to daemon.", true), coordinator.state.value)
    }

    @Test
    fun `only a lost answer or a double spend may have gone out`() {
        assertTrue(SendOutcome.mayHaveGoneOut(BroadcastOutcomeUnknownException("Send Transaction failed: no connection to daemon.")))
        // The outputs are already spent: maybe by an earlier try of this payment whose answer was lost.
        assertTrue(SendOutcome.mayHaveGoneOut(TransactionRejectedException("Send Transaction failed: transaction <ab> was rejected by daemon with status: Failed. Reason: double spend")))
        assertFalse(SendOutcome.mayHaveGoneOut(TransactionRejectedException("Send Transaction failed: transaction <ab> was rejected by daemon with status: Failed. Reason: fee too low")))
        assertFalse(SendOutcome.mayHaveGoneOut(TransactionNotSentException()))
        assertFalse(SendOutcome.mayHaveGoneOut(IllegalStateException("Send Transaction failed: daemon is busy. Please try again later.")))
        assertFalse(SendOutcome.mayHaveGoneOut(IllegalStateException("Create Transaction failed: not enough money")))
    }

    @Test
    fun `a payment of several transactions that sent a part says so`() {
        // The kit throws it only when the node refused the rest (iOS R-IE8).
        val partial = PartialBroadcastException("Send Transaction failed: transaction <cd> was rejected by daemon with status: Failed. Reason: fee too low")
        assertTrue(SendOutcome.partlySent(partial))
        // It keeps every rule of an unknown outcome: no "failed", no second send of the same payment.
        assertTrue(SendOutcome.mayHaveGoneOut(partial))
        // A part went out and the reply for the rest was lost, or the rest hit a double spend: the kit throws a
        // plain unknown outcome, so the screen shows the status-unknown text, still with no retry.
        for (lost in listOf(
            "Send Transaction failed: no connection to daemon.",
            "Send Transaction failed: transaction <cd> was rejected by daemon with status: Failed. Reason: double spend"
        )) {
            assertFalse(SendOutcome.partlySent(BroadcastOutcomeUnknownException(lost)))
            assertTrue(SendOutcome.mayHaveGoneOut(BroadcastOutcomeUnknownException(lost)))
        }
        assertFalse(SendOutcome.partlySent(TransactionRejectedException("Send Transaction failed: transaction <ab> was rejected by daemon with status: Failed. Reason: double spend")))
        assertFalse(SendOutcome.partlySent(IllegalStateException("Send Transaction failed: daemon is busy. Please try again later.")))

        val coordinator = SendCoordinator()
        val flow = SendFlow("wallet-a")
        val operation = coordinator.begin(flow, "wallet-a", true)!!
        coordinator.finish(operation, partial.message, unconfirmed = true, partlySent = true)
        assertEquals(SendState.Error(flow, partial.message!!, unconfirmed = true, partlySent = true), coordinator.state.value)
    }

    @Test
    fun `the partly-sent screen text has translations`() {
        // SendScreen's SendPhase.ERROR copy for a send that sent a part.
        assertTrue("Part of this payment was sent. Check your transactions before you send again." in localizedStrings)
    }

    @Test
    fun `the unknown-outcome screen text has translations`() {
        // SendScreen's SendPhase.ERROR copy for an unconfirmed send.
        assertTrue("Transaction Status Unknown" in localizedStrings)
        assertTrue("The node did not confirm this transaction. It may have gone through. Check Activity before you send it again." in localizedStrings)
    }
}
