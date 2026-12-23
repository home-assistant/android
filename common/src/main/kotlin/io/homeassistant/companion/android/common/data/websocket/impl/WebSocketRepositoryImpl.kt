package io.homeassistant.companion.android.common.data.websocket.impl

import io.homeassistant.companion.android.common.data.HomeAssistantVersion
import io.homeassistant.companion.android.common.data.integration.ActionData
import io.homeassistant.companion.android.common.data.integration.EntityFilter
import io.homeassistant.companion.android.common.data.integration.IntegrationDomains.TODO_DOMAIN
import io.homeassistant.companion.android.common.data.integration.impl.entities.EntityResponse
import io.homeassistant.companion.android.common.data.servers.ServerManager
import io.homeassistant.companion.android.common.data.websocket.SubscriptionReconnectPolicy
import io.homeassistant.companion.android.common.data.websocket.WebSocketCore
import io.homeassistant.companion.android.common.data.websocket.WebSocketRepository
import io.homeassistant.companion.android.common.data.websocket.WebSocketRequest
import io.homeassistant.companion.android.common.data.websocket.WebSocketState
import io.homeassistant.companion.android.common.data.websocket.impl.WebSocketConstants.EVENT_AREA_REGISTRY_UPDATED
import io.homeassistant.companion.android.common.data.websocket.impl.WebSocketConstants.EVENT_DEVICE_REGISTRY_UPDATED
import io.homeassistant.companion.android.common.data.websocket.impl.WebSocketConstants.EVENT_ENTITY_REGISTRY_UPDATED
import io.homeassistant.companion.android.common.data.websocket.impl.WebSocketConstants.EVENT_STATE_CHANGED
import io.homeassistant.companion.android.common.data.websocket.impl.WebSocketConstants.SUBSCRIBE_TYPE_ASSIST_PIPELINE_RUN
import io.homeassistant.companion.android.common.data.websocket.impl.WebSocketConstants.SUBSCRIBE_TYPE_CAMERA_WEBRTC_OFFER
import io.homeassistant.companion.android.common.data.websocket.impl.WebSocketConstants.SUBSCRIBE_TYPE_PUSH_NOTIFICATION_CHANNEL
import io.homeassistant.companion.android.common.data.websocket.impl.WebSocketConstants.SUBSCRIBE_TYPE_RENDER_TEMPLATE
import io.homeassistant.companion.android.common.data.websocket.impl.WebSocketConstants.SUBSCRIBE_TYPE_SUBSCRIBE_ENTITIES
import io.homeassistant.companion.android.common.data.websocket.impl.WebSocketConstants.SUBSCRIBE_TYPE_SUBSCRIBE_EVENTS
import io.homeassistant.companion.android.common.data.websocket.impl.WebSocketConstants.SUBSCRIBE_TYPE_SUBSCRIBE_TRIGGER
import io.homeassistant.companion.android.common.data.websocket.impl.WebSocketConstants.SUBSCRIBE_TYPE_TODO_ITEMS
import io.homeassistant.companion.android.common.data.websocket.impl.entities.AreaRegistryResponse
import io.homeassistant.companion.android.common.data.websocket.impl.entities.AreaRegistryUpdatedEvent
import io.homeassistant.companion.android.common.data.websocket.impl.entities.AssistPipelineEvent
import io.homeassistant.companion.android.common.data.websocket.impl.entities.AssistPipelineListResponse
import io.homeassistant.companion.android.common.data.websocket.impl.entities.AssistPipelineResponse
import io.homeassistant.companion.android.common.data.websocket.impl.entities.CameraCapabilitiesResponse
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
import io.homeassistant.companion.android.common.data.websocket.impl.entities.RawMessageSocketResponse
import io.homeassistant.companion.android.common.data.websocket.impl.entities.StateChangedEvent
import io.homeassistant.companion.android.common.data.websocket.impl.entities.TemplateUpdatedEvent
import io.homeassistant.companion.android.common.data.websocket.impl.entities.ThreadDatasetResponse
import io.homeassistant.companion.android.common.data.websocket.impl.entities.ThreadDatasetTlvResponse
import io.homeassistant.companion.android.common.data.websocket.impl.entities.TriggerEvent
import io.homeassistant.companion.android.common.data.websocket.impl.entities.WebRtcCandidate
import io.homeassistant.companion.android.common.data.websocket.impl.entities.WebRtcEvent
import io.homeassistant.companion.android.common.data.websocket.impl.entities.toDisplayResponse
import io.homeassistant.companion.android.common.data.websocket.impl.entities.webRtcJsonMapper
import io.homeassistant.companion.android.common.util.kotlinJsonMapper
import io.homeassistant.companion.android.common.util.toHexString
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.intOrNull
import okhttp3.WebSocketListener
import timber.log.Timber

