package io.homeassistant.companion.android.frontend.handler

import android.net.Uri
import io.homeassistant.companion.android.frontend.download.DownloadResult
import io.homeassistant.companion.android.frontend.error.FrontendConnectionError
import io.homeassistant.companion.android.frontend.externalbus.incoming.HapticType
import io.homeassistant.companion.android.frontend.externalbus.incoming.MatterShareDevicePayload
import io.homeassistant.companion.android.frontend.externalbus.incoming.WebRtcStreamType
import io.homeassistant.companion.android.frontend.navigation.FrontendEvent

/**
 * Events emitted by [FrontendMessageHandler].
 *
 * These events are triggered by messages received from the Home Assistant frontend
 * via the external bus.
 */
sealed interface FrontendHandlerEvent {

    /**
     * Frontend reported connection established.
     */
    data object Connected : FrontendHandlerEvent

    /**
     * Frontend reported disconnection from Home Assistant.
     */
    data object Disconnected : FrontendHandlerEvent

    /**
     * Frontend reported it finished rendering and is ready to be displayed.
     */
    data object Loaded : FrontendHandlerEvent

    /**
     * Frontend requested app configuration and the response was sent.
     */
    data object ConfigSent : FrontendHandlerEvent

    /**
     * User tapped the companion app settings button in the frontend.
     */
    data object OpenSettings : FrontendHandlerEvent

    /**
     * User tapped the companion app assist settings button in the frontend.
     */
    data object OpenAssistSettings : FrontendHandlerEvent

    /**
     * User triggered the voice assistant from the frontend.
     */
    data class ShowAssist(val pipelineId: String?, val startListening: Boolean) : FrontendHandlerEvent

    /**
     * Frontend theme changed (colors, dark mode, etc.).
     */
    data object ThemeUpdated : FrontendHandlerEvent

    /**
     * Frontend requested haptic feedback.
     */
    data class PerformHaptic(val hapticType: HapticType) : FrontendHandlerEvent

    /**
     * Received an unrecognized message type from the frontend.
     */
    data object UnknownMessage : FrontendHandlerEvent

    /**
     * Authentication failed with an error that should be displayed to the user.
     *
     * This occurs when the session is anonymous and external auth retrieval fails.
     */
    data class AuthError(val error: FrontendConnectionError) : FrontendHandlerEvent

    /**
     * Authentication failed due to a reverse proxy requiring authentication (401/403 or non-JSON HTML response).
     */
    data object ProxyAuthCheckRequired : FrontendHandlerEvent

    /**
     * The user logged out from the frontend and the session of the server was revoked.
     *
     * @property serverId The server whose session was revoked
     */
    data class SessionRevoked(val serverId: Int) : FrontendHandlerEvent

    /**
     * A blob download completed (via the JS bridge [handleBlob] callback).
     *
     * The ViewModel should process the [result] to emit appropriate UI feedback.
     */
    data class DownloadCompleted(val result: DownloadResult) : FrontendHandlerEvent

    /**
     * Frontend requested the NFC tag-write flow to be launched.
     *
     * @param messageId The correlation id from the incoming `tag/write` message; used to respond back
     *   to the frontend once the flow completes.
     * @param tagId Optional pre-filled tag identifier. When null, the user is prompted to enter one.
     */
    data class WriteNfcTag(val messageId: Int, val tagId: String?) : FrontendHandlerEvent

    /**
     * Frontend requested the app to start scanning for Improv (Wi-Fi onboarding) BLE devices.
     *
     * The ViewModel starts the scan and emits
     * [io.homeassistant.companion.android.frontend.externalbus.outgoing.ImprovDiscoveredDeviceMessage]
     * for each device the scanner reports.
     */
    data object StartImprovScan : FrontendHandlerEvent

    /**
     * User picked an Improv device in the frontend's list. The ViewModel should open the
     * Wi-Fi-credentials dialog seeded with [deviceName], drive the BLE provisioning flow, and
     * emit [io.homeassistant.companion.android.frontend.externalbus.outgoing.ImprovDeviceSetupDoneMessage]
     * once provisioning succeeds.
     *
     * @param deviceName Advertised name of the BLE device the user selected.
     */
    data class ConfigureImprovDevice(val deviceName: String) : FrontendHandlerEvent

