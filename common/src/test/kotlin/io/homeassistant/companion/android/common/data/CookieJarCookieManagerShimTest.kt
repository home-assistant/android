package io.homeassistant.companion.android.common.data

import android.webkit.CookieManager
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import io.mockk.verify
import okhttp3.Cookie
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

class CookieJarCookieManagerShimTest {

    private val cookieManager: CookieManager = mockk(relaxed = true)
    private val cookieUrl = "https://ha.example.com/api/".toHttpUrl()
    private val cookieJar = CookieJarCookieManagerShim()

    @BeforeEach
    fun setUp() {
        mockkStatic(CookieManager::class)
        every { CookieManager.getInstance() } returns cookieManager
    }

    @AfterEach
    fun tearDown() {
        unmockkStatic(CookieManager::class)
    }

    @Test
    fun `Given cookies in CookieManager when loading for request then parses them`() {
        every { cookieManager.getCookie(cookieUrl.toString()) } returns "session=abc; theme=dark"

        assertEquals(
            listOf(
                Cookie.parse(cookieUrl, "session=abc"),
                Cookie.parse(cookieUrl, "theme=dark"),
            ),
            cookieJar.loadForRequest(cookieUrl),
        )
    }

    @Test
    fun `Given response cookies when saving then updates and flushes CookieManager`() {
        val cookie = Cookie.Builder()
            .name("session")
            .value("abc")
            .domain("ha.example.com")
            .path("/")
            .build()

        cookieJar.saveFromResponse(cookieUrl, listOf(cookie))

        verify { cookieManager.setCookie(cookieUrl.toString(), cookie.toString(), null) }
        verify { cookieManager.flush() }
    }
}
