package io.homeassistant.companion.android.common.data.authentication.impl

import io.homeassistant.companion.android.common.data.HomeAssistantVersion
import io.homeassistant.companion.android.common.data.authentication.impl.AuthenticationService.Companion.SEGMENT_AUTH_REVOKE
import io.homeassistant.companion.android.common.data.authentication.impl.AuthenticationService.Companion.SEGMENT_AUTH_TOKEN
import io.homeassistant.companion.android.common.data.authentication.impl.entities.Token
import okhttp3.HttpUrl
import retrofit2.Response
import retrofit2.http.Field
import retrofit2.http.FormUrlEncoded
import retrofit2.http.POST
import retrofit2.http.Url

/** The first server version with the dedicated revoke endpoint. */
private val REVOKE_ENDPOINT_MIN_VERSION = HomeAssistantVersion(2022, 9, 0)

interface AuthenticationService {

    companion object {
        const val CLIENT_ID = "https://home-assistant.io/android"
        const val GRANT_TYPE_CODE = "authorization_code"
        const val GRANT_TYPE_REFRESH = "refresh_token"
        const val REVOKE_ACTION = "revoke"

        const val SEGMENT_AUTH_TOKEN = "auth/token"
        const val SEGMENT_AUTH_REVOKE = "auth/revoke"
    }

    @FormUrlEncoded
    @POST
    suspend fun getToken(
        @Url url: HttpUrl,
        @Field("grant_type") grandType: String,
        @Field("code") code: String,
        @Field("client_id") clientId: String,
    ): Token

    @FormUrlEncoded
    @POST
    suspend fun refreshToken(
        @Url url: HttpUrl,
        @Field("grant_type") grandType: String,
        @Field("refresh_token") refreshToken: String,
        @Field("client_id") clientId: String,
    ): Response<Token>

    @FormUrlEncoded
    @POST
    suspend fun revokeToken(@Url url: HttpUrl, @Field("token") refreshToken: String)

    @FormUrlEncoded
    @POST
    suspend fun revokeTokenLegacy(
        @Url url: HttpUrl,
        @Field("token") refreshToken: String,
        @Field("action") action: String,
    )
}

/**
 * Revokes [refreshToken] on the server at [baseUrl], through the endpoint that [serverVersion]
 * supports. An unknown version uses the older one.
 */
internal suspend fun AuthenticationService.revokeRefreshToken(
    baseUrl: HttpUrl,
    refreshToken: String,
    serverVersion: HomeAssistantVersion?,
) {
    if (serverVersion?.isAtLeast(REVOKE_ENDPOINT_MIN_VERSION) == true) {
        revokeToken(baseUrl.newBuilder().addPathSegments(SEGMENT_AUTH_REVOKE).build(), refreshToken)
    } else {
        revokeTokenLegacy(
            baseUrl.newBuilder().addPathSegments(SEGMENT_AUTH_TOKEN).build(),
            refreshToken,
            AuthenticationService.REVOKE_ACTION,
        )
    }
}
