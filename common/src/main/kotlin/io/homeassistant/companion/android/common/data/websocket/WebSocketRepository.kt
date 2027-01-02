package io.homeassistant.companion.android.common.data.websocket

import io.homeassistant.companion.android.common.data.integration.EntityFilter
import io.homeassistant.companion.android.common.data.integration.impl.entities.EntityResponse
import io.homeassistant.companion.android.common.data.servers.ServerManager
import io.homeassistant.companion.android.common.data.websocket.impl.WebSocketRepositoryImpl
import io.homeassistant.companion.android.common.data.websocket.impl.entities.AreaRegistryResponse
import io.homeassistant.companion.android.common.data.websocket.impl.entities.AreaRegistryUpdatedEvent
import io.homeassistant.companion.android.common.data.websocket.impl.entities.AssistPipelineEvent
import io.homeassistant.companion.android.common.data.websocket.impl.entities.AssistPipelineListResponse
import io.homeassistant.companion.android.common.data.websocket.impl.entities.AssistPipelineResponse
import io.homeassistant.companion.android.common.data.websocket.impl.entities.CameraCapabilitiesResponse
import io.homeassistant.companion.android.common.data.websocket.impl.entities.CameraStreamType
import io.homeassistant.companion.android.common.data.websocket.impl.entities.CameraWebRtcClientConfigResponse
import io.homeassistant.companion.android.common.data.websocket.impl.entities.CompressedStateChangedEvent
import io.homeassistant.companion.android.common.data.websocket.impl.entities.ConversationResponse
import io.homeassistant.companion.android.common.data.websocket.impl.entities.CurrentUserResponse
import io.homeassistant.companion.android.common.data.websocket.impl.entities.DeviceRegistryResponse
import io.homeassistant.companion.android.common.data.websocket.impl.entities.DeviceRegistryUpdatedEvent
import io.homeassistant.companion.android.common.data.websocket.impl.entities.DomainResponse
import io.homeassistant.companion.android.common.data.websocket.impl.entities.EntityRegistryDisplayResponse
import io.homeassistant.companion.android.common.data.websocket.impl.entities.EntityRegistryResponse
import io.homeassistant.companion.android.common.data.websocket.impl.entities.EntityRegistryUpdatedEvent
import io.homeassistant.companion.android.common.data.websocket.impl.entities.FloorRegistryResponse
import io.homeassistant.companion.android.common.data.websocket.impl.entities.GetConfigResponse
import io.homeassistant.companion.android.common.data.websocket.impl.entities.GetTodosResponse
import io.homeassistant.companion.android.common.data.websocket.impl.entities.MatterCommissionResponse
import io.homeassistant.companion.android.common.data.websocket.impl.entities.PanelResponse
import io.homeassistant.companion.android.common.data.websocket.impl.entities.StateChangedEvent
import io.homeassistant.companion.android.common.data.websocket.impl.entities.TemplateUpdatedEvent
import io.homeassistant.companion.android.common.data.websocket.impl.entities.ThreadDatasetResponse
import io.homeassistant.companion.android.common.data.websocket.impl.entities.ThreadDatasetTlvResponse
import io.homeassistant.companion.android.common.data.websocket.impl.entities.TriggerEvent
import io.homeassistant.companion.android.common.data.websocket.impl.entities.WebRtcCandidate
import io.homeassistant.companion.android.common.data.websocket.impl.entities.WebRtcEvent
import javax.inject.Inject
import javax.inject.Provider
import kotlinx.coroutines.flow.Flow

interface WebSocketRepository {
    fun getConnectionState(): WebSocketState
    fun shutdown()
    suspend fun sendPing(): Boolean
    suspend fun getCurrentUser(): CurrentUserResponse?
    suspend fun getConfig(): GetConfigResponse?

    /**
     * Return the frontend panels the current user can access. Panels restricted to admins are
     * left out for other users.
     *
     * @return the panels, or `null` if no response
     */
    suspend fun getPanels(): List<PanelResponse>?

