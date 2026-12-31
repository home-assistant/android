package io.homeassistant.companion.android.reauthentication.navigation

import android.net.Uri
import androidx.annotation.VisibleForTesting
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalResources
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.dropUnlessResumed
import androidx.navigation.NavController
import androidx.navigation.NavGraphBuilder
import androidx.navigation.compose.composable
import androidx.navigation.navOptions
import io.homeassistant.companion.android.loading.LoadingScreen
import io.homeassistant.companion.android.onboarding.connection.ConnectionErrorScreen
import io.homeassistant.companion.android.onboarding.connection.ConnectionScreen
import io.homeassistant.companion.android.onboarding.connection.ConnectionViewModel
import io.homeassistant.companion.android.onboarding.connection.navigation.HandleConnectionNavigationEvents
import io.homeassistant.companion.android.reauthentication.ReauthenticationNavigationEvent
import io.homeassistant.companion.android.reauthentication.ReauthenticationViewModel

internal fun NavController.navigateToReauthentication(serverId: Int, url: String) {
    navigate(
        route = ReauthenticationRoute(serverId = serverId, url = url),
        // Several taps on the action must not stack the login screen
        navOptions = navOptions { launchSingleTop = true },
    )
}

/**
 * Registers the screen where the user logs in again to a server that lost its session.
 *
 * @param onReauthenticated Invoked once the server has a new session
 * @param onBackClick Invoked when the user leaves without logging in
 * @param onOpenExternalLink Callback to open links that don't belong to the server
 * @param onShowSnackbar Callback to display snackbar messages to the user
 */
internal fun NavGraphBuilder.reauthenticationScreen(
    onReauthenticated: () -> Unit,
    onBackClick: () -> Unit,
    onOpenExternalLink: suspend (url: Uri) -> Unit,
    onShowSnackbar: suspend (message: String, action: String?) -> Boolean,
) {
    composable<ReauthenticationRoute> {
        val viewModel: ReauthenticationViewModel = hiltViewModel()
        val connectionViewModel: ConnectionViewModel = hiltViewModel()
        val isReauthenticating by viewModel.isReauthenticatingFlow.collectAsStateWithLifecycle()

        HandleConnectionNavigationEvents(
            viewModel = connectionViewModel,
            onAuthenticated = { authenticatedUrl, authCode, _ ->
                viewModel.onAuthenticated(url = authenticatedUrl, authCode = authCode)
            },
            onOpenExternalLink = onOpenExternalLink,
        )
        HandleReauthenticationNavigationEvents(
            viewModel = viewModel,
            onReauthenticated = onReauthenticated,
            onShowSnackbar = onShowSnackbar,
        )

        if (isReauthenticating) {
            LoadingScreen()
        } else {
            ConnectionScreen(
                viewModel = connectionViewModel,
                onBackClick = dropUnlessResumed(block = onBackClick),
            )
            ConnectionErrorScreen(
                stateProvider = connectionViewModel,
                onOpenExternalLink = onOpenExternalLink,
                onCloseClick = dropUnlessResumed(block = onBackClick),
            )
        }
    }
}

@Composable
@VisibleForTesting
internal fun HandleReauthenticationNavigationEvents(
    viewModel: ReauthenticationViewModel,
    onReauthenticated: () -> Unit,
    onShowSnackbar: suspend (message: String, action: String?) -> Boolean,
) {
    val resources = LocalResources.current

    LaunchedEffect(viewModel) {
        viewModel.navigationEventsFlow.collect {
            when (it) {
                ReauthenticationNavigationEvent.Reauthenticated -> onReauthenticated()

                is ReauthenticationNavigationEvent.Error -> onShowSnackbar(resources.getString(it.messageRes), null)
            }
        }
    }
}
