package io.homeassistant.companion.android.onboarding.connection.navigation

import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.dropUnlessResumed
import androidx.navigation.NavController
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavOptions
import androidx.navigation.compose.composable
import io.homeassistant.companion.android.onboarding.connection.ConnectionErrorScreen
import io.homeassistant.companion.android.onboarding.connection.ConnectionNavigationEvent
import io.homeassistant.companion.android.onboarding.connection.ConnectionScreen
import io.homeassistant.companion.android.onboarding.connection.ConnectionViewModel
import kotlinx.serialization.Serializable

/**
 * A route showing the [ConnectionScreen]. [ConnectionViewModel] reads its arguments as a
 * [ConnectionRoute], which only works while they share the name of [url].
 */
internal interface ConnectionUrlRoute {
    /** The URL of the server to authenticate against. */
    val url: String
}

@Serializable
internal data class ConnectionRoute(override val url: String) : ConnectionUrlRoute

internal fun NavController.navigateToConnection(url: String, navOptions: NavOptions? = null) {
    navigate(route = ConnectionRoute(url), navOptions)
}

internal fun NavGraphBuilder.connectionScreen(
    onAuthenticated: (url: String, authCode: String, requiredMTLS: Boolean) -> Unit,
    onBackClick: () -> Unit,
    onOpenExternalLink: suspend (url: Uri) -> Unit,
) {
    composable<ConnectionRoute> {
        val viewModel: ConnectionViewModel = hiltViewModel()

        HandleConnectionNavigationEvents(
            viewModel = viewModel,
            onAuthenticated = onAuthenticated,
            onOpenExternalLink = onOpenExternalLink,
        )

        ConnectionScreen(
            viewModel = viewModel,
            onBackClick = dropUnlessResumed(block = onBackClick),
        )

        ConnectionErrorScreen(
            stateProvider = viewModel,
            onOpenExternalLink = onOpenExternalLink,
            onCloseClick = dropUnlessResumed(block = onBackClick),
        )
    }
}

@Composable
internal fun HandleConnectionNavigationEvents(
    viewModel: ConnectionViewModel,
    onAuthenticated: (url: String, authCode: String, requiredMTLS: Boolean) -> Unit,
    onOpenExternalLink: suspend (url: Uri) -> Unit,
) {
    LaunchedEffect(viewModel) {
        viewModel.navigationEventsFlow.collect {
            when (it) {
                is ConnectionNavigationEvent.Authenticated -> onAuthenticated(it.url, it.authCode, it.requiredMTLS)
                is ConnectionNavigationEvent.OpenExternalLink -> onOpenExternalLink(it.url)
            }
        }
    }
}
