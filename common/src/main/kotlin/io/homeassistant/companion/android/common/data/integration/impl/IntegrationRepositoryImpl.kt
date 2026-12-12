package io.homeassistant.companion.android.common.data.integration.impl

import androidx.annotation.VisibleForTesting
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import io.homeassistant.companion.android.common.BuildConfig
import io.homeassistant.companion.android.common.data.HomeAssistantVersion
import io.homeassistant.companion.android.common.data.LocalStorage
import io.homeassistant.companion.android.common.data.integration.Action
import io.homeassistant.companion.android.common.data.integration.DeviceRegistration
import io.homeassistant.companion.android.common.data.integration.Entity
import io.homeassistant.companion.android.common.data.integration.EntityChange
import io.homeassistant.companion.android.common.data.integration.EntityFilter
import io.homeassistant.companion.android.common.data.integration.IntegrationException
import io.homeassistant.companion.android.common.data.integration.IntegrationRepository
import io.homeassistant.companion.android.common.data.integration.SensorRegistration
import io.homeassistant.companion.android.common.data.integration.UpdateLocation
import io.homeassistant.companion.android.common.data.integration.applyCompressedStateDiff
import io.homeassistant.companion.android.common.data.integration.impl.entities.ActionRequest
import io.homeassistant.companion.android.common.data.integration.impl.entities.CallServiceIntegrationRequest
import io.homeassistant.companion.android.common.data.integration.impl.entities.FireEventIntegrationRequest
import io.homeassistant.companion.android.common.data.integration.impl.entities.FireEventRequest
import io.homeassistant.companion.android.common.data.integration.impl.entities.GetConfigIntegrationRequest
import io.homeassistant.companion.android.common.data.integration.impl.entities.GetZonesIntegrationRequest
import io.homeassistant.companion.android.common.data.integration.impl.entities.IntegrationRequest
import io.homeassistant.companion.android.common.data.integration.impl.entities.RateLimitRequest
import io.homeassistant.companion.android.common.data.integration.impl.entities.RateLimitResponse
import io.homeassistant.companion.android.common.data.integration.impl.entities.RegisterDeviceIntegrationRequest
import io.homeassistant.companion.android.common.data.integration.impl.entities.RegisterDeviceRequest
import io.homeassistant.companion.android.common.data.integration.impl.entities.RegisterSensorIntegrationRequest
import io.homeassistant.companion.android.common.data.integration.impl.entities.RenderTemplateIntegrationRequest
import io.homeassistant.companion.android.common.data.integration.impl.entities.ScanTagIntegrationRequest
import io.homeassistant.companion.android.common.data.integration.impl.entities.SensorRegistrationRequest
import io.homeassistant.companion.android.common.data.integration.impl.entities.SensorUpdateRequest
import io.homeassistant.companion.android.common.data.integration.impl.entities.Template
import io.homeassistant.companion.android.common.data.integration.impl.entities.UpdateLocationIntegrationRequest
import io.homeassistant.companion.android.common.data.integration.impl.entities.UpdateLocationRequest
import io.homeassistant.companion.android.common.data.integration.impl.entities.UpdateSensorStatesIntegrationRequest
import io.homeassistant.companion.android.common.data.servers.ServerManager
import io.homeassistant.companion.android.common.data.servers.firstUrlOrNull
import io.homeassistant.companion.android.common.data.servers.tryOnUrls
import io.homeassistant.companion.android.common.data.websocket.WebSocketRepository
import io.homeassistant.companion.android.common.data.websocket.impl.MIN_VERSION_SUBSCRIBE_ENTITIES
import io.homeassistant.companion.android.common.data.websocket.impl.entities.AssistPipelineEvent
import io.homeassistant.companion.android.common.data.websocket.impl.entities.AssistPipelineEventType
import io.homeassistant.companion.android.common.data.websocket.impl.entities.AssistPipelineIntentEnd
import io.homeassistant.companion.android.common.data.websocket.impl.entities.CompressedStateChangedEvent
import io.homeassistant.companion.android.common.data.websocket.impl.entities.GetConfigResponse
import io.homeassistant.companion.android.common.data.websocket.impl.entities.StateChangedEvent
import io.homeassistant.companion.android.common.data.websocket.impl.entities.TriggerEvent
import io.homeassistant.companion.android.common.data.websocket.impl.supportsFilteringEntities
import io.homeassistant.companion.android.common.util.AppVersion
import io.homeassistant.companion.android.common.util.MessagingToken
import io.homeassistant.companion.android.common.util.isNullOrBlank
import io.homeassistant.companion.android.database.server.Server
import io.homeassistant.companion.android.di.qualifiers.NamedDeviceId
import io.homeassistant.companion.android.di.qualifiers.NamedIntegrationStorage
import io.homeassistant.companion.android.di.qualifiers.NamedManufacturer
import io.homeassistant.companion.android.di.qualifiers.NamedModel
import io.homeassistant.companion.android.di.qualifiers.NamedOsVersion
import java.io.IOException
import java.net.HttpURLConnection.HTTP_GONE
import java.net.HttpURLConnection.HTTP_NOT_FOUND
import java.net.HttpURLConnection.HTTP_OK
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.ResponseBody
import retrofit2.Response
import timber.log.Timber

