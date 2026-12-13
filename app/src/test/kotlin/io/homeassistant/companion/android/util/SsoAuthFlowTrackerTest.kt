package io.homeassistant.companion.android.util

import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class SsoAuthFlowTrackerTest {

    private lateinit var tracker: SsoAuthFlowTracker
    private val serverOrigin = "https://ha.example.com:8123".toHttpUrl()

    @Before
    fun setUp() {
        tracker = SsoAuthFlowTracker()
    }

    @Test
    fun `shouldAllowNavigation allows same-host navigation and resets tracker`() {
        tracker.registerTrackedOrigin("https://auth.example.com")
        assertTrue(tracker.isTrackedAuthUrl("https://auth.example.com/login"))

        val allowed = tracker.shouldAllowNavigation(
            uriString = "https://ha.example.com:8123/auth/authorize",
            isForMainFrame = true,
            isRedirect = false,
            serverOrigin = serverOrigin,
            isServerOriginMatch = true,
        )

        assertTrue(allowed)
        assertFalse(tracker.isTrackedAuthUrl("https://auth.example.com/login"))
    }

    @Test
    fun `shouldAllowNavigation allows main-frame redirect to cross-host auth portal`() {
        val allowed = tracker.shouldAllowNavigation(
            uriString = "https://auth.example.com/login?rd=https%3A%2F%2Fha.example.com",
            isForMainFrame = true,
            isRedirect = true,
            serverOrigin = serverOrigin,
            isServerOriginMatch = false,
        )

        assertTrue(allowed)
        assertTrue(tracker.isTrackedAuthUrl("https://auth.example.com/login"))
    }

    @Test
    fun `shouldAllowNavigation allows non-redirect subpage loads on tracked auth portal`() {
        tracker.registerTrackedOrigin("https://auth.example.com/login")

        val allowed = tracker.shouldAllowNavigation(
            uriString = "https://auth.example.com/2fa/verify",
            isForMainFrame = true,
            isRedirect = false,
            serverOrigin = serverOrigin,
            isServerOriginMatch = false,
        )

        assertTrue(allowed)
    }

    @Test
    fun `shouldAllowNavigation rejects untracked external links on auth portal`() {
        tracker.registerTrackedOrigin("https://auth.example.com/login")

        val allowed = tracker.shouldAllowNavigation(
            uriString = "https://help.authelia.com/docs",
            isForMainFrame = true,
            isRedirect = false,
            serverOrigin = serverOrigin,
            isServerOriginMatch = false,
        )

        assertFalse(allowed)
    }

    @Test
    fun `shouldAllowNavigation blocks https to http downgrade`() {
        val allowed = tracker.shouldAllowNavigation(
            uriString = "http://auth.example.com/login",
            isForMainFrame = true,
            isRedirect = true,
            serverOrigin = serverOrigin,
            isServerOriginMatch = false,
        )

        assertFalse(allowed)
    }

    @Test
    fun `isHttpsDowngrade identifies plaintext redirects from secure servers`() {
        assertTrue(tracker.isHttpsDowngrade("http://auth.example.com/login", serverOrigin))
        assertFalse(tracker.isHttpsDowngrade("https://auth.example.com/login", serverOrigin))
        assertFalse(tracker.isHttpsDowngrade("http://ha.example.com/login", "http://ha.example.com".toHttpUrl()))
        assertFalse(tracker.isHttpsDowngrade("not a URL", serverOrigin))
    }
}
