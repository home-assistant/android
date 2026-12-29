package io.homeassistant.companion.android.frontend.externalbus.incoming

import io.homeassistant.companion.android.common.util.UnknownJsonContent
import io.homeassistant.companion.android.common.util.UnknownJsonContentBuilder
import io.homeassistant.companion.android.common.util.UnknownJsonContentDeserializer
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.modules.SerializersModule
import timber.log.Timber

/**
 * Base sealed interface for messages received from the Home Assistant frontend via the external bus.
 *
 * The external bus is a communication channel between the Home Assistant frontend
 * and the Android app, allowing the frontend to request native functionality like
 * NFC tag writing, Matter commissioning, haptic feedback, etc.
 *
 * @see <a href="https://contributors.home-assistant.io/frontend/reference/external-bus/">External bus documentation</a>
 * @see <a href="https://github.com/home-assistant/frontend/blob/dev/src/external_app/external_messaging.ts">Frontend implementation</a>
 */
@Serializable
sealed interface IncomingExternalBusMessage {

    /**
     * The message ID used to correlate responses.
     * May be null for fire-and-forget messages.
     */
    val id: Int?

    companion object {
        /**
         * Serializers module for polymorphic deserialization of incoming external bus messages.
         *
         * This module must be added to the Json builder to handle unknown message types gracefully.
         * Unknown types are deserialized as [UnknownIncomingMessage] instead of throwing an exception.
         */
        internal val serializersModule = SerializersModule {
            polymorphicDefaultDeserializer(IncomingExternalBusMessage::class) { className ->
                object : UnknownJsonContentDeserializer<UnknownIncomingMessage>() {
                    override val builder = UnknownJsonContentBuilder { content ->
                        UnknownIncomingMessage(className, content)
                    }
                }
            }
        }
    }
}

/**
 * Fallback message type for unknown or unhandled external bus message types.
 *
 * This allows the app to gracefully handle new message types from newer Home Assistant
 * versions without crashing. The raw JSON content is preserved for debugging or
 * forward compatibility.
 *
 * @property content The raw JSON content of the unknown message
 */
data class UnknownIncomingMessage(override val discriminator: String?, override val content: JsonElement) :
    IncomingExternalBusMessage,
    UnknownJsonContent {
    override val id: Int? = null
}

/**
 * Message indicating the frontend's connection status to the Home Assistant server.
 *
 * Sent when the frontend WebSocket connection state changes (connected/disconnected).
 */
@Serializable
@SerialName("connection-status")
data class ConnectionStatusMessage(override val id: Int? = null, val payload: ConnectionStatusPayload) :
    IncomingExternalBusMessage

@Serializable
data class ConnectionStatusPayload(val event: String) {
    val isConnected: Boolean
        get() = event == "connected"
}

/**
 * Message indicating the frontend has fully rendered and can be displayed.
 *
 * Sent once the frontend removes its launch screen. No response is expected for this message.
 */
@Serializable
@SerialName("frontend/loaded")
data class FrontendLoaded(override val id: Int? = null) : IncomingExternalBusMessage

/**
 * Reply of the frontend to a command sent by the app, correlated by [id].
 *
 * The frontend also replies with [success] `false` to commands it does not know.
 */
@Serializable
@SerialName("result")
data class CommandResultMessage(override val id: Int? = null, val success: Boolean) : IncomingExternalBusMessage

/**
 * Message requesting the app's configuration and capabilities.
 *
 * The frontend sends this to discover what native features the app supports,
 * such as NFC tag writing, Matter commissioning, barcode scanning, etc.
 *
 * The app should respond with an [io.homeassistant.companion.android.frontend.externalbus.outgoing.OutgoingExternalBusMessage] containing the capabilities.
 */
@Serializable
@SerialName("config/get")
data class ConfigGetMessage(override val id: Int? = null) : IncomingExternalBusMessage

/**
 * Message requesting the app to open its settings.
 * No response is expected for this message
 */
@Serializable
@SerialName("config_screen/show")
data class OpenSettingsMessage(override val id: Int? = null) : IncomingExternalBusMessage

/**
 * Message requesting the app to open its assist settings
 * No response is expected for this message
 */
@Serializable
@SerialName("assist/settings")
data class OpenAssistSettingsMessage(override val id: Int? = null) : IncomingExternalBusMessage

/**
 * Message indicating that the frontend theme has changed.
 *
 * Sent when the user changes the theme in the frontend, allowing the app
 * to update the status bar and navigation bar colors to match.
 * No response is expected for this message.
 */
