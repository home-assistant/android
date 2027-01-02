package io.homeassistant.companion.android.frontend.error

import io.homeassistant.companion.android.common.R as commonR
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class ErrorActionsTest {

    private fun actionsFor(error: FrontendConnectionError) = errorActions(error)

    private val tlsNotFound = FrontendConnectionError.TlsCertNotFound(null, "t")
    private val tlsExpired = FrontendConnectionError.TlsCertExpired(null, "t")
    private val authRevoked = FrontendConnectionError.AuthRevoked(commonR.string.error_auth_revoked, null, "t")
    private val ssl = FrontendConnectionError.SslError(commonR.string.webview_error_SSL_UNTRUSTED, null, "t")
    private val externalBusTimeout = FrontendConnectionError.ExternalBusTimeout
    private val timeout = FrontendConnectionError.Timeout(null, "t")
    private val unreachable = FrontendConnectionError.Unreachable(commonR.string.webview_error_HOST_LOOKUP, null, "t")
    private val unknown = FrontendConnectionError.Unknown(null, "t")
    private val webViewCreation = FrontendConnectionError.Unrecoverable.WebViewCreationError(RuntimeException("boom"))

    @Test
    fun `Given TlsCertNotFound when building actions then install-cert primary then retry remove settings`() {
        assertEquals(
            listOf(
                ErrorAction(commonR.string.error_action_install_certificate, ErrorAction.Style.Primary, ErrorActionIntent.OpenSecuritySettings),
                ErrorAction(commonR.string.refresh, ErrorAction.Style.Secondary, ErrorActionIntent.Refresh),
                ErrorAction(commonR.string.error_action_remove_server, ErrorAction.Style.Secondary, ErrorActionIntent.RemoveServerAndRelaunch),
                ErrorAction(commonR.string.open_settings, ErrorAction.Style.Secondary, ErrorActionIntent.GoToSettings),
            ),
            actionsFor(tlsNotFound),
        )
    }

    @Test
    fun `Given SessionRevoked when building actions then log-in-again primary then remove settings`() {
        assertEquals(
            listOf(
                ErrorAction(commonR.string.error_action_log_in_again, ErrorAction.Style.Primary, ErrorActionIntent.LogInAgain),
                ErrorAction(commonR.string.error_action_remove_server, ErrorAction.Style.Secondary, ErrorActionIntent.RemoveServerAndRelaunch),
                ErrorAction(commonR.string.open_settings, ErrorAction.Style.Secondary, ErrorActionIntent.GoToSettings),
            ),
            actionsFor(FrontendConnectionError.SessionRevoked(null, "t")),
        )
    }

    @Test
    fun `Given AuthRevoked when building actions then remove-server primary then settings`() {
        assertEquals(
            listOf(ErrorActionIntent.RemoveServerAndRelaunch, ErrorActionIntent.GoToSettings),
            actionsFor(authRevoked).map { it.intent },
        )
    }

    @Test
    fun `Given TlsCertExpired when building actions then install-cert primary then clear retry settings`() {
        assertEquals(
            listOf(
                ErrorAction(commonR.string.error_action_install_certificate, ErrorAction.Style.Primary, ErrorActionIntent.OpenSecuritySettings),
                ErrorAction(commonR.string.error_action_clear_credentials, ErrorAction.Style.Secondary, ErrorActionIntent.ClearKeychainAndRelaunch),
                ErrorAction(commonR.string.refresh, ErrorAction.Style.Secondary, ErrorActionIntent.Refresh),
                ErrorAction(commonR.string.open_settings, ErrorAction.Style.Secondary, ErrorActionIntent.GoToSettings),
            ),
            actionsFor(tlsExpired),
        )
    }

    @Test
    fun `Given errors that can clear on their own when building actions then auto refresh primary then settings`() {
        listOf(timeout, unknown, unreachable).forEach { error ->
            assertEquals(
                listOf(
                    ErrorAction(
                        commonR.string.refresh,
                        ErrorAction.Style.Primary,
                        ErrorActionIntent.RefreshWhenReachable,
                        autoTriggerAfter = AUTO_REFRESH_DELAY,
                    ),
                    ErrorAction(commonR.string.open_settings, ErrorAction.Style.Secondary, ErrorActionIntent.GoToSettings),
                ),
                actionsFor(error),
                "Unexpected actions for $error",
            )
        }
    }

    @Test
    fun `Given errors needing user action when building actions then nothing triggers automatically`() {
        listOf(tlsNotFound, tlsExpired, authRevoked, ssl, externalBusTimeout, webViewCreation).forEach { error ->
            assertEquals(emptyList<ErrorAction>(), actionsFor(error).filter { it.autoTriggerAfter != null }, "For $error")
        }
    }

    @Test
    fun `Given SslError when building actions then settings primary only`() {
        assertEquals(
            listOf(ErrorAction(commonR.string.open_settings, ErrorAction.Style.Primary, ErrorActionIntent.GoToSettings)),
            actionsFor(ssl),
        )
    }

    @Test
    fun `Given WebViewCreationError when building actions then update-webview primary then settings`() {
        assertEquals(
            listOf(
                ErrorAction(commonR.string.error_action_update_webview, ErrorAction.Style.Primary, ErrorActionIntent.UpdateWebView),
                ErrorAction(commonR.string.open_settings, ErrorAction.Style.Secondary, ErrorActionIntent.GoToSettings),
            ),
            actionsFor(webViewCreation),
        )
    }

    @Test
    fun `Given ExternalBusTimeout when building actions then refresh settings and wait`() {
        assertEquals(
            listOf(
                ErrorActionIntent.Refresh,
                ErrorActionIntent.GoToSettings,
                ErrorActionIntent.Wait,
            ),
            actionsFor(externalBusTimeout).map { it.intent },
        )
    }

    @Test
    fun `Given an auto triggering action when retrying then it is disabled and labeled as retrying`() {
        assertEquals(
            listOf(
                ErrorAction(
                    commonR.string.error_action_retrying,
                    ErrorAction.Style.Primary,
                    ErrorActionIntent.RefreshWhenReachable,
                    enabled = false,
                ),
                ErrorAction(commonR.string.open_settings, ErrorAction.Style.Secondary, ErrorActionIntent.GoToSettings),
            ),
            actionsFor(unreachable).whileRetrying(),
        )
    }
}
