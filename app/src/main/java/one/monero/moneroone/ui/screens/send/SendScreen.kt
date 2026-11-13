package one.monero.moneroone.ui.screens.send

import one.monero.moneroone.core.contacts.Contact
import one.monero.moneroone.core.contacts.ContactStore
import one.monero.moneroone.core.contacts.Contacts
import one.monero.moneroone.core.locale.tr
import one.monero.moneroone.core.wallet.SendAddressCheck
import one.monero.moneroone.core.wallet.SendWait
import one.monero.moneroone.data.model.Currency
import one.monero.moneroone.data.util.AmountInput
import one.monero.moneroone.data.util.MoneyFormat
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.DisposableEffect
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.Backspace
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Cancel
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.filled.WifiOff
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.horizontalsystems.monerokit.MoneroKit
import io.horizontalsystems.monerokit.SignedTransaction
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import one.monero.moneroone.core.openalias.OpenAlias
import one.monero.moneroone.core.openalias.OpenAliasName
import one.monero.moneroone.core.openalias.OpenAliasSummary
import one.monero.moneroone.core.openalias.RecipientInput
import one.monero.moneroone.core.util.NetworkMonitor
import one.monero.moneroone.core.wallet.ReviewFee
import one.monero.moneroone.core.wallet.ReviewFeeResult
import one.monero.moneroone.core.wallet.ReviewFeeState
import one.monero.moneroone.core.wallet.SendState
import one.monero.moneroone.core.wallet.SendFlow
import one.monero.moneroone.core.wallet.SendRequest
import one.monero.moneroone.core.wallet.SeedValidation
import one.monero.moneroone.core.wallet.SendNameStore
import one.monero.moneroone.core.wallet.SendNames
import one.monero.moneroone.core.wallet.TransferReview
import one.monero.moneroone.core.wallet.TransferDestination
import one.monero.moneroone.core.wallet.TransferTo
import one.monero.moneroone.core.wallet.WalletInfo
import one.monero.moneroone.core.wallet.WalletViewModel
import one.monero.moneroone.paymentlinks.EnvelopeDraft
import one.monero.moneroone.paymentlinks.LinkNames
import one.monero.moneroone.paymentlinks.rememberDaemonHeight
import one.monero.moneroone.paymentlinks.PaymentLinkCodec
import one.monero.moneroone.paymentlinks.PaymentLinkParse
import one.monero.moneroone.paymentlinks.EnvelopeCardFace
import one.monero.moneroone.paymentlinks.LinkSendResult
import one.monero.moneroone.paymentlinks.envelopeFigures
import one.monero.moneroone.paymentlinks.shareLink
import one.monero.moneroone.paymentlinks.PaymentLinkRecipientToken
import one.monero.moneroone.paymentlinks.PaymentLinkReview
import one.monero.moneroone.paymentlinks.PaymentLinksViewModel
import one.monero.moneroone.paymentlinks.fundingFailedBeforeBroadcast
import one.monero.moneroone.paymentlinks.linkFundingErrorText
import one.monero.moneroone.paymentlinks.linkFundingUnconfirmed
import one.monero.moneroone.ui.components.AuthGateDialog
import one.monero.moneroone.ui.components.BlockOverlays
import one.monero.moneroone.ui.components.CapsuleShape
import one.monero.moneroone.ui.components.DismissTextButton
import one.monero.moneroone.ui.components.FieldShape
import one.monero.moneroone.ui.components.GlassButton
import one.monero.moneroone.ui.components.GlassCard
import one.monero.moneroone.ui.components.MoneroTextField
import one.monero.moneroone.ui.components.Motion
import one.monero.moneroone.ui.components.OnNavEntryEnd
import one.monero.moneroone.ui.components.PrimaryButton
import one.monero.moneroone.ui.components.ShrinkToFitText
import one.monero.moneroone.ui.components.dropObscuredTouches
import one.monero.moneroone.ui.theme.ErrorRed
import one.monero.moneroone.ui.theme.MoneroOrange
import one.monero.moneroone.ui.theme.MoneroTheme
import one.monero.moneroone.ui.theme.MonoCaption
import one.monero.moneroone.ui.theme.SuccessGreen
import one.monero.moneroone.ui.theme.TabularFigures
import one.monero.moneroone.ui.theme.WarningYellow
import one.monero.moneroone.ui.theme.truncateMiddle

internal enum class SendPhase { ADDRESS, AMOUNT, REVIEW, SENDING, SUCCESS, ERROR }

/** Where Send's pre-filled amount came from; the amount step says which (iOS AmountPrefill). */
enum class SendPrefillSource { QR_CODE, LINK }

/** A `monero:` link that arrived while Send is open, already checked by the caller. */
class OpenSendLink(val address: String, val amount: String?)

/**
 * Whether an open Send takes a new payment link (android-findings M2). Only a Send with nothing in it
 * does: the Address step with no recipient, amount or note typed and Send as a link off. That is the same
 * as opening Send from the link. Any other open Send refuses it (the caller says so in an alert), so a
 * link from another app never replaces a recipient or an amount the user already sees, at Review least of
 * all. iOS SendFlowView.apply still replaces them up to Review. A Transfer never takes one: its
 * destination is one of your wallets.
 */
internal fun acceptsPaymentLink(phase: SendPhase, confirmed: Boolean, entered: Boolean, transfer: Boolean = false): Boolean =
    !transfer && !confirmed && !entered && phase == SendPhase.ADDRESS

/** Keeps a Send's identity in saved state, so a recreated screen still gets its own send result. */
private val SendFlowSaver = listSaver<SendFlow, String?>(
    save = { listOf(it.walletId, it.id) },
    restore = { SendFlow(walletId = it[0], id = requireNotNull(it[1])) }
)

/** What system back does on a Send step. */
internal sealed interface SendBack {
    /** Leave Send. */
    object Close : SendBack

    /** Go back one step. */
    data class Step(val to: SendPhase) : SendBack

    /** Nothing: the step has no back. */
    object Blocked : SendBack
}

/**
 * System back on each Send step (iOS SendFlowView). Address closes Send; Amount and Review go
 * back one step. Sending, Success and Error have no back: back must never leave a broadcast in
 * flight, and Success and Error leave only through their own buttons (Done, Try Again, Close).
 * A [transfer] starts on Amount, so back there leaves Send for the Transfer screen.
 */
