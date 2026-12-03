package io.homeassistant.companion.android.onboarding

import android.app.Activity
import android.net.Uri
import androidx.annotation.VisibleForTesting
import androidx.navigation.NavController
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavOptions
import androidx.navigation.navOptions
import androidx.navigation.navigation
import io.homeassistant.companion.android.launch.HAStartDestinationRoute
import io.homeassistant.companion.android.onboarding.connection.navigation.ConnectionRoute
import io.homeassistant.companion.android.onboarding.connection.navigation.connectionScreen
import io.homeassistant.companion.android.onboarding.connection.navigation.navigateToConnection
import io.homeassistant.companion.android.onboarding.localfirst.navigation.LocalFirstRoute
import io.homeassistant.companion.android.onboarding.localfirst.navigation.localFirstScreen
import io.homeassistant.companion.android.onboarding.localfirst.navigation.navigateToLocalFirst
import io.homeassistant.companion.android.onboarding.locationforsecureconnection.navigation.URL_SECURITY_LEVEL_DOCUMENTATION
import io.homeassistant.companion.android.onboarding.locationforsecureconnection.navigation.locationForSecureConnectionScreen
import io.homeassistant.companion.android.onboarding.locationforsecureconnection.navigation.navigateToLocationForSecureConnection
import io.homeassistant.companion.android.onboarding.locationsharing.navigation.LocationSharingRoute
import io.homeassistant.companion.android.onboarding.locationsharing.navigation.locationSharingScreen
import io.homeassistant.companion.android.onboarding.locationsharing.navigation.navigateToLocationSharing
import io.homeassistant.companion.android.onboarding.manualserver.navigation.manualServerScreen
import io.homeassistant.companion.android.onboarding.manualserver.navigation.navigateToManualServer
import io.homeassistant.companion.android.onboarding.nameyourdevice.navigation.nameYourDeviceScreen
import io.homeassistant.companion.android.onboarding.nameyourdevice.navigation.navigateToNameYourDevice
import io.homeassistant.companion.android.onboarding.nameyourweardevice.navigation.nameYourWearDeviceScreen
import io.homeassistant.companion.android.onboarding.nameyourweardevice.navigation.navigateToNameYourWearDevice
import io.homeassistant.companion.android.onboarding.serverdiscovery.navigation.ServerDiscoveryMode
import io.homeassistant.companion.android.onboarding.serverdiscovery.navigation.ServerDiscoveryRoute
import io.homeassistant.companion.android.onboarding.serverdiscovery.navigation.navigateToServerDiscovery
import io.homeassistant.companion.android.onboarding.serverdiscovery.navigation.serverDiscoveryScreen
import io.homeassistant.companion.android.onboarding.sethomenetwork.navigation.navigateToSetHomeNetworkRoute
import io.homeassistant.companion.android.onboarding.sethomenetwork.navigation.setHomeNetworkScreen
import io.homeassistant.companion.android.onboarding.wearmtls.navigation.URL_MTLS_DOCUMENTATION
import io.homeassistant.companion.android.onboarding.wearmtls.navigation.navigateToWearMTLS
import io.homeassistant.companion.android.onboarding.wearmtls.navigation.wearMTLSScreen
import io.homeassistant.companion.android.onboarding.welcome.navigation.WelcomeInvitationRoute
import io.homeassistant.companion.android.onboarding.welcome.navigation.WelcomeRoute
import io.homeassistant.companion.android.onboarding.welcome.navigation.welcomeInvitationScreen
import io.homeassistant.companion.android.onboarding.welcome.navigation.welcomeScreen
import io.homeassistant.companion.android.util.canGoBack
import io.homeassistant.companion.android.util.compose.navigateToUri
import kotlinx.serialization.Serializable

@VisibleForTesting
const val URL_GETTING_STARTED_DOCUMENTATION =
    "https://companion.home-assistant.io/docs/getting_started/"

