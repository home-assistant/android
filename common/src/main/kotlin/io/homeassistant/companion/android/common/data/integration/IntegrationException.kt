package io.homeassistant.companion.android.common.data.integration

import okhttp3.ResponseBody

open class IntegrationException : Exception {
    val httpCode: Int?

    constructor() : super() {
        httpCode = null
    }

    constructor(message: String) : super(message) {
        httpCode = null
    }

    constructor(cause: Throwable) : super(cause) {
        httpCode = null
    }

    constructor(message: String, cause: Throwable) : super(message, cause) {
        httpCode = null
    }

    constructor(
        message: String,
        httpCode: Int,
        errorBody: ResponseBody?,
        cause: Throwable? = null,
    ) : super("$message, httpCode: $httpCode, errorBody: ${errorBody?.string()}", cause) {
        this.httpCode = httpCode
    }
}

class NoUrlAvailableException :
    IntegrationException("No URL available at the moment, check networks and URL configuration")
