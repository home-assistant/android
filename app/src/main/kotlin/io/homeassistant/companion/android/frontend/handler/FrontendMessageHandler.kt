package io.homeassistant.companion.android.frontend.handler

import android.content.pm.PackageManager
import androidx.core.net.toUri
import dagger.hilt.android.scopes.ViewModelScoped
import io.homeassistant.companion.android.common.util.AppVersion
import io.homeassistant.companion.android.di.qualifiers.IsAutomotive
import io.homeassistant.companion.android.frontend.EvaluateJavascriptUsage
import io.homeassistant.companion.android.frontend.WebViewAction
import io.homeassistant.companion.android.frontend.addto.ExternalEntityAddToAction
import io.homeassistant.companion.android.frontend.addto.FrontendEntityAddToManager
import io.homeassistant.companion.android.frontend.download.FrontendDownloadManager
import io.homeassistant.companion.android.frontend.externalbus.FrontendExternalBusRepository
import io.homeassistant.companion.android.frontend.externalbus.ReceivedMessage
import io.homeassistant.companion.android.frontend.externalbus.incoming.BarcodeCloseMessage
import io.homeassistant.companion.android.frontend.externalbus.incoming.BarcodeNotifyMessage
import io.homeassistant.companion.android.frontend.externalbus.incoming.BarcodeScanMessage
import io.homeassistant.companion.android.frontend.externalbus.incoming.ConfigGetMessage
import io.homeassistant.companion.android.frontend.externalbus.incoming.ConnectionStatusMessage
import io.homeassistant.companion.android.frontend.externalbus.incoming.EntityAddToGetActionsMessage
import io.homeassistant.companion.android.frontend.externalbus.incoming.EntityAddToMessage
import io.homeassistant.companion.android.frontend.externalbus.incoming.ExoPlayerPlayHlsMessage
import io.homeassistant.companion.android.frontend.externalbus.incoming.ExoPlayerResizeMessage
import io.homeassistant.companion.android.frontend.externalbus.incoming.ExoPlayerStopMessage
import io.homeassistant.companion.android.frontend.externalbus.incoming.FrontendLoaded
import io.homeassistant.companion.android.frontend.externalbus.incoming.HandleBlobMessage
import io.homeassistant.companion.android.frontend.externalbus.incoming.HapticMessage
import io.homeassistant.companion.android.frontend.externalbus.incoming.ImprovConfigureDeviceMessage
import io.homeassistant.companion.android.frontend.externalbus.incoming.ImprovScanMessage
import io.homeassistant.companion.android.frontend.externalbus.incoming.IncomingExternalBusMessage
import io.homeassistant.companion.android.frontend.externalbus.incoming.MatterCommissionMessage
import io.homeassistant.companion.android.frontend.externalbus.incoming.MatterShareDeviceMessage
import io.homeassistant.companion.android.frontend.externalbus.incoming.OpenAssistMessage
import io.homeassistant.companion.android.frontend.externalbus.incoming.OpenAssistSettingsMessage
import io.homeassistant.companion.android.frontend.externalbus.incoming.OpenSettingsMessage
import io.homeassistant.companion.android.frontend.externalbus.incoming.TagWriteMessage
import io.homeassistant.companion.android.frontend.externalbus.incoming.ThemeUpdateMessage
import io.homeassistant.companion.android.frontend.externalbus.incoming.ThreadImportCredentialsMessage
import io.homeassistant.companion.android.frontend.externalbus.incoming.ThreadStoreInPlatformKeychainMessage
import io.homeassistant.companion.android.frontend.externalbus.incoming.UnknownIncomingMessage
import io.homeassistant.companion.android.frontend.externalbus.incoming.WebRtcStreamStartMessage
import io.homeassistant.companion.android.frontend.externalbus.incoming.WebRtcStreamStopMessage
import io.homeassistant.companion.android.frontend.externalbus.outgoing.ConfigResultMessage
import io.homeassistant.companion.android.frontend.externalbus.outgoing.EntityAddToActionsResultMessage
import io.homeassistant.companion.android.frontend.externalbus.outgoing.SuccessResultMessage
import io.homeassistant.companion.android.frontend.improv.BluetoothCapabilities
import io.homeassistant.companion.android.frontend.js.FrontendJsHandler
import io.homeassistant.companion.android.frontend.session.AuthPayload
import io.homeassistant.companion.android.frontend.session.ExternalAuthResult
import io.homeassistant.companion.android.frontend.session.RevokeAuthResult
import io.homeassistant.companion.android.frontend.session.ServerSessionManager
import io.homeassistant.companion.android.matter.MatterManager
import io.homeassistant.companion.android.thread.ThreadManager
import io.homeassistant.companion.android.util.sensitive
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement
import timber.log.Timber