/**
 * Navigation route for the main onboarding flow.
 *
 * @property hasLocationTracking Whether location tracking is available (default to full flavor = true, minimal = false)
 * @property urlToOnboard Optional server URL to onboard directly. If null, shows server discovery.
 * @property hideExistingServers When true, hides already registered servers from discovery results.
 * @property skipWelcome When true, skips the welcome screen and navigates directly to server discovery,
 *  or to the connection screen if [urlToOnboard] is provided.
 * @property fromInvitation When true and [urlToOnboard] is set, starts on the WelcomeInvitation screen.
 */
@Serializable
data class OnboardingRoute(
    val hasLocationTracking: Boolean,
    val urlToOnboard: String? = null,
    val hideExistingServers: Boolean = false,
    val skipWelcome: Boolean = false,
    val fromInvitation: Boolean = false,
) : HAStartDestinationRoute

/**
 * Navigation route for Wear OS device onboarding flow.
 *
 * @property wearName The name of the Wear device being onboarded.
 * @property urlToOnboard Optional server URL to onboard directly. If null, shows server discovery with existing servers.
 */
@Serializable
data class WearOnboardingRoute(val wearName: String, val urlToOnboard: String? = null) : HAStartDestinationRoute

/**
 * Defines the complete onboarding navigation graph.
 *
 * This graph manages the user flow from initial welcome through server connection, device
 * registration, and optional location/security configuration. The flow adapts based on:
 * - Server accessibility (local vs public)
 * - App flavor (full with Google Play Services vs minimal FOSS)
 * - Connection security (HTTP vs HTTPS)
 *
 * ## Flow Overview
 * 1. Welcome screen (skipped if [skipWelcome] is true)
 * 2. Server discovery (skipped if [urlToOnboard] is provided)
 * 3. Connection and authentication
 * 4. Device naming and registration
 * 5. Post-registration flow based on server configuration:
 *    - Local-only servers: Local first screen → (full flavor only: Location sharing →) Secure connection (HTTP) or done (HTTPS)
 *    - Public servers with full flavor: Location sharing → Secure connection (HTTP) or done (HTTPS)
 *    - Public servers with minimal flavor: Secure connection (HTTP) or done (HTTPS)
 * 6. Home network configuration (if user opts for secure-only connection)
 *
 * @param navController Navigation controller for managing navigation actions
 * @param onShowSnackbar Callback to display snackbar messages to the user
 * @param onOnboardingDone Callback invoked when onboarding completes successfully
 * @param urlToOnboard Optional server URL to onboard directly, bypassing server discovery
 * @param hideExistingServers When true, hides already registered servers from discovery
 * @param skipWelcome When true, skips the welcome screen and goes directly to server discovery or connection
 * @param hasLocationTracking Whether location tracking is available (full flavor = true, minimal = false)
 * @param fromInvitation When true with a non-empty [urlToOnboard], starts on the WelcomeInvitation screen
 */