internal fun sendBack(phase: SendPhase, transfer: Boolean = false): SendBack = when (phase) {
    SendPhase.ADDRESS -> SendBack.Close
    SendPhase.AMOUNT -> if (transfer) SendBack.Close else SendBack.Step(SendPhase.ADDRESS)
    SendPhase.REVIEW -> SendBack.Step(SendPhase.AMOUNT)
    SendPhase.SENDING, SendPhase.SUCCESS, SendPhase.ERROR -> SendBack.Blocked
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SendScreen(
    walletViewModel: WalletViewModel,
    initialAddress: String? = null,
    initialAmount: String? = null,
    prefillSource: SendPrefillSource? = null,
    incomingLink: OpenSendLink? = null,
    onIncomingLink: (link: OpenSendLink, accepted: Boolean) -> Unit = { _, _ -> },
    initialName: String? = null,
    /** A Transfer: Send's amount step under the To card (This Wallet or another of your wallets). */
    transfer: Boolean = false,
    onBack: () -> Unit,
    onScanQr: () -> Unit,
    onSent: () -> Unit,
    // Payment links: the Link capsule, and claim links pasted into the recipient field.
    paymentLinks: PaymentLinksViewModel? = null,
    onClaimLink: (String) -> Unit = {}
) {
    BlockOverlays()
    val walletState by walletViewModel.walletState.collectAsState()
    val flow = rememberSaveable(saver = SendFlowSaver) { SendFlow(walletViewModel.activeWallet.value?.id) }
    val sharedSendState by walletViewModel.sendState.collectAsState()
    val sendState = sharedSendState.takeIf { it.flow == flow } ?: SendState.Idle
    val wallets by walletViewModel.wallets.collectAsState()

    // A Transfer goes to the main address of the wallet under To, checked as a typed address is:
    // This Wallet first, then your other wallets (iOS TransferPartiesCard). It does not remember
    // the last choice. With no open wallet, Transfer closes.
    val isTransfer = transfer
    val current by walletViewModel.activeWallet.collectAsState()
    if (isTransfer && current == null) {
        LaunchedEffect(Unit) { onBack() }
        return
    }
    var transferChosenId by rememberSaveable { mutableStateOf<String?>(null) }
    val restoreIds = remember(wallets) { wallets.filter { walletViewModel.needsRestore(it.id) }.map { it.id }.toSet() }
    val destinationOf = { w: WalletInfo -> TransferDestination.of(w, w.id in restoreIds) { isValidMoneroAddress(it) } }
    val transferChoice = if (isTransfer) TransferTo.resolve(wallets, current?.id, transferChosenId, destinationOf) else null
    val transferTo = transferChoice?.wallet
    val nameStore = SendNameStore.get(LocalContext.current)

    // Pre-fill arrives via QR / deep link and is untrusted: it must pass the
    // same checks as manual entry or be dropped, so the flow can never skip
    // the phase where the dropped value would have been entered.
    val prefilledAddress = remember {
        initialAddress?.trim()?.takeIf { isValidMoneroAddress(it) }
    }
    // An OpenAlias name from a QR code: the flow starts on the address step and
    // looks the name up at once.
    val prefilledName = remember {
        initialName?.trim()?.takeIf { name ->
            prefilledAddress == null &&
                OpenAlias.classify(name).let { it is RecipientInput.Name || it == RecipientInput.Reserved }
        }
    }
    val prefilledAmount = remember {
        initialAmount?.trim()?.takeIf { walletViewModel.parseXmr(it) > 0 }
    }
    // Only skip past the amount step once the balance is actually known to cover
    // it; an unloaded balance reads as 0, which must not silently drop a legitimate
    // amount nor let an over-balance one reach review unchecked.
    val prefillCoveredByBalance = remember {
        val parsed = prefilledAmount?.let { walletViewModel.parseXmr(it) } ?: 0L
        parsed > 0 && parsed <= walletState.balance.unlocked
    }

    // Determine starting phase based on pre-fill. A payment link stops on
    // the amount step, never the review: it is someone else's text, so the
    // user confirms the amount first (iOS SendFlowView.apply).
    val startPhase = when {
        isTransfer -> SendPhase.AMOUNT
        prefilledAddress != null && prefillCoveredByBalance && prefillSource != SendPrefillSource.LINK -> SendPhase.REVIEW
        prefilledAddress != null -> SendPhase.AMOUNT
        else -> SendPhase.ADDRESS
    }

    // Saved state keeps the step and what the user entered through a
    // rotation, a dark mode switch or a font size change.
    var phase by rememberSaveable { mutableStateOf(startPhase) }
    var navigatingForward by remember { mutableStateOf(true) }

    // Send flow state
    var address by rememberSaveable { mutableStateOf(prefilledAddress ?: "") }
    // A Transfer sends to the wallet under To; none chosen keeps the address empty.
    LaunchedEffect(transferChoice?.address) { if (isTransfer) address = transferChoice?.address.orEmpty() }
    // The field text (an address or an OpenAlias name). `address` stays the
    // only value that reaches the fee estimate and the send.
    var recipientInput by rememberSaveable { mutableStateOf(prefilledAddress ?: prefilledName ?: "") }
    var openAliasSummary by rememberSaveable(stateSaver = OpenAliasSummarySaver) { mutableStateOf<OpenAliasSummary?>(null) }
    val openAlias = rememberOpenAliasLookup()
    val contactStore = ContactStore.get(LocalContext.current)
    val contacts by contactStore.contacts.collectAsState()
    // A prefilled address or name (from a scan) is classified at once, like a paste.
    LaunchedEffect(Unit) { if (recipientInput.isNotEmpty()) openAlias.onInputChanged(recipientInput, immediate = true) }
    var amount by rememberSaveable { mutableStateOf(prefilledAmount ?: "") }
    // What the recipient gets, kept for the Sending and Sent amount (a sweep sends the balance less the fee).
    var sentAtomic by rememberSaveable { mutableLongStateOf(0L) }
    var isSweepAll by rememberSaveable { mutableStateOf(false) }
    var memo by rememberSaveable { mutableStateOf("") }
    // A link's note: this phone only, never in the link or the tx memo.
    var linkNote by rememberSaveable { mutableStateOf("") }
    // The confirmation stays in memory only: after a recreation, Review
    // shows again and Send asks for a new confirmation.
    var sendInProgress by remember { mutableStateOf(false) }
    // Re-authentication is required between confirming and broadcasting: an
    // unlocked, unattended phone must not be able to drain the wallet.
    var showAuthGate by remember { mutableStateOf(false) }
    var amountPrefilledFromQR by rememberSaveable { mutableStateOf(prefilledAmount != null) }
    var amountSource by rememberSaveable { mutableStateOf(prefillSource) }
    // The amount as typed in fiat, kept while the amount step is gone (back to the recipient,
    // on to Review), so the amount comes back in fiat (iOS SendFlowView.typedFiat).
    var typedFiat by rememberSaveable(stateSaver = TypedFiat.Saver) { mutableStateOf<TypedFiat?>(null) }
    // Counts the `monero:` links that filled the flow; the amount step shows a new link's amount in
    // XMR, or clears its amount for a link with none.
    var linkFills by rememberSaveable { mutableIntStateOf(0) }

    // Fee state, built on the REVIEW phase: the review builds and signs the transfer, shows its real fee, and
    // Send broadcasts that same transfer (reviewFee.prepared).
    var reviewFee by remember { mutableStateOf(ReviewFeeState()) }
    // Bumped to build the review's transfer again (the one it built is gone).
    var reviewBuild by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()

    // Link mode: the recipient is "Anyone with the link" and the funds go to a new envelope.
    // Saved with the step, so a recreated Review stays a link review. The draft and the signed
    // funding stay in memory only: after a recreation, Review builds them again.
    var linkMode by rememberSaveable { mutableStateOf(false) }
    var linkDraft by remember { mutableStateOf<EnvelopeDraft?>(null) }
    var linkFeeReserve by remember { mutableLongStateOf(0L) }
    // The funding the review built and signed (its real fee shows there); Send broadcasts this one.
    var linkPrepared by remember { mutableStateOf<SignedTransaction?>(null) }
    // Bumped to build the funding again (the one the review built is gone).
    var linkRebuild by remember { mutableIntStateOf(0) }
    var linkFundingError by remember { mutableStateOf<String?>(null) }
    val canSendWithLink = paymentLinks != null && walletViewModel.activeWallet.value?.isViewOnly == false

    // React to send state changes from ViewModel
    LaunchedEffect(sendState) {
        when (sendState) {
            is SendState.Sending -> phase = SendPhase.SENDING
            is SendState.Success -> {
                if (linkMode) linkDraft?.let { paymentLinks?.fundingFinished(it.link.id, success = true) }
                phase = SendPhase.SUCCESS; sendInProgress = false
                openAlias.onSendState(sendState, openAliasSummary, address)
            }
            is SendState.Error -> {
                // A failure before the broadcast needs no envelope scan; any other may have reached the network.
                val error = (sendState as? SendState.Error)?.message.orEmpty()
                if (linkMode) linkDraft?.let {
                    paymentLinks?.fundingFinished(it.link.id, success = false, beforeBroadcast = fundingFailedBeforeBroadcast(error))
                }
                phase = SendPhase.ERROR; sendInProgress = false
            }
            // Sending, restored with no send in progress: the process stopped
            // during the send, so its result is lost. Leave Send. The wallet
            // shows the payment if it went out.
            else -> if (phase == SendPhase.SENDING) onBack()
        }
    }

    // Send clears its result when it leaves the back stack. A recreation also
    // disposes the screen, but the recreated screen still needs the result.
    OnNavEntryEnd("send-flow") { walletViewModel.resetSendState(flow) }

    // Send opens at any time; Review builds once the main wallet runs and is synced. A link check stops the main
    // wallet, so the one that runs stops and no new one starts while Send is open.
    val sendWaitGate = rememberSendWaitGate(walletViewModel)
    DisposableEffect(paymentLinks) {
        paymentLinks?.sendOpened()
        onDispose { paymentLinks?.sendClosed() }
    }
    // Retry on the offline or node banner: open the wallet again (offline, the wait goes on by itself).
    val retryWait: () -> Unit = { if (NetworkMonitor.isConnected.value) walletViewModel.refreshSync() }

    fun goForward(to: SendPhase) {
        navigatingForward = true
        phase = to
    }

    fun goBack(to: SendPhase) {
        // Leaving the review drops the transfer it built: it never goes out, and the next review builds its own.
        // The fee it showed stays while the review slides away.
        if (phase == SendPhase.REVIEW) reviewFee = reviewFee.copy(prepared = null)
        navigatingForward = false
        phase = to
    }

    // A link tapped while an empty Send is open fills it and goes to the amount step, as a Send
    // opened from the link would. Any other open Send refuses it (acceptsPaymentLink). Holding it
    // would open a Send of its own after this one, which a user who just paid could send again.
    LaunchedEffect(incomingLink) {
        val link = incomingLink ?: return@LaunchedEffect
        val entered = recipientInput.isNotBlank() || address.isNotBlank() || amount.isNotBlank() ||
            memo.isNotBlank() || linkNote.isNotBlank() || linkMode
        val accepted = acceptsPaymentLink(phase, confirmed = sendInProgress, entered = entered, transfer = isTransfer)
        if (accepted) {
            linkMode = false
            linkDraft = null
            address = link.address
            // A link holds an address only (iOS SendFlowView.apply): the field
            // shows it, its row shows at once, and no looked-up name stays.
            recipientInput = link.address
            openAlias.onInputChanged(link.address, immediate = true)
            openAliasSummary = null
            amount = link.amount?.trim()?.takeIf { walletViewModel.parseXmr(it) > 0 } ?: ""
            amountPrefilledFromQR = amount.isNotEmpty()
            amountSource = SendPrefillSource.LINK
            // A link's amount shows in XMR, as it came; a link with no amount clears the amount.
            // The fiat typed before is dropped either way, so a later return does not bring it
            // back (iOS SendFlowView.apply).
            typedFiat = null
            linkFills++
            isSweepAll = false
            reviewFee = ReviewFeeState()
            goForward(SendPhase.AMOUNT)
        }
        onIncomingLink(link, accepted)
    }

    // System back button and gesture. Always enabled, so on Sending, Success and Error it
    // takes the back and does nothing, as iOS (the Send screen must not close mid-broadcast).
    BackHandler {
        when (val back = sendBack(phase, transfer = isTransfer)) {
            SendBack.Close -> onBack()
            is SendBack.Step -> goBack(back.to)
            SendBack.Blocked -> {}
        }
    }

    // A Send to the saved address of one of your wallets reads as a Transfer: the title and Review
    // name the wallet. A wallet wins over a contact; a contact over an OpenAlias name.
    val toWalletShown = transferTo ?: if (!linkMode && openAliasSummary == null) SendNames.matchWallet(address, wallets) else null
    val sendContact = if (linkMode || toWalletShown != null) null else Contacts.forInput(recipientInput, contacts)

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets(0.dp),
        topBar = {
            TopAppBar(
                title = {
                    // A Transfer's amount step: "Transfer" over "From <wallet name>" (iOS SendFlowView).
                    if (isTransfer && phase == SendPhase.AMOUNT) {
                        Column(modifier = Modifier.semantics(mergeDescendants = true) { heading() }) {
                            Text(
                                text = tr("Transfer"),
                                style = MaterialTheme.typography.titleMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = tr("From %s", current?.name.orEmpty()),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    } else {
                        Text(
                            text = when (phase) {
                                SendPhase.ADDRESS -> tr("Send XMR")
                                SendPhase.AMOUNT -> if (linkMode) tr("Send with a Link") else toWalletShown?.let { tr("Send to %s", it.name) }
                                    ?: sendContact?.let { tr("Send to %s", it.name) }
                                    ?: openAliasSummary?.let { openAliasAmountTitle(it) }
                                    ?: if (address.length > 20) tr("Send to %s", truncateMiddle(address)) else tr("Amount")
                                SendPhase.REVIEW -> tr("Review")
                                else -> ""
                            },
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                },
                navigationIcon = {
                    if (phase in listOf(SendPhase.ADDRESS, SendPhase.AMOUNT, SendPhase.REVIEW)) {
                        IconButton(onClick = {
                            when (phase) {
                                SendPhase.ADDRESS -> onBack()
                                SendPhase.AMOUNT -> if (isTransfer) onBack() else goBack(SendPhase.ADDRESS)
                                SendPhase.REVIEW -> goBack(SendPhase.AMOUNT)
                                else -> {}
                            }
                        }) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = tr("Back"))
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent),
                modifier = Modifier.windowInsetsPadding(WindowInsets.statusBars)
            )
        }
    ) { padding ->
        AnimatedContent(
            targetState = phase,
            transitionSpec = {
                val direction = if (navigatingForward) 1 else -1
                (slideInHorizontally(
                    animationSpec = spring(dampingRatio = 0.85f, stiffness = 700f),
                    initialOffsetX = { it * direction }
                ) + fadeIn(animationSpec = tween(200)))
                    .togetherWith(
                        slideOutHorizontally(
                            animationSpec = spring(dampingRatio = 0.85f, stiffness = 700f),
                            targetOffsetX = { -it * direction }
                        ) + fadeOut(animationSpec = tween(150))
                    )
            },
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            // Sending and Sent are one screen: the amount stays put while the spinner becomes the check
            // (a link: the check becomes the note in its envelope).
            contentKey = { if (it == SendPhase.SENDING || it == SendPhase.SUCCESS) "status" else it },
            label = "sendPhase"
        ) { currentPhase ->
            when (currentPhase) {
                SendPhase.ADDRESS -> AddressPhase(
                    input = recipientInput,
                    lookup = openAlias,
                    wallets = wallets,
                    contacts = contacts,
                    onInputChange = { text, immediate ->
                        // A pasted claim link opens the claim sheet (which explains a cut-off one); it is never
                        // an address or a name. Typed by hand, a link opens once it is whole.
                        val pasted = text.length - recipientInput.length > 1
                        val link = PaymentLinkCodec.parse(text)
                        val whole = link is PaymentLinkParse.Valid || link == PaymentLinkParse.NeedsUpdate
                        if (paymentLinks != null && (whole || pasted && link != PaymentLinkParse.NotALink)) {
                            // The start of the link typed so far is no address either.
                            if (PaymentLinkCodec.isClaimLink(recipientInput)) {
                                recipientInput = ""
                                openAlias.onInputChanged("", true)
                            }
                            onClaimLink(text.trim())
                        } else {
                            recipientInput = text
                            openAlias.onInputChanged(text, immediate)
                        }
                    },
                    onScanQr = onScanQr,
                    onContinueAddress = {
                        // A link sends to a new envelope: the typed recipient is not the address.
                        if (!linkMode) address = recipientInput.trim()
                        openAliasSummary = null
                        goForward(SendPhase.AMOUNT)
                    },
                    onContinueName = { summary ->
                        address = summary.address
                        openAliasSummary = summary
                        goForward(SendPhase.AMOUNT)
                    },
                    linkMode = linkMode,
                    showLinkButton = canSendWithLink,
                    onLinkModeChange = { on ->
                        linkMode = on
                        linkDraft = null
                        isSweepAll = false
                    }
                )
                SendPhase.AMOUNT -> {
                    val currentPrice by walletViewModel.currentPrice.collectAsState()
                    val selectedCurrency by walletViewModel.selectedCurrency.collectAsState()
                    val fiatMode by walletViewModel.fiatMode.collectAsState()
                    AmountPhase(
                        amount = amount,
                        onAmountChange = {
                            amountPrefilledFromQR = SendAmountStart.prefillNoteShows(amountPrefilledFromQR, before = amount, after = it)
                            amount = it
                            isSweepAll = false
                        },
                        isSweepAll = isSweepAll,
                        onMaxTap = {
                            amount = walletViewModel.formatXmr(walletState.balance.unlocked)
                            isSweepAll = true
                            amountPrefilledFromQR = false
                        },
                        availableBalance = walletViewModel.formatXmr(walletState.balance.unlocked),
                        unlockedBalance = walletState.balance.unlocked,
                        balance = walletState.balance.all,
                        unlockMinutes = SendBlockedReason.unlockMinutes(walletState.transactions, rememberDaemonHeight()),
                        parseXmr = walletViewModel::parseXmr,
                        amountPrefilledFromQR = amountPrefilledFromQR,
                        prefillSource = amountSource,
                        xmrPrice = currentPrice?.price,
                        currency = selectedCurrency,
                        fiatMode = fiatMode,
                        typedFiat = typedFiat,
                        onTypedFiat = { typedFiat = it },
                        linkFill = linkFills,
                        memo = if (linkMode) linkNote else memo,
                        onMemoChange = { if (linkMode) linkNote = it.take(LinkNames.NOTE_LIMIT) else memo = it },
                        onContinue = { goForward(SendPhase.REVIEW) },
                        linkMode = linkMode,
                        notePlaceholder = if (linkMode) remember(paymentLinks) { paymentLinks?.nextName() } else null,
                        // A Transfer waits for a wallet under To before Continue.
                        recipientReady = !isTransfer || transferChoice != null,
                        header = if (isTransfer) {
                            {
                                TransferToCard(
                                    wallets = wallets,
                                    current = current,
                                    shown = TransferTo.shown(wallets, current?.id, transferChosenId),
                                    destinationOf = destinationOf,
                                    balanceText = { atomic ->
                                        currentPrice?.price?.takeIf { fiatMode }?.let { price ->
                                            MoneyFormat.format(atomic / 1_000_000_000_000.0 * price, selectedCurrency, fractionDigits = 2)
                                        } ?: "${walletViewModel.formatXmr(atomic)} XMR"
                                    },
                                    onChoose = { transferChosenId = it.id }
                                )
                            }
                        } else null
                    )
                }
                SendPhase.REVIEW -> if (linkMode && paymentLinks != null) {
                    val currentPrice by walletViewModel.currentPrice.collectAsState()
                    val selectedCurrency by walletViewModel.selectedCurrency.collectAsState()
                    val fiatMode by walletViewModel.fiatMode.collectAsState()
                    PaymentLinkReview(
                        paymentLinks = paymentLinks,
                        amount = walletViewModel.parseXmr(amount),
                        unlockedBalance = walletState.balance.unlocked,
                        existingDraft = linkDraft,
                        onDraft = { linkDraft = it },
                        estimateFee = { to, amt -> walletViewModel.estimateFee(to, amt) },
                        prepareFunding = { to, amt -> walletViewModel.prepareSend(to, amt, memo = "Payment link") },
                        gate = sendWaitGate,
                        onRetryWait = retryWait,
                        rebuild = linkRebuild,
                        xmrPrice = currentPrice?.price,
                        currency = selectedCurrency,
                        fiatMode = fiatMode,
                        sendInProgress = sendInProgress,
                        note = LinkNames.cleanNote(linkNote).orEmpty(),
                        onConfirm = { draft, reserve, prepared ->
                            linkDraft = draft
                            linkFeeReserve = reserve
                            linkPrepared = prepared
                            sendInProgress = true
                            showAuthGate = true
                        }
                    )
                } else {
                    val currentPrice by walletViewModel.currentPrice.collectAsState()
                    val selectedCurrency by walletViewModel.selectedCurrency.collectAsState()
                    val fiatMode by walletViewModel.fiatMode.collectAsState()
                    ReviewPhase(
                        address = address,
                        openAliasSummary = openAliasSummary,
                        fromWallet = if (toWalletShown != null) walletViewModel.activeWallet.value else null,
                        toWallet = toWalletShown,
                        toContact = sendContact,
                        amount = amount,
                        memo = memo,
                        isSweepAll = isSweepAll,
                        amountPrefilledFromQR = amountPrefilledFromQR,
                        onUpgradeToSweepAll = { isSweepAll = true },
                        reviewFee = reviewFee,
                        onReviewFee = { reviewFee = it },
                        rebuild = reviewBuild,
                        unlockedBalance = walletState.balance.unlocked,
                        formatXmr = walletViewModel::formatXmr,
                        parseXmr = walletViewModel::parseXmr,
                        buildFee = { amt, sweep, unlocked ->
                            ReviewFee.build(
                                address, amt, sweep, unlocked,
                                estimate = { a, s -> walletViewModel.estimateFee(address, a, isSweepAll = s) },
                                prepare = { a, s -> walletViewModel.prepareSend(address, a, isSweepAll = s) }
                            )
                        },
                        xmrPrice = currentPrice?.price,
                        currency = selectedCurrency,
                        fiatMode = fiatMode,
                        sendInProgress = sendInProgress,
                        gate = sendWaitGate,
                        onRetryWait = retryWait,
                        onConfirm = {
                        sendInProgress = true
                        showAuthGate = true
                    }
                )
                }
                SendPhase.SENDING, SendPhase.SUCCESS -> {
                    val draft = linkDraft
                    val fiatMode by walletViewModel.fiatMode.collectAsState()
                    val currentPrice by walletViewModel.currentPrice.collectAsState()
                    val selectedCurrency by walletViewModel.selectedCurrency.collectAsState()
                    val context = LocalContext.current
                    // A link's amount is the note's: what the link holds.
                    val sent = if (linkMode) draft?.amount ?: 0L else sentAtomic
                    val xmr = walletViewModel.formatXmr(sent)
                    val fiat = currentPrice?.price?.let { MoneyFormat.format(sent / 1_000_000_000_000.0 * it, selectedCurrency, fractionDigits = 2) }
                    val amount = when {
                        sent <= 0L -> null
                        fiatMode && fiat != null -> SentAmount(fiat, null, "$xmr XMR")
                        else -> SentAmount(xmr, "XMR", fiat?.let { "≈ $it" })
                    }
                    SendStatusPhase(
                        // A link with no draft keeps its sending screen (it has nothing to share).
                        success = currentPhase == SendPhase.SUCCESS && (!linkMode || draft != null),
                        amount = amount,
                        txHash = (sendState as? SendState.Success)?.txHash ?: "",
                        note = TransferReview.sentNote(transferTo, current?.id),
                        onDone = onSent,
                        link = if (linkMode && draft != null && amount != null) {
                            LinkSendResult(
                                face = EnvelopeCardFace(amount.big, unit = amount.unit != null),
                                spoken = envelopeFigures(xmr, fiat, estimated = false, fiatMode = fiatMode).spoken,
                                onShare = { shareLink(context, xmr, draft.link) }
                            )
                        } else {
                            null
                        }
                    )
                }
                SendPhase.ERROR -> {
                    // No answer from the node: the payment may have gone out. Never "failed", never the same send again.
                    val unconfirmed = !linkMode && linkFundingError == null && (sendState as? SendState.Error)?.unconfirmed == true
                    // A part of a payment of several transactions went out for sure: say that, not "may have".
                    val partlySent = unconfirmed && (sendState as? SendState.Error)?.partlySent == true
                    ErrorPhase(
                        title = if (unconfirmed) tr("Transaction Status Unknown") else tr("Transaction Failed"),
                        message = if (partlySent) {
                            tr("Part of this payment was sent. Check your transactions before you send again.")
                        } else if (unconfirmed) {
                            tr("The node did not confirm this transaction. It may have gone through. Check Activity before you send it again.")
                        } else linkFundingError
                            ?: (sendState as? SendState.Error)?.message?.let { if (linkMode) linkFundingErrorText(it) else it }
                            ?: tr("Transaction Failed"),
                        canRetry = !linkMode && !unconfirmed,
                        statusUnknown = unconfirmed,
                        onRetry = {
                            linkFundingError = null
                            walletViewModel.resetSendState(flow)
                            goBack(SendPhase.REVIEW)
                        },
                        onClose = {
                            walletViewModel.resetSendState(flow)
                            onBack()
                        }
                    )
                }
            }
        }
    }

    if (showAuthGate) {
        AuthGateDialog(
            walletViewModel = walletViewModel,
            title = tr("Confirm transaction"),
            subtitle = tr("Confirm this transaction"),
            onAuthenticated = {
                showAuthGate = false
                val draft = linkDraft
                if (linkMode && paymentLinks != null && draft != null) scope.launch {
                    val id = draft.link.id
                    val prepared = linkPrepared
                    val record = paymentLinks.store.sent(id)
                    when {
                        // The funding the review built is gone (the wallet restarted meanwhile): the review builds
                        // it again and shows its fee. Nothing is saved or sent.
                        record == null && (prepared == null || !withContext(Dispatchers.IO) { walletViewModel.isPrepared(prepared) }) -> {
                            linkPrepared = null
                            linkRebuild++
                            sendInProgress = false
                        }
                        // A saved record consumed this link's one funding attempt, which may have gone out.
                        record != null -> {
                            linkFundingError = linkFundingUnconfirmed()
                            phase = SendPhase.ERROR
                            sendInProgress = false
                        }
                        // The record is saved before any broadcast; without it, nothing is sent.
                        !paymentLinks.recordBeforeFunding(
                            draft, walletViewModel.activeWallet.value?.id.orEmpty(), linkFeeReserve, note = linkNote
                        ) -> {
                            // Send flow error: the link's record could not be saved, so no funding went out.
                            linkFundingError = tr("Could not save the payment link. Nothing was sent.")
                            phase = SendPhase.ERROR
                            sendInProgress = false
                        }
                        // The signed funding's txids go on the record before the broadcast: a funding whose
                        // broadcast times out is still found by its txid once it shows.
                        // The transaction the review built goes out as it is: its fee is the one the review showed.
                        else -> walletViewModel.send(
                            flow,
                            draft.address,
                            prepared?.amount ?: (draft.amount + linkFeeReserve),
                            memo = "Payment link",
                            beforeCommit = { signed -> paymentLinks.fundingSigned(id, signed.txids) },
                            prepared = prepared,
                            // The sending screen plays the chime with its check.
                            playChime = false
                        )
                    }
                } else {
                    val prepared = reviewFee.prepared
                    scope.launch {
                        // The transfer the review built is gone (the wallet closed meanwhile): the review builds it
                        // again and shows its fee. Nothing is sent.
                        if (prepared == null || !withContext(Dispatchers.IO) { walletViewModel.isPrepared(prepared) }) {
                            sendInProgress = false
                            reviewBuild++
                            return@launch
                        }
                        // A send to one of your wallets (a Transfer, or its saved address typed, pasted or scanned)
                        // names both sides in History. The name is saved before the broadcast.
                        val fromId = flow.walletId
                        val toId = transferTo?.id ?: SendNames.matchWallet(address, wallets)?.id
                        // The transfer the review built goes out as it is: its fee is the one the review showed.
                        sentAtomic = prepared.sentAmount
                        // The Sent screen plays the chime when its circle closes.
                        walletViewModel.send(
                            flow,
                            SendRequest.of(address, walletViewModel.parseXmr(amount), memo, isSweepAll),
                            prepared = prepared,
                            beforeCommit = if (fromId != null && toId != null) {
                                { signed -> nameStore.recordSend(signed.txids, fromId, toId) }
                            } else null,
                            playChime = false
                        )
                    }
                }
            },
            onCancel = {
                showAuthGate = false
                sendInProgress = false
            }
        )
    }
}

// ============================================================
// PHASE 1: ADDRESS
// ============================================================

@Composable
private fun AddressPhase(
    input: String,
    lookup: OpenAliasLookupModel,
    onInputChange: (text: String, immediate: Boolean) -> Unit,
    onScanQr: () -> Unit,
    onContinueAddress: () -> Unit,
    onContinueName: (OpenAliasSummary) -> Unit,
    linkMode: Boolean = false,
    /** The Link capsule: any wallet that can send (view-only wallets do not see it). */
    showLinkButton: Boolean = false,
    onLinkModeChange: (Boolean) -> Unit = {},
    /** Your wallets: an address that is one's saved primary address shows that wallet's card. */
    wallets: List<WalletInfo> = emptyList(),
    /** Your contacts: one's address or OpenAlias name shows its card; typing lists the matches. */
    contacts: List<Contact> = emptyList()
) {
    val kind = remember(input) { OpenAlias.classify(input) }
    val ownWallet = remember(input, wallets) {
        (kind as? RecipientInput.Address)?.text
            ?.takeIf { isValidMoneroAddress(it) }
            ?.let { SendNames.matchWallet(it, wallets) }
    }
    // A wallet match wins over a contact match.
    val contact = remember(input, contacts, ownWallet) { if (ownWallet != null) null else Contacts.forInput(input, contacts) }
    var showContacts by rememberSaveable { mutableStateOf(false) }
    // The contact picked last: its row keeps the check when the sheet opens again.
    var pickedId by rememberSaveable { mutableStateOf<String?>(null) }
    val status = lookup.status
    val resolved = (status as? LookupStatus.Resolved)?.takeIf { kind is RecipientInput.Name }
    val resolvedSummary = resolved?.summary()
    // While the field holds text and no card, the contacts that match show under it (ios-12).
    val matches = remember(input, contacts, contact, ownWallet, resolvedSummary, linkMode) {
        if (linkMode || contact != null || ownWallet != null || resolvedSummary != null) emptyList() else Contacts.matches(input, contacts)
    }
    val lookingUp = (status as? LookupStatus.Running)?.name?.takeIf { kind is RecipientInput.Name }
    val fieldFocus = remember { FocusRequester() }
    // Set by the card's clear button: the field that comes back gets the cursor.
    var focusFieldOnShow by remember { mutableStateOf(false) }
    val isValid = linkMode || when (kind) {
        // Continue follows the text at once; the row under the field waits for the typing delay.
        is RecipientInput.Address -> isValidMoneroAddress(kind.text)
        is RecipientInput.Name -> resolved != null
        else -> false
    }
    // iOS SendAddressStep: no sending while offline (canContinue needs a network).
    val isOnline by NetworkMonitor.isConnected.collectAsState()
    var confirming by remember { mutableStateOf<LookupStatus.Resolved?>(null) }
    val clipboardManager = LocalClipboardManager.current

    // Entrance animation
    var visible by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { delay(100); visible = true }
    val alpha by animateFloatAsState(
        if (visible) 1f else 0f,
        animationSpec = tween(400),
        label = "addressAlpha"
    )
    val offsetY by animateFloatAsState(
        if (visible) 0f else 20f,
        animationSpec = tween(400),
        label = "addressOffset"
    )

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 24.dp)
            .graphicsLayer { this.alpha = alpha; translationY = offsetY.dp.toPx() }
    ) {
        Spacer(modifier = Modifier.height(16.dp))

        // iOS ErrorBanner(.offline) at the top of the step: gray tint, label
        // text, 24 above the field. It appears without an animation, as on iOS.
        if (!isOnline) {
            val gray = MoneroTheme.colors.gray
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(gray.copy(alpha = 0.1f))
                    .padding(16.dp)
                    .clearAndSetSemantics { contentDescription = tr("Offline: no internet connection") },
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Default.WifiOff,
                    contentDescription = null,
                    tint = gray,
                    modifier = Modifier.size(20.dp)
                )
                Spacer(modifier = Modifier.width(12.dp))
                Text(
                    text = tr("No internet connection. Cannot send."),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
            Spacer(modifier = Modifier.height(24.dp))
        }

        Text(
            text = tr("Recipient"),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(bottom = 8.dp)
        )

        // Only the field changes: it cross-fades with the payment-link token in
        // place (iOS: opacity, easeInOut 0.2 s), and the buttons below follow its height.
        val fieldMotion = CubicBezierEasing(0.42f, 0f, 0.58f, 1f)
        Crossfade(
            targetState = linkMode,
            animationSpec = tween(200, easing = fieldMotion),
            modifier = Modifier.animateContentSize(tween(200, easing = fieldMotion)),
            label = "recipient"
        ) { link ->
            if (link) {
                PaymentLinkRecipientToken(onClear = { onLinkModeChange(false) })
            } else {
            // Address field. A resolved name turns it into the recipient card,
            // inside the same rounded field, with the iOS step-forward spring.
            AnimatedContent(
                targetState = ownWallet ?: contact ?: resolvedSummary,
                contentKey = { card -> when (card) { null -> 0; is WalletInfo -> 2; is Contact -> 3; else -> 1 } },
                transitionSpec = {
                    fadeIn(openAliasCardSpring()) togetherWith fadeOut(openAliasCardSpring()) using
                        SizeTransform(clip = false) { _, _ -> openAliasCardSpring(IntSize.VisibilityThreshold) }
                },
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surfaceVariant, FieldShape),
                label = "recipientField"
            ) { card ->
                if (card is OpenAliasSummary) {
                    OpenAliasRecipientCard(card, onClear = {
                        focusFieldOnShow = true
                        onInputChange("", true)
                    })
                } else if (card is WalletInfo) {
                    OwnWalletRecipientCard(card, onClear = {
                        focusFieldOnShow = true
                        onInputChange("", true)
                    })
                } else if (card is Contact) {
                    ContactRecipientCard(card, onClear = {
                        focusFieldOnShow = true
                        onInputChange("", true)
                    })
                } else {
                    // Addresses and names are mono caption, as on iOS. TalkBack reads the
                    // typed text, then this label (checked with TalkBack 14.2).
                    val fieldLabel = tr("Recipient address or OpenAlias name")
                    MoneroTextField(
                        value = input,
                        onValueChange = { onInputChange(it, false) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .focusRequester(fieldFocus)
                            .semantics { contentDescription = fieldLabel },
                        placeholder = { Text(tr("Name, address or OpenAlias"), style = MonoCaption) },
                        textStyle = MonoCaption,
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Text,
                            imeAction = ImeAction.Done,
                            autoCorrectEnabled = false
                        ),
                        keyboardActions = KeyboardActions(onDone = {
                            onInputChange(input, true)
                            defaultKeyboardAction(ImeAction.Done)
                        }),
                        trailingIcon = if (input.isNotEmpty()) {
                            { RecipientFieldTrailing(lookingUp, onClear = { onInputChange("", true) }) }
                        } else {
                            { ContactsFieldButton(onClick = { showContacts = true }) }
                        },
                        singleLine = true
                    )
                    LaunchedEffect(Unit) {
                        if (focusFieldOnShow) {
                            focusFieldOnShow = false
                            fieldFocus.requestFocus()
                        }
                    }
                }
            }
            }
        }

        // Inline validation indicator (addresses). On the name path the
        // OpenAlias row takes its place, in a slot one row high while the
        // field has text, so the buttons keep their positions (as on iOS). A link has no recipient to check.
        if (!linkMode && input.isNotEmpty() && matches.isEmpty()) {
            Box(modifier = Modifier.fillMaxWidth()) {
                AddressCheckRow(valid = false, modifier = Modifier.alpha(0f).clearAndSetSemantics { })
                AddressCheckSlot(status)
                OpenAliasStatusRow(status = status, onRetry = lookup::retry)
                OpenAliasResolvedLines(resolvedSummary)
            }
        }

        // The gap above the buttons, and where TalkBack hears a lookup end.
        OpenAliasAnnouncement(lookup, Modifier.fillMaxWidth().height(16.dp))

        // Scan QR, Paste and Link fill the recipient. Scan QR and Paste leave a link
        // for the address they bring. Three capsules stack at large text (iOS AX sizes).
        val linkHint = tr("Sends the money as a link anyone can claim")
        val narrow = PaddingValues(horizontal = 8.dp, vertical = 12.dp)
        // They step aside while the field has typed text and no card (ios-11, ios-12).
        val stackButtons = LocalDensity.current.fontScale >= 1.5f
        val buttonsShown = linkMode || input.isEmpty() || ownWallet != null || contact != null || resolvedSummary != null
        AnimatedVisibility(visible = buttonsShown, enter = fadeIn(openAliasFadeSpec), exit = fadeOut(openAliasFadeSpec)) {
        RecipientButtons(stack = stackButtons) {
            PrimaryButton(onClick = onScanQr, contentPadding = narrow) {
                Icon(Icons.Default.QrCodeScanner, contentDescription = null, modifier = Modifier.size(20.dp))
                Text(tr("Scan QR"))
            }
            PrimaryButton(
                onClick = {
                    clipboardManager.getText()?.text?.let {
                        if (linkMode) onLinkModeChange(false)
                        onInputChange(it.trim(), true)
                    }
                },
                contentPadding = narrow
            ) {
                Icon(Icons.Default.ContentPaste, contentDescription = null, modifier = Modifier.size(20.dp))
                Text(tr("Paste"))
            }
            if (showLinkButton) {
                // TalkBack and Voice Access use the visible "Link"; the action label explains it.
                PrimaryButton(
                    onClick = { onLinkModeChange(true) },
                    enabled = !linkMode,
                    contentPadding = narrow,
                    modifier = if (linkMode) Modifier else Modifier.semantics {
                        onClick(label = linkHint) { onLinkModeChange(true); true }
                    }
                ) {
                    Icon(Icons.Default.Link, contentDescription = null, modifier = Modifier.size(20.dp))
                    Text(tr("Link"))
                }
            }
        }
        }

        if (matches.isNotEmpty()) {
            LazyColumn(
                modifier = Modifier.fillMaxWidth().weight(1f),
                contentPadding = PaddingValues(bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                items(matches, key = { it.id }) { match ->
                    ContactRow(match, onClick = { onInputChange(match.destination, true) })
                }
            }
        } else {
            Spacer(modifier = Modifier.weight(1f))
        }

        // Continue button
        PrimaryButton(
            onClick = {
                when {
                    linkMode || kind is RecipientInput.Address -> onContinueAddress()
                    resolved == null -> Unit
                    resolved.needsConfirmation -> confirming = resolved
                    else -> onContinueName(resolved.summary())
                }
            },
            modifier = Modifier
                .fillMaxWidth()
                .then(openAliasContinueHint(running = kind is RecipientInput.Name && status is LookupStatus.Running)),
            enabled = isValid && isOnline
        ) {
            Text(tr("Continue"))
            Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = null, modifier = Modifier.size(20.dp))
        }

        Spacer(modifier = Modifier.height(40.dp))
    }

    if (showContacts) {
        ContactsSheet(
            selectedId = contact?.id ?: pickedId,
            onPick = { picked ->
                showContacts = false
                pickedId = picked.id
                onInputChange(picked.destination, true)
            },
            onDismiss = { showContacts = false }
        )
    }

    confirming?.let { request ->
        OpenAliasContinueDialog(
            request = request,
            onConfirm = {
                confirming = null
                onContinueName(request.summary())
            },
            onDismiss = { confirming = null }
        )
    }
}

/**
 * The recipient buttons: equal capsules 12 apart in one row, or one under
 * another when [stack] is set or a label would not fit its share of the row
 * (like iOS ViewThatFits).
 */
@Composable
private fun RecipientButtons(stack: Boolean, content: @Composable () -> Unit) {
    Layout(content = content, modifier = Modifier.fillMaxWidth()) { measurables, constraints ->
        val gap = 12.dp.roundToPx()
        val count = measurables.size.coerceAtLeast(1)
        val width = constraints.maxWidth
        val cell = (width - gap * (count - 1)) / count
        val inRow = !stack && measurables.all { it.maxIntrinsicWidth(constraints.maxHeight) <= cell }
        if (inRow) {
            val placeables = measurables.map { it.measure(Constraints(minWidth = cell, maxWidth = cell)) }
            val height = placeables.maxOfOrNull { it.height } ?: 0
            layout(width, height) {
                placeables.forEachIndexed { i, p -> p.placeRelative(i * (cell + gap), (height - p.height) / 2) }
            }
        } else {
            val placeables = measurables.map { it.measure(Constraints(minWidth = width, maxWidth = width)) }
            val height = placeables.sumOf { it.height } + gap * (placeables.size - 1).coerceAtLeast(0)
            layout(width, height) {
                var y = 0
                placeables.forEach { p -> p.placeRelative(0, y); y += p.height + gap }
            }
        }
    }
}

// ============================================================
// PHASE 2: AMOUNT
// ============================================================

/** Why Continue is off (iOS SendAmountStep): a glyph and a caption under the amount. TalkBack reads it with the amount. */
@Composable
private fun BlockedReasonLine(reason: SendBlockedReason) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .padding(top = 4.dp)
            .clearAndSetSemantics {}
    ) {
        when (reason) {
            SendBlockedReason.AboveAvailable ->
                Icon(Icons.Default.Warning, contentDescription = null, tint = WarningYellow, modifier = Modifier.size(12.dp))
            is SendBlockedReason.Locked ->
                Icon(Icons.Outlined.Schedule, contentDescription = null, tint = MoneroOrange, modifier = Modifier.size(12.dp))
        }
        Text(
            reason.text,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )
    }
}

