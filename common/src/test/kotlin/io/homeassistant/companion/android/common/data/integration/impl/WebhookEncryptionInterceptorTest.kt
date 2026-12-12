package io.homeassistant.companion.android.common.data.integration.impl

import java.io.IOException
import kotlin.io.encoding.Base64
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

class WebhookEncryptionInterceptorTest {

    private val json = "application/json".toMediaType()
    private val secret = WebhookSecret("0f1e2d3c4b5a69788796a5b4c3d2e1f00112233445566778899aabbccddeeff0")

    private var sentBody: String? = null

    /** A client whose last interceptor plays the server: it records the request body and answers [code] and [body]. */
    private fun client(code: Int = 200, body: String = "{}") = OkHttpClient.Builder()
        .addInterceptor(WebhookEncryptionInterceptor())
        .addInterceptor { chain ->
            sentBody = chain.request().body?.let { Buffer().also(it::writeTo).readUtf8() }
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(code)
                .message("")
                .body(body.toResponseBody(json))
                .build()
        }
        .build()

    private fun webhookRequest(body: String, secret: WebhookSecret?) = Request.Builder()
        .url("http://homeassistant:8123/api/webhook/abc")
        .post(body.toRequestBody(json))
        .tag(WebhookSecret::class.java, secret)
        .build()

    private fun encrypted(content: String) = """{"encrypted":true,"encrypted_data":"${Base64.encode(WebhookSecretBox.seal(secret.key, content.encodeToByteArray()))}"}"""

    private fun String.decrypted(): String = WebhookSecretBox.open(secret.key, Base64.decode(this)).decodeToString()

    @Test
    fun `Given a request without secret when calling then it is sent and answered as is`() {
        val request = """{"type":"update_location","data":{"gps":[1.0,2.0]}}"""

        val response = client(body = """{"a":1}""").newCall(webhookRequest(request, null)).execute()

        assertEquals(request, sentBody)
        assertEquals("""{"a":1}""", response.body.string())
    }

    @Test
    fun `Given a request with data and a secret when calling then only its data is sent encrypted`() {
        client().newCall(webhookRequest("""{"type":"update_location","data":{"gps":[1.0,2.0]}}""", secret)).execute()

        val sent = Json.parseToJsonElement(sentBody!!).jsonObject
        assertEquals(setOf("type", "encrypted", "encrypted_data"), sent.keys)
        assertEquals("update_location", sent.getValue("type").jsonPrimitive.content)
        assertEquals(true, sent.getValue("encrypted").jsonPrimitive.content.toBoolean())
        assertEquals("""{"gps":[1.0,2.0]}""", sent.getValue("encrypted_data").jsonPrimitive.content.decrypted())
    }

    @Test
    fun `Given a request without data and a secret when calling then an empty object is sent encrypted`() {
        client().newCall(webhookRequest("""{"type":"get_config"}""", secret)).execute()

        val sent = Json.parseToJsonElement(sentBody!!).jsonObject
        assertEquals("get_config", sent.getValue("type").jsonPrimitive.content)
        assertEquals("{}", sent.getValue("encrypted_data").jsonPrimitive.content.decrypted())
    }

    @Test
    fun `Given an encrypted response when calling with a secret then the decrypted content is returned`() {
        val config = """{"location_name":"Home","version":"2026.12.2"}"""

        val response = client(body = encrypted(config))
            .newCall(webhookRequest("""{"type":"get_config"}""", secret)).execute()

        assertEquals("application/json", response.body.contentType()?.let { "${it.type}/${it.subtype}" })
        assertEquals(config, response.body.string())
    }

    @Test
    fun `Given a plain error response when calling with a secret then it is returned as is`() {
        val error = """{"success":false,"error":{"code":"encryption_required","message":"Encryption required"}}"""

        val response = client(code = 400, body = error)
            .newCall(webhookRequest("""{"type":"get_config"}""", secret)).execute()

        assertEquals(400, response.code)
        assertEquals(error, response.body.string())
    }

    @Test
    fun `Given an empty response when calling with a secret then it stays empty`() {
        val response = client(body = "").newCall(webhookRequest("""{"type":"get_config"}""", secret)).execute()

        assertEquals(0L, response.body.contentLength())
    }

    @Test
    fun `Given an empty object response when calling with a secret then it is returned as is`() {
        val response = client(body = "{}").newCall(webhookRequest("""{"type":"update_location"}""", secret)).execute()

        assertEquals("{}", response.body.string())
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            """{"location_name":"Home","remote_ui_url":"https://example.com"}""",
            """{"encrypted":false,"remote_ui_url":"https://example.com"}""",
            """[{"entity_id":"zone.home"}]""",
            "not json",
        ],
    )
    fun `Given an unencrypted response with content when calling with a secret then it fails with an IOException`(body: String) {
        val call = client(body = body).newCall(webhookRequest("""{"type":"get_config"}""", secret))

        assertThrows(IOException::class.java) { call.execute() }
    }

    @Test
    fun `Given a response encrypted with another key when calling then it fails with an IOException`() {
        val otherKey = WebhookSecret("ff".repeat(32)).key
        val box = Base64.encode(WebhookSecretBox.seal(otherKey, "{}".encodeToByteArray()))

        val call = client(body = """{"encrypted":true,"encrypted_data":"$box"}""")
            .newCall(webhookRequest("""{"type":"get_config"}""", secret))

        assertThrows(IOException::class.java) { call.execute() }
    }

    @Test
    fun `Given a request with a null data and a secret when calling then an empty object is sent encrypted`() {
        client().newCall(webhookRequest("""{"type":"get_zones","data":null}""", secret)).execute()

        val sent = Json.parseToJsonElement(sentBody!!) as JsonObject
        assertNull(sent["data"])
        assertEquals("{}", sent.getValue("encrypted_data").jsonPrimitive.content.decrypted())
    }
}