@Serializable
@SerialName("theme-update")
data class ThemeUpdateMessage(override val id: Int? = null) : IncomingExternalBusMessage

/**
 * Message requesting the app to open the voice assistant (Assist).
 * No response is expected for this message.
 */
@Serializable
@SerialName("assist/show")
data class OpenAssistMessage(override val id: Int? = null, val payload: OpenAssistPayload = OpenAssistPayload()) :
    IncomingExternalBusMessage

@Serializable
data class OpenAssistPayload(
    @SerialName("pipeline_id") val pipelineId: String? = null,
    @SerialName("start_listening") val startListening: Boolean = true,
)

/**
 * Message requesting haptic feedback from the Home Assistant frontend.
 * No response is expected for this message.
 */
@Serializable
@SerialName("haptic")
data class HapticMessage(override val id: Int? = null, val payload: HapticType) : IncomingExternalBusMessage

/**
 * Message requesting the app to open the NFC tag-write flow.
 *
 * The optional [TagWritePayload.tag] is a pre-filled tag identifier. When null or missing, the
 * user is prompted to enter/scan a tag manually. Once handled, a [io.homeassistant.companion.android.frontend.externalbus.outgoing.SuccessResultMessage]
 * should be sent back to the frontend with the [id].
 */
@Serializable
@SerialName("tag/write")
data class TagWriteMessage(override val id: Int? = null, val payload: TagWritePayload = TagWritePayload()) :
    IncomingExternalBusMessage

@Serializable
data class TagWritePayload(val tag: String? = null)

/**
 * Message carrying blob data for a file download initiated by the frontend.
 *
 * Sent internally by JavaScript injected in
 * [io.homeassistant.companion.android.frontend.download.FrontendDownloadManager] via the external bus callback.
 * The blob is read as a data URI and passed in [data], along with a [filename] derived from the
 * original URL's content disposition or MIME type.
 */
@Serializable
@SerialName("handleBlob")
data class HandleBlobMessage(override val id: Int? = null, val data: String, val filename: String) :
    IncomingExternalBusMessage

/**
 * Message requesting to start playing an HLS stream via ExoPlayer.
 *
 * The frontend provides the stream URL and an optional muted flag.
 * The app should respond with a result message on success using the [id].
 */
@Serializable
@SerialName("exoplayer/play_hls")
data class ExoPlayerPlayHlsMessage(
    override val id: Int? = null,
    val payload: ExoPlayerPlayHlsPayload = ExoPlayerPlayHlsPayload(),
) : IncomingExternalBusMessage

@Serializable
data class ExoPlayerPlayHlsPayload(val url: String? = null, val muted: Boolean = false)

/**
 * Message requesting to stop ExoPlayer playback and release the player.
 * No response is expected for this message.
 */
@Serializable
@SerialName("exoplayer/stop")
data class ExoPlayerStopMessage(override val id: Int? = null) : IncomingExternalBusMessage

/**
 * Message requesting to resize and reposition the ExoPlayer overlay.
 *
 * Payload values come from `Element.getBoundingClientRect()` and are already scaled
 * to screen coordinates.
 * No response is expected for this message.
 */
@Serializable
@SerialName("exoplayer/resize")
data class ExoPlayerResizeMessage(
    override val id: Int? = null,
    val payload: ExoPlayerResizePayload = ExoPlayerResizePayload(),
) : IncomingExternalBusMessage

@Serializable
data class ExoPlayerResizePayload(
    val left: Double = 0.0,
    val top: Double = 0.0,
    val right: Double = 0.0,
    val bottom: Double = 0.0,
)

/**
 * Message requesting the app to start scanning for nearby BLE devices that advertise the
 * Improv Wi-Fi service.
 *
 * The app responds out-of-band with a stream of [io.homeassistant.companion.android.frontend.externalbus.outgoing.ImprovDiscoveredDeviceMessage]
 * commands as devices are discovered.
 *
 * Will not be sent by the frontend when the device reports
 * [io.homeassistant.companion.android.frontend.externalbus.outgoing.ConfigResultMessage.ConfigResult.canSetupImprov] = `false`.
 */
@Serializable
@SerialName("improv/scan")
data class ImprovScanMessage(override val id: Int? = null) : IncomingExternalBusMessage

/**
 * Message requesting the app to begin Wi-Fi onboarding for the named Improv device the user
 * picked from the discovery list.
 *
 * The app should onboard [ImprovConfigureDevicePayload.name] and, once the device has been
 * provisioned, emit
 * [io.homeassistant.companion.android.frontend.externalbus.outgoing.ImprovDeviceSetupDoneMessage].
 */
