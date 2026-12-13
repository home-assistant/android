package io.homeassistant.companion.android.common.data.authentication

import okhttp3.ResponseBody

class AuthorizationException : Exception {
    val httpCode: Int?

    constructor() : super() {
        httpCode = null
    }

    constructor(
        message: String,
        httpCode: Int,
        errorBody: ResponseBody?,
    ) : super("$message, httpCode: $httpCode, errorBody: ${errorBody?.string()}") {
        this.httpCode = httpCode
    }

    constructor(message: String, cause: Throwable) : super(message, cause) {
        httpCode = null
    }
}