internal fun NavGraphBuilder.onboarding(
    navController: NavController,
    onShowSnackbar: suspend (message: String, action: String?) -> Boolean,
    onOnboardingDone: () -> Unit,
    urlToOnboard: String?,
    hideExistingServers: Boolean,
    skipWelcome: Boolean,
    hasLocationTracking: Boolean,
    fromInvitation: Boolean,
) {
    val serverDiscoveryMode = if (hideExistingServers) {
        ServerDiscoveryMode.HIDE_EXISTING
    } else {
        ServerDiscoveryMode.NORMAL
    }

    val startDestination = when {
        fromInvitation && !urlToOnboard.isNullOrEmpty() -> WelcomeInvitationRoute(urlToOnboard)
        !skipWelcome -> WelcomeRoute
        urlToOnboard.isNullOrEmpty() -> ServerDiscoveryRoute(serverDiscoveryMode)
        else -> ConnectionRoute(urlToOnboard)
    }

    navigation<OnboardingRoute>(startDestination = startDestination) {
        welcomeScreen(
            onConnectClick = {
                if (urlToOnboard.isNullOrEmpty()) {
                    navController.navigateToServerDiscovery(serverDiscoveryMode)
                } else {
                    navController.navigateToConnection(urlToOnboard)
                }
            },
            onLearnMoreClick = {
                navController.navigateToUri(URL_GETTING_STARTED_DOCUMENTATION, onShowSnackbar)
            },
        )
        welcomeInvitationScreen(
            onAcceptClick = { serverUrl ->
                navController.navigateToConnection(serverUrl)
            },
            onRejectClick = {
                if (navController.canGoBack()) {
                    navController.popBackStack()
                } else {
                    // The invitation is the start destination when launched from a link, so there is
                    // nothing to go back to. Rejecting then closes the onboarding activity.
                    (navController.context as? Activity)?.finish()
                }
            },
            onLearnMoreClick = {
                navController.navigateToUri(URL_GETTING_STARTED_DOCUMENTATION, onShowSnackbar)
            },
        )
        commonScreens(navController = navController, onShowSnackbar = onShowSnackbar)
        nameYourDeviceScreen(
            onBackClick = navController::popBackStack,
            onDeviceNamed = { serverId, hasPlainTextAccess, isPubliclyAccessible, isRestored ->
                if (isRestored) {
                    // Preserved server configuration already carries the user's location and
                    // network preferences; skip fresh-install screens to avoid overwriting them.
                    onOnboardingDone()
                } else {
                    navController.navigateAfterDeviceRegistration(
                        serverId = serverId,
                        hasPlainTextAccess = hasPlainTextAccess,
                        isPubliclyAccessible = isPubliclyAccessible,
                        hasLocationTracking = hasLocationTracking,
                        navOptions = navOptions {
                            // We don't want to come back to name your device once the device
                            // is named since the auth_code has already been used.
                            popUpTo(startDestination) {
                                inclusive = true
                            }
                        },
                        onOnboardingDone = onOnboardingDone,
                    )
                }
            },
            onShowSnackbar = onShowSnackbar,
            onHelpClick = {
                navController.navigateToUri(URL_GETTING_STARTED_DOCUMENTATION, onShowSnackbar)
            },
        )
        localFirstScreen(
            onNextClick = { serverId, hasPlainTextAccess ->
                val navOptions = navOptions {
                    popUpTo<LocalFirstRoute> { inclusive = true }
                }
                if (hasLocationTracking) {
                    navController.navigateToLocationSharing(
                        serverId = serverId,
                        hasPlainTextAccess = hasPlainTextAccess,
                        navOptions = navOptions,
                    )
                } else {
                    navController.navigateToLocationForSecureConnectionConditionally(
                        serverId = serverId,
                        hasPlainTextAccess = hasPlainTextAccess,
                        navOptions = navOptions,
                        onOnboardingDone = onOnboardingDone,
                    )
                }
            },
            // We don't have back button since after name your device the device is registered
        )
        locationSharingScreen(
            onHelpClick = {
                navController.navigateToUri(URL_GETTING_STARTED_DOCUMENTATION, onShowSnackbar)
            },
            onGotoNextScreen = { serverId, hasPlainTextAccess ->
                navController.navigateToLocationForSecureConnectionConditionally(
                    serverId = serverId,
                    navOptions = navOptions {
                        popUpTo<LocationSharingRoute> { inclusive = true }
                    },
                    hasPlainTextAccess = hasPlainTextAccess,
                    onOnboardingDone = onOnboardingDone,
                )
            },
            // We don't have back button since after name your device the device is registered
        )
        locationForSecureConnectionScreen(
            onHelpClick = {
                navController.navigateToUri(URL_SECURITY_LEVEL_DOCUMENTATION, onShowSnackbar)
            },
            onGotoNextScreen = { allowInsecureConnection, serverId ->
                if (allowInsecureConnection) {
                    onOnboardingDone()
                } else {
                    // Keep the security choice on the back stack so the user can go back and change it.
                    navController.navigateToSetHomeNetworkRoute(serverId = serverId)
                }
            },
            onShowSnackbar = onShowSnackbar,
            // We don't have back button since after name your device the device is registered
        )

        setHomeNetworkScreen(
            onBackClick = navController::popBackStack,
            onHelpClick = {
                navController.navigateToUri(URL_SECURITY_LEVEL_DOCUMENTATION, onShowSnackbar)
            },
            onGotoNextScreen = {
                onOnboardingDone()
            },
        )
    }
}

