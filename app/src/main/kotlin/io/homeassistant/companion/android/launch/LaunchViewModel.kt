package io.homeassistant.companion.android.launch

import androidx.annotation.VisibleForTesting
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.work.WorkManager
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import io.homeassistant.companion.android.BuildConfig
import io.homeassistant.companion.android.applock.AppLockStateManager
import io.homeassistant.companion.android.automotive.navigation.AutomotiveRoute
import io.homeassistant.companion.android.common.data.authentication.SessionState
import io.homeassistant.companion.android.common.data.network.NetworkState
import io.homeassistant.companion.android.common.data.network.NetworkStatusMonitor
import io.homeassistant.companion.android.common.data.prefs.PrefsRepository
import io.homeassistant.companion.android.common.data.servers.ServerManager
import io.homeassistant.companion.android.common.util.ResyncRegistrationWorker.Companion.enqueueResyncRegistration
import io.homeassistant.companion.android.database.server.Server
import io.homeassistant.companion.android.di.qualifiers.IsAutomotive
import io.homeassistant.companion.android.di.qualifiers.LocationTrackingSupport
import io.homeassistant.companion.android.frontend.navigation.FrontendRoute
import io.homeassistant.companion.android.frontend.navigation.FrontendTarget
import io.homeassistant.companion.android.onboarding.OnboardingRoute
import io.homeassistant.companion.android.onboarding.WearOnboardingRoute
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.launch
import timber.log.Timber

/**
 * Represents the UI state of the launch screen.
 */
internal sealed interface LaunchUiState {
    /**
     * Initial loading state while determining where to navigate.
     */
    data object Loading : LaunchUiState

    /**
     * The app is ready to navigate to the start destination.
     */
    data class Ready(val startDestination: HAStartDestinationRoute) : LaunchUiState

    /**
     * The network is unavailable and the app cannot connect to the server.
     */
    data object NetworkUnavailable : LaunchUiState

    /**
     * Wear OS onboarding was requested but is not supported in the minimal flavor.
     */
    data object WearUnsupported : LaunchUiState
}

/**
 * Whether the app content must be covered while app lock is on.
 *
 * Distinguishes being covered from being prompted: when the app becomes visible again the lock
 * state is not known yet, so the content is covered without asking the user to authenticate until
 * the check resolves. This keeps the content out of reach during that moment instead of leaving it
 * live until the asynchronous check returns.
 */
internal sealed interface AppLockUiState {

    /** The content is visible and interactive. */
    data object Unlocked : AppLockUiState

    /** The lock state is not known, at launch or when coming back unlocked: cover the content, but do not prompt. */
    data object Unknown : AppLockUiState

    /** The content is locked: cover it and ask the user to authenticate. */
    data object Locked : AppLockUiState

    /** Whether the lock overlay must cover the content. */
    val isCovered: Boolean get() = this != Unlocked
}

/**
 * ViewModel for the launch activity. Upon instantiation, it checks for servers to remove
 * and verifies the presence of an active, registered, and connected server.
 *
 * If no such server is found, or if an error occurs during this check (e.g., network connectivity issues),
 * it navigates to onboarding. Otherwise, it schedules a resync of all server registrations
 * asynchronously and navigates to the frontend.
 */
