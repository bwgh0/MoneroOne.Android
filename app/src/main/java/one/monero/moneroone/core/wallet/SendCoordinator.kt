package one.monero.moneroone.core.wallet

import io.horizontalsystems.monerokit.BroadcastOutcomeUnknownException
import io.horizontalsystems.monerokit.TransactionRejectedException
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** A confirmation belongs to the wallet and screen that collected it. */
data class SendFlow(val walletId: String?, val id: String = UUID.randomUUID().toString())

sealed class SendState(open val flow: SendFlow? = null) {
    object Idle : SendState()
    data class Sending(override val flow: SendFlow) : SendState(flow)
    data class Success(override val flow: SendFlow, val txHash: String) : SendState(flow)
    /**
     * [unconfirmed]: the broadcast failed with no answer from the node, so the payment may have gone out.
     * The screen must not call it failed for sure, nor offer the same send again.
     */
    data class Error(override val flow: SendFlow, val message: String, val unconfirmed: Boolean = false) : SendState(flow)
}

/** UI dismissal never releases the broadcast gate or transfers a result to another screen. */
class SendCoordinator {
    class Operation internal constructor(val flow: SendFlow, val sequence: Long)

    private val mutableState = MutableStateFlow<SendState>(SendState.Idle)
    val state = mutableState.asStateFlow()
    private var inFlight: Operation? = null
    private var sequence = 0L

    @Synchronized
    fun begin(flow: SendFlow, activeWalletId: String?, validAmount: Boolean): Operation? {
        if (inFlight?.flow == flow) return null
        val error = when {
            flow.walletId == null || flow.walletId != activeWalletId ->
                "The wallet changed. Close this payment and start again."
            inFlight != null -> "A transaction is still in progress. Wait for it to finish before sending again."
            !validAmount -> "Invalid amount"
            else -> null
        }
        if (error != null) {
            mutableState.value = SendState.Error(flow, error)
            return null
        }
        return Operation(flow, ++sequence).also {
            inFlight = it
            mutableState.value = SendState.Sending(flow)
        }
    }

    /** [txHash]: the first txid of the broadcast transaction; the Sent screen shows it. [unconfirmed]: see [SendState.Error]. */
    @Synchronized
    fun finish(operation: Operation, error: String? = null, txHash: String = "", unconfirmed: Boolean = false) {
        if (inFlight != operation) return
        inFlight = null
        if (mutableState.value is SendState.Sending && mutableState.value.flow == operation.flow) {
            mutableState.value = if (error == null) SendState.Success(operation.flow, txHash)
            else SendState.Error(operation.flow, error, unconfirmed)
        }
    }

    @Synchronized
    fun dismiss(flow: SendFlow) {
        if (mutableState.value.flow == flow) mutableState.value = SendState.Idle
    }
}

/** What a failed send says about the payment. */
object SendOutcome {
    /**
     * True when the failed broadcast [e] may still have reached the network: the node did not answer, or
     * answered "double spend" (the outputs are already spent, maybe by an earlier try of this payment whose
     * answer was lost). The user checks Activity before sending again.
     */
    fun mayHaveGoneOut(e: Throwable): Boolean = when (e) {
        is BroadcastOutcomeUnknownException -> true
        is TransactionRejectedException -> "double spend" in e.message.orEmpty()
        else -> false
    }
}