private val MATTER_TIMEOUT = 2.minutes

/**
 * Minimum server version to use `config/entity_registry/list_for_display`.
 *
 * The command itself exists since 2023.3, but only since 2024.10 (https://github.com/home-assistant/core/pull/125832)
 * is the `en` field the server-resolved display name (`name or original_name`) and the `hn`
 * (`has_entity_name`) flag present. Before 2024.10, `en` was only sent for entities with
 * `has_entity_name` and no user-set name, so it cannot be trusted as the display name. Older
 * servers use `config/entity_registry/list` instead.
 */
private val MIN_VERSION_ENTITY_REGISTRY_DISPLAY = HomeAssistantVersion(year = 2024, month = 10, release = 0)

/**
 * Minimum server version to limit `config/entity_registry/list_for_display` to an entity filter
 * (https://github.com/home-assistant/core/pull/193111).
 */
private val MIN_VERSION_ENTITY_REGISTRY_DISPLAY_FILTER = HomeAssistantVersion(year = 2026, month = 12, release = 0)

/** Minimum server version of the `subscribe_entities` command, which can be limited to entity ids. */
internal val MIN_VERSION_SUBSCRIBE_ENTITIES = HomeAssistantVersion(year = 2022, month = 4, release = 0)

/** Minimum server version to limit `subscribe_entities` to domains (https://github.com/home-assistant/core/pull/124641). */
private val MIN_VERSION_SUBSCRIBE_ENTITIES_DOMAINS = HomeAssistantVersion(year = 2024, month = 9, release = 0)

/** How long [WebSocketRepositoryImpl.getStates] waits for the states of a filter, like any other request. */
private val FILTERED_STATES_TIMEOUT = 30.seconds

/** Minimum server version of the `config/floor_registry/list` command (https://github.com/home-assistant/core/pull/110741). */
private val MIN_VERSION_FLOOR_REGISTRY = HomeAssistantVersion(year = 2024, month = 3, release = 0)

