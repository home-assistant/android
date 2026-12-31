package io.homeassistant.companion.android.frontend.error

import androidx.annotation.StringRes
import io.homeassistant.companion.android.common.R as commonR
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** Delay before the error screen tries to refresh the connection on its own. */
internal val AUTO_REFRESH_DELAY = 10.seconds

/**
 * A single button shown on the connection-error screen.
 *
 * @property labelRes The button label.
 * @property style How prominently to render the button.
 * @property intent What happens when the button is tapped.
 * @property enabled Whether the button can be tapped.
 * @property autoTriggerAfter When set, the button counts down this delay and then triggers on
 *   its own.
 */
data class ErrorAction(
    @param:StringRes val labelRes: Int,
    val style: Style,
    val intent: ErrorActionIntent,
    val enabled: Boolean = true,
    val autoTriggerAfter: Duration? = null,
) {
    enum class Style { Primary, Secondary }
}

/**
 * The actions to show while an automatic trigger is in progress: the triggering button is
 * disabled and labeled as retrying, the others stay available.
 */
fun List<ErrorAction>.whileRetrying(): List<ErrorAction> = map { action ->
    if (action.autoTriggerAfter == null) {
        action
    } else {
        action.copy(labelRes = commonR.string.error_action_retrying, enabled = false, autoTriggerAfter = null)
    }
}

/**
 * Maps a [FrontendConnectionError] to the ordered list of actions the error screen should offer.
 *
 * The first action is the recommended recovery action; the rest are secondary. "Go to Settings"
 * is always offered as the universal escape hatch.
 */
fun errorActions(error: FrontendConnectionError): List<ErrorAction> {
    val settings = ErrorAction(
        labelRes = commonR.string.open_settings,
        style = ErrorAction.Style.Secondary,
        intent = ErrorActionIntent.GoToSettings,
    )

    return when (error) {
        is FrontendConnectionError.TlsCertNotFound -> listOf(
            installCertificate(),
            refresh(ErrorAction.Style.Secondary),
            removeServer(style = ErrorAction.Style.Secondary),
            settings,
        )

        is FrontendConnectionError.TlsCertExpired -> listOf(
            installCertificate(),
            ErrorAction(
                labelRes = commonR.string.error_action_clear_credentials,
                style = ErrorAction.Style.Secondary,
                intent = ErrorActionIntent.ClearKeychainAndRelaunch,
            ),
            refresh(ErrorAction.Style.Secondary),
            settings,
        )

        is FrontendConnectionError.SessionRevoked -> listOf(
            ErrorAction(
                labelRes = commonR.string.error_action_log_in_again,
                style = ErrorAction.Style.Primary,
                intent = ErrorActionIntent.LogInAgain,
            ),
            removeServer(style = ErrorAction.Style.Secondary),
            settings,
        )

        is FrontendConnectionError.AuthRevoked -> listOf(removeServer(), settings)

        is FrontendConnectionError.Unrecoverable.WebViewCreationError -> listOf(
            ErrorAction(
                labelRes = commonR.string.error_action_update_webview,
                style = ErrorAction.Style.Primary,
                intent = ErrorActionIntent.UpdateWebView,
            ),
            settings,
        )

        is FrontendConnectionError.SslError,
        is FrontendConnectionError.Unrecoverable,
        -> listOf(settings.copy(style = ErrorAction.Style.Primary))

        is FrontendConnectionError.ExternalBusTimeout -> listOf(
            refresh(),
            settings,
            ErrorAction(
                labelRes = commonR.string.wait,
                style = ErrorAction.Style.Secondary,
                intent = ErrorActionIntent.Wait,
            ),
        )

        // Same layout for every error that refreshes on its own, since consecutive attempts can
        // fail with different ones and the buttons must not move between them.
        is FrontendConnectionError.Timeout,
        is FrontendConnectionError.Unknown,
        is FrontendConnectionError.Unreachable,
        -> listOf(autoRefresh(), settings)
    }
}

/**
 * A [refresh] that only reloads once the server is reachable and also triggers on its own, for
 * errors that can clear without user action.
 */
private fun autoRefresh() = refresh().copy(
    intent = ErrorActionIntent.RefreshWhenReachable,
    autoTriggerAfter = AUTO_REFRESH_DELAY,
)

private fun refresh(style: ErrorAction.Style = ErrorAction.Style.Primary) = ErrorAction(
    labelRes = commonR.string.refresh,
    style = style,
    intent = ErrorActionIntent.Refresh,
)

private fun installCertificate(style: ErrorAction.Style = ErrorAction.Style.Primary) = ErrorAction(
    labelRes = commonR.string.error_action_install_certificate,
    style = style,
    intent = ErrorActionIntent.OpenSecuritySettings,
)

private fun removeServer(style: ErrorAction.Style = ErrorAction.Style.Primary) = ErrorAction(
    labelRes = commonR.string.error_action_remove_server,
    style = style,
    intent = ErrorActionIntent.RemoveServerAndRelaunch,
)
