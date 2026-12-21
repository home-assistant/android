package io.homeassistant.companion.android.common.data.integration.impl

import kotlin.io.encoding.Base64
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource

class WebhookSecretBoxTest {

    companion object {
        private const val SECRET = "0f1e2d3c4b5a69788796a5b4c3d2e1f00112233445566778899aabbccddeeff0"
        private val NONCE = ByteArray(24) { it.toByte() }

        /**
         * Boxes made by PyNaCl, the library Home Assistant uses, with [SECRET] and [NONCE]:
         * `SecretBox(SECRET, encoder=HexEncoder).encrypt(message, NONCE, encoder=Base64Encoder)`.
         */
        @JvmStatic
        fun pyNaClBoxes() = listOf(
            arrayOf("", "AAECAwQFBgcICQoLDA0ODxAREhMUFRYXv4Dm0bpVhN7z1707ATbp7g=="),
            arrayOf("{}", "AAECAwQFBgcICQoLDA0ODxAREhMUFRYX1hX1dWJyUR+1R7Fcku/G/EZE"),
            arrayOf(
                """{"gps":[-34.9285,138.6007],"gps_accuracy":12,"battery":87}""",
                "AAECAwQFBgcICQoLDA0ODxAREhMUFRYXn2oATsBB2YvRpvnevHpFrUYbxcjlQgKb91Zsf6uonOD3/NvIZ22PLq1AJIe++p+hCIJNnIZyZC4UzNqqa8MtjW9GZSvBRRxcC5o=",
            ),
            arrayOf(
                """{"template":{"template":"${"{{ states('sensor.x') }}".repeat(8)}","variables":{}}}""",
                "AAECAwQFBgcICQoLDA0ODxAREhMUFRYXk+tudiwwJPSjWWKLYmsG80Yb1t37EFShrgB6a+m40LC2vYSRPT6dJLhmc4Wq/o2KDJIGzod2aSRZhMXgYMhvkWZJe3nLE0cQWZS+V9ByRT9nlgnhAsAoyTCkNkjlshQbgUbwM2n+i/xkb/VWGzFCYYzMwNm9HUSVjxXwywyjcvMglu2XBS0noFrvfkDPlyoA2XfdJkEcOE5QBa7kavt//1AVO1Jl0aH5AZu3aWSaFGB2Cru7oYlIVoI/NrJJbWISAPeebiDTCDahew0w/azxkj9bJMmq/3B/GVr909SC2V++h6/nw5rw66O0gk5DXEfEdUrQylZWcPv+pA4=",
            ),
        )
    }

    private val key = WebhookSecret(SECRET).key

    @ParameterizedTest
    @MethodSource("pyNaClBoxes")
    fun `Given a message and a nonce when sealing then the box is the one made by PyNaCl`(message: String, box: String) {
        val sealed = WebhookSecretBox.seal(key, message.encodeToByteArray(), NONCE)

        assertEquals(box, Base64.encode(sealed))
    }

    @ParameterizedTest
    @MethodSource("pyNaClBoxes")
    fun `Given a box made by PyNaCl when opening then it returns the message`(message: String, box: String) {
        val opened = WebhookSecretBox.open(key, Base64.decode(box))

        assertEquals(message, opened.decodeToString())
    }

    @Test
    fun `Given a message when sealing twice then the nonces differ and both boxes open`() {
        val message = "hello".encodeToByteArray()

        val first = WebhookSecretBox.seal(key, message)
        val second = WebhookSecretBox.seal(key, message)

        assertFalse(first.copyOfRange(0, 24).contentEquals(second.copyOfRange(0, 24)))
        assertArrayEquals(message, WebhookSecretBox.open(key, first))
        assertArrayEquals(message, WebhookSecretBox.open(key, second))
    }

    @Test
    fun `Given an altered box when opening then it throws`() {
        val box = WebhookSecretBox.seal(key, "hello".encodeToByteArray())
        box[box.size - 1] = (box[box.size - 1].toInt() xor 1).toByte()

        assertThrows(IllegalArgumentException::class.java) { WebhookSecretBox.open(key, box) }
    }

    @Test
    fun `Given another key when opening then it throws`() {
        val box = WebhookSecretBox.seal(key, "hello".encodeToByteArray())
        val otherKey = WebhookSecret("ff".repeat(32)).key

        assertThrows(IllegalArgumentException::class.java) { WebhookSecretBox.open(otherKey, box) }
    }

    @Test
    fun `Given a box shorter than a nonce and a MAC when opening then it throws`() {
        assertThrows(IllegalArgumentException::class.java) { WebhookSecretBox.open(key, ByteArray(39)) }
    }

    @Test
    fun `Given a secret that is not 32 bytes of hex when creating a WebhookSecret then it throws`() {
        assertThrows(IllegalArgumentException::class.java) { WebhookSecret("00".repeat(31)) }
        assertThrows(IllegalArgumentException::class.java) { WebhookSecret("not hex") }
    }

    @Test
    fun `Given a WebhookSecret when printing it then the secret is not shown`() {
        assertEquals("WebhookSecret(redacted)", WebhookSecret(SECRET).toString())
    }
}