/**
 * Defines screens shared between normal and Wear OS onboarding flows.
 *
 * This includes:
 * - Server discovery: Find servers on the network or via manual entry
 * - Manual server entry: Direct URL input for server connection
 * - Connection: Authentication and server validation
 */
private fun NavGraphBuilder.commonScreens(
    navController: NavController,
    onShowSnackbar: suspend (message: String, action: String?) -> Boolean,
    wearNameToOnboard: String? = null,
) {
    serverDiscoveryScreen(
        onConnectClick = {
            navController.navigateToConnection(it.toString())
        },
        onBackClick = {
            if (navController.canGoBack()) {
                navController.popBackStack()
            } else {
                // This should only happen when we open the onboarding from the settings.
                // Once we have a navigation graph for the whole app this could be dropped.
                // For more context see: https://github.com/home-assistant/android/pull/5897#pullrequestreview-3316313923
                (navController.context as? Activity)?.finish()
            }
        },
        onManualSetupClick = navController::navigateToManualServer,
        onLocalNetworkPermissionDenied = {
            // Replace ServerDiscovery on the back stack so that pressing back from ManualServer
            // returns to the entry before discovery (e.g. Welcome) instead of bouncing back
            // through the denied-permission redirect.
            navController.navigateToManualServer(
                navOptions = navOptions {
                    popUpTo<ServerDiscoveryRoute> { inclusive = true }
                },
            )
        },
        onHelpClick = {
            navController.navigateToUri(URL_GETTING_STARTED_DOCUMENTATION, onShowSnackbar)
        },
    )
    manualServerScreen(
        onBackClick = {
            if (navController.canGoBack()) {
                navController.popBackStack()
            } else {
                // This should only happen when we open the onboarding from the settings with local network permission rejected.
                // Once we have a navigation graph for the whole app this could be dropped.
                // For more context see: https://github.com/home-assistant/android/pull/5897#pullrequestreview-3316313923
                (navController.context as? Activity)?.finish()
            }
        },
        onConnectTo = {
            navController.navigateToConnection(it.toString())
        },
        onHelpClick = {
            navController.navigateToUri(URL_GETTING_STARTED_DOCUMENTATION, onShowSnackbar)
        },
    )
    connectionScreen(
        onAuthenticated = { url, authCode, requiredMTLS ->
            val navOptions = navOptions {
                // We don't want to come back to the connection screen if we navigate to the name your device screen
                popUpTo<ConnectionRoute> {
                    inclusive = true
                }
            }
            if (wearNameToOnboard != null) {
                navController.navigateToNameYourWearDevice(
                    url = url,
                    authCode = authCode,
                    requiredMTLS = requiredMTLS,
                    navOptions = navOptions,
                    defaultDeviceName = wearNameToOnboard,
                )
            } else {
                navController.navigateToNameYourDevice(
                    url = url,
                    authCode = authCode,
                    navOptions = navOptions,
                )
            }
        },
        onBackClick = navController::popBackStack,
        onOpenExternalLink = {
            navController.navigateToUri(it.toString(), onShowSnackbar = onShowSnackbar)
        },
    )
}

/**
 * Navigates to the appropriate next screen after device registration based on server configuration.
 *
 * Navigation decision tree:
 * - Local-only server (!isPubliclyAccessible) → Local first screen
 * - Public server with location tracking (full flavor) → Location sharing screen
 * - Public server without location tracking (minimal flavor) → Secure connection (HTTP) or done (HTTPS)
 *
 * @param serverId The ID of the registered server
 * @param hasPlainTextAccess Whether the server connection uses HTTP (insecure)
 * @param isPubliclyAccessible Whether the server is accessible from the public internet
 * @param hasLocationTracking Whether this app flavor includes location tracking (full flavor)
 * @param navOptions Navigation options to apply when navigating
 * @param onOnboardingDone Callback to invoke when onboarding is complete
 */
