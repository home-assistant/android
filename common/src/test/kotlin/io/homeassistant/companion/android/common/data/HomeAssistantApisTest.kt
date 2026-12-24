package io.homeassistant.companion.android.common.data

import android.content.Context
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import okhttp3.logging.HttpLoggingInterceptor
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class HomeAssistantApisTest {
    @Test
    fun `Given the download client when following redirects then only same scheme redirects are allowed`() = runTest {
        val context = mockk<Context>(relaxed = true)
        val apis = HomeAssistantApis(mockk(relaxed = true), context, emptySet())

        val client = apis.getDownloadClient()

        assertTrue(client.followRedirects)
        assertFalse(client.followSslRedirects)
        assertEquals(0, client.callTimeoutMillis)
        assertTrue(client.interceptors.none { it is HttpLoggingInterceptor })
    }
}
