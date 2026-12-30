package io.homeassistant.companion.android.common.data.integration

import okhttp3.ResponseBody
import retrofit2.HttpException
import retrofit2.Response

open class IntegrationException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * The server answered with the HTTP error [httpCode].
 */
class IntegrationHttpException(message: String, val httpCode: Int, cause: Throwable? = null) :
    IntegrationException("$message, httpCode: $httpCode", cause) {

    internal constructor(message: String, response: Response<*>) :
        this(message.withErrorBody(response.errorBody()), response.code())

    internal constructor(message: String, cause: HttpException) :
        this(message.withErrorBody(cause.response()?.errorBody()), cause.code(), cause)
}

private fun String.withErrorBody(errorBody: ResponseBody?): String = "$this, errorBody: ${errorBody?.string()}"

class NoUrlAvailableException :
    IntegrationException("No URL available at the moment, check networks and URL configuration")