@HiltViewModel(assistedFactory = LaunchViewModelFactory::class)
internal class LaunchViewModel @VisibleForTesting constructor(
    initialDeepLink: LaunchActivity.DeepLink?,
    private val workManager: WorkManager,
    private val serverManager: ServerManager,
    private val networkStatusMonitor: NetworkStatusMonitor,
    prefsRepository: PrefsRepository,
    private val appLockStateManager: AppLockStateManager,
    private val hasLocationTrackingSupport: Boolean,
    isAutomotive: Boolean,
    isFullFlavor: Boolean,
) : ViewModel() {

    @AssistedInject
    constructor(
        @Assisted initialDeepLink: LaunchActivity.DeepLink?,
        workManager: WorkManager,
        serverManager: ServerManager,
        networkStatusMonitor: NetworkStatusMonitor,
        prefsRepository: PrefsRepository,
        appLockStateManager: AppLockStateManager,
        @LocationTrackingSupport hasLocationTrackingSupport: Boolean,
        @IsAutomotive isAutomotive: Boolean,
    ) : this(
        initialDeepLink,
        workManager,
        serverManager,
        networkStatusMonitor,
        prefsRepository,
        appLockStateManager,
        hasLocationTrackingSupport,
        isAutomotive = isAutomotive,
        isFullFlavor = BuildConfig.FLAVOR == "full",
    )

    /**
     * Indicates whether the app should navigate to the automotive-specific screen.
     *
     * This is only true when running on Android Automotive with the full flavor.
     * The Play Store requires automotive apps to use a dedicated UI instead of a WebView,
     * otherwise the app gets rejected.
     */
    private val shouldNavigateToAutomotive: Boolean = isAutomotive && isFullFlavor

    private val _uiState = MutableStateFlow<LaunchUiState>(LaunchUiState.Loading)
    val uiState = _uiState.asStateFlow()

    private val _navigationEvents = Channel<HAStartDestinationRoute>(Channel.BUFFERED)

    /**
     * One-shot routes to navigate to when a deep link arrives after the initial start destination
     * has already been resolved (for example via [LaunchActivity.onNewIntent]).
     */
    val navigationEvents: Flow<HAStartDestinationRoute> = _navigationEvents.receiveAsFlow()

    /** One-time startup cleanup job, awaited by every deep-link resolution so it is never cancelled or raced. */
    private val cleanupJob: Job

    /** Tracks whether the initial start destination has already been resolved. */
    private var hasResolvedInitialRoute = false

    /** The active deep-link resolution job, replaced whenever a newer deep link arrives. */
    private var deepLinkJob: Job? = null

    private val fullscreenRequested = MutableStateFlow(false)

    /**
     * Emits whether the app should currently be in fullscreen mode.
     *
     * Combines the user's fullscreen preference with temporary fullscreen requests from the
     * frontend (e.g. ExoPlayer entering fullscreen) via a logical OR. The preference therefore
     * takes priority: while it is enabled, a `false` request cannot leave fullscreen.
     */
    val isFullScreen: StateFlow<Boolean> = combine(
        flow { emitAll(prefsRepository.fullScreenEnabledFlow()) },
        fullscreenRequested,
    ) { preference, requested -> preference || requested }
        .stateIn(viewModelScope, SharingStarted.Eagerly, initialValue = false)

    /** The running lock check, replaced by each refresh so the late result of an older one is never applied. */
    private var lockCheck: Job? = null

    /** The running authentication activation job, cancelled if the target server changes or the app pauses. */
    private var authenticationJob: Job? = null

    /** The server whose lock state is currently being checked or authenticated (`null` = active server). */
    private var lockCheckServerId: Int? = null

    /**
     * Concrete cross-server ID authenticated before frontend activation completes, retained so
     * [onAppPaused] or a subsequent cross-server switch still deactivates it.
     */
    private var authenticatedServerId: Int? = null

    /** Server whose app-lock setting drives [isAppLockEnabled] (`null` = active server). */
    private val appLockServerId = MutableStateFlow<Int?>(null)

    /** Active server ID at the time [appLockServerId] was overridden, used to release the override once frontend activates. */
    private var appLockOverrideBaseServerId: Int? = null

    private val _appLockState = MutableStateFlow<AppLockUiState>(AppLockUiState.Unknown)
    val appLockState: StateFlow<AppLockUiState> = _appLockState.asStateFlow()

    /**
     * Emits whether app lock is turned on for the current server, so the app content must stay out of
     * the Recents screen. Reacts to the setting changing while the app is running (e.g. toggled from
     * settings) and follows warm cross-server deep links immediately.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    val isAppLockEnabled: StateFlow<Boolean> = appLockServerId
        .flatMapLatest { serverId -> appLockStateManager.isAppLockEnabledFlow(serverId) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, initialValue = false)

    private val _pipReadiness = MutableStateFlow<PipReadiness?>(null)

    /**
     * Latest [PipReadiness] reported by the active screen, or `null` if no screen is currently
     * displaying PiP-eligible content.
     *
     * Read by [LaunchActivity] to build [android.app.PictureInPictureParams] when the user
     * backgrounds the app or when `setAutoEnterEnabled` is honored by the OS (API 31+).
     */
    val pipReadiness: StateFlow<PipReadiness?> = _pipReadiness.asStateFlow()

    init {
        cleanupJob = viewModelScope.launch {
            cleanupServers()
        }
        viewModelScope.launch {
            serverManager.serversFlow.collect {
                releaseAppLockOverrideIfActivated()
            }
        }
        deepLinkJob = viewModelScope.launch {
            cleanupJob.join()
            ensureActive()
            handleDeepLink(initialDeepLink)
        }
    }

    /**
     * Handles a [deepLink] delivered to an already-running [LaunchActivity] via `onNewIntent`.
     *
     * Cancels any in-flight deep-link resolution, discards any superseded buffered navigation
     * events, awaits the one-time startup cleanup, and resolves [deepLink].
     */
    fun onNewDeepLink(deepLink: LaunchActivity.DeepLink) {
        deepLinkJob?.cancel()
        drainPendingNavigationEvents()
        deepLinkJob = viewModelScope.launch {
            cleanupJob.join()
            ensureActive()
            handleDeepLink(deepLink)
        }
    }

    /**
     * Determine when to hide the application's splash screen.
     */
    fun shouldShowSplashScreen(): Boolean = _uiState.value is LaunchUiState.Loading

    /**
     * Refresh the [appLockState], called when the app becomes visible or switches to [serverId].
     */
    fun refreshAppLockState(serverId: Int? = null) {
        val previousServerId = lockCheckServerId
        val resolvedServerId = serverId ?: lockCheckServerId.takeIf { _appLockState.value !is AppLockUiState.Unlocked }
        val supersededAuthCleanup = cancelSupersededAuthentication(previousServerId, resolvedServerId)
        lockCheckServerId = resolvedServerId
        // Locked stays known until the user authenticates, leaving it would prompt again.
        val isExplicitServerSwitch = serverId != null
        if ((isExplicitServerSwitch || isAppLockEnabled.value) && _appLockState.value is AppLockUiState.Unlocked) {
            _appLockState.value = AppLockUiState.Unknown
        }
        lockCheck?.cancel()
        lockCheck = viewModelScope.launch {
            supersededAuthCleanup?.join()
            if (serverId == null && resolvedServerId == null) {
                releaseAppLockOverrideIfActivated()
            }
            val locked = appLockStateManager.isAppLocked(resolvedServerId)
            ensureActive()
            if (!locked) {
                lockCheckServerId = null
            }
            _appLockState.value = if (locked) AppLockUiState.Locked else AppLockUiState.Unlocked
        }
    }

    private suspend fun releaseAppLockOverrideIfActivated() {
        val baseServerId = appLockOverrideBaseServerId ?: return
        val targetServerId = appLockServerId.value
        val currentActiveId = serverManager.getServer(ServerManager.SERVER_ID_ACTIVE)?.id
        if (currentActiveId != baseServerId &&
            appLockOverrideBaseServerId == baseServerId &&
            appLockServerId.value == targetServerId
        ) {
            appLockOverrideBaseServerId = null
            appLockServerId.value = null
            authenticatedServerId = null
        }
    }

    private fun cancelSupersededAuthentication(previousServerId: Int?, resolvedServerId: Int?): Job? {
        val serverChanged = (resolvedServerId ?: ServerManager.SERVER_ID_ACTIVE) !=
            (previousServerId ?: ServerManager.SERVER_ID_ACTIVE)
        val supersededAuth = authenticationJob?.takeIf { it.isActive && serverChanged } ?: return null
        authenticationJob = null
        supersededAuth.cancel()
        return viewModelScope.launch {
            supersededAuth.join()
            appLockStateManager.setAppActive(serverId = previousServerId, active = false)
        }
    }

    /**
     * Mark the app as inactive for the active server and any pending cross-server lock target.
     */
    fun onAppPaused() {
        val pendingServerId = lockCheckServerId
        val lastAuthenticatedServerId = authenticatedServerId
        authenticatedServerId = null
        val inFlightAuthJob = authenticationJob
        authenticationJob = null
        inFlightAuthJob?.cancel()
        viewModelScope.launch {
            inFlightAuthJob?.join()
            appLockStateManager.setAppActive(active = false)
            setOfNotNull(pendingServerId, lastAuthenticatedServerId)
                .filter { it != ServerManager.SERVER_ID_ACTIVE }
                .forEach { appLockStateManager.setAppActive(serverId = it, active = false) }
        }
    }

    /**
     * Mark the app as active for the authenticated server and unlock the UI after a successful
     * authentication.
     */
    fun onAuthenticated() {
        val serverId = lockCheckServerId
        lockCheck?.cancel()
        authenticationJob?.cancel()
        authenticationJob = viewModelScope.launch {
            appLockStateManager.setAppActive(serverId = serverId, active = true)
            ensureActive()
            if (lockCheckServerId == serverId) {
                authenticatedServerId = serverId?.takeIf { it != ServerManager.SERVER_ID_ACTIVE }
                lockCheckServerId = null
                _appLockState.value = AppLockUiState.Unlocked
            }
        }
    }

    /**
     * Request a temporary fullscreen state from the frontend.
     *
     * A `true` request makes the app enter fullscreen regardless of the user preference.
     * A `false` request only leaves fullscreen when the user preference is also disabled.
     */
    fun onFullscreenRequested(fullscreen: Boolean) {
        fullscreenRequested.value = fullscreen
    }

    /**
     * Updates [pipReadiness] from the screen layer. `null` indicates no PiP-eligible content.
     */
    fun onPipReadinessChanged(readiness: PipReadiness?) {
        _pipReadiness.value = readiness
    }

    private suspend fun handleDeepLink(deepLink: LaunchActivity.DeepLink?) {
        when (deepLink) {
            is LaunchActivity.DeepLink.OpenOnboarding -> navigateToOnboarding(
                deepLink.urlToOnboard,
                hideExistingServers = deepLink.hideExistingServers,
                skipWelcome = deepLink.skipWelcome,
            )

            is LaunchActivity.DeepLink.OpenInvitation -> navigateToOnboarding(
                deepLink.serverUrl,
                fromInvitation = true,
            )

            is LaunchActivity.DeepLink.NavigateTo,
            -> connectToServer(deepLink.serverId, deepLink.target)

            is LaunchActivity.DeepLink.OpenWearOnboarding -> navigateToWearOnboarding(
                wearName = deepLink.wearName,
                urlToOnboard = deepLink.urlToOnboard,
            )

            null -> connectToServer(ServerManager.SERVER_ID_ACTIVE, FrontendTarget.Default)
        }
    }

    private suspend fun connectToServer(serverId: Int, target: FrontendTarget) {
        try {
            getServerConnectedAndRegistered(serverId)?.let { server ->
                Timber.d("Server (id=${server.id}) is connected and registered checking network status")

                networkStatusMonitor.observeNetworkStatus(serverManager.connectionStateProvider(server.id))
                    .takeWhile { state ->
                        // Until the network is ready we continue to observe network status changes
                        !handleNetworkState(state, target, serverId)
                    }.collect()
            } ?: navigateToOnboarding()
        } catch (e: CancellationException) {
            throw e
        } catch (e: IllegalStateException) {
            Timber.e(
                e,
                "Something went wrong while checking if any server are registered with a connected session",
            )
            navigateToOnboarding()
        }
    }

    private suspend fun getServerConnectedAndRegistered(serverId: Int): Server? {
        return serverManager.getServer(serverId)?.takeIf {
            try {
                serverManager.isRegistered() &&
                    serverManager.authenticationRepository().getSessionState() == SessionState.CONNECTED
            } catch (e: CancellationException) {
                throw e
            } catch (e: IllegalStateException) {
                Timber.e(e, "Failed to get server state")
                false
            }
        }
    }

    private suspend fun navigateToWearOnboarding(wearName: String, urlToOnboard: String? = null) {
        if (!hasLocationTrackingSupport) {
            // Wear OS requires Google Play Services for communication, which is only available in full flavor
            drainPendingNavigationEvents()
            _uiState.value = LaunchUiState.WearUnsupported
            return
        }
        deliverStartDestination(
            WearOnboardingRoute(wearName = wearName, urlToOnboard = urlToOnboard),
        )
    }

    private suspend fun navigateToOnboarding(
        urlToOnboard: String? = null,
        hideExistingServers: Boolean = false,
        skipWelcome: Boolean = false,
        fromInvitation: Boolean = false,
    ) {
        deliverStartDestination(
            OnboardingRoute(
                hasLocationTracking = hasLocationTrackingSupport,
                urlToOnboard = urlToOnboard,
                hideExistingServers = hideExistingServers,
                skipWelcome = skipWelcome,
                fromInvitation = fromInvitation,
            ),
        )
    }

    private suspend fun deliverStartDestination(route: HAStartDestinationRoute) {
        drainPendingNavigationEvents()
        val isInitialRoute = !hasResolvedInitialRoute
        hasResolvedInitialRoute = true
        if (_uiState.value != LaunchUiState.Ready(route)) {
            _uiState.value = LaunchUiState.Ready(route)
        }
        if (!isInitialRoute) {
            // Updating NavHost's startDestination does not navigate an existing back stack when
            // destination IDs are unchanged, so always emit a navigation event after initial launch.
            _navigationEvents.send(route)
        }
    }

    private suspend fun cleanupServers() {
        // Remove any invalid servers (incomplete, partly migrated from another device)
        serverManager.servers()
            .filter {
                try {
                    serverManager.authenticationRepository(it.id)
                        .getSessionState() == SessionState.ANONYMOUS
                } catch (e: CancellationException) {
                    throw e
                } catch (e: IllegalStateException) {
                    Timber.w(e, "Failed to get server ${it.id} state")
                    false
                }
            }
            .forEach { serverManager.removeServer(it.id) }
    }

    private suspend fun handleNetworkState(state: NetworkState, target: FrontendTarget, serverId: Int): Boolean {
        Timber.i("Current network state $state")
        return when (state) {
            NetworkState.READY_INTERNAL, NetworkState.READY_NET_VALIDATED, NetworkState.READY_NET_LOCAL -> {
                workManager.enqueueResyncRegistration()
                deliverRoute(
                    if (shouldNavigateToAutomotive) {
                        AutomotiveRoute
                    } else {
                        FrontendRoute(target, serverId)
                    },
                )
                true
            }

            NetworkState.CONNECTING -> {
                false
            }

            NetworkState.UNAVAILABLE -> {
                _uiState.value = LaunchUiState.NetworkUnavailable
                false
            }
        }
    }

    private suspend fun deliverRoute(route: HAStartDestinationRoute) {
        if (route is FrontendRoute) {
            val activeServerId = serverManager.getServer(ServerManager.SERVER_ID_ACTIVE)?.id
            val isCrossServerSwitch = route.serverId != ServerManager.SERVER_ID_ACTIVE &&
                route.serverId != activeServerId
            val previousAuthenticatedId = authenticatedServerId
            if (isCrossServerSwitch) {
                // Deactivate the outgoing active and previously authenticated servers so returning to
                // them later enforces their app lock, and switch Recents protection to the destination.
                setOfNotNull(activeServerId, previousAuthenticatedId)
                    .filter { it != route.serverId }
                    .forEach { appLockStateManager.setAppActive(serverId = it, active = false) }
                // Update authenticatedServerId only after deactivation completes so a cancelled deep link
                // does not drop cleanup tracking for a previously authenticated server.
                authenticatedServerId = previousAuthenticatedId?.takeIf { it == route.serverId }
                appLockOverrideBaseServerId = activeServerId
                appLockServerId.value = route.serverId
                refreshAppLockState(route.serverId)
            } else {
                if (previousAuthenticatedId != null && previousAuthenticatedId != activeServerId) {
                    appLockStateManager.setAppActive(serverId = previousAuthenticatedId, active = false)
                }
                authenticatedServerId = null
                val switchingFromDifferentServer =
                    (appLockServerId.value != null && appLockServerId.value != activeServerId) ||
                        (previousAuthenticatedId != null && previousAuthenticatedId != activeServerId)
                appLockOverrideBaseServerId = null
                appLockServerId.value = null
                if (lockCheckServerId != null || switchingFromDifferentServer) {
                    refreshAppLockState(ServerManager.SERVER_ID_ACTIVE)
                }
            }
        }
        if (!hasResolvedInitialRoute) {
            hasResolvedInitialRoute = true
            _uiState.value = LaunchUiState.Ready(route)
            return
        }
        if (_uiState.value !is LaunchUiState.Ready) {
            _uiState.value = LaunchUiState.Ready(route)
        }
        _navigationEvents.send(route)
    }

    private fun drainPendingNavigationEvents() {
        while (_navigationEvents.tryReceive().isSuccess) {
            // Discard superseded navigation events before delivering a newer deep link.
        }
    }
}

@AssistedFactory
internal interface LaunchViewModelFactory {
    fun create(initialDeepLink: LaunchActivity.DeepLink?): LaunchViewModel
}