    /**
     * Frontend requested the Matter device commissioning flow to be launched.
     *
     * The ViewModel drives the Google Play Services Matter intent and, once it resolves, replies
     * to the frontend with a
     * [io.homeassistant.companion.android.frontend.externalbus.outgoing.ResultMessage] correlated
     * by [messageId].
     */
    data object StartMatterCommissioning : FrontendHandlerEvent

    /** Frontend requested to share a commissioned Matter device; the reply goes to [messageId]. */
    data class StartMatterSharing(val messageId: Int?, val payload: MatterShareDevicePayload) : FrontendHandlerEvent

    /**
     * Frontend requested the app to share its locally-stored Thread credentials with the server.
     *
     * The ViewModel reads the preferred Thread dataset via Google Play Services, forwards it to
     * the server.
     */
    data object ImportThreadCredentials : FrontendHandlerEvent

    /**
     * Inverse of [ImportThreadCredentials]: the frontend Thread panel asked the app to store a
     * Thread Active Operational Dataset in the device's Thread credential storage.
     *
     * @param borderAgentId Hex string identifying the preferred border router that owns the
     *   network on the server side; the credential should be added under this BA so it can be
     *   removed later if the server is removed. `null` when the border router doesn't report
     *   one, in which case the credential cannot be stored.
     * @param tlv Decoded raw Thread Active Operational Dataset bytes.
     */
    data class StoreThreadCredentialsInPlatformKeychain(val borderAgentId: String?, val tlv: ByteArray) :
        FrontendHandlerEvent

    /**
     * Frontend requested the app to open the barcode scanner overlay.
     *
     * Carries the original message [messageId] (required — the frontend correlates the eventual
     * scan result or cancellation by this id) and the user-facing strings the overlay should display.
     */
    data class ShowBarcodeScanner(
        val messageId: Int,
        val title: String,
        val description: String,
        val alternativeOptionLabel: String?,
    ) : FrontendHandlerEvent

    /**
     * Frontend requested the app to display a notification dialog on top of the active scanner.
     *
     * No id is carried — the frontend treats this as fire-and-forget. If no scanner is active
     * when the event is observed, the consumer should silently drop it.
     */
    data class NotifyBarcodeScanner(val message: String) : FrontendHandlerEvent

    /** Frontend asked the app to close the active scanner overlay (fire-and-forget). */
    data object CloseBarcodeScanner : FrontendHandlerEvent

    sealed interface ExoPlayerAction : FrontendHandlerEvent {

        /**
         * Start playing an HLS stream.
         *
         * @param messageId The external bus message ID for the result callback
         * @param url The HLS stream URL
         * @param muted Whether playback should start muted
         */
        data class PlayHls(val messageId: Int?, val url: Uri, val muted: Boolean) : ExoPlayerAction

        /** Stop playback and release the player. */
        data object Stop : ExoPlayerAction

        /**
         * Resize and reposition the player overlay.
         *
         * Values come from the frontend's `Element.getBoundingClientRect()` and are already
         * scaled to screen pixels (expressed as dp for Compose).
         *
         * @param left Left offset in dp
         * @param top Top offset in dp
         * @param right Right edge in dp
         * @param bottom Bottom edge in dp, or 0 if the frontend does not impose a height constraint
         */
        data class Resize(val left: Double, val top: Double, val right: Double, val bottom: Double) : ExoPlayerAction
    }

    /**
     * Frontend requested available EntityAddTo actions and the response was sent.
     */
    data object EntityAddToActionsSent : FrontendHandlerEvent

    /**
     * Frontend requested execution of an EntityAddTo action.
     *
     * The ViewModel should forward the [event] to the navigation layer.
     * When null, the action is unimplemented and should be ignored.
     */
    data class EntityAddToExecuted(val event: FrontendEvent?) : FrontendHandlerEvent

    /**
     * Frontend requested a WebRTC session for an entity (`webrtc/stream/start`).
     *
     * @param messageId correlation id from the incoming message, carried into the reply
     * @param streamType the requested stream type
     * @param entityId the camera entity to stream to
     */
    data class StartWebRtcStream(val messageId: Int?, val streamType: WebRtcStreamType, val entityId: String) :
        FrontendHandlerEvent

    /** Frontend asked to stop a WebRTC session (`webrtc/stream/stop`). */
    data class StopWebRtcStream(val sessionId: String) : FrontendHandlerEvent
}
