package io.homeassistant.companion.android.common.data.integration.impl

import androidx.annotation.VisibleForTesting
import java.security.MessageDigest
import java.security.SecureRandom
import org.bouncycastle.crypto.engines.XSalsa20Engine
import org.bouncycastle.crypto.macs.Poly1305
import org.bouncycastle.crypto.params.KeyParameter
import org.bouncycastle.crypto.params.ParametersWithIV

// The sizes of libsodium's crypto_secretbox, in bytes
private const val KEY_SIZE = 32
private const val NONCE_SIZE = 24
private const val MAC_SIZE = 16

/**
 * The key of a registration that encrypts its webhooks: the `secret` returned by Home Assistant
 * when the app registered with `supports_encryption`.
 *
 * Webhook calls carry it as their Retrofit tag, so that [WebhookEncryptionInterceptor] encrypts them.
 *
 * @param secret the secret, 64 hexadecimal characters
 */
class WebhookSecret(secret: String) {
    internal val key: ByteArray = secret.hexToByteArray()

    init {
        require(key.size == KEY_SIZE) { "A webhook secret is $KEY_SIZE bytes" }
    }

    override fun toString(): String = "WebhookSecret(redacted)"
}

/**
 * The secret-key authenticated encryption of libsodium, `crypto_secretbox` (XSalsa20 with Poly1305),
 * that Home Assistant uses for webhooks.
 *
 * A box is the nonce followed by the MAC and the encrypted message, like the output of libsodium's
 * `crypto_secretbox_easy` with its nonce in front.
 */
internal object WebhookSecretBox {
    private val random = SecureRandom()

    /** Encrypts [message] with [key] and a random nonce. */
    fun seal(key: ByteArray, message: ByteArray): ByteArray =
        seal(key, message, ByteArray(NONCE_SIZE).also(random::nextBytes))

    @VisibleForTesting
    internal fun seal(key: ByteArray, message: ByteArray, nonce: ByteArray): ByteArray {
        val (stream, macKey) = startStream(key, nonce)
        val encrypted = ByteArray(message.size)
        stream.processBytes(message, 0, message.size, encrypted, 0)
        return nonce + mac(macKey, encrypted) + encrypted
    }

    /**
     * Decrypts [box] with [key].
     *
     * @throws IllegalArgumentException if the box was not made with [key] or was altered
     */
    fun open(key: ByteArray, box: ByteArray): ByteArray {
        require(box.size >= NONCE_SIZE + MAC_SIZE) { "Box too short" }
        val nonce = box.copyOfRange(0, NONCE_SIZE)
        val mac = box.copyOfRange(NONCE_SIZE, NONCE_SIZE + MAC_SIZE)
        val encrypted = box.copyOfRange(NONCE_SIZE + MAC_SIZE, box.size)
        val (stream, macKey) = startStream(key, nonce)
        require(MessageDigest.isEqual(mac, mac(macKey, encrypted))) { "Box not authenticated by this key" }
        val message = ByteArray(encrypted.size)
        stream.processBytes(encrypted, 0, encrypted.size, message, 0)
        return message
    }

    /**
     * Starts the XSalsa20 stream of [key] and [nonce]. Its first [KEY_SIZE] bytes are the one-time
     * Poly1305 key, returned with the stream; the stream continues where the message is encrypted.
     */
    private fun startStream(key: ByteArray, nonce: ByteArray): Pair<XSalsa20Engine, ByteArray> {
        val stream = XSalsa20Engine()
        stream.init(true, ParametersWithIV(KeyParameter(key), nonce))
        val macKey = ByteArray(KEY_SIZE)
        stream.processBytes(ByteArray(KEY_SIZE), 0, KEY_SIZE, macKey, 0)
        return stream to macKey
    }

    private fun mac(macKey: ByteArray, data: ByteArray): ByteArray {
        val poly1305 = Poly1305()
        poly1305.init(KeyParameter(macKey))
        poly1305.update(data, 0, data.size)
        return ByteArray(MAC_SIZE).also { poly1305.doFinal(it, 0) }
    }
}