@Serializable
@SerialName("improv/configure_device")
data class ImprovConfigureDeviceMessage(override val id: Int? = null, val payload: ImprovConfigureDevicePayload) :
    IncomingExternalBusMessage

@Serializable
data class ImprovConfigureDevicePayload(val name: String)

/**
 * Message requesting the list of "add to" actions the app offers for a given entity.
 *
 * The app should respond with an
 * [io.homeassistant.companion.android.frontend.externalbus.outgoing.EntityAddToActionsResultMessage]
 * listing the actions available for [EntityAddToGetActionsPayload.entityId], correlated by [id].
 */
@Serializable
@SerialName("entity/add_to/get_actions")
data class EntityAddToGetActionsMessage(override val id: Int? = null, val payload: EntityAddToGetActionsPayload) :
    IncomingExternalBusMessage

@Serializable
data class EntityAddToGetActionsPayload(@SerialName("entity_id") val entityId: String)

/**
 * Message requesting the app to run one of the "add to" actions previously offered for an entity.
 *
 * [EntityAddToPayload.appPayload] is the opaque identifier the app returned for the
 * chosen action, echoed back verbatim to select it. No response is expected for this message.
 */
@Serializable
@SerialName("entity/add_to")
data class EntityAddToMessage(override val id: Int? = null, val payload: EntityAddToPayload) :
    IncomingExternalBusMessage

@Serializable
data class EntityAddToPayload(
    @SerialName("entity_id") val entityId: String,
    @SerialName("app_payload") val appPayload: String,
)

/**
 * Message requesting the app to start the Matter device commissioning flow.
 *
 * The app is expected to run the commissioning flow.
 *
 * Will not be sent by the frontend when the device reports
 * [io.homeassistant.companion.android.frontend.externalbus.outgoing.ConfigResultMessage.ConfigResult.canCommissionMatter] = `false`.
 */
@Serializable
@SerialName("matter/commission")
data class MatterCommissionMessage(override val id: Int? = null) : IncomingExternalBusMessage

/**
 * Message requesting the app to share a device already commissioned to Home Assistant through the
 * platform share sheet. Answered with a success result, or an error coded `canceled` or `failed`.
 * A message whose payload cannot be decoded is dropped without an answer.
 */
@Serializable
@SerialName("matter/share_device")
data class MatterShareDeviceMessage(override val id: Int? = null, val payload: MatterShareDevicePayload) :
    IncomingExternalBusMessage

/**
 * Commissioning window the Matter server opened for [MatterShareDeviceMessage], with the device
 * details for the share sheet.
 *
 * [discriminator] is the long, 12-bit form.
 */
@Serializable
data class MatterShareDevicePayload(
    @SerialName("setup_pin_code") val passcode: Long,
    val discriminator: Int,
    @SerialName("remaining_seconds") val remainingSeconds: Long,
    @SerialName("vendor_id") val vendorId: Int? = null,
    @SerialName("product_id") val productId: Int? = null,
    @SerialName("device_name") val deviceName: String? = null,
)

/**
 * Message requesting the app to share its locally-stored Thread credentials with the Home Assistant
 * server. Inverse of [ThreadStoreInPlatformKeychainMessage].
 *
 * The app is expected to push the credentials to the server and send back a
 * [io.homeassistant.companion.android.frontend.externalbus.outgoing.ResultMessage] correlated by
 * [id] (success or failure).
 *
 * Will not be sent by the frontend when the device reports
 * [io.homeassistant.companion.android.frontend.externalbus.outgoing.ConfigResultMessage.ConfigResult.canImportThreadCredentials] = `false`.
 */
@Serializable
@SerialName("thread/import_credentials")
data class ThreadImportCredentialsMessage(override val id: Int? = null) : IncomingExternalBusMessage

/**
 * The frontend Thread panel's "Send credentials to the app" button on a preferred dataset is pressed
 * and fires this with the active operational dataset for the Thread network. Inverse of
 * [ThreadImportCredentialsMessage].
 *
 * The app stores the credential in the device's Thread credential storage. All fields are hex strings
 * as sent by the frontend; the [activeOperationalDataset] decodes to the raw Thread TLV.
 *
 * Will not be sent by the frontend when the device reports
 * [io.homeassistant.companion.android.frontend.externalbus.outgoing.ConfigResultMessage.ConfigResult.canTransferThreadCredentialsToKeychain]
 * = `false`.
 *
 * @see <a href="https://github.com/home-assistant/frontend/blob/dev/src/panels/config/integrations/integration-panels/thread/thread-config-panel.ts">thread-config-panel.ts</a>
 */
