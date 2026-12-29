package io.homeassistant.companion.android.frontend.matterthread

import android.content.IntentSender
import androidx.activity.result.ActivityResult
import androidx.annotation.StringRes
import androidx.core.net.toUri
import dagger.hilt.android.scopes.ViewModelScoped
import io.homeassistant.companion.android.common.R as commonR
import io.homeassistant.companion.android.common.data.servers.ServerManager
import io.homeassistant.companion.android.frontend.dialog.ConfirmButtons
import io.homeassistant.companion.android.frontend.dialog.FrontendDialogManager
import io.homeassistant.companion.android.frontend.externalbus.FrontendExternalBusRepository
import io.homeassistant.companion.android.frontend.externalbus.incoming.MatterShareDevicePayload
import io.homeassistant.companion.android.frontend.externalbus.outgoing.ErrorResultMessage
import io.homeassistant.companion.android.frontend.externalbus.outgoing.MatterAddDeviceMessage
import io.homeassistant.companion.android.frontend.externalbus.outgoing.MatterCommissionFinishMessage
import io.homeassistant.companion.android.frontend.externalbus.outgoing.SuccessResultMessage
import io.homeassistant.companion.android.matter.MatterDeviceHandover
import io.homeassistant.companion.android.matter.MatterManager
import io.homeassistant.companion.android.thread.ThreadManager
import io.homeassistant.companion.android.util.sensitive
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import timber.log.Timber

private const val SHARE_ERROR_CANCELED = "canceled"
private const val SHARE_ERROR_FAILED = "failed"

/**
 * Companion documentation for Thread credential management, linked from the HA → device store
 * dialogs so users can read up on how Android's preferred Thread network behaves.
 */
private const val THREAD_DOCS_URL = "https://companion.home-assistant.io/docs/integrations/thread"

/**
 * Coordinates the Matter commissioning, Matter sharing and Thread credential export flows.
 * Sits between the external-bus handler events
 * ([io.homeassistant.companion.android.frontend.handler.FrontendHandlerEvent.StartMatterCommissioning],
 * [io.homeassistant.companion.android.frontend.handler.FrontendHandlerEvent.StartMatterSharing],
 * [io.homeassistant.companion.android.frontend.handler.FrontendHandlerEvent.ImportThreadCredentials])
 * and the screen.
 *
 * **Stateful**: the handler owns mutable state in [inFlight] that spans the request →
 * Play-Services-intent → result round-trip. Method calls are not independent: callers must
 * invoke them in the natural sequence (start → result, or start → terminal). Calling
 * [onMatterThreadIntentResult] without a preceding start is a no-op (the handler logs and
 * ignores); a second start while a flow is in-flight is refused, which for commissioning and Thread
 * means it is ignored and for sharing means the frontend gets a `failed` result. This is why the
 * scope is `@ViewModelScoped`.
 *
 * **User-facing dialogs** go through [FrontendDialogManager] just like all other dialogs on the
 * frontend screen — `showMatterThreadProgress()` for the "syncing" spinner and
 * `showMatterThreadTerminal(terminal)` for the post-flow alert.
 *
 * **One-shot screen events** flow through [events]:
 *  - [Event.LaunchIntent] when a Play Services `IntentSender` is ready to launch. The screen
 *    collects and forwards the resulting [ActivityResult] back through
 *    [onMatterThreadIntentResult].
 *  - [Event.ShowSnackbar] for transient feedback.
 *
 * On the external bus the handler sends [MatterCommissionFinishMessage], reporting the outcome of
 * the Matter commissioning flow on every outcome so the frontend's add-device dialog can hide its
 * spinner, and the result of a `matter/share_device` request.
 */