    /**
     * Current state of the entities selected by [filter], or of every entity when it is empty, as
     * the server treats an empty filter. The server only sends the selected states when it supports
     * it (2022.4 for entity ids, 2024.9 for domains), otherwise every state is fetched and filtered
     * on the device.
     */
    suspend fun getStates(filter: EntityFilter = EntityFilter()): List<EntityResponse>?
    suspend fun getAreaRegistry(): List<AreaRegistryResponse>?
    suspend fun getDeviceRegistry(): List<DeviceRegistryResponse>?
    suspend fun getEntityRegistry(): List<EntityRegistryResponse>?

    /**
     * Return [EntityRegistryDisplayResponse], a bandwidth-efficient version of the entity registry
     * meant for display, limited to the entities selected by [filter] or holding every entity when
     * it is empty. Pass a filter whenever possible, so the whole registry isn't downloaded to
     * resolve a few entities; the ones without a registry entry are omitted.
     *
     * The server does the filtering since 2026.12. Before that, a filter on entity ids only fetches
     * their entries, and a filter on domains downloads the whole registry to filter it on the device.
     * Requires Home Assistant 2024.10 or later, null is returned for older servers. Some fields may
     * require later versions of Home Assistant, see [EntityRegistryDisplayEntry].
     */
    suspend fun getEntityRegistryDisplay(filter: EntityFilter = EntityFilter()): EntityRegistryDisplayResponse?
    suspend fun getEntityRegistryFor(entityId: String): EntityRegistryResponse?

    /**
     * Return the floor registry.
     * Requires Home Assistant 2024.3 or later.
     */
    suspend fun getFloorRegistry(): List<FloorRegistryResponse>?
    suspend fun getServices(): List<DomainResponse>?

    /**
     * State changes of every entity of the server.
     * Prefer [getCompressedStateAndChanges] on servers supporting it.
     */
    fun getStateChanges(): Flow<StateChangedEvent>

    /**
     * State changes of [entityIds], filtered by the server.
     * Requires the current user to be an admin.
     * Prefer [getCompressedStateAndChanges] on servers supporting it.
     */
    fun getStateChanges(entityIds: List<String>): Flow<TriggerEvent>

    /**
     * State changes of the entities selected by [filter], or of every entity when it is empty.
     * It requires Home Assistant 2022.4 or later, and 2024.9 or later when [filter] selects domains.
     */
    fun getCompressedStateAndChanges(filter: EntityFilter = EntityFilter()): Flow<CompressedStateChangedEvent>
    fun getAreaRegistryUpdates(): Flow<AreaRegistryUpdatedEvent>
    fun getDeviceRegistryUpdates(): Flow<DeviceRegistryUpdatedEvent>
    fun getEntityRegistryUpdates(): Flow<EntityRegistryUpdatedEvent>
    fun getTemplateUpdates(template: String): Flow<TemplateUpdatedEvent>
    suspend fun getNotifications(): Flow<Map<String, Any>>?
    suspend fun ackNotification(confirmId: String): Boolean

    suspend fun getTodos(entityId: String): GetTodosResponse?

    /**
     * All the items of the to-do list [entityId], each time one of them changes. The server also sends the current
     * items when the subscription starts, which a collector joining an existing subscription does not receive.
     */
    fun getTodoUpdates(entityId: String): Flow<GetTodosResponse.TodoResponse>
    suspend fun updateTodo(entityId: String, todoItem: String, newName: String?, status: String?): Boolean

    /**
     * Request the server to add a Matter device to the network and commission it.
     * @return [MatterCommissionResponse] detailing the server's response, or `null` if the server
     * did not return a response.
     */
    suspend fun commissionMatterDevice(code: String): MatterCommissionResponse?

    /**
     * Request the server to commission a Matter device that is already on the network.
     * @return [MatterCommissionResponse] detailing the server's response, or `null` if the server
     * did not return a response.
     */
    suspend fun commissionMatterDeviceOnNetwork(pin: Long, ip: String): MatterCommissionResponse?

    /**
     * Return a list of all Thread datasets known to the server.
     * @return List with [ThreadDatasetResponse]s, or `null` if not an admin or no response.
     */
    suspend fun getThreadDatasets(): List<ThreadDatasetResponse>?

    /**
     * Return the TLV value for a dataset.
     * @return [ThreadDatasetTlvResponse] for the Thread dataset, or `null` if not found, not an
     * admin or no response.
     */
    suspend fun getThreadDatasetTlv(datasetId: String): ThreadDatasetTlvResponse?