@Serializable
@SerialName("thread/store_in_platform_keychain")
data class ThreadStoreInPlatformKeychainMessage(
    override val id: Int? = null,
    val payload: ThreadStoreInPlatformKeychainPayload,
) : IncomingExternalBusMessage

@Serializable
data class ThreadStoreInPlatformKeychainPayload(
    @SerialName("mac_extended_address") val macExtendedAddress: String? = null,
    @SerialName("border_agent_id") val borderAgentId: String? = null,
    @SerialName("active_operational_dataset") val activeOperationalDataset: String,
    @SerialName("extended_pan_id") val extendedPanId: String,
)

/**
 * Message requesting the app to open the in-app barcode scanner overlay.
 *
 * Once scanning completes (or is cancelled), the app responds out-of-band with a
 * [io.homeassistant.companion.android.frontend.externalbus.outgoing.BarcodeScanResultMessage]
 * or [io.homeassistant.companion.android.frontend.externalbus.outgoing.BarcodeScanAbortedMessage]
 * carrying the same [id].
 */
@Serializable
@SerialName("bar_code/scan")
data class BarcodeScanMessage(override val id: Int? = null, val payload: BarcodeScanPayload) :
    IncomingExternalBusMessage

@Serializable
data class BarcodeScanPayload(
    val title: String,
    val description: String,
    @SerialName("alternative_option_label") val alternativeOptionLabel: String? = null,
)

/**
 * Message requesting the app to display a notification dialog on top of the active scanner.
 * No response is expected for this message.
 */
@Serializable
@SerialName("bar_code/notify")
data class BarcodeNotifyMessage(override val id: Int? = null, val payload: BarcodeNotifyPayload) :
    IncomingExternalBusMessage

@Serializable
data class BarcodeNotifyPayload(val message: String)

/**
 * Message requesting the app to close the active scanner overlay.
 * No response is expected for this message.
 */
@Serializable
@SerialName("bar_code/close")
data class BarcodeCloseMessage(override val id: Int? = null) : IncomingExternalBusMessage

/**
 * Message asking the app to start a stream to an entity in its own WebRTC session.
 *
 * The app opens a session to [WebRtcStreamStartPayload.entityId] and replies, correlated
 * by [id], with a result carrying a `session_id` once connected.
 */
@Serializable
@SerialName("webrtc/stream/start")
data class WebRtcStreamStartMessage(override val id: Int? = null, val payload: WebRtcStreamStartPayload) :
    IncomingExternalBusMessage

@Serializable
data class WebRtcStreamStartPayload(
    @SerialName("stream_type") val streamType: WebRtcStreamType,
    @SerialName("entity_id") val entityId: String,
)

/** Stream types the app can open for a `webrtc/stream/start` message. */
@Serializable(with = WebRtcStreamTypeSerializer::class)
enum class WebRtcStreamType {
    /** A microphone talk-back session (the only type the app currently supports). */
    MICROPHONE,

    /** A value the app does not recognise; the request is rejected. */
    UNKNOWN,
}

/** Maps the frontend's `stream_type` string, decoding an unrecognised value as [WebRtcStreamType.UNKNOWN]. */
private object WebRtcStreamTypeSerializer : KSerializer<WebRtcStreamType> {
    private const val STREAM_TYPE_MICROPHONE = "microphone"

    override val descriptor: SerialDescriptor = PrimitiveSerialDescriptor("WebRtcStreamType", PrimitiveKind.STRING)

    override fun serialize(encoder: Encoder, value: WebRtcStreamType) = encoder.encodeString(
        when (value) {
            WebRtcStreamType.MICROPHONE -> STREAM_TYPE_MICROPHONE
            WebRtcStreamType.UNKNOWN -> throw IllegalArgumentException("Forbidden usage of UNKNOWN stream type")
        },
    )

    override fun deserialize(decoder: Decoder): WebRtcStreamType = when (val value = decoder.decodeString()) {
        STREAM_TYPE_MICROPHONE -> WebRtcStreamType.MICROPHONE
        else -> {
            Timber.w("Unknown WebRTC stream type '$value'")
            WebRtcStreamType.UNKNOWN
        }
    }
}

/**
 * Message asking the app to stop a stream previously started with a
 * [WebRtcStreamStartMessage]. No response is expected for this message.
 */
@Serializable
@SerialName("webrtc/stream/stop")
data class WebRtcStreamStopMessage(override val id: Int? = null, val payload: WebRtcStreamStopPayload) :
    IncomingExternalBusMessage

@Serializable
data class WebRtcStreamStopPayload(@SerialName("session_id") val sessionId: String)
