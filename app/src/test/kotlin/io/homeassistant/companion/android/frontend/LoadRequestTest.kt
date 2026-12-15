package io.homeassistant.companion.android.frontend

import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Test

class LoadRequestTest {

    @Test
    fun `Given two requests for the same URL when compared then they are not equal`() {
        val url = "https://example.com"

        assertNotEquals(LoadRequest.Frontend(url), LoadRequest.Frontend(url))
    }
}