/**
 * Handles external bus message routing and script evaluation for the frontend WebView.
 *
 * This handler implements [FrontendJsHandler] to receive JavaScript bridge callbacks
 * and processes incoming messages from the Home Assistant frontend via the external bus,
 * mapping them to [FrontendHandlerEvent].
 *
 * Responsibilities:
 * - Route incoming external bus messages to repository
 * - Handle the response of the messages that needs responses
 * - Exposes the needed events based on the messaged received
 * - Provide scripts flow for WebView JavaScript evaluation
 * - Provide a way to execute scripts on the frontend
 */
@ViewModelScoped
class FrontendMessageHandler @Inject constructor(
    private val externalBusRepository: FrontendExternalBusRepository,
    private val packageManager: PackageManager,
    private val matterManager: MatterManager,
    private val threadManager: ThreadManager,
    private val appVersion: AppVersion,
    private val sessionManager: ServerSessionManager,
    private val downloadManager: FrontendDownloadManager,
    private val bluetoothCapabilities: BluetoothCapabilities,
    private val entityAddToManager: FrontendEntityAddToManager,
    @param:IsAutomotive private val isAutomotive: Boolean,
) : FrontendJsHandler,
    FrontendBusObserver {

    private val jsCallbackEvents = Channel<ReceivedMessage<FrontendHandlerEvent>>(Channel.BUFFERED)

    /**
     * Called when the frontend requests authentication.
     *
     * The bridge has already parsed and validated the callback name before calling this.
     *
     * Opts into [EvaluateJavascriptUsage] because the auth protocol runs on its own channel,
     * not the external bus: the frontend installs a callback on `window` (e.g.
     * `window.externalAuthSetToken`) and waits for the native app to invoke it directly
     * with the auth response.
     */
    @OptIn(EvaluateJavascriptUsage::class)
    override suspend fun getExternalAuth(authPayload: AuthPayload, serverId: Int, isCurrent: () -> Boolean) {
        Timber.d("getExternalAuth called")
        val result = sessionManager.getExternalAuth(serverId, authPayload)
        if (!isCurrent()) return
        when (result) {
            is ExternalAuthResult.Success -> {
                externalBusRepository.evaluateScript(result.callbackScript)
            }

            is ExternalAuthResult.Failed -> {
                externalBusRepository.evaluateScript(result.callbackScript)
                result.error?.let {
                    jsCallbackEvents.send(ReceivedMessage(FrontendHandlerEvent.AuthError(it), isCurrent))
                }
            }
        }
    }

    /**
     * Called when the frontend requests to revoke the current authentication.
     *
     * Opts into [EvaluateJavascriptUsage] for the same reason as [getExternalAuth]: the frontend
     * installs a `window.externalAuthRevokeToken` callback and waits for the native app to
     * invoke it directly.
     */
    @OptIn(EvaluateJavascriptUsage::class)
    override suspend fun revokeExternalAuth(
        authPayload: AuthPayload,
        serverId: Int,
        sessionScope: CoroutineScope,
        isCurrent: () -> Boolean,
    ) {
        Timber.d("revokeExternalAuth called")
        // The server may already have revoked the token. Let local cleanup finish if the page goes away.
        val result = sessionScope.async { sessionManager.revokeExternalAuth(serverId, authPayload) }.await()
        if (!isCurrent()) return
        when (result) {
            is RevokeAuthResult.Success -> {
                externalBusRepository.evaluateScript(result.callbackScript)
            }

            is RevokeAuthResult.Failed -> {
                externalBusRepository.evaluateScript(result.callbackScript)
            }
        }
    }

    override suspend fun externalBus(message: JsonElement, isCurrent: () -> Boolean) {
        Timber.v("External bus message received: ${sensitive { message.toString() }}")
        externalBusRepository.onMessageReceived(message, isCurrent)
    }

    /**
     * Flow of events from incoming external bus messages and JavaScript bridge callbacks.
     *
     * Merges deserialized external bus messages with authentication errors. Both carry the
     * originating page's validity check through the merge buffer.
     */
    override fun messageResults(): Flow<FrontendHandlerEvent> {
        val incomingResults = externalBusRepository.incomingMessages()
            .filter { it.isCurrent() }
            .map { ReceivedMessage(handleMessage(it), it.isCurrent) }
        // A retry can retire the page while an event waits behind a suspended handler in merge.
        return merge(incomingResults, jsCallbackEvents.receiveAsFlow())
            .mapNotNull { (event, isCurrent) -> event.takeIf { isCurrent() } }
    }

    override fun webViewActions(): Flow<WebViewAction> = externalBusRepository.webViewActions()

    private suspend fun handleMessage(received: ReceivedMessage<IncomingExternalBusMessage>): FrontendHandlerEvent {
        return when (val message = received.message) {
            is ConnectionStatusMessage -> {
                val isConnected = message.payload.isConnected
                Timber.d("Connection status: ${if (isConnected) "connected" else "disconnected"}")
                if (isConnected) {
                    FrontendHandlerEvent.Connected
                } else {
                    FrontendHandlerEvent.Disconnected
                }
            }
            is FrontendLoaded -> {
                Timber.d("Frontend is loaded and ready to be displayed")
                FrontendHandlerEvent.Loaded
            }

            is ConfigGetMessage -> {
                Timber.d("Config/get request received with id: ${message.id}")
                sendConfigResponse(message.id)
                FrontendHandlerEvent.ConfigSent
            }

            is OpenSettingsMessage -> {
                Timber.d("Open settings request received with id: ${message.id}")
                FrontendHandlerEvent.OpenSettings
            }

            is OpenAssistSettingsMessage -> {
                Timber.d("Open assist settings request received with id: ${message.id}")
                FrontendHandlerEvent.OpenAssistSettings
            }

            is OpenAssistMessage -> {
                Timber.d("Open assist request received with id: ${message.id}")
                FrontendHandlerEvent.ShowAssist(
                    pipelineId = message.payload.pipelineId,
                    startListening = message.payload.startListening,
                )
            }

            is ThemeUpdateMessage -> {
                Timber.d("Theme update received")
                FrontendHandlerEvent.ThemeUpdated
            }

            is HapticMessage -> FrontendHandlerEvent.PerformHaptic(message.payload)

            is TagWriteMessage -> {
                Timber.d("Tag write request received with id: ${message.id}")
                FrontendHandlerEvent.WriteNfcTag(
                    messageId = message.id ?: -1,
                    tagId = message.payload.tag,
                )
            }

            is ExoPlayerPlayHlsMessage -> {
                val url = message.payload.url
                if (url == null) {
                    Timber.w("exoplayer/play_hls received without URL")
                    FrontendHandlerEvent.UnknownMessage
                } else {
                    Timber.d("exoplayer/play_hls url=${sensitive(url)} muted=${message.payload.muted}")
                    externalBusRepository.send(SuccessResultMessage(id = message.id))
                    FrontendHandlerEvent.ExoPlayerAction.PlayHls(
                        messageId = message.id,
                        url = url.toUri(),
                        muted = message.payload.muted,
                    )
                }
            }

            is ExoPlayerStopMessage -> {
                Timber.d("exoplayer/stop received")
                FrontendHandlerEvent.ExoPlayerAction.Stop
            }

            is ExoPlayerResizeMessage -> {
                Timber.d("exoplayer/resize received")
                FrontendHandlerEvent.ExoPlayerAction.Resize(
                    left = message.payload.left,
                    top = message.payload.top,
                    right = message.payload.right,
                    bottom = message.payload.bottom,
                )
            }

            is HandleBlobMessage -> {
                Timber.d("handleBlob called with filename=${message.filename}")
                // Finish a file save that was already started even if the page is replaced.
                val result = withContext(NonCancellable) {
                    downloadManager.handleBlob(data = message.data, filename = message.filename)
                }
                FrontendHandlerEvent.DownloadCompleted(result)
            }

            is BarcodeScanMessage -> {
                Timber.d("Barcode scan request received with id: ${message.id}")
                FrontendHandlerEvent.ShowBarcodeScanner(
                    messageId = message.id ?: -1,
                    title = message.payload.title,
                    description = message.payload.description,
                    alternativeOptionLabel = message.payload.alternativeOptionLabel,
                )
            }

            is BarcodeNotifyMessage -> {
                Timber.d("Barcode notify received")
                FrontendHandlerEvent.NotifyBarcodeScanner(message.payload.message)
            }

            is BarcodeCloseMessage -> {
                Timber.d("Barcode close received")
                FrontendHandlerEvent.CloseBarcodeScanner
            }

            is ImprovScanMessage -> {
                Timber.d("improv/scan received with id: ${message.id}")
                FrontendHandlerEvent.StartImprovScan
            }

            is ImprovConfigureDeviceMessage -> {
                Timber.d("improv/configure_device received with id: ${message.id}")
                FrontendHandlerEvent.ConfigureImprovDevice(deviceName = message.payload.name)
            }

            is EntityAddToGetActionsMessage -> {
                Timber.d("Entity add_to get_actions request received for: ${message.payload.entityId}")
                val actions = entityAddToManager.getActionsForEntity(message.payload.entityId)
                if (received.isCurrent()) {
                    externalBusRepository.send(EntityAddToActionsResultMessage(id = message.id, actions = actions))
                }
                FrontendHandlerEvent.EntityAddToActionsSent
            }

            is EntityAddToMessage -> {
                Timber.d("Entity add_to request received for: ${message.payload.entityId}")
                val action = ExternalEntityAddToAction.appPayloadToAction(message.payload.appPayload)
                val event = entityAddToManager.execute(message.payload.entityId, action)
                FrontendHandlerEvent.EntityAddToExecuted(event)
            }

            is MatterCommissionMessage -> {
                Timber.d("matter/commission received with id: ${message.id}")
                FrontendHandlerEvent.StartMatterCommissioning
            }

            is MatterShareDeviceMessage -> {
                Timber.d("matter/share_device received with id: ${message.id}")
                FrontendHandlerEvent.StartMatterSharing(messageId = message.id, payload = message.payload)
            }

            is ThreadImportCredentialsMessage -> {
                Timber.d("thread/import_credentials received with id: ${message.id}")
                FrontendHandlerEvent.ImportThreadCredentials
            }

            is ThreadStoreInPlatformKeychainMessage -> {
                Timber.d("thread/store_in_platform_keychain received with id: ${message.id}")
                val tlv = try {
                    message.payload.activeOperationalDataset.hexToByteArray()
                } catch (e: IllegalArgumentException) {
                    Timber.w(e, "thread/store_in_platform_keychain: cannot decode TLV hex")
                    null
                }
                if (tlv == null) {
                    FrontendHandlerEvent.UnknownMessage
                } else {
                    FrontendHandlerEvent.StoreThreadCredentialsInPlatformKeychain(
                        borderAgentId = message.payload.borderAgentId?.takeIf { it.isNotBlank() },
                        tlv = tlv,
                    )
                }
            }

            is WebRtcStreamStartMessage -> {
                Timber.d("webrtc/stream/start received type=${message.payload.streamType}")
                FrontendHandlerEvent.StartWebRtcStream(
                    messageId = message.id,
                    streamType = message.payload.streamType,
                    entityId = message.payload.entityId,
                )
            }

            is WebRtcStreamStopMessage -> {
                Timber.d("webrtc/stream/stop received")
                FrontendHandlerEvent.StopWebRtcStream(message.payload.sessionId)
            }

            is UnknownIncomingMessage -> {
                Timber.d("Unknown message type received: ${message.content}")
                FrontendHandlerEvent.UnknownMessage
            }
        }
    }

    private suspend fun sendConfigResponse(messageId: Int?) {
        val hasNfc = packageManager.hasSystemFeature(PackageManager.FEATURE_NFC)
        val canCommissionMatter = matterManager.appSupportsCommissioning()
        val canShareMatterDevice = matterManager.appSupportsSharing()
        val canExportThread = threadManager.appSupportsThread()
        val hasBarCodeScanner = if (
            packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY) && !isAutomotive
        ) {
            1
        } else {
            0
        }
        val hasCameraMicrophoneStream = packageManager.hasSystemFeature(PackageManager.FEATURE_MICROPHONE)

        val response = ConfigResultMessage(
            id = messageId,
            hasNfc = hasNfc,
            canCommissionMatter = canCommissionMatter,
            canShareMatterDevice = canShareMatterDevice,
            canExportThread = canExportThread,
            hasBarCodeScanner = hasBarCodeScanner,
            canSetupImprov = bluetoothCapabilities.hasBluetoothLe(),
            appVersion = appVersion,
            hasCameraMicrophoneStream = hasCameraMicrophoneStream,
        )
        externalBusRepository.send(response)
    }
}