class WebSocketRepositoryImpl internal constructor(
    private val webSocketCore: WebSocketCore,
    private val serverManager: ServerManager,
) : WebSocketListener(),
    WebSocketRepository {

    override fun getConnectionState(): WebSocketState {
        return webSocketCore.getConnectionState()
    }

    override fun shutdown() {
        return webSocketCore.shutdown()
    }

    override suspend fun sendPing(): Boolean = webSocketCore.ping()

    override suspend fun getConfig(): GetConfigResponse? {
        val socketResponse = webSocketCore.sendMessage(
            mapOf(
                "type" to "get_config",
            ),
        )

        return mapResponse(socketResponse)
    }

    override suspend fun getPanels(): List<PanelResponse>? {
        val socketResponse = webSocketCore.sendMessage(
            mapOf(
                "type" to "get_panels",
            ),
        )

        // The result is keyed by panel, each panel repeats its key as url_path
        return mapResponse<Map<String, PanelResponse>>(socketResponse)?.values?.toList()
    }

    override suspend fun getTodos(entityId: String): GetTodosResponse? {
        val response = webSocketCore.sendMessage(
            mapOf(
                "type" to "call_service",
                "domain" to TODO_DOMAIN,
                "service" to "get_items",
                "target" to mapOf(
                    "entity_id" to entityId,
                ),
                "return_response" to true,
            ),
        )
        return mapResponse(response)
    }

    override fun getTodoUpdates(entityId: String): Flow<GetTodosResponse.TodoResponse> =
        webSocketCore.subscribeTo(SUBSCRIBE_TYPE_TODO_ITEMS, mapOf("entity_id" to entityId))

    override suspend fun updateTodo(entityId: String, todoItem: String, newName: String?, status: String?): Boolean {
        val response = webSocketCore.sendMessage(
            mapOf(
                "type" to "call_service",
                "domain" to TODO_DOMAIN,
                "service" to "update_item",
                "target" to mapOf(
                    "entity_id" to entityId,
                ),
                "service_data" to mapOf(
                    "item" to todoItem,
                    "status" to status,
                    "rename" to newName,
                ).filterValues { it != null },
            ),
        )
        return response?.success == true
    }

    override suspend fun getCurrentUser(): CurrentUserResponse? {
        val socketResponse = webSocketCore.sendMessage(
            mapOf(
                "type" to "auth/current_user",
            ),
        )

        val response: CurrentUserResponse? = mapResponse(socketResponse)
        response?.let { updateServerWithUser(it) }
        return response
    }

    override suspend fun getStates(filter: EntityFilter): List<EntityResponse>? = when {
        filter.isEmpty -> getAllStates()
        webSocketCore.server()?.version.supportsFilteringEntities(filter) -> getFilteredStates(filter)
        else -> getAllStates()?.filter { filter.matches(it.entityId) }
    }

    private suspend fun getAllStates(): List<EntityResponse>? {
        val socketResponse = webSocketCore.sendMessage(
            mapOf(
                "type" to "get_states",
            ),
        )

        return mapResponse(socketResponse)
    }

    private suspend fun getFilteredStates(filter: EntityFilter): List<EntityResponse>? {
        // A subscription starts with the states of the entities it follows, filtered by the server
        val initialStates = withTimeoutOrNull(FILTERED_STATES_TIMEOUT) {
            webSocketCore.firstEventOf<CompressedStateChangedEvent>(
                SUBSCRIBE_TYPE_SUBSCRIBE_ENTITIES,
                filter.toFilterData(),
            )
        }?.added
        if (initialStates == null) Timber.w("Unable to fetch the states of the filtered entities")
        return initialStates?.map { (entityId, state) -> state.toEntity(entityId) }
    }

    override suspend fun getAreaRegistry(): List<AreaRegistryResponse>? {
        val socketResponse = webSocketCore.sendMessage(
            mapOf(
                "type" to "config/area_registry/list",
            ),
        )

        return mapResponse(socketResponse)
    }

    override suspend fun getDeviceRegistry(): List<DeviceRegistryResponse>? {
        val socketResponse = webSocketCore.sendMessage(
            mapOf(
                "type" to "config/device_registry/list",
            ),
        )

        return mapResponse(socketResponse)
    }

    override suspend fun getEntityRegistry(): List<EntityRegistryResponse>? {
        val socketResponse = webSocketCore.sendMessage(
            mapOf(
                "type" to "config/entity_registry/list",
            ),
        )

        return mapResponse(socketResponse)
    }

    override suspend fun getEntityRegistryDisplay(filter: EntityFilter): EntityRegistryDisplayResponse? = when {
        !isServerAtLeast(MIN_VERSION_ENTITY_REGISTRY_DISPLAY) -> null
        filter.isEmpty || isServerAtLeast(MIN_VERSION_ENTITY_REGISTRY_DISPLAY_FILTER) ->
            listEntityRegistryDisplay(filter)
        filter.domains.isEmpty() -> getEntityRegistryDisplayEntries(filter.entityIds.toList())
        // The server is too old to do the filtering server side
        else -> listEntityRegistryDisplay(EntityFilter())?.let { response ->
            response.copy(entities = response.entities.filter { filter.matches(it.entityId) })
        }
    }

    /** Lists the display registry, limited by the server to [filter] when it isn't empty. */
    private suspend fun listEntityRegistryDisplay(filter: EntityFilter): EntityRegistryDisplayResponse? {
        val socketResponse = webSocketCore.sendMessage(
            buildMap {
                put("type", "config/entity_registry/list_for_display")
                putAll(filter.toFilterData())
            },
        )

        return mapResponse(socketResponse)
    }

    private suspend fun getEntityRegistryDisplayEntries(entityIds: List<String>): EntityRegistryDisplayResponse? {
        val socketResponse = webSocketCore.sendMessage(
            mapOf(
                "type" to "config/entity_registry/get_entries",
                "entity_ids" to entityIds,
            ),
        )
        // The entry of an entity the registry doesn't know is null
        return socketResponse?.takeIf { it.success == true }
            ?.let { mapResponse<Map<String, EntityRegistryResponse?>>(it) }
            ?.values?.filterNotNull()?.toDisplayResponse()
    }

    override suspend fun getFloorRegistry(): List<FloorRegistryResponse>? {
        if (!isServerAtLeast(MIN_VERSION_FLOOR_REGISTRY)) return null

        val socketResponse = webSocketCore.sendMessage(
            mapOf(
                "type" to "config/floor_registry/list",
            ),
        )

        return mapResponse(socketResponse)
    }

    override suspend fun getEntityRegistryFor(entityId: String): EntityRegistryResponse? {
        val socketResponse = webSocketCore.sendMessage(
            mapOf(
                "type" to "config/entity_registry/get",
                "entity_id" to entityId,
            ),
        )

        return mapResponse(socketResponse)
    }

    override suspend fun getServices(): List<DomainResponse>? {
        val socketResponse = webSocketCore.sendMessage(
            mapOf(
                "type" to "get_services",
            ),
        )

        val response: Map<String, Map<String, ActionData>>? = mapResponse(socketResponse)
        return response?.map {
            DomainResponse(it.key, it.value)
        }
    }

    override suspend fun getConversation(speech: String): ConversationResponse? {
        // TODO: Send default locale of device with request.
        val socketResponse = webSocketCore.sendMessage(
            mapOf(
                "type" to "conversation/process",
                "text" to speech,
            ),
        )

        return mapResponse(socketResponse)
    }

    override suspend fun getAssistPipeline(pipelineId: String?): AssistPipelineResponse? {
        val socketResponse = webSocketCore.sendMessage(
            buildMap {
                put("type", "assist_pipeline/pipeline/get")
                pipelineId?.let { put("pipeline_id", pipelineId) }
            },
        )

        return mapResponse(socketResponse)
    }

    override suspend fun getAssistPipelines(): AssistPipelineListResponse? {
        val socketResponse = webSocketCore.sendMessage(
            mapOf(
                "type" to "assist_pipeline/pipeline/list",
            ),
        )

        return mapResponse(socketResponse)
    }

    @Suppress("UNCHECKED_CAST")
    override suspend fun runAssistPipelineForText(
        text: String,
        pipelineId: String?,
        conversationId: String?,
    ): Flow<AssistPipelineEvent> = runAssistPipeline(
        startStage = "intent",
        endStage = "intent",
        input = mapOf("text" to text),
        pipelineId = pipelineId,
        conversationId = conversationId,
    )

    @Suppress("UNCHECKED_CAST")
    override suspend fun runAssistPipelineForVoice(
        sampleRate: Int,
        outputTts: Boolean,
        pipelineId: String?,
        conversationId: String?,
        wakeWordPhrase: String?,
    ): Flow<AssistPipelineEvent> = runAssistPipeline(
        startStage = "stt",
        endStage = if (outputTts) "tts" else "intent",
        input = buildMap {
            put("sample_rate", sampleRate)
            wakeWordPhrase?.let { put("wake_word_phrase", it) }
        },
        pipelineId = pipelineId,
        conversationId = conversationId,
    )

    override suspend fun sendVoiceData(binaryHandlerId: Int, data: ByteArray): Boolean =
        webSocketCore.sendBytes(byteArrayOf(binaryHandlerId.toByte()) + data)

    override fun getStateChanges(): Flow<StateChangedEvent> = subscribeToEventsForType(EVENT_STATE_CHANGED)

    override fun getStateChanges(entityIds: List<String>): Flow<TriggerEvent> =
        subscribeToTrigger("state", mapOf("entity_id" to entityIds))

    override fun getCompressedStateAndChanges(filter: EntityFilter): Flow<CompressedStateChangedEvent> =
        webSocketCore.subscribeTo(SUBSCRIBE_TYPE_SUBSCRIBE_ENTITIES, filter.toFilterData())

    override fun getAreaRegistryUpdates(): Flow<AreaRegistryUpdatedEvent> =
        subscribeToEventsForType(EVENT_AREA_REGISTRY_UPDATED)

    override fun getDeviceRegistryUpdates(): Flow<DeviceRegistryUpdatedEvent> =
        subscribeToEventsForType(EVENT_DEVICE_REGISTRY_UPDATED)

    override fun getEntityRegistryUpdates(): Flow<EntityRegistryUpdatedEvent> =
        subscribeToEventsForType(EVENT_ENTITY_REGISTRY_UPDATED)

    private fun <T : Any> subscribeToEventsForType(eventType: String): Flow<T> =
        webSocketCore.subscribeTo(SUBSCRIBE_TYPE_SUBSCRIBE_EVENTS, mapOf("event_type" to eventType))

    override fun getTemplateUpdates(template: String): Flow<TemplateUpdatedEvent> =
        webSocketCore.subscribeTo(SUBSCRIBE_TYPE_RENDER_TEMPLATE, mapOf("template" to template))

    private fun subscribeToTrigger(platform: String, data: Map<Any, Any>): Flow<TriggerEvent> {
        val triggerData = buildMap {
            put("platform", platform)
            putAll(data)
        }
        return webSocketCore.subscribeTo(SUBSCRIBE_TYPE_SUBSCRIBE_TRIGGER, mapOf("trigger" to triggerData))
    }

    override suspend fun getNotifications(): Flow<Map<String, Any>>? = webSocketCore.server()?.let {
        webSocketCore.subscribeTo(
            SUBSCRIBE_TYPE_PUSH_NOTIFICATION_CHANNEL,
            mapOf(
                "webhook_id" to it.connection.webhookId!!,
                "support_confirm" to true,
            ),
            10.seconds,
        )
    }

    override suspend fun ackNotification(confirmId: String): Boolean {
        val response = webSocketCore.server()?.let {
            webSocketCore.sendMessage(
                mapOf(
                    "type" to "mobile_app/push_notification_confirm",
                    "webhook_id" to it.connection.webhookId!!,
                    "confirm_id" to confirmId,
                ),
            )
        }
        return response?.success == true
    }

    override suspend fun commissionMatterDevice(code: String): MatterCommissionResponse? {
        val response = webSocketCore.sendMessage(
            WebSocketRequest(
                message = mapOf(
                    "type" to "matter/commission",
                    "code" to code,
                ),
                // Matter commissioning takes at least 60 seconds + interview
                timeout = MATTER_TIMEOUT,
            ),
        )

        return response?.let {
            MatterCommissionResponse(
                success = response.success == true,
                errorCode = ((response.error as? JsonObject)?.get("code") as? JsonPrimitive)?.intOrNull,
            )
        }
    }

    override suspend fun commissionMatterDeviceOnNetwork(pin: Long, ip: String): MatterCommissionResponse? {
        val response = webSocketCore.sendMessage(
            WebSocketRequest(
                message = buildMap {
                    put("type", "matter/commission_on_network")
                    put("pin", pin)
                    if (isServerAtLeast(HomeAssistantVersion(2024, 1, 0))) {
                        put("ip_addr", ip)
                    }
                },
                // Matter commissioning takes at least 60 seconds + interview
                timeout = MATTER_TIMEOUT,
            ),
        )

        return response?.let {
            MatterCommissionResponse(
                success = response.success == true,
                errorCode = ((response.error as? JsonObject)?.get("code") as? JsonPrimitive)?.intOrNull,
            )
        }
    }

    override suspend fun getThreadDatasets(): List<ThreadDatasetResponse>? {
        val response = webSocketCore.sendMessage(
            mapOf(
                "type" to "thread/list_datasets",
            ),
        )

        val result = (response?.result as? JsonObject)?.get("datasets")
        return if (response?.success == true && result != null) {
            kotlinJsonMapper.decodeFromJsonElement(result)
        } else {
            null
        }
    }

    override suspend fun getThreadDatasetTlv(datasetId: String): ThreadDatasetTlvResponse? {
        val response = webSocketCore.sendMessage(
            mapOf(
                "type" to "thread/get_dataset_tlv",
                "dataset_id" to datasetId,
            ),
        )

        return mapResponse(response)
    }

    override suspend fun addThreadDataset(tlv: ByteArray): Boolean {
        val response = webSocketCore.sendMessage(
            mapOf(
                "type" to "thread/add_dataset_tlv",
                "source" to "Google",
                "tlv" to tlv.toHexString(),
            ),
        )
        return response?.success == true
    }

    override suspend fun getCameraCapabilities(entityId: String): CameraCapabilitiesResponse? {
        val socketResponse = webSocketCore.sendMessage(
            mapOf(
                "type" to "camera/capabilities",
                "entity_id" to entityId,
            ),
        )

        return mapResponse(socketResponse)
    }

    override suspend fun getCameraWebRtcClientConfig(entityId: String): CameraWebRtcClientConfigResponse? {
        val socketResponse = webSocketCore.sendMessage(
            mapOf(
                "type" to "camera/webrtc/get_client_config",
                "entity_id" to entityId,
            ),
        )

        // The response follows the camelCase W3C dictionaries so it cannot be decoded with the
        // shared snake_case mapper used by mapResponse. The success check avoids decoding an
        // error payload when the camera does not support WebRTC.
        return socketResponse?.takeIf { it.success == true }?.result?.let {
            webRtcJsonMapper.decodeFromJsonElement(it)
        }
    }

    override fun startCameraWebRtcSession(entityId: String, offerSdp: String): Flow<WebRtcEvent> =
        webSocketCore.subscribeTo(
            SUBSCRIBE_TYPE_CAMERA_WEBRTC_OFFER,
            mapOf(
                "entity_id" to entityId,
                "offer" to offerSdp,
            ),
            // The server closes the session with the connection; replaying the offer would open a
            // new one for a peer connection that is already negotiated
            reconnectPolicy = SubscriptionReconnectPolicy.Complete,
        )

    override suspend fun sendCameraWebRtcCandidate(
        entityId: String,
        sessionId: String,
        candidate: WebRtcCandidate,
    ): Boolean {
        val response = webSocketCore.sendMessage(
            mapOf(
                "type" to "camera/webrtc/candidate",
                "entity_id" to entityId,
                "session_id" to sessionId,
                "candidate" to webRtcJsonMapper.encodeToJsonElement(candidate),
            ),
        )
        return response?.success == true
    }

    private suspend fun runAssistPipeline(
        startStage: String,
        endStage: String,
        input: Map<String, Any?>,
        pipelineId: String?,
        conversationId: String?,
    ): Flow<AssistPipelineEvent> {
        val data = buildMap {
            put("start_stage", startStage)
            put("end_stage", endStage)
            put("input", input)
            put("conversation_id", conversationId)
            pipelineId?.let { put("pipeline", it) }
            webSocketCore.server()?.deviceRegistryId?.let { put("device_id", it) }
        }
        return webSocketCore.subscribeTo(
            SUBSCRIBE_TYPE_ASSIST_PIPELINE_RUN,
            data,
            // The server drops the run with the connection; replaying the command would start a new
            // run, executing the request a second time
            reconnectPolicy = SubscriptionReconnectPolicy.Complete,
        )
    }

    /**
     * Data limiting a `subscribe_entities` or `config/entity_registry/list_for_display` command to
     * this filter, none when it is empty. Ids are sorted so that the same selection always shares
     * the same subscription.
     */
    private fun EntityFilter.toFilterData(): Map<String, Any?> = when {
        isEmpty -> emptyMap()
        domains.isEmpty() -> mapOf("entity_ids" to entityIds.sorted())
        else -> mapOf("include" to mapOf("domains" to domains.sorted(), "entities" to entityIds.sorted()))
    }

    /**
     * Update server entry in [serverManager] with information from a [CurrentUserResponse] like user
     * name and admin status.
     */
    private suspend fun updateServerWithUser(user: CurrentUserResponse) {
        webSocketCore.server()?.let { server ->
            serverManager.updateServer(server.id) {
                this.user {
                    if (id != user.id) picturePath = null
                    id = user.id
                    name = user.name
                    isOwner = user.isOwner
                    isAdmin = user.isAdmin
                }
            }
        }
    }

    /** Whether the server this repository talks to runs at least [version]. */
    private suspend fun isServerAtLeast(version: HomeAssistantVersion): Boolean =
        webSocketCore.server()?.version?.isAtLeast(version) == true

    private inline fun <reified T> mapResponse(response: RawMessageSocketResponse?): T? =
        response?.result?.run { kotlinJsonMapper.decodeFromJsonElement(this) }
}

/** Whether a server running this version can limit `subscribe_entities` to [filter] itself. */
internal fun HomeAssistantVersion?.supportsFilteringEntities(filter: EntityFilter): Boolean {
    val minimumVersion =
        if (filter.domains.isEmpty()) MIN_VERSION_SUBSCRIBE_ENTITIES else MIN_VERSION_SUBSCRIBE_ENTITIES_DOMAINS
    return this?.isAtLeast(minimumVersion) == true
}
