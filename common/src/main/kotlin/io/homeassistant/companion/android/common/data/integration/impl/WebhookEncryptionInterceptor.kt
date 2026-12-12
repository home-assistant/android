package io.homeassistant.companion.android.common.data.integration.impl

import io.homeassistant.companion.android.common.util.kotlinJsonMapper
import java.io.IOException
import kotlin.io.encoding.Base64
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import okhttp3.Interceptor
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer

private const val KEY_TYPE = "type"
private const val KEY_DATA = "data"
private const val KEY_ENCRYPTED = "encrypted"
private const val KEY_ENCRYPTED_DATA = "encrypted_data"

/**
 * Encrypts the webhook requests of registrations that use encryption, and decrypts their responses.
 *
 * Only requests tagged with a [WebhookSecret] are changed. Their body `{"type": ..., "data": ...}` is
 * sent as `{"type": ..., "encrypted": true, "encrypted_data": ...}`, `data` being encrypted as an
 * empty object when there is none. A response with `"encrypted": true` is replaced by its
 * decrypted content, so callers parse it as usual. Home Assistant doesn't encrypt errors, empty
 * bodies and empty objects, so these are returned as they are. Any other unencrypted response
 * fails, as anyone relaying the call, like a cloudhook, could have written it.
 *
 * See https://developers.home-assistant.io/docs/api/native-app-integration/sending-data
 */
internal class WebhookEncryptionInterceptor : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val secret = request.tag(WebhookSecret::class.java)
        val body = request.body
        if (secret == null || body == null) return chain.proceed(request)

        // OkHttp only expects IOExceptions from interceptors
        val encryptedBody = try {
            encrypt(body, secret)
        } catch (e: IllegalArgumentException) {
            throw IOException("Unable to encrypt the webhook request", e)
        }
        val response = chain.proceed(request.newBuilder().method(request.method, encryptedBody).build())
        return try {
            decrypt(response, secret)
        } catch (e: IllegalArgumentException) {
            response.close()
            throw IOException("Unable to decrypt the webhook response", e)
        }
    }

    private fun encrypt(body: RequestBody, secret: WebhookSecret): RequestBody {
        val plain = Buffer().also(body::writeTo).readUtf8()
        val json = kotlinJsonMapper.parseToJsonElement(plain) as? JsonObject
            ?: throw IllegalArgumentException("Webhook request is not a JSON object")
        val data = json[KEY_DATA]?.takeUnless { it is JsonNull } ?: JsonObject(emptyMap())
        val encrypted = WebhookSecretBox.seal(secret.key, data.toString().encodeToByteArray())
        return buildJsonObject {
            json[KEY_TYPE]?.let { put(KEY_TYPE, it) }
            put(KEY_ENCRYPTED, true)
            put(KEY_ENCRYPTED_DATA, Base64.encode(encrypted))
        }.toString().toRequestBody(body.contentType())
    }

    private fun decrypt(response: Response, secret: WebhookSecret): Response {
        if (!response.isSuccessful) return response
        val contentType = response.body.contentType()
        val body = response.body.bytes()
        val json = try {
            kotlinJsonMapper.parseToJsonElement(body.decodeToString()) as? JsonObject
        } catch (_: SerializationException) {
            null
        }
        val encryptedData = json?.let(::encryptedDataOf)
        val content = when {
            encryptedData != null -> WebhookSecretBox.open(secret.key, Base64.decode(encryptedData))
            body.decodeToString().isBlank() || json?.isEmpty() == true -> body
            else -> throw IllegalArgumentException("Unencrypted webhook response")
        }
        return response.newBuilder().body(content.toResponseBody(contentType)).build()
    }

    /** @return the `encrypted_data` of an encrypted response, or `null` for any other one */
    private fun encryptedDataOf(json: JsonObject): String? =
        json.takeIf { (it[KEY_ENCRYPTED] as? JsonPrimitive)?.booleanOrNull == true }?.let {
            (it[KEY_ENCRYPTED_DATA] as? JsonPrimitive)?.contentOrNull
                ?: throw IllegalArgumentException("Encrypted webhook response without data")
        }
}