private const val PUSH_URL = BuildConfig.PUSH_URL
private const val RATE_LIMIT_URL = BuildConfig.RATE_LIMIT_URL

// Registering again updates the registration of the device instead of failing
// https://github.com/home-assistant/core/pull/190176
private val MIN_VERSION_REGISTER_AGAIN = HomeAssistantVersion(year = 2026, month = 12, release = 0)

private const val MOBILE_APP_DOMAIN = "mobile_app"

class IntegrationRepositoryImpl @AssistedInject constructor(
    private val integrationService: IntegrationService,
    private val serverManager: ServerManager,
    @Assisted private val serverId: Int,
    @NamedIntegrationStorage private val localStorage: LocalStorage,
    @NamedManufacturer private val manufacturer: String,
    @NamedModel private val model: String,
    @NamedOsVersion private val osVersion: String,
    @NamedDeviceId private val deviceId: String,
) : IntegrationRepository {

    companion object {
        private const val APP_ID = "io.homeassistant.companion.android"
        private const val APP_NAME = "Home Assistant"
        private const val OS_NAME = "Android"

        // Note: _not_ server-specific
        private const val PREF_APP_VERSION = "app_version"

        // Note: _not_ server-specific
        private const val PREF_PUSH_TOKEN = "push_token"

        // Note: _not_ server-specific
        private const val PREF_ORPHANED_THREAD_BORDER_AGENT_IDS = "orphaned_thread_border_agent_ids"

        private const val PREF_CHECK_SENSOR_REGISTRATION_NEXT = "sensor_reg_last"
        private const val PREF_SESSION_TIMEOUT = "session_timeout"
        private const val PREF_SESSION_EXPIRE = "session_expire"
        private const val PREF_TRUSTED = "trusted"
        private const val PREF_SEC_WARNING_NEXT = "sec_warning_last"
        private const val PREF_LAST_USED_PIPELINE_ID = "last_used_pipeline"
        private const val PREF_LAST_USED_PIPELINE_STT = "last_used_pipeline_stt"
        private const val PREF_THREAD_BORDER_AGENT_IDS = "thread_border_agent_ids"

        @VisibleForTesting internal const val PREF_ASK_NOTIFICATION_PERMISSION = "ask_notification_permission"

        private const val APPLOCK_TIMEOUT_GRACE_MS = 1000
    }

    private suspend fun server(): Server {
        return checkNotNull(serverManager.getServer(serverId)) { "No server found for id $serverId" }
    }

    private suspend fun webSocketRepository(): WebSocketRepository = serverManager.webSocketRepository(serverId)

    private suspend fun connectionStateProvider() = serverManager.connectionStateProvider(serverId)

    /** The key of the webhooks, if the registration encrypts them. */
    private suspend fun webhookSecret(): WebhookSecret? = server().connection.secret?.let(::WebhookSecret)

    private var appActive = false

    override suspend fun registerDevice(deviceRegistration: DeviceRegistration) {
        register(deviceRegistration, keepUseCloud = false)
    }

    /**
     * Registers the device. When it is registered already, Home Assistant 2026.12 and later update its
     * registration: same device and entities, new webhook and secret.
     *
     * @param keepUseCloud keep the current choice of the cloud URL instead of using it whenever there is one
     * @return false if there was no URL to register with
     */
    private suspend fun register(deviceRegistration: DeviceRegistration, keepUseCloud: Boolean): Boolean {
        val request = createUpdateRegistrationRequest(deviceRegistration)
        request.appId = APP_ID
        request.appName = APP_NAME
        request.osName = OS_NAME
        request.supportsEncryption = true
        request.deviceId = deviceId

        val url = connectionStateProvider().urlFlow().firstUrlOrNull {
            "Insecure state to register a device"
        }?.toHttpUrlOrNull()
        if (url == null) {
            Timber.e("Unable to register device due to missing URL")
            return false
        }
        val response =
            integrationService.registerDevice(
                url.newBuilder().addPathSegments("api/mobile_app/registrations").build(),
                serverManager.authenticationRepository(serverId).buildBearerToken(),
                request,
            )
        try {
            persistDeviceRegistration(deviceRegistration)
            serverManager.updateServer(serverId) {
                connection {
                    webhookId = response.webhookId
                    cloudhookUrl = response.cloudhookUrl
                    cloudUrl = response.remoteUiUrl
                    if (!keepUseCloud) useCloud = response.remoteUiUrl != null
                    secret = response.secret
                }
            }
            getConfig() // To get version, name, etc stored
            webSocketRepository().getCurrentUser() // To get user info stored
        } catch (e: Exception) {
            Timber.e(e, "Unable to save device registration")
        }
        return true
    }

    override suspend fun updateRegistration(deviceRegistration: DeviceRegistration, allowReregistration: Boolean) {
        if (allowReregistration && registerAgainToEncryptWebhooks(deviceRegistration)) return
        val request = RegisterDeviceIntegrationRequest(createUpdateRegistrationRequest(deviceRegistration))
        val response = callUpdateRegistration(request)
        // The server should return a body with the registration, but might return:
        // 200 with empty body for broken direct webhook
        // 404 for broken cloudhook
        // 410 for missing config entry
        if (response.code() == HTTP_OK && response.body()?.contentLength() == 0L) {
            Timber.w("update_registration returned empty body")
            maybeReregisterDeviceOnFailedUpdate(deviceRegistration, allowReregistration)
        } else if (response.code() == HTTP_NOT_FOUND || response.code() == HTTP_GONE) {
            Timber.w("update_registration returned HTTP ${response.code()}")
            maybeReregisterDeviceOnFailedUpdate(deviceRegistration, allowReregistration)
        } else {
            persistDeviceRegistration(deviceRegistration)
        }
    }

    /**
     * Turns on the encryption of the webhooks of a registration made without it, by registering again
     * when Home Assistant updates the registration then. Like the first registration, it goes to the
     * API of the server and never through a cloudhook, so the new secret isn't readable by the cloud.
     *
     * @return true if the device registered again, false to update the registration as usual
     */
    private suspend fun registerAgainToEncryptWebhooks(deviceRegistration: DeviceRegistration): Boolean {
        val server = server()
        if (server.connection.secret != null || server.version?.isAtLeast(MIN_VERSION_REGISTER_AGAIN) != true) {
            return false
        }
        return try {
            webSocketRepository().canRegisterAgain(deviceId) && register(deviceRegistration, keepUseCloud = true)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.w(e, "Unable to register again to encrypt webhooks")
            false
        }
    }

    /**
     * Sends the registration update to the first URL that answers about the registration itself.
     *
     * A 404 only tells that the URL is not usable (e.g. a broken cloudhook) while the registration
     * can still be valid, so the remaining URLs are tried first. It is returned when none of them
     * answered. If one answered with another error (e.g. a 500), the state of the registration is
     * unknown and the call fails instead.
     */
    private suspend fun callUpdateRegistration(request: IntegrationRequest): Response<ResponseBody> {
        var notFoundResponse: Response<ResponseBody>? = null
        var hasOtherHttpError = false
        val secret = webhookSecret()
        return try {
            tryOnUrls("update_registration") { url ->
                val response = integrationService.callWebhook(url, request, secret)
                when {
                    response.isSuccessful || response.code() == HTTP_GONE -> return@tryOnUrls response
                    response.code() == HTTP_NOT_FOUND -> notFoundResponse = response
                    else -> hasOtherHttpError = true
                }
                throw IntegrationException("Error calling webhook", response.code(), response.errorBody())
            }
        } catch (e: IntegrationException) {
            notFoundResponse?.takeUnless { hasOtherHttpError } ?: throw e
        }
    }

    private suspend fun maybeReregisterDeviceOnFailedUpdate(
        deviceRegistration: DeviceRegistration,
        allowReregistration: Boolean,
    ) {
        if (allowReregistration) {
            Timber.w("Device registration broken and reregistration allowed, reregistering")
            try {
                registerDevice(deviceRegistration)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                throw IntegrationException("Device registration broken and reregistration failed", e)
            }
        } else {
            throw IntegrationException("Device registration broken and reregistration not allowed.")
        }
    }

    private suspend fun getRegistration(): DeviceRegistration {
        return DeviceRegistration(
            localStorage.getString(PREF_APP_VERSION)?.let { AppVersion.from(rawVersion = it) },
            server().deviceName,
            localStorage.getString(PREF_PUSH_TOKEN)?.let { MessagingToken(it) },
        )
    }

    private suspend fun persistDeviceRegistration(deviceRegistration: DeviceRegistration) {
        if (deviceRegistration.appVersion != null) {
            localStorage.putString(PREF_APP_VERSION, deviceRegistration.appVersion.toString())
        }
        if (deviceRegistration.deviceName != null) {
            serverManager.updateServer(serverId) { deviceName = deviceRegistration.deviceName }
        }
        deviceRegistration.pushToken?.let {
            localStorage.putString(PREF_PUSH_TOKEN, it.value)
        }
    }

    override suspend fun deletePreferences() {
        localStorage.remove("${serverId}_$PREF_CHECK_SENSOR_REGISTRATION_NEXT")
        localStorage.remove("${serverId}_$PREF_SESSION_TIMEOUT")
        localStorage.remove("${serverId}_$PREF_SESSION_EXPIRE")
        localStorage.remove("${serverId}_$PREF_TRUSTED")
        localStorage.remove("${serverId}_$PREF_SEC_WARNING_NEXT")
        localStorage.remove("${serverId}_$PREF_LAST_USED_PIPELINE_ID")
        localStorage.remove("${serverId}_$PREF_LAST_USED_PIPELINE_STT")

        // Thread credentials are managed in the app module and can't be deleted now, so store them
        val threadBorderAgentIds = getThreadBorderAgentIds()
        if (threadBorderAgentIds.any()) {
            val orphanedBorderAgentIds = localStorage.getStringSet(PREF_ORPHANED_THREAD_BORDER_AGENT_IDS).orEmpty()
            localStorage.putStringSet(
                PREF_ORPHANED_THREAD_BORDER_AGENT_IDS,
                orphanedBorderAgentIds + threadBorderAgentIds.toSet(),
            )
        }
        localStorage.remove("${serverId}_$PREF_THREAD_BORDER_AGENT_IDS")

        // app version and push token are device-specific
    }

    override suspend fun renderTemplate(template: String, variables: Map<String, String>): String? {
        val secret = webhookSecret()
        val templateResult = tryOnUrls("render_template") { url ->
            integrationService.getTemplate(
                url,
                RenderTemplateIntegrationRequest(
                    mapOf("template" to Template(template, variables)),
                ),
                secret,
            )["template"]
        }
        // We check if the result is a JsonPrimitive instead of a simple global toString to avoid rendering " around the string
        return if (templateResult is JsonPrimitive) templateResult.contentOrNull else templateResult.toString()
    }

    override suspend fun getTemplateUpdates(template: String): Flow<String?> {
        return webSocketRepository().getTemplateUpdates(template)
            .map {
                it.result
            }
    }

    override suspend fun updateLocation(updateLocation: UpdateLocation) {
        val updateLocationRequest = createUpdateLocation(updateLocation)
        callWebhookOnUrls(updateLocationRequest)
    }

    override suspend fun callAction(domain: String, action: String, actionData: Map<String, Any?>) {
        callWebhookOnUrls(
            CallServiceIntegrationRequest(
                ActionRequest(
                    domain,
                    action,
                    actionData,
                ),
            ),
        )
    }

    override suspend fun scanTag(data: Map<String, String>) {
        callWebhookOnUrls(ScanTagIntegrationRequest(data))
    }

    override suspend fun fireEvent(eventType: String, eventData: Map<String, Any>) {
        callWebhookOnUrls(
            FireEventIntegrationRequest(
                FireEventRequest(
                    eventType,
                    eventData.plus(Pair("device_id", deviceId)),
                ),
            ),
        )
    }

    override suspend fun getZones(): List<Entity> {
        val secret = webhookSecret()
        return tryOnUrls("get_zones") { url ->
            integrationService.getZones(url, GetZonesIntegrationRequest, secret)
        }
    }

    override suspend fun isAppLocked(): Boolean {
        val lockEnabled = serverManager.authenticationRepository(serverId).isLockEnabled()
        val sessionExpireMillis = getSessionExpireMillis()
        val currentMillis = System.currentTimeMillis()
        val sessionExpired = currentMillis > sessionExpireMillis
        val appLocked = lockEnabled && !appActive && sessionExpired

        Timber.d(
            "isAppLocked(): $appLocked. (LockEnabled: $lockEnabled, appActive: $appActive, expireMillis: $sessionExpireMillis, currentMillis: $currentMillis)",
        )
        return appLocked
    }

    override suspend fun setAppActive(active: Boolean) {
        if (!active && appActive) {
            setSessionExpireMillis(System.currentTimeMillis() + (getSessionTimeOut() * 1000) + APPLOCK_TIMEOUT_GRACE_MS)
        }
        Timber.d("setAppActive(): $active")
        appActive = active
    }

    override suspend fun sessionTimeOut(value: Int) = localStorage.putInt("${serverId}_$PREF_SESSION_TIMEOUT", value)

    override suspend fun getSessionTimeOut(): Int = localStorage.getInt("${serverId}_$PREF_SESSION_TIMEOUT") ?: 0

    private suspend fun setSessionExpireMillis(value: Long) =
        localStorage.putLong("${serverId}_$PREF_SESSION_EXPIRE", value)

    private suspend fun getSessionExpireMillis(): Long = localStorage.getLong("${serverId}_$PREF_SESSION_EXPIRE") ?: 0

    override suspend fun isTrusted(): Boolean = localStorage.getBooleanOrNull("${serverId}_$PREF_TRUSTED") ?: true

    override suspend fun setTrusted(trusted: Boolean) = localStorage.putBoolean("${serverId}_$PREF_TRUSTED", trusted)

    override suspend fun getNotificationRateLimits(): RateLimitResponse {
        val pushToken = localStorage.getString(PREF_PUSH_TOKEN) ?: ""
        val requestBody = RateLimitRequest(pushToken)

        return try {
            integrationService.getRateLimit(
                RATE_LIMIT_URL,
                requestBody,
            ).rateLimits
        } catch (e: Exception) {
            Timber.e(e, "Unable to get notification rate limits")
            throw IntegrationException(e)
        }
    }

    override suspend fun getHomeAssistantVersion(): String {
        val current = System.currentTimeMillis()
        val next = localStorage.getLong("${serverId}_$PREF_CHECK_SENSOR_REGISTRATION_NEXT") ?: 0
        if (current <= next) {
            return server()._version
                ?: "" // Skip checking HA version as it has not been 4 hours yet
        }

        return try {
            getConfig().let { response ->
                updateServerWithConfig(response)
                localStorage.putLong(
                    "${serverId}_$PREF_CHECK_SENSOR_REGISTRATION_NEXT",
                    current + TimeUnit.HOURS.toMillis(4),
                )
                response.version
            }
        } catch (e: Exception) {
            Timber.e(e, "Issue getting new version from core.")
            server()._version ?: ""
        }
    }

    override suspend fun isHomeAssistantVersionAtLeast(year: Int, month: Int, release: Int): Boolean {
        if (!server().connection.isRegistered) return false

        val version = HomeAssistantVersion.fromString(getHomeAssistantVersion())
        return version?.isAtLeast(year, month, release) ?: false
    }

    override suspend fun getConfig(): GetConfigResponse {
        val secret = webhookSecret()
        return tryOnUrls("get_config") { url ->
            integrationService.getConfig(url, GetConfigIntegrationRequest, secret)
        }.also { response ->
            updateServerWithConfig(response)
            localStorage.putLong(
                "${serverId}_$PREF_CHECK_SENSOR_REGISTRATION_NEXT",
                System.currentTimeMillis() + TimeUnit.HOURS.toMillis(4),
            )
        }
    }

    /**
     * Update this repository's [server] with information from a [GetConfigResponse] like original
     * name and core version.
     */
    private suspend fun updateServerWithConfig(config: GetConfigResponse) {
        serverManager.updateServer(serverId) {
            name = config.locationName
            version = config.version
            config.hassDeviceId?.let { deviceRegistryId = it }
            connection {
                cloudUrl = config.remoteUiUrl
                cloudhookUrl = config.cloudhookUrl
            }
        }
    }

    override suspend fun getServices(): List<Action>? {
        val response = webSocketRepository().getServices()

        return response?.flatMap {
            it.services.map { service ->
                Action(it.domain, service.key, service.value)
            }
        }?.toList()
    }

    override suspend fun getAssistResponse(
        text: String,
        pipelineId: String?,
        conversationId: String?,
    ): Flow<AssistPipelineEvent> {
        return if (server().version?.isAtLeast(2023, 5, 0) == true) {
            webSocketRepository().runAssistPipelineForText(text, pipelineId, conversationId)
        } else {
            flow {
                emit(AssistPipelineEvent(type = AssistPipelineEventType.RUN_START, data = null))
                emit(AssistPipelineEvent(type = AssistPipelineEventType.INTENT_START, data = null))
                val response = webSocketRepository().getConversation(text)
                if (response != null) {
                    emit(
                        AssistPipelineEvent(
                            type = AssistPipelineEventType.INTENT_END,
                            data = AssistPipelineIntentEnd(response),
                        ),
                    )
                } else {
                    emit(AssistPipelineEvent(type = AssistPipelineEventType.ERROR, data = null))
                }
                emit(AssistPipelineEvent(type = AssistPipelineEventType.RUN_END, data = null))
            }
        }
    }

    override suspend fun getLastUsedPipelineId(): String? =
        localStorage.getString("${serverId}_$PREF_LAST_USED_PIPELINE_ID")

    override suspend fun getLastUsedPipelineSttSupport(): Boolean =
        localStorage.getBoolean("${serverId}_$PREF_LAST_USED_PIPELINE_STT")

    override suspend fun setLastUsedPipeline(pipelineId: String, supportsStt: Boolean) {
        localStorage.putString("${serverId}_$PREF_LAST_USED_PIPELINE_ID", pipelineId)
        localStorage.putBoolean("${serverId}_$PREF_LAST_USED_PIPELINE_STT", supportsStt)
    }

    override suspend fun getThreadBorderAgentIds(): List<String> =
        localStorage.getStringSet("${serverId}_$PREF_THREAD_BORDER_AGENT_IDS").orEmpty().toList()

    override suspend fun setThreadBorderAgentIds(ids: List<String>) {
        localStorage.putStringSet("${serverId}_$PREF_THREAD_BORDER_AGENT_IDS", ids.toSet())
    }

    override suspend fun getOrphanedThreadBorderAgentIds(): List<String> =
        localStorage.getStringSet(PREF_ORPHANED_THREAD_BORDER_AGENT_IDS).orEmpty().toList()

    override suspend fun clearOrphanedThreadBorderAgentIds() {
        localStorage.remove(PREF_ORPHANED_THREAD_BORDER_AGENT_IDS)
    }

    override suspend fun getEntities(filter: EntityFilter): List<Entity>? =
        webSocketRepository().getStates(filter)?.sortedBy { it.entityId }

    override suspend fun getEntity(entityId: String): Entity? {
        val url = connectionStateProvider().urlFlow().firstUrlOrNull {
            "Insecure state to get entity"
        }?.toHttpUrlOrNull()
        if (url == null) {
            Timber.e("Unable to register device due to missing URL")
            return null
        }

        val response = integrationService.getState(
            url.newBuilder().addPathSegments("api/states/$entityId").build(),
            serverManager.authenticationRepository(serverId).buildBearerToken(),
        )
        return response
    }

    override suspend fun getEntityChanges(filter: EntityFilter): Flow<EntityChange> = when {
        supportsFilteringOnServer(filter) ->
            webSocketRepository().getCompressedStateAndChanges(filter).toEntityChanges(filter)
        supportsCompressedStateChanges() ->
            // The server sends every entity, the selection is done on the device
            webSocketRepository().getCompressedStateAndChanges().map {
                it.copy(
                    added = it.added?.filterKeys(filter::matches),
                    changed = it.changed?.filterKeys(filter::matches),
                    removed = it.removed?.filter(filter::matches),
                )
            }.toEntityChanges(filter)
        filter.entityIds.isNotEmpty() && filter.domains.isEmpty() && server().user.isAdmin == true ->
            webSocketRepository().getStateChanges(filter.entityIds.toList())
                .mapNotNull { it.toEntityChange() }
        else ->
            webSocketRepository().getStateChanges()
                .filter { filter.matches(it.entityId) }
                .map { it.toEntityChange() }
    }

    /** An event without new state is the removal of the entity. */
    private fun StateChangedEvent.toEntityChange(): EntityChange =
        newState?.let { EntityChange.StateChanged(it) } ?: EntityChange.Removed(entityId)

    /** An event without new state is the removal of the entity, null for a trigger without entity. */
    private fun TriggerEvent.toEntityChange(): EntityChange? {
        val entityId = entityId ?: return null
        return toState?.let { EntityChange.StateChanged(it) } ?: EntityChange.Removed(entityId)
    }

    /** Whether the server supports `subscribe_entities` (compressed state changes), added in 2022.4. */
    private suspend fun supportsCompressedStateChanges(): Boolean =
        server().version?.isAtLeast(MIN_VERSION_SUBSCRIBE_ENTITIES) == true

    /** Whether the server can limit `subscribe_entities` to [filter] itself. */
    private suspend fun supportsFilteringOnServer(filter: EntityFilter): Boolean =
        server().version.supportsFilteringEntities(filter)

    /**
     * Converts compressed state change events to [EntityChange]s, resolving the diffs against the
     * last known state of each entity. The full states the subscription sends when it starts are
     * emitted too, so collectors also converge back to the server state after a reconnection.
     */
    private fun Flow<CompressedStateChangedEvent>.toEntityChanges(filter: EntityFilter): Flow<EntityChange> = flow {
        val entities = mutableMapOf<String, Entity>()
        // Seed before collecting: a collector joining an already active shared subscription missed
        // its initial full states, and fetching while handling an event would deadlock because the
        // websocket processes messages sequentially, so the fetch response could never arrive.
        entities.seedCurrentStates(filter)
        collect { event ->
            event.added?.forEach { (entityId, state) ->
                val entity = state.toEntity(entityId)
                entities[entityId] = entity
                emit(EntityChange.StateChanged(entity))
            }
            event.changed?.forEach { (entityId, diff) ->
                val entity = entities[entityId]?.applyCompressedStateDiff(diff)
                if (entity != null) {
                    entities[entityId] = entity
                    emit(EntityChange.StateChanged(entity))
                } else {
                    // The entity converges again on its next full state event.
                    Timber.w("Dropping state diff for $entityId without a known state")
                }
            }
            event.removed?.forEach { entityId ->
                entities.remove(entityId)
                emit(EntityChange.Removed(entityId))
            }
        }
    }

    /**
     * Seeds with the current state of the entities the server limits the subscription to with
     * [filter], or of every entity when it is empty, fetched on the websocket.
     */
    private suspend fun MutableMap<String, Entity>.seedCurrentStates(filter: EntityFilter) {
        val states = webSocketRepository().getStates(filter)
        if (states == null) {
            Timber.w("Unable to fetch the current states to resolve state diffs")
            return
        }
        states.associateByTo(this) { it.entityId }
    }

    override suspend fun registerSensor(sensorRegistration: SensorRegistration<Any>) {
        // Version is read from server variable (cached) to prevent multiple failed requests in a
        // row and very long suspend if server is offline for a longer period of time. This function
        // will only be called from other places which already refresh the config + version.
        val server = server()
        val canRegisterCategoryStateClass = server.version?.isAtLeast(2021, 11, 0) == true
        val canRegisterEntityDisabledState = server.version?.isAtLeast(2022, 6, 0) == true
        val canRegisterDeviceClassDistance = server.version?.isAtLeast(2022, 10, 0) == true
        val canRegisterNullProperties = server.version?.isAtLeast(2023, 2, 0) == true
        val canRegisterDeviceClassEnum = server.version?.isAtLeast(2023, 1, 0) == true
        val canRegisterDeviceClassEnergyCalories = server.version?.isAtLeast(2024, 10, 0) == true
        val canRegisterDeviceClassBloodGlucose = server.version?.isAtLeast(2024, 12, 0) == true
        val canRegisterDeviceClassAtmosphericPressure = server.version?.isAtLeast(2023, 1, 0) == true

        val registrationData = SensorRegistrationRequest(
            sensorRegistration.uniqueId,
            if (canRegisterEntityDisabledState && sensorRegistration.disabled) {
                null
            } else if (sensorRegistration.state is String) {
                sensorRegistration.state.ifBlank { null }
            } else {
                sensorRegistration.state
            },
            sensorRegistration.type,
            sensorRegistration.icon,
            // Attributes are shared by all servers, a server where the sensor is disabled must not receive them
            if (sensorRegistration.disabled) emptyMap() else sensorRegistration.attributes,
            sensorRegistration.name,
            when (sensorRegistration.deviceClass) {
                "atmospheric_pressure" -> if (canRegisterDeviceClassAtmosphericPressure) {
                    sensorRegistration.deviceClass
                } else {
                    null
                }

                "distance" -> if (canRegisterDeviceClassDistance) sensorRegistration.deviceClass else null
                "enum" -> if (canRegisterDeviceClassEnum) sensorRegistration.deviceClass else null
                "energy" -> if (
                    canRegisterDeviceClassEnergyCalories ||
                    sensorRegistration.unitOfMeasurement !in listOf("cal", "kcal")
                ) {
                    sensorRegistration.deviceClass
                } else {
                    null
                }

                "blood_glucose_concentration" -> if (canRegisterDeviceClassBloodGlucose) {
                    sensorRegistration.deviceClass
                } else {
                    null
                }

                else -> sensorRegistration.deviceClass
            },
            sensorRegistration.unitOfMeasurement,
            if (canRegisterCategoryStateClass) sensorRegistration.stateClass else null,
            if (canRegisterCategoryStateClass) sensorRegistration.entityCategory else null,
            if (canRegisterEntityDisabledState) sensorRegistration.disabled else null,
            canRegisterNullProperties,
        )

        val integrationRequest = RegisterSensorIntegrationRequest(registrationData)

        callWebhookOnUrls(
            integrationRequest,
            isValidResponse = { response ->
                // If we created sensor or it already exists
                response.isSuccessful || response.code() == 409
            },
        )
    }

    override suspend fun updateSensors(sensors: List<SensorRegistration<Any>>): Boolean {
        val integrationRequest = UpdateSensorStatesIntegrationRequest(
            sensors.map {
                SensorUpdateRequest(
                    it.uniqueId,
                    if (it.state is String) it.state.ifBlank { null } else it.state,
                    it.type,
                    it.icon,
                    it.attributes,
                )
            },
        )

        val secret = webhookSecret()
        val responses = tryOnUrls("update_sensor_states") { url ->
            integrationService.updateSensors(url, integrationRequest, secret).also {
                // Home Assistant answers for each sensor, so an empty reply didn't come from it
                if (it.isEmpty() && sensors.isNotEmpty()) throw IOException("No result for the sensors")
            }
        }
        return responses.values.none { it.success == false }
    }

    override suspend fun shouldNotifySecurityWarning(): Boolean {
        val current = System.currentTimeMillis()
        val next = localStorage.getLong("${serverId}_$PREF_SEC_WARNING_NEXT") ?: 0
        return if (current > next) {
            localStorage.putLong("${serverId}_$PREF_SEC_WARNING_NEXT", current + (86400000)) // 24 hours
            true
        } else {
            false
        }
    }

    override suspend fun shouldAskNotificationPermission(): Boolean? {
        return localStorage.getBooleanOrNull("${serverId}_$PREF_ASK_NOTIFICATION_PERMISSION")
    }

    override suspend fun setAskNotificationPermission(shouldAsk: Boolean) {
        localStorage.putBoolean("${serverId}_$PREF_ASK_NOTIFICATION_PERMISSION", shouldAsk)
    }

    private suspend fun callWebhookOnUrls(
        request: IntegrationRequest,
        isValidResponse: (response: Response<ResponseBody>) -> Boolean = { it.isSuccessful },
    ) {
        val secret = webhookSecret()
        tryOnUrls("webhook") { url ->
            val response = integrationService.callWebhook(url, request, secret)
            if (!isValidResponse(response)) {
                throw IntegrationException(
                    "Error calling webhook",
                    response.code(),
                    response.errorBody(),
                )
            }
        }
    }

    private suspend fun <T> tryOnUrls(requestName: String, action: suspend (HttpUrl) -> T): T =
        tryOnUrls(urls = connectionStateProvider().getApiUrls(), requestName = requestName, action = action)

    private suspend fun createUpdateRegistrationRequest(deviceRegistration: DeviceRegistration): RegisterDeviceRequest {
        val oldDeviceRegistration = getRegistration()
        val pushToken = deviceRegistration.pushToken ?: oldDeviceRegistration.pushToken

        val appData = mutableMapOf<String, Any>("push_websocket_channel" to deviceRegistration.pushWebsocket)
        if (!pushToken.isNullOrBlank()) {
            appData["push_url"] = PUSH_URL
            appData["push_token"] = pushToken
        }

        return RegisterDeviceRequest(
            null,
            null,
            deviceRegistration.appVersion ?: oldDeviceRegistration.appVersion,
            deviceRegistration.deviceName ?: oldDeviceRegistration.deviceName,
            manufacturer,
            model,
            null,
            osVersion,
            null,
            appData,
            null,
        )
    }

    private fun createUpdateLocation(updateLocation: UpdateLocation): UpdateLocationIntegrationRequest {
        return UpdateLocationIntegrationRequest(
            UpdateLocationRequest(
                gps = updateLocation.gps,
                gpsAccuracy = updateLocation.gpsAccuracy,
                locationName = updateLocation.locationName,
                inZones = updateLocation.inZones,
                speed = updateLocation.speed,
                altitude = updateLocation.altitude,
                course = updateLocation.course,
                verticalAccuracy = updateLocation.verticalAccuracy,
            ),
        )
    }
}

/**
 * Whether registering again updates the registration of this device, as Home Assistant has a device with
 * its id. A registration restored from a backup of another device has the id of that device instead, and
 * registering again would add this device next to it.
 */
private suspend fun WebSocketRepository.canRegisterAgain(deviceId: String): Boolean {
    val identifier = JsonArray(listOf(JsonPrimitive(MOBILE_APP_DOMAIN), JsonPrimitive(deviceId)))
    val canRegisterAgain = getDeviceRegistry()?.any { identifier in it.identifiers } == true
    if (canRegisterAgain) {
        Timber.i("Registering again to encrypt webhooks")
    } else {
        Timber.i("Not registering again to encrypt webhooks, this device isn't registered")
    }
    return canRegisterAgain
}
