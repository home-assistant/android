package io.homeassistant.companion.android.common.util

import java.util.concurrent.TimeUnit
import kotlin.time.Duration.Companion.minutes
import okhttp3.OkHttpClient
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class ExoPlayerExtTest {

    @Test
    fun `Given a base client when applying media timeouts then connect and read use the timeout and call timeout is disabled`() {
        val baseClient = OkHttpClient.Builder()
            .callTimeout(30, TimeUnit.SECONDS)
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .build()

        val mediaClient = baseClient.withMediaTimeouts(5.minutes)

        assertEquals(5.minutes.inWholeMilliseconds.toInt(), mediaClient.connectTimeoutMillis)
        assertEquals(5.minutes.inWholeMilliseconds.toInt(), mediaClient.readTimeoutMillis)
        assertEquals(0, mediaClient.callTimeoutMillis)
        // The shared client must be left untouched.
        assertEquals(10_000, baseClient.connectTimeoutMillis)
        assertEquals(30_000, baseClient.callTimeoutMillis)
    }
}