@Composable
private fun AmountPhase(
    amount: String,
    onAmountChange: (String) -> Unit,
    isSweepAll: Boolean,
    onMaxTap: () -> Unit,
    availableBalance: String,
    unlockedBalance: Long,
    /** The whole balance, locked funds too: the line under the amount tells "locked" from "too much". */
    balance: Long,
    /** About when the locked funds unlock, when a transaction is locked. */
    unlockMinutes: Int?,
    parseXmr: (String) -> Long,
    amountPrefilledFromQR: Boolean,
    prefillSource: SendPrefillSource?,
    xmrPrice: Double?,
    /** The selected currency: its symbol before a fiat amount, its format for fiat lines. */
    currency: Currency,
    /** Fiat Mode: the amount starts in fiat (iOS SendAmountStep.startsInFiat). */
    fiatMode: Boolean,
    /** The amount typed in fiat when the step last went away; it comes back in fiat. */
    typedFiat: TypedFiat?,
    /** The step goes away: the fiat text and its XMR, or null when it shows XMR. */
    onTypedFiat: (TypedFiat?) -> Unit,
    /** Goes up when a `monero:` link fills the flow; the step then shows its amount in XMR, or none. */
    linkFill: Int,
    memo: String,
    onMemoChange: (String) -> Unit,
    onContinue: () -> Unit,
    // Link mode: no Max (the envelope needs its fee reserve). The memo field becomes the link's
    // note, which stays on this phone (the tx memo stays "Payment link").
    linkMode: Boolean = false,
    /** Link mode: the name the link gets without a note ("Link 9"). */
    notePlaceholder: String? = null,
    /** False while Continue waits for a destination (a Transfer with no wallet under To yet). */
    recipientReady: Boolean = true,
    /** Above the amount: a Transfer's To card. */
    header: (@Composable () -> Unit)? = null
) {
    val parsedAmount = parseXmr(amount)
    val canContinue = recipientReady && parsedAmount > 0 && parsedAmount <= unlockedBalance
    // Why Continue is off, under the amount (iOS SendAmountStep.blockedReason).
    val blockedReason = if (recipientReady) SendBlockedReason.of(parsedAmount, unlockedBalance, balance, unlockMinutes) else null
    val blockedText = blockedReason?.text
    // TalkBack reads the reason with the amount (iOS accessibilityValue).
    val amountSemantics = Modifier.semantics(mergeDescendants = true) { stateDescription = blockedText.orEmpty() }
    val clipboardManager = LocalClipboardManager.current

    // Fiat mode toggle. Saved, as the amount is, through a recreation. Set once when the step
    // appears, and only to fiat, so a swap to XMR stays (iOS SendAmountStep.onAppear): the fiat
    // the user typed comes back while the amount is still its XMR; else Fiat Mode decides.
    val restoredFiat = remember { SendAmountStart.restoredFiat(typedFiat, amount, xmrPrice) }
    var isFiatMode by rememberSaveable {
        mutableStateOf(restoredFiat != null || SendAmountStart.startsInFiat(fiatMode, xmrPrice, amount))
    }
    var fiatString by rememberSaveable { mutableStateOf(restoredFiat.orEmpty()) }
    var showMemo by rememberSaveable { mutableStateOf(memo.isNotEmpty()) }

    // Sync fiat ↔ XMR when toggling or typing
    fun syncFiatFromXmr() {
        val price = xmrPrice ?: return
        val xmrVal = amount.toDoubleOrNull() ?: 0.0
        fiatString = if (xmrVal > 0) SendAmountStart.fiatInput(xmrVal * price) else ""
    }

    fun syncXmrFromFiat() {
        // This division decides how much XMR leaves the wallet, so the price has to be sane: with no
        // plausible price the amount clears (iOS SendAmountStep.syncXMRFromFiat). The swap to XMR and Paste use it.
        val price = xmrPrice?.takeIf { SendAmountStart.isPlausiblePrice(it) }
        val fiatVal = fiatString.toDoubleOrNull() ?: 0.0
        if (price == null || fiatVal <= 0) {
            onAmountChange("")
            return
        }
        val xmr = fiatVal / price
        onAmountChange(if (xmr > 0) "%.12f".format(java.util.Locale.US, xmr).trimEnd('0').trimEnd('.') else "")
    }

    // The fiat that came back keeps its text; its XMR follows the current price (iOS onChange(of: fiatString)).
    LaunchedEffect(Unit) { if (restoredFiat != null && isFiatMode) syncXmrFromFiat() }
    // A `monero:` link filled the flow while the step shows (iOS SendAmountStep.onChange(of:
    // paymentRequest)): a link's amount shows in XMR, as it came, not the old fiat. A link with no
    // amount cleared the amount; the step keeps its unit, and in fiat the fiat text clears too, as
    // on a fresh Send.
    var seenLinkFill by rememberSaveable { mutableIntStateOf(linkFill) }
    LaunchedEffect(linkFill) {
        if (linkFill != seenLinkFill) {
            seenLinkFill = linkFill
            if (!SendAmountStart.linkKeepsFiat(amount)) isFiatMode = false
            fiatString = ""
        }
    }
    // The step goes away: the flow keeps the fiat text and its XMR (iOS SendAmountStep.onDisappear).
    val leaving by rememberUpdatedState(if (isFiatMode) TypedFiat(fiatString, amount) else null)
    val keepTypedFiat by rememberUpdatedState(onTypedFiat)
    DisposableEffect(Unit) { onDispose { keepTypedFiat(leaving) } }

    // Entrance animation
    var visible by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { delay(100); visible = true }
    val alpha by animateFloatAsState(if (visible) 1f else 0f, tween(400), label = "amountAlpha")
    val offsetY by animateFloatAsState(if (visible) 0f else 20f, tween(400), label = "amountOffset")

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 24.dp)
            .graphicsLayer { this.alpha = alpha; translationY = offsetY.dp.toPx() },
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        // Where the amount came from (iOS SendAmountStep); the donation's
        // suggested amount has no note, as on iOS.
        val prefillNote = when (prefillSource) {
            SendPrefillSource.QR_CODE -> tr("Amount pre-filled from QR code")
            SendPrefillSource.LINK -> tr("Amount pre-filled from payment link")
            null -> null
        }
        // The amount sits at the iOS height (SendAmountStep: a 12 spacer and the
        // stack's 16 above, the amount's 8 padding); the free space goes under the note row.
        // A Transfer's To card sits on top instead (iOS: 4 above it, 8 under it).
        if (header != null) {
            Spacer(modifier = Modifier.height(4.dp))
            header()
            Spacer(modifier = Modifier.height(8.dp))
        } else {
            Spacer(modifier = Modifier.height(28.dp))
        }
        if (amountPrefilledFromQR && prefillNote != null) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Default.Warning, contentDescription = null, tint = WarningYellow, modifier = Modifier.size(14.dp))
                Text(prefillNote, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Spacer(modifier = Modifier.height(16.dp))
        }
        Spacer(modifier = Modifier.height(8.dp))

        // Large amount display
        if (isFiatMode) {
            Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.Center, modifier = amountSemantics) {
                Text(
                    text = currency.symbol,
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.alignByBaseline()
                )
                Spacer(modifier = Modifier.width(8.dp))
                // Shrinks like iOS (minimumScaleFactor 0.4) instead of clipping.
                ShrinkToFitText(
                    text = fiatString.ifEmpty { "0" },
                    style = MaterialTheme.typography.displayLarge,
                    minScale = 0.4f,
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .alignByBaseline()
                )
            }
            // The XMR shows once, in the swap chip under the amount, as on iOS.
        } else {
            Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.Center, modifier = amountSemantics) {
                // Shrinks like iOS (minimumScaleFactor 0.4) instead of clipping.
                ShrinkToFitText(
                    text = amount.ifEmpty { "0" },
                    style = MaterialTheme.typography.displayLarge,
                    minScale = 0.4f,
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .alignByBaseline()
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "XMR",
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.alignByBaseline()
                )
            }
        }

        Spacer(modifier = Modifier.height(4.dp)) // iOS: the amount and its swap chip stack 4 apart

        // Fiat toggle capsule
        if (xmrPrice != null) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier
                    .clip(CapsuleShape)
                    .background(MoneroOrange.copy(alpha = 0.15f))
                    .clickable {
                        if (isFiatMode) {
                            // Switching back to XMR mode: the amount stays as it is (each fiat
                            // edit already set it), so a link's amount stays exact and keeps its
                            // note (iOS SendAmountStep.toggleFiatMode).
                            isFiatMode = false
                        } else {
                            // Switching to fiat mode — sync fiat from XMR
                            syncFiatFromXmr()
                            isFiatMode = true
                        }
                    }
                    .padding(horizontal = 12.dp, vertical = 6.dp)
            ) {
                Text(
                    text = if (isFiatMode) {
                        "≈ ${amount.ifEmpty { "0" }} XMR"
                    } else {
                        val xmrVal = amount.toDoubleOrNull() ?: 0.0
                        if (xmrVal > 0) "≈ ${MoneyFormat.format(xmrVal * xmrPrice, currency, fractionDigits = 2)}" else "≈ ${currency.symbol}0"
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    // iOS: .secondary inside a Button, the brand tint at the secondary level.
                    color = MoneroOrange.copy(alpha = 0.5f)
                )
                Text("⇅", style = MaterialTheme.typography.bodyMedium, color = MoneroOrange)
            }
        }

        // The line under the swap chip: it fades in and out over 0.2 s while the rows under it
        // move, as on iOS (.transition(.opacity) in the animated stack).
        var shownReason by remember { mutableStateOf(blockedReason) }
        if (blockedReason != null) shownReason = blockedReason
        AnimatedVisibility(
            visible = blockedReason != null,
            enter = fadeIn(tween(200)) + expandVertically(tween(200), expandFrom = Alignment.Top),
            exit = fadeOut(tween(200)) + shrinkVertically(tween(200), shrinkTowards = Alignment.Top)
        ) {
            Crossfade(targetState = shownReason, animationSpec = tween(200), label = "blockedReason") { reason ->
                if (reason != null) BlockedReasonLine(reason)
            }
        }

        Spacer(modifier = Modifier.height(16.dp))

        // Available balance + Paste/Max buttons. The buttons keep their size
        // and the balance wraps in the width that is left, as on iOS.
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                tr("Available: %s XMR", availableBalance),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f).padding(end = 8.dp)
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                modifier = Modifier
                    .clip(CapsuleShape)
                    .background(MoneroOrange.copy(alpha = 0.15f))
                    .clickable {
                        // An address or a link on the clipboard is not an amount: Paste leaves the field.
                        clipboardManager.getText()?.text?.let(AmountInput::pasted)?.let { filtered ->
                            if (isFiatMode) { fiatString = filtered; syncXmrFromFiat() }
                            else onAmountChange(filtered)
                        }
                    }
                    .padding(horizontal = 12.dp, vertical = 6.dp)
            ) {
                Icon(Icons.Default.ContentPaste, contentDescription = null, tint = MoneroOrange, modifier = Modifier.size(14.dp))
                Text(tr("Paste"), style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold, color = MoneroOrange)
            }
            if (!linkMode) Spacer(modifier = Modifier.width(8.dp))
            if (!linkMode) Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .clip(CapsuleShape)
                    .background(MoneroOrange.copy(alpha = 0.15f))
                    .clickable {
                        isFiatMode = false
                        onMaxTap()
                    }
                    .padding(horizontal = 12.dp, vertical = 6.dp)
            ) {
                Text(tr("Max"), style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold, color = MoneroOrange)
            }
        }

        // Add memo. iOS draws the row .secondary inside a Button: the brand tint at the
        // secondary level (about half), with a chevron that turns over when it opens.
        val memoTint = MoneroOrange.copy(alpha = 0.5f)
        val memoChevron by animateFloatAsState(if (showMemo) 180f else 0f, Motion.disclose(), label = "memoChevron")
        Spacer(modifier = Modifier.height(8.dp))
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .clickable { showMemo = !showMemo }
                .padding(vertical = 8.dp)
        ) {
            Icon(Icons.Default.Description, contentDescription = null, tint = memoTint, modifier = Modifier.size(18.dp))
            Spacer(modifier = Modifier.width(8.dp))
            Text(memoToggleText(showMemo, linkMode), style = MaterialTheme.typography.bodySmall, color = memoTint)
            Spacer(modifier = Modifier.weight(1f))
            Icon(
                Icons.Default.KeyboardArrowDown,
                contentDescription = null,
                tint = memoTint,
                modifier = Modifier.size(18.dp).rotate(memoChevron)
            )
        }
        AnimatedVisibility(visible = showMemo) {
            MoneroTextField(
                value = memo,
                onValueChange = onMemoChange,
                modifier = Modifier.fillMaxWidth(),
                placeholder = { Text(notePlaceholder?.takeIf { linkMode } ?: tr("Add a note")) },
                singleLine = true,
                textStyle = MaterialTheme.typography.bodyMedium
            )
        }

        Spacer(modifier = Modifier.weight(1f))

        // Numeric keypad
        NumericKeypad(
            onKey = { key ->
                if (isFiatMode) {
                    when (key) {
                        "⌫" -> { if (fiatString.isNotEmpty()) { fiatString = fiatString.dropLast(1); syncXmrFromFiat() } }
                        "." -> { if (!fiatString.contains(".")) { fiatString = if (fiatString.isEmpty()) "0." else "$fiatString."; syncXmrFromFiat() } }
                        else -> {
                            val newFiat = if (fiatString == "0" && key != ".") key else fiatString + key
                            val parts = newFiat.split(".")
                            if (parts.size <= 1 || parts[1].length <= 2) { fiatString = newFiat; syncXmrFromFiat() }
                        }
                    }
                } else {
                    when (key) {
                        "⌫" -> if (amount.isNotEmpty()) onAmountChange(amount.dropLast(1))
                        "." -> {
                            if (!amount.contains(".")) onAmountChange(if (amount.isEmpty()) "0." else "$amount.")
                        }
                        else -> {
                            val newAmount = if (amount == "0" && key != ".") key else amount + key
                            val parts = newAmount.split(".")
                            if (parts.size <= 1 || parts[1].length <= 12) onAmountChange(newAmount)
                        }
                    }
                }
            }
        )

        Spacer(modifier = Modifier.height(12.dp))

        // Continue button (below keypad, matching iOS)
        PrimaryButton(
            onClick = onContinue,
            modifier = Modifier.fillMaxWidth(),
            enabled = canContinue
        ) {
            Text(tr("Continue"))
            Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = null, modifier = Modifier.size(20.dp))
        }

        Spacer(modifier = Modifier.height(40.dp))
    }
}