@Suppress("TooManyFunctions")
@ViewModelScoped
internal class FrontendMatterThreadHandler @Inject constructor(
    private val matterManager: MatterManager,
    private val threadManager: ThreadManager,
    private val dialogManager: FrontendDialogManager,
    private val externalBusRepository: FrontendExternalBusRepository,
    private val serverManager: ServerManager,
    private val matterDeviceHandover: MatterDeviceHandover,
) {

    /**
     * What kind of flow is currently in-flight, if any. Non-null between request and the moment
     * the flow resolves (terminal shown, or [onMatterThreadIntentResult] processed). Kept set
     * across the Play Services intent round-trip so [onMatterThreadIntentResult] can dispatch
     * correctly. `compareAndSet(null, …)` enforces the single-flow invariant.
     */
    private val inFlight = AtomicReference<InFlight?>(null)

    private val sharedDeviceMessageId = AtomicInteger(0)

    /** The shared device sent to the frontend by message id, until the frontend replied. */
    private val sentSharedDevice = AtomicReference<Pair<Int, MatterDeviceHandover.Offer>?>(null)

    private val _events = Channel<Event>(Channel.BUFFERED)
    val events: Flow<Event> = _events.receiveAsFlow()

    /**
     * Start the Matter commissioning flow. Drives [MatterManager.prepareMatterDeviceCommissioning], emits
     * [Event.LaunchIntent] when an `IntentSender` is ready, or shows the
     * [MatterThreadTerminal.Snackbar.MatterError] feedback if Play Services cannot prepare the flow.
     *
     * No-op if another flow is already in-flight.
     */
    suspend fun onStartMatterCommissioning() {
        if (!inFlight.compareAndSet(null, InFlight.Matter)) {
            Timber.w("matter/commission ignored: another flow is in-flight")
            return
        }
        var awaitingIntentResult = false
        try {
            when (val result = matterManager.prepareMatterDeviceCommissioning()) {
                is MatterManager.CommissioningResult.Ready -> {
                    awaitingIntentResult = true
                    _events.send(Event.LaunchIntent(result.intentSender))
                }

                is MatterManager.CommissioningResult.Error -> {
                    Timber.e(result.cause, "Matter commissioning couldn't be prepared")
                    showTerminal(MatterThreadTerminal.Snackbar.MatterError)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.e(e, "Unexpected error preparing Matter commissioning")
            showTerminal(MatterThreadTerminal.Snackbar.MatterError)
        } finally {
            // Keep inFlight set across the intent round-trip — onMatterThreadIntentResult clears
            // it after dispatching. Clear here only on the no-intent paths (error, cancellation).
            if (!awaitingIntentResult) inFlight.set(null)
        }
    }

    /**
     * Sends the Matter device another app shared for the server with [serverId] to the frontend, if there is one.
     * Must be called once the frontend is loaded.
     */
    suspend fun sendSharedMatterDevice(serverId: Int) {
        val offer = matterDeviceHandover.take(serverId) ?: return
        val messageId = sharedDeviceMessageId.incrementAndGet()
        sentSharedDevice.set(messageId to offer)
        externalBusRepository.send(
            MatterAddDeviceMessage(
                id = messageId,
                device = offer.device,
                remainingSeconds = (-offer.device.windowExpiration.elapsedNow()).inWholeSeconds.coerceAtLeast(0),
            ),
        )
    }

    /** Handles the frontend's reply to the message sent by [sendSharedMatterDevice], other replies are ignored. */
    fun onCommandResult(messageId: Int?, success: Boolean) {
        val sent = sentSharedDevice.get()?.takeIf { (id, _) -> id == messageId } ?: return
        if (sentSharedDevice.compareAndSet(sent, null)) {
            Timber.d("Frontend ${if (success) "took over" else "refused"} the shared Matter device")
            sent.second.answer(accepted = success)
        }
    }

    /**
     * Starts the Matter device sharing flow. Emits [Event.LaunchIntent] for the share sheet, or answers
     * [messageId] with `failed`. The frontend has no timeout, so a path that never answers (cancelled
     * scope, uncollected event, lost intent result) leaves its dialog waiting until the user closes it.
     */
    suspend fun onStartMatterSharing(messageId: Int?, payload: MatterShareDevicePayload) {
        if (messageId == null) {
            Timber.w("matter/share_device ignored: no message id")
            return
        }
        if (!inFlight.compareAndSet(null, InFlight.MatterShare(messageId))) {
            val reason = "Another flow is in progress"
            Timber.w("matter/share_device refused: $reason")
            sendShareError(messageId, SHARE_ERROR_FAILED, reason)
            return
        }
        var awaitingIntentResult = false
        try {
            when (val result = matterManager.prepareDeviceSharing(payload)) {
                is MatterManager.CommissioningResult.Ready -> {
                    awaitingIntentResult = true
                    _events.send(Event.LaunchIntent(result.intentSender))
                }

                is MatterManager.CommissioningResult.Error -> {
                    Timber.e(result.cause, "Failed to prepare Matter sharing")
                    sendShareError(messageId, SHARE_ERROR_FAILED, "Sharing could not be prepared")
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.e(e, "Failed to prepare Matter sharing")
            sendShareError(messageId, SHARE_ERROR_FAILED, "Sharing could not be prepared")
        } finally {
            if (!awaitingIntentResult) inFlight.set(null)
        }
    }

    /**
     * Start the Thread credential export flow. Drives [ThreadManager.exportPreferredDataset],
     * shows the progress dialog while reading the dataset, then either emits [Event.LaunchIntent]
     * or shows a terminal dialog/snackbar.
     *
     * No-op if another flow is already in-flight.
     */
    suspend fun onImportThreadCredentials(serverId: Int) {
        if (!inFlight.compareAndSet(null, InFlight.Thread(serverId))) {
            Timber.w("thread/import_credentials ignored: another flow is in-flight")
            return
        }
        var awaitingIntentResult = false
        try {
            val result = withProgress {
                try {
                    threadManager.exportPreferredDataset(serverId)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Timber.e(e, "Error while trying to export preferred dataset")
                    null
                }
            }
            when (result) {
                is ThreadManager.SyncResult.OnlyOnDevice -> {
                    val intent = result.exportIntent
                    if (intent != null) {
                        awaitingIntentResult = true
                        _events.send(Event.LaunchIntent(intent))
                    } else {
                        showTerminal(MatterThreadTerminal.Dialog.ThreadNoDataset)
                    }
                }

                is ThreadManager.SyncResult.NoneHaveCredentials,
                is ThreadManager.SyncResult.OnlyOnServer,
                -> showTerminal(MatterThreadTerminal.Dialog.ThreadNoDataset)

                is ThreadManager.SyncResult.NotConnected ->
                    showTerminal(MatterThreadTerminal.Dialog.ThreadNotConnected)

                is ThreadManager.SyncResult.AppUnsupported,
                is ThreadManager.SyncResult.ServerUnsupported,
                null,
                -> {
                    Timber.w("Thread export returned unsupported variant: $result")
                    showTerminal(MatterThreadTerminal.Snackbar.ThreadError)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.e(e, "Unexpected error preparing Thread export")
            showTerminal(MatterThreadTerminal.Snackbar.ThreadError)
        } finally {
            if (!awaitingIntentResult) inFlight.set(null)
        }
    }

    /**
     * Process the result of the Play Services intent launched in response to [Event.LaunchIntent].
     * Dispatches based on what's [inFlight] — Matter reports the outcome (and the user-entered
     * device name) to the frontend via [MatterCommissionFinishMessage], sharing answers the
     * frontend's `matter/share_device` request, Thread forwards the dataset to the server and
     * reports success / no-dataset.
     *
     * Silently ignores stale results when nothing is in-flight (shouldn't happen in practice
     * since only one launcher exists, but guards against bugs).
     */
    suspend fun onMatterThreadIntentResult(result: ActivityResult) {
        val current = inFlight.get() ?: run {
            Timber.w("Matter/Thread intent result received but nothing is in-flight; ignoring")
            return
        }
        if (current is InFlight.ThreadStore) {
            // The store flow never launches an IntentSender, so this result is stale. Leave
            // inFlight alone: clearing it here would drop the mutual-exclusion guard while the
            // store flow is still running.
            Timber.w("Matter/Thread intent result received during a ThreadStore flow; ignoring")
            return
        }
        try {
            when (current) {
                is InFlight.Matter -> handleMatterIntentResult(result)
                is InFlight.MatterShare -> handleMatterShareIntentResult(result, current.messageId)
                is InFlight.Thread -> handleThreadIntentResult(result, current.serverId)
            }
        } finally {
            inFlight.set(null)
        }
    }

    /**
     * Drive the HA → device Thread credential add flow triggered by the frontend Thread panel.
     *
     * Unlike [onImportThreadCredentials], this flow does not launch an `IntentSender` — the
     * credential is added directly via [ThreadManager.addCredentialToDevice].
     * The shape is therefore:
     *  1. progress dialog while [ThreadManager.predictPreferredOutcome] reads the stored
     *     credentials state;
     *  2. preflight confirm/information dialog based on the prediction (4 variants);
     *  3. progress dialog while [ThreadManager.addCredentialToDevice] writes;
     *  4. result information dialog reporting whether the device prefers the just-added
     *     credential.
     *
     * The result is always reported via [FrontendDialogManager.showInformation].
     *
     * No-op if another flow is already in-flight.
     */
    suspend fun onStoreThreadCredentialsInPlatformKeychain(serverId: Int, borderAgentId: String?, tlv: ByteArray) {
        if (!inFlight.compareAndSet(null, InFlight.ThreadStore)) {
            Timber.w("thread/store_in_platform_keychain ignored: another flow is in-flight")
            return
        }
        try {
            storeThreadCredentials(serverId = serverId, borderAgentId = borderAgentId, tlv = tlv)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.e(e, "Unexpected error storing Thread credentials on the device")
            val networkName = threadManager.networkNameFromTlv(tlv)
            if (networkName == null) {
                showThreadInformation(commonR.string.thread_store_invalid_payload)
            } else {
                reportThreadAddCredentialFailure(networkName, e)
            }
        } finally {
            inFlight.set(null)
        }
    }

    private suspend fun storeThreadCredentials(serverId: Int, borderAgentId: String?, tlv: ByteArray) {
        val networkName = threadManager.networkNameFromTlv(tlv)
        when {
            !threadManager.appSupportsThread() -> showThreadInformation(commonR.string.thread_store_unsupported)

            networkName == null -> showThreadInformation(commonR.string.thread_store_invalid_payload)

            // The device stores credentials per border agent ID, so there is nothing to store
            // them under when the border router doesn't report one.
            borderAgentId == null -> showThreadInformation(commonR.string.thread_store_no_border_agent_id)

            else -> {
                val outcome = withProgress { threadManager.predictPreferredOutcome(tlv) }
                if (confirmThreadPreflight(outcome, networkName)) {
                    addThreadCredentialAndReport(
                        serverId = serverId,
                        borderAgentId = borderAgentId,
                        tlv = tlv,
                        networkName = networkName,
                    )
                }
            }
        }
    }

    /**
     * Surface the [outcome] of the Thread store credentials preflight check to the user.
     *
     * @return `true` if the add should proceed, `false` if the user declined or there is nothing
     *   to do.
     */
    private suspend fun confirmThreadPreflight(outcome: ThreadManager.PreflightOutcome, networkName: String): Boolean =
        when (outcome) {
            ThreadManager.PreflightOutcome.AlreadyPreferred -> {
                showThreadInformation(commonR.string.thread_store_already_preferred, networkName)
                false
            }
            is ThreadManager.PreflightOutcome.AppCredentialPreferred ->
                showThreadConfirm(commonR.string.thread_store_different_preferred, networkName, outcome.networkName)
            ThreadManager.PreflightOutcome.LikelyToBecomePreferred ->
                showThreadConfirm(commonR.string.thread_store_likely_preferred, networkName)
            ThreadManager.PreflightOutcome.Unknown ->
                showThreadConfirm(commonR.string.thread_store_unknown_preferred, networkName)
        }

    /**
     * [FrontendDialogManager.showConfirm] for a yes/no question, with a "Learn more" link to the
     * Thread documentation.
     */
    @Suppress("SpreadOperator")
    private suspend fun showThreadConfirm(@StringRes messageRes: Int, vararg formatArgs: Any): Boolean =
        dialogManager.showConfirm(
            messageRes,
            *formatArgs,
            moreInfoUrl = THREAD_DOCS_URL.toUri(),
            buttons = ConfirmButtons.YesNo,
        )

    /** [FrontendDialogManager.showInformation] with a "Learn more" link to the Thread documentation. */
    @Suppress("SpreadOperator")
    private suspend fun showThreadInformation(@StringRes messageRes: Int, vararg formatArgs: Any) {
        dialogManager.showInformation(messageRes, *formatArgs, moreInfoUrl = THREAD_DOCS_URL.toUri())
    }

    /** Add the Thread credential to the device and report the outcome with an information dialog. */
    private suspend fun addThreadCredentialAndReport(
        serverId: Int,
        borderAgentId: String,
        tlv: ByteArray,
        networkName: String,
    ) {
        try {
            val result = withProgress {
                threadManager.addCredentialToDevice(serverId = serverId, tlv = tlv, borderAgentId = borderAgentId)
            }
            Timber.d("Thread store: added '${sensitive(networkName)}' ($result)")
            when (result) {
                ThreadManager.AddCredentialResult.Preferred ->
                    showThreadInformation(commonR.string.thread_store_added_preferred, networkName)
                ThreadManager.AddCredentialResult.NotPreferred ->
                    showThreadInformation(commonR.string.thread_store_added_not_preferred, networkName)
                ThreadManager.AddCredentialResult.PreferredUnknown ->
                    showThreadInformation(commonR.string.thread_store_added_unknown, networkName)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.w(e, "Thread store: failed to add credential '${sensitive(networkName)}'")
            reportThreadAddCredentialFailure(networkName, e)
        }
    }

    /** Tell the user that storing [networkName] failed, with the reason taken from [error]. */
    private suspend fun reportThreadAddCredentialFailure(networkName: String, error: Exception) {
        showThreadInformation(
            commonR.string.thread_store_failed,
            networkName,
            error.message ?: error.javaClass.simpleName,
        )
    }

    /**
     * Run [block] with the Matter/Thread progress dialog on screen for its duration. The
     * progress dialog is dismissed by cancelling its job — the [FrontendDialogManager] frees the
     * slot from [SingleSlotQueue.awaitResult]'s cancellation handler so the next dialog can
     * follow immediately.
     */
    private suspend fun <T> withProgress(block: suspend () -> T): T = supervisorScope {
        val job = launch { dialogManager.showMatterThreadProgress() }
        try {
            block()
        } finally {
            job.cancel()
        }
    }

    private suspend fun handleMatterIntentResult(result: ActivityResult) {
        when (val outcome = matterManager.parseCommissioningIntentResult(result)) {
            is MatterManager.CommissioningRequestResult.Success -> {
                Timber.d("Matter commissioning returned success")
                externalBusRepository.send(MatterCommissionFinishMessage(name = outcome.deviceName, success = true))
            }

            is MatterManager.CommissioningRequestResult.Failed -> {
                Timber.d("Matter commissioning was cancelled or failed")
                externalBusRepository.send(MatterCommissionFinishMessage(name = null, success = false))
                // Frontends that handle the finish message show their own failure feedback and
                // close the add-device dialog; older ones show nothing, so show a simple Snackbar.
                if (!MatterCommissionFinishMessage.isAvailable(serverManager.getServer()?.version)) {
                    showTerminal(MatterThreadTerminal.Snackbar.MatterCancelled)
                }
            }
        }
    }

    private suspend fun handleMatterShareIntentResult(result: ActivityResult, messageId: Int) {
        when (matterManager.parseSharingIntentResult(result)) {
            is MatterManager.SharingRequestResult.Shared -> {
                Timber.d("Matter sharing returned success")
                externalBusRepository.send(SuccessResultMessage(messageId))
            }

            is MatterManager.SharingRequestResult.Cancelled -> {
                Timber.d("Matter sharing was cancelled")
                sendShareError(messageId, SHARE_ERROR_CANCELED, "Cancelled by the user")
            }

            is MatterManager.SharingRequestResult.Failed -> {
                Timber.d("Matter sharing failed")
                sendShareError(messageId, SHARE_ERROR_FAILED, "Sharing failed")
            }
        }
    }

    private suspend fun sendShareError(messageId: Int, code: String, message: String) {
        externalBusRepository.send(ErrorResultMessage(id = messageId, code = code, message = message))
    }

    private suspend fun handleThreadIntentResult(result: ActivityResult, serverId: Int) {
        val networkName = try {
            threadManager.sendThreadDatasetExportResult(result, serverId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.e(e, "Failed to send Thread dataset export result")
            showTerminal(MatterThreadTerminal.Snackbar.ThreadError)
            return
        }
        if (!networkName.isNullOrBlank()) {
            Timber.d("Thread sent credential for $networkName")
            showTerminal(MatterThreadTerminal.Snackbar.ThreadSuccess)
        } else {
            Timber.d("Thread did not send credential")
            showTerminal(MatterThreadTerminal.Dialog.ThreadNoDataset)
        }
    }

    /**
     * Routes a terminal to either the dialog queue (informational acknowledgements that need an
     * explicit OK) or the snackbar event stream (transient feedback, possibly with a "Get help"
     * action). Suspends only for [MatterThreadTerminal.Dialog] — snackbars are fire-and-forget
     * so a follow-up flow can start immediately.
     */
    private suspend fun showTerminal(terminal: MatterThreadTerminal) {
        when (terminal) {
            is MatterThreadTerminal.Dialog -> dialogManager.showMatterThreadTerminal(terminal)
            is MatterThreadTerminal.Snackbar -> _events.send(Event.ShowSnackbar(terminal))
        }
    }

    /** One-shot side effects the screen must consume. */
    sealed interface Event {
        /**
         * Launch this Play Services `IntentSender` and forward the [ActivityResult] back through
         * [onMatterThreadIntentResult]. The handler knows internally which flow the result
         * belongs to.
         */
        data class LaunchIntent(val intentSender: IntentSender) : Event

        /**
         * Show a snackbar with the variant's message. When [MatterThreadTerminal.Snackbar.helpUrl]
         * is non-null, surface a "Get help" action and open the URL externally if tapped.
         */
        data class ShowSnackbar(val snackbar: MatterThreadTerminal.Snackbar) : Event
    }

    /**
     * Tracks which flow is awaiting completion. Carries the [Thread.serverId] or [MatterShare.messageId]
     * needed by the result handler.
     */
    private sealed interface InFlight {
        data object Matter : InFlight
        data class MatterShare(val messageId: Int) : InFlight
        data class Thread(val serverId: Int) : InFlight

        /**
         * Flow to store Thread credentials from Home Assistant in the device's credential store.
         */
        data object ThreadStore : InFlight
    }
}