private fun NavController.navigateAfterDeviceRegistration(
    serverId: Int,
    hasPlainTextAccess: Boolean,
    isPubliclyAccessible: Boolean,
    hasLocationTracking: Boolean,
    navOptions: NavOptions,
    onOnboardingDone: () -> Unit,
) {
    when {
        // Local-only servers shows local first screen
        !isPubliclyAccessible -> navigateToLocalFirst(
            serverId = serverId,
            hasPlainTextAccess = hasPlainTextAccess,
            navOptions = navOptions,
        )
        // Full flavor with location tracking: always show location sharing screen
        hasLocationTracking -> navigateToLocationSharing(
            serverId = serverId,
            hasPlainTextAccess = hasPlainTextAccess,
            navOptions = navOptions,
        )

        else -> navigateToLocationForSecureConnectionConditionally(
            serverId = serverId,
            hasPlainTextAccess = hasPlainTextAccess,
            navOptions = navOptions,
            onOnboardingDone = onOnboardingDone,
        )
    }
}

/**
 * Conditionally navigates to the secure connection screen based on connection security.
 *
 * Navigation decision:
 * - HTTPS connection (!hasPlainTextAccess) → Onboarding complete
 * - HTTP connection → Navigate to secure connection screen to configure home network detection
 */
private fun NavController.navigateToLocationForSecureConnectionConditionally(
    serverId: Int,
    hasPlainTextAccess: Boolean,
    navOptions: NavOptions,
    onOnboardingDone: () -> Unit,
) {
    if (!hasPlainTextAccess) {
        // HTTPS connection: secure, onboarding complete
        onOnboardingDone()
        return
    }

    navigateToLocationForSecureConnection(serverId = serverId, navOptions = navOptions)
}

/**
 * Defines the onboarding navigation graph for Wear OS devices.
 *
 * This simplified flow is designed for pairing a Wear OS device with an existing Home Assistant
 * server. The flow includes:
 * 1. Server discovery showing existing servers (only shown if [urlToOnboard] is empty)
 * 2. Connection
 * 3. Wear device naming
 * 4. Optional mTLS certificate configuration (if required by server)
 *
 * Unlike mobile onboarding, this flow doesn't include location or home network configuration.
 *
 * @param navController Navigation controller for managing navigation actions
 * @param onOnboardingDone Callback invoked with device details when onboarding completes
 * @param urlToOnboard Optional server URL to onboard directly, bypassing server discovery
 * @param wearNameToOnboard Default name for the Wear device being onboarded
 */
internal fun NavGraphBuilder.wearOnboarding(
    navController: NavController,
    onOnboardingDone: (
        deviceName: String,
        serverUrl: String,
        authCode: String,
        certUri: Uri?,
        certPassword: String?,
    ) -> Unit,
    onShowSnackbar: suspend (message: String, action: String?) -> Boolean,
    urlToOnboard: String?,
    wearNameToOnboard: String,
) {
    val startRoute = if (urlToOnboard.isNullOrEmpty()) {
        ServerDiscoveryRoute(discoveryMode = ServerDiscoveryMode.ADD_EXISTING)
    } else {
        ConnectionRoute(urlToOnboard)
    }

    navigation<WearOnboardingRoute>(startDestination = startRoute) {
        commonScreens(
            navController = navController,
            onShowSnackbar = onShowSnackbar,
            wearNameToOnboard = wearNameToOnboard,
        )
        nameYourWearDeviceScreen(
            onBackClick = navController::popBackStack,
            onDeviceNamed = { deviceName, serverUrl, authCode, neededMTLS ->
                if (neededMTLS) {
                    navController.navigateToWearMTLS(
                        deviceName = deviceName,
                        serverUrl = serverUrl,
                        authCode = authCode,
                    )
                } else {
                    onOnboardingDone(deviceName, serverUrl, authCode, null, null)
                }
            },
            onHelpClick = {
                navController.navigateToUri(URL_GETTING_STARTED_DOCUMENTATION, onShowSnackbar)
            },
        )
        wearMTLSScreen(
            onBackClick = navController::popBackStack,
            onHelpClick = {
                navController.navigateToUri(URL_MTLS_DOCUMENTATION, onShowSnackbar)
            },
            onNext = onOnboardingDone,
        )
    }
}