    /**
     * Add a new set of Thread network credentials to the server.
     * @return `true` if the server indicated success
     */
    suspend fun addThreadDataset(tlv: ByteArray): Boolean

    /**
     * Get an Assist response for the given text input. For core >= 2023.5, use [runAssistPipelineForText]
     * instead.
     */
    suspend fun getConversation(speech: String): ConversationResponse?

    /**
     * Get information about an Assist pipeline.
     * @param pipelineId the ID of the pipeline to get details for, if not specified the preferred
     * pipeline will be returned
     * @return [AssistPipelineResponse] detailing the Assist pipeline, or `null` if not found or no
     * response.
     */
    suspend fun getAssistPipeline(pipelineId: String? = null): AssistPipelineResponse?

    /**
     * @return [AssistPipelineListResponse] listing all Assist pipelines and which one is preferred.
     */
    suspend fun getAssistPipelines(): AssistPipelineListResponse?

    /**
     * Run the Assist pipeline for the given text input
     * @return a Flow that will emit all events for the pipeline
     */
    suspend fun runAssistPipelineForText(
        text: String,
        pipelineId: String? = null,
        conversationId: String? = null,
    ): Flow<AssistPipelineEvent>

    /**
     * Run the Assist pipeline for voice input
     * @return a Flow that will emit all events for the pipeline
     */
    suspend fun runAssistPipelineForVoice(
        sampleRate: Int,
        outputTts: Boolean,
        pipelineId: String? = null,
        conversationId: String? = null,
        wakeWordPhrase: String? = null,
    ): Flow<AssistPipelineEvent>

    /**
     * Send voice data for an active Assist pipeline
     * @return `true`/`false` indicating if it was enqueued, or `null` on unexpected failures
     */
    suspend fun sendVoiceData(binaryHandlerId: Int, data: ByteArray): Boolean

    /**
     * Get the stream types that can be used for a camera entity. Consumers should only start
     * a WebRTC session when [CameraStreamType.WebRtc] is reported and fall back to HLS
     * otherwise.
     *
     * @return [CameraCapabilitiesResponse] for the entity, or `null` if the server did not return
     * a successful response.
     */
    suspend fun getCameraCapabilities(entityId: String): CameraCapabilitiesResponse?

    /**
     * Get the WebRTC client configuration (STUN/TURN servers and optional data channel label) to
     * use when creating a peer connection for a camera entity.
     *
     * @return [CameraWebRtcClientConfigResponse] for the entity, or `null` if the server did not
     * return a successful response, for example when the camera does not support WebRTC
     * (`webrtc_get_client_config_failed`).
     */
    suspend fun getCameraWebRtcClientConfig(entityId: String): CameraWebRtcClientConfigResponse?

    /**
     * Start a WebRTC session for a camera entity by sending the SDP offer, and subscribe to the
     * signaling events for this session.
     *
     * The subscription lifetime is the session lifetime: when the returned Flow is no longer
     * collected the subscription is cancelled and closes the WebRTC session on the server
     * (there is no dedicated close command). The server also closes the session when the
     * connection is lost and does not reconnect automatically.
     *
     * @return a Flow that will emit all [WebRtcEvent]s for the session, completing without any
     * event if the subscription could not be started.
     */
    fun startCameraWebRtcSession(entityId: String, offerSdp: String): Flow<WebRtcEvent>

    /**
     * Send a local ICE candidate for a WebRTC session previously started with
     * [startCameraWebRtcSession].
     *
     * @param sessionId the session identifier received in [WebRtcEvent.Session]
     * @return `true` if the server accepted the candidate
     */
    suspend fun sendCameraWebRtcCandidate(entityId: String, sessionId: String, candidate: WebRtcCandidate): Boolean
}

internal class WebSocketRepositoryFactory @Inject internal constructor(
    private val coreFactory: WebSocketCoreFactory,
    // Use a Provider to avoid a dependency circle since serverManager needs the factory
    private val serverManagerProvider: Provider<ServerManager>,
) {

    suspend fun create(serverId: Int): WebSocketRepository {
        return WebSocketRepositoryImpl(coreFactory.create(serverId), serverManagerProvider.get())
    }
}
