package io.homeassistant.companion.android.common.data.integration.impl

import io.homeassistant.companion.android.common.data.integration.impl.entities.CheckRateLimits
import io.homeassistant.companion.android.common.data.integration.impl.entities.EntityResponse
import io.homeassistant.companion.android.common.data.integration.impl.entities.IntegrationRequest
import io.homeassistant.companion.android.common.data.integration.impl.entities.RateLimitRequest
import io.homeassistant.companion.android.common.data.integration.impl.entities.RegisterDeviceRequest
import io.homeassistant.companion.android.common.data.integration.impl.entities.RegisterDeviceResponse
import io.homeassistant.companion.android.common.data.integration.impl.entities.UpdateSensorResponse
import io.homeassistant.companion.android.common.data.websocket.impl.entities.GetConfigResponse
import kotlinx.serialization.json.JsonObject
import okhttp3.HttpUrl
import okhttp3.ResponseBody
import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.Header
import retrofit2.http.POST
import retrofit2.http.Tag
import retrofit2.http.Url

interface IntegrationService {

    @POST
    suspend fun registerDevice(
        @Url url: HttpUrl,
        @Header("Authorization") auth: String,
        @Body request: RegisterDeviceRequest,
    ): RegisterDeviceResponse

    @GET
    suspend fun getState(@Url url: HttpUrl, @Header("Authorization") auth: String): EntityResponse

    @GET
    suspend fun getStates(@Url url: HttpUrl, @Header("Authorization") auth: String): List<EntityResponse>

    // The webhook calls take the secret of a registration that encrypts its webhooks, null otherwise

    @POST
    suspend fun callWebhook(
        @Url url: HttpUrl,
        @Body request: IntegrationRequest,
        @Tag secret: WebhookSecret?,
    ): Response<ResponseBody>

    @POST
    suspend fun getTemplate(
        @Url url: HttpUrl,
        @Body request: IntegrationRequest,
        @Tag secret: WebhookSecret?,
    ): JsonObject

    @POST
    suspend fun getZones(
        @Url url: HttpUrl,
        @Body request: IntegrationRequest,
        @Tag secret: WebhookSecret?,
    ): List<EntityResponse>

    @POST
    suspend fun getConfig(
        @Url url: HttpUrl,
        @Body request: IntegrationRequest,
        @Tag secret: WebhookSecret?,
    ): GetConfigResponse

    @POST
    suspend fun getRateLimit(@Url url: String, @Body request: RateLimitRequest): CheckRateLimits

    @POST
    suspend fun updateSensors(
        @Url url: HttpUrl,
        @Body request: IntegrationRequest,
        @Tag secret: WebhookSecret?,
    ): Map<String, UpdateSensorResponse>
}