// ============================================================
// PHASE 3: REVIEW
// ============================================================

@Composable
private fun ReviewPhase(
    address: String,
    openAliasSummary: OpenAliasSummary?,
    /** A Transfer: the wallet it leaves, over [toWallet]. */
    fromWallet: WalletInfo? = null,
    /** A Transfer: the wallet it goes to, at [address]. Null keeps the Recipient row. */
    toWallet: WalletInfo? = null,
    /** A send to a contact: Review names the contact, as it names a wallet. */
    toContact: Contact? = null,
    amount: String,
    memo: String,
    isSweepAll: Boolean,
    amountPrefilledFromQR: Boolean,
    onUpgradeToSweepAll: () -> Unit,
    reviewFee: ReviewFeeState,
    onReviewFee: (ReviewFeeState) -> Unit,
    /** A new value builds the transfer again (the one built here is gone). */
    rebuild: Int,
    unlockedBalance: Long,
    formatXmr: (Long) -> String,
    parseXmr: (String) -> Long,
    /** Builds and signs the transfer (amount, sweep, unlocked balance). Blocking: called off Main. */
    buildFee: (Long, Boolean, Long) -> ReviewFeeResult,
    xmrPrice: Double?,
    currency: Currency,
    /** Fiat Mode: with a plausible price the amounts show fiat on top and the exact XMR under it. */
    fiatMode: Boolean,
    sendInProgress: Boolean,
    /** The wait for the main wallet: the review builds only once it runs and is synced. */
    gate: SendWaitGate,
    /** Retry on the slot's offline or node banner. */
    onRetryWait: () -> Unit,
    onConfirm: () -> Unit
) {
    val parsedAmount = parseXmr(amount)
    // The balance when the build starts: the wait for the wallet can outlast the one Review opened with.
    val currentUnlocked by rememberUpdatedState(unlockedBalance)
    var attempt by remember { mutableIntStateOf(0) }
    val wait by gate.collectAsState()

    // Build and sign the transfer when the review opens, and again for a sweep or when the one built is gone.
    // wallet2's fee estimate counts one input; the fee shown is the one this transfer pays, and Send broadcasts it.
    // The build waits until the main wallet runs and is synced (a link check stops it for a moment).
    LaunchedEffect(isSweepAll, rebuild, attempt) {
        onReviewFee(ReviewFeeState(loading = true))
        var result: ReviewFeeResult
        while (true) {
            gate.awaitReady()
            result = try {
                withContext(Dispatchers.IO) { buildFee(parsedAmount, isSweepAll, currentUnlocked) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ReviewFeeResult.Failed(e.message)
            }
            // The wallet stopped while the transfer was built, or the network just came back: build again
            // instead of failing.
            if (result is ReviewFeeResult.Failed && gate.retriesFailure()) continue
            break
        }
        when (result) {
            is ReviewFeeResult.Ready -> onReviewFee(ReviewFeeState(fee = result.prepared.fee, prepared = result.prepared))
            // wallet2 could not pay the amount and its fee. An amount never becomes the full balance by itself,
            // typed or pre-filled: the review offers "Send all funds instead", and that tap builds the sweep.
            is ReviewFeeResult.OverBalance -> onReviewFee(ReviewFeeState(fee = result.fee, overBalance = true))
            is ReviewFeeResult.Failed -> onReviewFee(ReviewFeeState(error = result.message ?: tr("Fee estimation failed")))
        }
    }

    // Entrance animation
    var visible by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { delay(100); visible = true }
    val alpha by animateFloatAsState(if (visible) 1f else 0f, tween(400), label = "reviewAlpha")
    val offsetY by animateFloatAsState(if (visible) 0f else 20f, tween(400), label = "reviewOffset")

    val feeReady = reviewFee.ready
    val feeLoading = reviewFee.loading
    val feeError = reviewFee.error
    val estimatedFee = reviewFee.fee
    val needsSweepAllChoice = reviewFee.offersAllFunds(isSweepAll)
    // An amount in the order Fiat Mode picks (iOS SendReviewStep.lines).
    fun lines(atomic: Long) = ReviewAmountLines.of(atomic, xmrPrice, currency, fiatMode)
    // What the built sweep sends: the balance it spends less its fee.
    val sweepAmount = reviewFee.prepared?.sentAmount ?: (unlockedBalance - estimatedFee).coerceAtLeast(0)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 24.dp)
            .graphicsLayer { this.alpha = alpha; translationY = offsetY.dp.toPx() }
    ) {
        // The details scroll and the Send button stays below them, as iOS
        // puts them in a ScrollView: a long name or description, or a large
        // text size, never pushes the button off the screen.
        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
        ) {
            Spacer(modifier = Modifier.height(16.dp))

            // QR warning
            if (amountPrefilledFromQR && !isSweepAll) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(bottom = 8.dp)
                ) {
                    Icon(Icons.Default.Warning, contentDescription = null, tint = WarningYellow, modifier = Modifier.size(14.dp))
                    Text(tr("Amount pre-filled from QR code"), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }

            // Transaction card: iOS review table (radius 16, fill, no shadow)
            GlassCard(
                modifier = Modifier.fillMaxWidth(),
                cornerRadius = 16.dp,
                shadow = false,
                color = MaterialTheme.colorScheme.surfaceVariant
            ) {
                Column(modifier = Modifier.padding(16.dp)) {

                    if (toWallet != null) {
                        // A Transfer: From over To, each wallet's emoji, name and address 8…8.
                        fromWallet?.let { from ->
                            ReviewWalletRow(
                                label = tr("From"),
                                wallet = from,
                                address = from.cachedPrimaryAddress?.takeIf { SeedValidation.isPlausiblePrimaryAddress(it) }
                            )
                            Spacer(modifier = Modifier.height(12.dp))
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                            Spacer(modifier = Modifier.height(12.dp))
                        }
                        ReviewWalletRow(
                            label = tr("To"),
                            wallet = toWallet,
                            address = address,
                            name = TransferReview.toName(fromWallet, toWallet)
                        )
                    } else if (toContact != null) {
                        ReviewContactRow(toContact, address)
                        // A name keeps its checks (signature, pin) under the row.
                        openAliasSummary?.let { OpenAliasReviewNotes(it, modifier = Modifier.padding(start = 52.dp)) }
                    } else {
                    // Recipient: the transaction-list disc (40, tint 0.15, 20dp glyph).
                    // A name shows its picture, the name, the OpenAlias name and
                    // every character of the address.
                    Row(
                        verticalAlignment = if (openAliasSummary == null) Alignment.CenterVertically else Alignment.Top,
                        modifier = openAliasRecipientSemantics(openAliasSummary, address)
                    ) {
                        if (openAliasSummary != null) {
                            RecipientAvatar(openAliasSummary, diameter = 40.dp)
                        } else {
                            Box(
                                modifier = Modifier
                                    .size(40.dp)
                                    .clip(CircleShape)
                                    .background(MoneroOrange.copy(alpha = 0.15f)),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(Icons.Default.Person, contentDescription = null, tint = MoneroOrange, modifier = Modifier.size(20.dp))
                            }
                        }
                        Spacer(modifier = Modifier.width(12.dp))
                        Column(verticalArrangement = if (openAliasSummary != null) Arrangement.spacedBy(2.dp) else Arrangement.Top) {
                            Text(tr("Recipient"), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            if (openAliasSummary != null) {
                                OpenAliasReviewNames(openAliasSummary)
                            } else {
                                Text(
                                    text = truncateMiddle(address),
                                    style = MonoCaption,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                    // The notes start at the text column: the 40 dp disc plus the 12 dp gap.
                    openAliasSummary?.let { OpenAliasReviewNotes(it, modifier = Modifier.padding(start = 52.dp)) }
                    }

                    Spacer(modifier = Modifier.height(12.dp))
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    Spacer(modifier = Modifier.height(16.dp))

                    // Amount (centered)
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        if (isSweepAll) {
                            Text(tr("All Funds"), style = MaterialTheme.typography.headlineMedium)
                            Spacer(modifier = Modifier.height(4.dp))
                            if (feeReady) {
                                val sent = lines(sweepAmount)
                                Text(
                                    sent.primary,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                sent.secondary?.let {
                                    Text(
                                        it,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            } else {
                                ReviewLinesPlaceholder(
                                    lines = lines(unlockedBalance),
                                    style = MaterialTheme.typography.bodyMedium,
                                    alignment = Alignment.CenterHorizontally
                                )
                            }
                        } else {
                            val sent = lines(parsedAmount)
                            Text(
                                sent.primary,
                                style = MaterialTheme.typography.headlineMedium
                            )
                            sent.secondary?.let {
                                Text(
                                    it,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(16.dp))
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    Spacer(modifier = Modifier.height(12.dp))

                    // Fee row
                    // TalkBack reads the row as one, in the order of the screen (iOS SendReviewFee.accessibilityLabel).
                    val feeLabel = if (feeReady) SendReviewSpoken.feeLabel(estimatedFee, lines(estimatedFee)) else SendReviewSpoken.feeLoadingLabel()
                    ReviewDetailRow(
                        label = { Text(tr("Network Fee"), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) },
                        modifier = Modifier.clearAndSetSemantics { contentDescription = feeLabel }
                    ) {
                        // Gray placeholders hold the row until the fee is known; an error shows in the status slot.
                        FillIn(
                            ready = feeReady,
                            placeholder = {
                                ReviewLinesPlaceholder(
                                    lines = lines(ReviewAmountLines.FEE_SAMPLE_ATOMIC),
                                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium)
                                )
                            }
                        ) {
                            val feeLines = lines(estimatedFee)
                            Column(horizontalAlignment = Alignment.End) {
                                Text(feeLines.primary, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                                feeLines.secondary?.let {
                                    Text(
                                        it,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }

                    // Total row. A send back to this wallet has no Total: only the fee leaves it.
                    if (TransferReview.showsTotal(fromWallet, toWallet)) {
                        Spacer(modifier = Modifier.height(12.dp))
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        Spacer(modifier = Modifier.height(12.dp))

                        ReviewDetailRow(
                            label = { Text(tr("Total"), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold) }
                        ) {
                            FillIn(
                                ready = feeReady,
                                placeholder = {
                                    ReviewLinesPlaceholder(
                                        lines = lines(if (parsedAmount > 0) parsedAmount else unlockedBalance),
                                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold)
                                    )
                                }
                            ) {
                                val totalLines = lines(reviewFee.prepared?.total ?: (parsedAmount + estimatedFee))
                                Column(horizontalAlignment = Alignment.End) {
                                    Text(
                                        totalLines.primary,
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MoneroOrange
                                    )
                                    totalLines.secondary?.let {
                                        Text(
                                            it,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }
                        }
                    }

                    // The description in the OpenAlias record.
                    openAliasSummary?.txDescription?.let { description ->
                        Spacer(modifier = Modifier.height(12.dp))
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        Spacer(modifier = Modifier.height(12.dp))
                        OpenAliasDescriptionRow(description)
                    }

                    // Memo: the last row, as on iOS, when the user wrote one.
                    if (memo.isNotEmpty()) {
                        Spacer(modifier = Modifier.height(12.dp))
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        Spacer(modifier = Modifier.height(12.dp))
                        ReviewMemoRow(memo)
                    }
                }
            }

            // A send back to this wallet: what it does, 8 under the card (iOS footnote, 16 inset).
            TransferReview.note(fromWallet, toWallet)?.let { note ->
                Text(
                    text = note,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 16.dp, top = 8.dp, end = 16.dp)
                )
            }

            // The amount plus its fee does not fit the balance (wallet2 said so)
            if (needsSweepAllChoice) {
                Spacer(modifier = Modifier.height(12.dp))
                GlassCard(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Default.Warning, contentDescription = null, tint = WarningYellow, modifier = Modifier.size(18.dp))
                            Text(
                                tr("Amount plus network fee exceeds your available balance"),
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium
                            )
                        }
                        Spacer(modifier = Modifier.height(4.dp))
                        TextButton(
                            onClick = onUpgradeToSweepAll,
                            modifier = Modifier.align(Alignment.End)
                        ) {
                            Text(tr("Send all funds instead"), style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold, color = MoneroOrange)
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(16.dp))
        }

        // One status slot directly above Send: the wait for the wallet, or a real failure.
        SendStatusSlot(
            wait = wait,
            pending = feeLoading,
            error = feeError,
            onRetryWait = onRetryWait,
            onRetryBuild = { attempt++ }
        )

        // TalkBack on Send once the fee is in: the amount it sends, in the order of the screen (iOS sendHint).
        val sendHint = if (feeReady) {
            val sent = if (isSweepAll) sweepAmount else parsedAmount
            SendReviewSpoken.sendHint(sent, lines(sent))
        } else null

        // Send button
        PrimaryButton(
            onClick = onConfirm,
            modifier = Modifier
                .fillMaxWidth()
                .sendWaitHint(feeLoading && wait != SendWait.Ready)
                .sendHint(sendHint)
                .dropObscuredTouches(),
            enabled = feeReady && reviewFee.prepared != null && !sendInProgress && !needsSweepAllChoice
        ) {
            Icon(Icons.AutoMirrored.Filled.Send, contentDescription = null, modifier = Modifier.size(20.dp))
            Text(tr("Send"))
        }

        Spacer(modifier = Modifier.height(40.dp))
    }
}

/**
 * Gray bars the size of a sample amount's lines while the value loads (iOS ReviewValuePlaceholder: the
 * sample, redacted), so the bars follow the order Fiat Mode picks.
 */
@Composable
internal fun ReviewLinesPlaceholder(
    lines: ReviewAmountLines,
    style: TextStyle,
    alignment: Alignment.Horizontal = Alignment.End
) {
    Column(horizontalAlignment = alignment) {
        SampleBar(lines.primary, style)
        lines.secondary?.let { SampleBar(it, MaterialTheme.typography.bodySmall) }
    }
}

/** One gray bar as wide as [sample] would be in [style]. */
@Composable
private fun SampleBar(sample: String, style: TextStyle) {
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val width = remember(sample, style, density) {
        with(density) { measurer.measure(sample, style, maxLines = 1).size.width.toDp() }
    }
    ValuePlaceholder(width = width, style = style)
}

/** TalkBack's hint on Send, given as the wait hint is: a state description. Labels only. */
internal fun Modifier.sendHint(hint: String?): Modifier =
    if (hint == null) this else semantics { stateDescription = hint }

/**
 * The memo toggle's text, as on iOS (SendAmountStep.memoToggleTitle): "Hide memo" while the memo field shows,
 * else "Add memo". In link mode the field holds the link's note: "Hide note" or "Add note".
 */
internal fun memoToggleText(showMemo: Boolean, linkMode: Boolean = false): String = when {
    linkMode -> if (showMemo) tr("Hide note") else tr("Add note")
    else -> if (showMemo) tr("Hide memo") else tr("Add memo")
}

/**
 * The memo row of the Review card, as on iOS: the note icon and the memo.
 * TalkBack reads "Memo" and the memo in one stop.
 */
@Composable
private fun ReviewMemoRow(memo: String) {
    Row(
        modifier = Modifier.fillMaxWidth().semantics(mergeDescendants = true) {},
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            Icons.Default.Description,
            contentDescription = tr("Memo"),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(18.dp)
        )
        Text(memo, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** The least room between a Review row's label and its value on one line. */
private val ReviewRowGap = 16.dp

/** The space between the label and the value when the value goes under the label. */
private val ReviewRowStackGap = 2.dp

/**
 * A Review card row: the label at the start and the value at the end.
 * When the two do not fit on one line with [ReviewRowGap] between them, as
 * at large font sizes, the value goes under the label at the end. iOS does
 * the same with ViewThatFits. Each part can still wrap in its own width.
 */
@Composable
private fun ReviewDetailRow(
    label: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    value: @Composable () -> Unit
) {
    Layout(
        content = {
            Box { label() }
            Column(horizontalAlignment = Alignment.End) { value() }
        },
        modifier = modifier.fillMaxWidth()
    ) { measurables, constraints ->
        val labelMeasurable = measurables[0]
        val valueMeasurable = measurables[1]
        val width = constraints.maxWidth
        val gap = ReviewRowGap.roundToPx()
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val oneLine = labelMeasurable.maxIntrinsicWidth(constraints.maxHeight) + gap +
            valueMeasurable.maxIntrinsicWidth(constraints.maxHeight) <= width
        if (oneLine) {
            val valuePlaceable = valueMeasurable.measure(loose)
            val labelPlaceable = labelMeasurable.measure(
                loose.copy(maxWidth = (width - gap - valuePlaceable.width).coerceAtLeast(0))
            )
            layout(width, maxOf(labelPlaceable.height, valuePlaceable.height)) {
                labelPlaceable.placeRelative(0, 0)
                valuePlaceable.placeRelative(width - valuePlaceable.width, 0)
            }
        } else {
            val labelPlaceable = labelMeasurable.measure(loose)
            val valuePlaceable = valueMeasurable.measure(loose)
            val valueTop = labelPlaceable.height + ReviewRowStackGap.roundToPx()
            layout(width, valueTop + valuePlaceable.height) {
                labelPlaceable.placeRelative(0, 0)
                valuePlaceable.placeRelative(width - valuePlaceable.width, valueTop)
            }
        }
    }
}

// ============================================================
// PHASE 4: STATUS SCREENS
// ============================================================

@Composable
private fun ErrorPhase(
    title: String,
    message: String,
    onRetry: () -> Unit,
    onClose: () -> Unit,
    canRetry: Boolean = true,
    statusUnknown: Boolean = false,
) {
    // As iOS SendStatusStep.errorLook: a send that may have gone out has an unknown outcome, not a failure. It
    // shows a yellow caution triangle and a title in the label color (brand: text next to a caution glyph stays
    // in the label color). A failure keeps the red mark and the red title.
    val tint = if (statusUnknown) WarningYellow else ErrorRed
    val titleColor = if (statusUnknown) MaterialTheme.colorScheme.onSurface else ErrorRed
    Box(
        modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.padding(horizontal = 32.dp)
        ) {
            Box(
                modifier = Modifier.size(120.dp).clip(CircleShape).background(tint.copy(alpha = 0.15f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    if (statusUnknown) Icons.Default.Warning else Icons.Default.Error,
                    contentDescription = if (statusUnknown) tr("Warning") else tr("Error"),
                    tint = tint,
                    modifier = Modifier.size(80.dp),
                )
            }

            Spacer(modifier = Modifier.height(40.dp))

            Text(title, style = MaterialTheme.typography.headlineSmall, color = titleColor)

            Spacer(modifier = Modifier.height(12.dp))

            Text(message, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)

            Spacer(modifier = Modifier.height(48.dp))

            // Only ordinary address sends can retry. A link is funded once.
            if (canRetry) {
                PrimaryButton(onClick = onRetry, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(20.dp))
                    Text(tr("Retry"))
                }
                Spacer(modifier = Modifier.height(12.dp))
            }
            DismissTextButton(onClick = onClose, modifier = Modifier.fillMaxWidth()) {
                Text(tr("Close"))
            }
        }
    }
}

// ============================================================
// SHARED COMPONENTS
// ============================================================

@Composable
private fun NumericKeypad(onKey: (String) -> Unit) {
    val keys = listOf(
        listOf("1", "2", "3"),
        listOf("4", "5", "6"),
        listOf("7", "8", "9"),
        listOf(".", "0", "⌫")
    )

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        keys.forEach { row ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                row.forEach { key ->
                    GlassButton(
                        onClick = { onKey(key) },
                        modifier = Modifier.weight(1f).height(60.dp)
                    ) {
                        if (key == "⌫") {
                            Icon(
                                Icons.AutoMirrored.Filled.Backspace,
                                contentDescription = tr("Delete"),
                                modifier = Modifier.align(Alignment.Center).size(24.dp)
                            )
                        } else {
                            Text(
                                text = key,
                                style = MaterialTheme.typography.headlineMedium.copy(fontFeatureSettings = TabularFigures),
                                fontWeight = FontWeight.Medium,
                                modifier = Modifier.align(Alignment.Center)
                            )
                        }
                    }
                }
            }
        }
    }
}

/** Share of the circle each GradientSpinner ring draws (tokens.json motion.loops). */
private const val SpinnerOuterTrim = 0.7f
private const val SpinnerInnerTrim = 0.4f

@Composable
internal fun GradientSpinner() {
    val infiniteTransition = rememberInfiniteTransition(label = "spinner")
    val orange = MoneroOrange  // read in the drawBehind lambdas, which are not composable

    val outerRotation by infiniteTransition.animateFloat(
        initialValue = 0f, targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(1500, easing = LinearEasing)),
        label = "outerRotation"
    )
    val innerRotation by infiniteTransition.animateFloat(
        initialValue = 0f, targetValue = -360f,
        animationSpec = infiniteRepeatable(tween(2140, easing = LinearEasing)),
        label = "innerRotation"
    )
    val pulseScale by infiniteTransition.animateFloat(
        initialValue = 1f, targetValue = 1.15f,
        animationSpec = infiniteRepeatable(tween(2000), RepeatMode.Reverse),
        label = "pulse"
    )

    Box(contentAlignment = Alignment.Center, modifier = Modifier.size(160.dp)) {
        // Pulsing background
        Box(
            modifier = Modifier
                .size(160.dp)
                .graphicsLayer { scaleX = pulseScale; scaleY = pulseScale }
                .clip(CircleShape)
                .background(MoneroOrange.copy(alpha = 0.08f))
        )

        // Outer ring
        Box(
            modifier = Modifier
                .size(120.dp)
                .rotate(outerRotation)
                .drawBehind {
                    drawArc(
                        brush = Brush.sweepGradient(
                            listOf(
                                orange.copy(alpha = 0f),
                                orange,
                                orange.copy(alpha = 0f)
                            )
                        ),
                        startAngle = 0f,
                        sweepAngle = SpinnerOuterTrim * 360f,
                        useCenter = false,
                        style = Stroke(width = 4.dp.toPx(), cap = StrokeCap.Round)
                    )
                }
        )

        // Inner ring
        Box(
            modifier = Modifier
                .size(80.dp)
                .rotate(innerRotation)
                .drawBehind {
                    drawArc(
                        brush = Brush.sweepGradient(
                            listOf(
                                orange.copy(alpha = 0f),
                                orange.copy(alpha = 0.6f),
                                orange.copy(alpha = 0f)
                            )
                        ),
                        startAngle = 0f,
                        sweepAngle = SpinnerInnerTrim * 360f,
                        useCenter = false,
                        style = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round)
                    )
                }
        )

        // Center icon
        Icon(
            Icons.AutoMirrored.Filled.Send,
            contentDescription = null,
            tint = MoneroOrange,
            modifier = Modifier.size(32.dp)
        )
    }
}

private fun atomicToXmr(atomic: Long): Double {
    return atomic.toDouble() / 1_000_000_000_000.0
}

/** The end of the recipient field: the spinner while a name lookup runs, then the clear button. */
@Composable
private fun RecipientFieldTrailing(lookingUp: OpenAliasName?, onClear: () -> Unit) {
    // The last name stays on the spinner while it fades out.
    val last = remember { arrayOfNulls<OpenAliasName>(1) }
    if (lookingUp != null) last[0] = lookingUp
    Row(verticalAlignment = Alignment.CenterVertically) {
        AnimatedVisibility(
            visible = lookingUp != null,
            enter = fadeIn(openAliasFadeSpec),
            exit = fadeOut(openAliasFadeSpec)
        ) {
            last[0]?.let { OpenAliasLookupSpinner(it) }
        }
        OpenAliasClearButton(onClear = onClear)
    }
}

/** The "Valid address" / "Invalid address" row under the recipient field. */
@Composable
private fun AddressCheckRow(valid: Boolean, modifier: Modifier = Modifier) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier.padding(top = 6.dp)
    ) {
        Icon(
            if (valid) Icons.Default.CheckCircle else Icons.Default.Cancel,
            contentDescription = null,
            tint = if (valid) SuccessGreen else ErrorRed,
            modifier = Modifier.size(14.dp)
        )
        Text(
            if (valid) tr("Valid address") else tr("Invalid address"),
            style = MaterialTheme.typography.bodySmall,
            color = if (valid) SuccessGreen else ErrorRed
        )
    }
}

/**
 * The address row fades in and out, as on iOS. When the name row takes its
 * place, it goes at once, so the two never show together.
 */
@Composable
internal fun AddressCheckSlot(status: LookupStatus) {
    val checked = status as? LookupStatus.Address
    // The last row stays in place while it fades out.
    val last = remember { arrayOfNulls<LookupStatus.Address>(1) }
    if (checked != null) last[0] = checked
    AnimatedVisibility(
        visible = checked != null,
        enter = fadeIn(openAliasFadeSpec),
        exit = if (status is LookupStatus.Idle) fadeOut(openAliasFadeSpec) else ExitTransition.None
    ) {
        last[0]?.let { AddressCheckRow(valid = it.valid) }
    }
}

/** Every Send entry checks its address here: wallet2's check, and no burn address (SendAddressCheck). */
internal fun isValidMoneroAddress(address: String): Boolean =
    SendAddressCheck.isSendable(address) { runCatching { MoneroKit.validateAddress(it) }.isSuccess }
