package io.homeassistant.companion.android.launch

import android.graphics.Rect
import android.util.Rational
import androidx.work.OneTimeWorkRequest
import androidx.work.WorkManager
import app.cash.turbine.test
import io.homeassistant.companion.android.applock.AppLockStateManager
import io.homeassistant.companion.android.automotive.navigation.AutomotiveRoute
import io.homeassistant.companion.android.common.data.authentication.SessionState
import io.homeassistant.companion.android.common.data.network.NetworkState
import io.homeassistant.companion.android.common.data.network.NetworkStatusMonitor
import io.homeassistant.companion.android.common.data.prefs.PrefsRepository
import io.homeassistant.companion.android.common.data.servers.ServerManager
import io.homeassistant.companion.android.database.server.Server
import io.homeassistant.companion.android.database.server.ServerConnectionInfo
import io.homeassistant.companion.android.database.server.ServerSessionInfo
import io.homeassistant.companion.android.database.server.ServerUserInfo
import io.homeassistant.companion.android.frontend.navigation.FrontendRoute
import io.homeassistant.companion.android.frontend.navigation.FrontendTarget
import io.homeassistant.companion.android.onboarding.OnboardingRoute
import io.homeassistant.companion.android.onboarding.WearOnboardingRoute
import io.homeassistant.companion.android.testing.unit.MainDispatcherJUnit5Extension
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertNull
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.EnumSource
import org.junit.jupiter.params.provider.ValueSource

@OptIn(ExperimentalCoroutinesApi::class)
@ExtendWith(MainDispatcherJUnit5Extension::class)
class LaunchViewModelTest {
    private val serverManager: ServerManager = mockk(relaxed = true)
    private val networkStatusMonitor: NetworkStatusMonitor = mockk(relaxed = true)
    private val fullScreenEnabledFlow = MutableStateFlow(false)
    private val prefsRepository: PrefsRepository = mockk(relaxed = true) {
        coEvery { this@mockk.fullScreenEnabledFlow() } returns this@LaunchViewModelTest.fullScreenEnabledFlow
    }

    private val workManager: WorkManager = mockk()
    private val appLockEnabledFlow = MutableStateFlow(false)
    private val appLockStateManager: AppLockStateManager = mockk(relaxed = true) {
        every { isAppLockEnabledFlow() } returns appLockEnabledFlow
    }

    private lateinit var viewModel: LaunchViewModel

    private fun createViewModel(
        initialDeepLink: LaunchActivity.DeepLink? = null,
        hasLocationTrackingSupport: Boolean = false,
        isAutomotive: Boolean = false,
        isFullFlavor: Boolean = true,
    ) {
        viewModel = LaunchViewModel(
            initialDeepLink,
            workManager,
            serverManager,
            networkStatusMonitor,
            prefsRepository,
            appLockStateManager,
            hasLocationTrackingSupport,
            isAutomotive,
            isFullFlavor,
        )
    }

    @ParameterizedTest
    @EnumSource(NetworkState::class, names = ["READY_INTERNAL", "READY_NET_VALIDATED", "READY_NET_LOCAL"])
    fun `Given active server connected and registered, when network is READY, then navigate to frontend and resync registration`(
        state: NetworkState,
    ) = runTest {
        val activeServer = mockk<Server>(relaxed = true)
        val notActiveServer = mockk<Server>(relaxed = true)

        every { workManager.enqueue(any<OneTimeWorkRequest>()) } returns mockk()

        every { notActiveServer.id } returns 1
        coEvery { serverManager.getServer(ServerManager.SERVER_ID_ACTIVE) } returns activeServer
        coEvery { serverManager.servers() } returns listOf(activeServer, notActiveServer)
        coEvery { serverManager.isRegistered() } returns true
        coEvery { serverManager.authenticationRepository().getSessionState() } returns SessionState.CONNECTED
        val networkStateFlow = MutableStateFlow(state)
        coEvery { networkStatusMonitor.observeNetworkStatus(any()) } returns networkStateFlow

        createViewModel()
        advanceUntilIdle()

        assertEquals(
            LaunchUiState.Ready(FrontendRoute(FrontendTarget.Default, ServerManager.SERVER_ID_ACTIVE)),
            viewModel.uiState.value,
        )
        assertEquals(0, networkStateFlow.subscriptionCount.value)

        // verify resync registration
        verify(exactly = 1) {
            workManager.enqueue(any<OneTimeWorkRequest>())
        }
    }

    @Test
    fun `Given active server connected and registered, when network is CONNECTING, then do not navigate but continue observing network changes`() = runTest {
        val server = mockk<Server>(relaxed = true)
        coEvery { serverManager.getServer(ServerManager.SERVER_ID_ACTIVE) } returns server
        coEvery { serverManager.isRegistered() } returns true
        coEvery { serverManager.authenticationRepository().getSessionState() } returns SessionState.CONNECTED
        val networkStateFlow = MutableStateFlow(NetworkState.CONNECTING)
        coEvery { networkStatusMonitor.observeNetworkStatus(any()) } returns networkStateFlow

        createViewModel()
        advanceUntilIdle()

        assertEquals(LaunchUiState.Loading, viewModel.uiState.value)
        assertEquals(1, networkStateFlow.subscriptionCount.value)
    }

    @Test
    fun `Given active server connected and registered, when network is UNAVAILABLE, then show network unavailable but continue observing network changes`() = runTest {
        val server = mockk<Server>(relaxed = true)
        coEvery { serverManager.getServer(ServerManager.SERVER_ID_ACTIVE) } returns server
        coEvery { serverManager.isRegistered() } returns true
        coEvery { serverManager.authenticationRepository().getSessionState() } returns SessionState.CONNECTED
        val networkStateFlow = MutableStateFlow(NetworkState.UNAVAILABLE)
        coEvery { networkStatusMonitor.observeNetworkStatus(any()) } returns networkStateFlow

        createViewModel()
        advanceUntilIdle()

        assertEquals(LaunchUiState.NetworkUnavailable, viewModel.uiState.value)
        assertEquals(1, networkStateFlow.subscriptionCount.value)
    }

    @Test
    fun `Given active server connected and registered, when network is CONNECTING then READY, then navigate to frontend and resync registrations`() = runTest {
        val server = mockk<Server>(relaxed = true)

        every { workManager.enqueue(any<OneTimeWorkRequest>()) } returns mockk()

        coEvery { serverManager.getServer(ServerManager.SERVER_ID_ACTIVE) } returns server
        coEvery { serverManager.isRegistered() } returns true
        coEvery { serverManager.authenticationRepository().getSessionState() } returns SessionState.CONNECTED
        val networkStateFlow = MutableStateFlow(NetworkState.CONNECTING)
        coEvery { networkStatusMonitor.observeNetworkStatus(any()) } returns networkStateFlow

        createViewModel()
        advanceUntilIdle()
        assertEquals(LaunchUiState.Loading, viewModel.uiState.value)
        assertEquals(1, networkStateFlow.subscriptionCount.value)

        networkStateFlow.emit(NetworkState.READY_NET_VALIDATED)
        advanceUntilIdle()

        assertEquals(
            LaunchUiState.Ready(FrontendRoute(FrontendTarget.Default, ServerManager.SERVER_ID_ACTIVE)),
            viewModel.uiState.value,
        )
        assertEquals(0, networkStateFlow.subscriptionCount.value)

        // verify resync registration
        verify(exactly = 1) {
            workManager.enqueue(any<OneTimeWorkRequest>())
        }
    }

    @Test
    fun `Given no active server, when creating viewModel, then navigate to onboarding`() = runTest {
        coEvery { serverManager.getServer(ServerManager.SERVER_ID_ACTIVE) } returns null

        createViewModel()
        advanceUntilIdle()

        assertEquals(
            LaunchUiState.Ready(
                OnboardingRoute(
                    hasLocationTracking = false,
                    urlToOnboard = null,
                    hideExistingServers = false,
                    skipWelcome = false,
                ),
            ),
            viewModel.uiState.value,
        )
    }

    @Test
    fun `Given server not registered, when creating viewModel, then navigate to onboarding`() = runTest {
        val server = mockk<Server>(relaxed = true)
        coEvery { serverManager.getServer(ServerManager.SERVER_ID_ACTIVE) } returns server
        coEvery { serverManager.isRegistered() } returns false

        createViewModel()
        advanceUntilIdle()

        assertEquals(
            LaunchUiState.Ready(
                OnboardingRoute(
                    hasLocationTracking = false,
                    urlToOnboard = null,
                    hideExistingServers = false,
                    skipWelcome = false,
                ),
            ),
            viewModel.uiState.value,
        )
    }

    @Test
    fun `Given session not connected, when creating viewModel, then navigate to onboarding`() = runTest {
        val server = mockk<Server>(relaxed = true)
        coEvery { serverManager.getServer(ServerManager.SERVER_ID_ACTIVE) } returns server
        coEvery { serverManager.isRegistered() } returns true
        coEvery { serverManager.authenticationRepository().getSessionState() } returns SessionState.ANONYMOUS

        createViewModel()
        advanceUntilIdle()

        assertEquals(
            LaunchUiState.Ready(
                OnboardingRoute(
                    hasLocationTracking = false,
                    urlToOnboard = null,
                    hideExistingServers = false,
                    skipWelcome = false,
                ),
            ),
            viewModel.uiState.value,
        )
    }

    @Test
    fun `Given IllegalStateException thrown while getting auth repository, when creating viewModel, then navigate to onboarding`() = runTest {
        coEvery { serverManager.getServer(ServerManager.SERVER_ID_ACTIVE) } returns null
        coEvery { serverManager.isRegistered() } returns true
        coEvery { serverManager.authenticationRepository().getSessionState() } throws IllegalStateException("server not found")

        createViewModel()
        advanceUntilIdle()

        assertEquals(
            LaunchUiState.Ready(
                OnboardingRoute(
                    hasLocationTracking = false,
                    urlToOnboard = null,
                    hideExistingServers = false,
                    skipWelcome = false,
                ),
            ),
            viewModel.uiState.value,
        )
    }

    @Test
    fun `given invalid servers, when creating viewModel, then cleanup servers`() = runTest {
        val invalidServer = Server(
            id = 1,
            _name = "Invalid Server",
            connection = ServerConnectionInfo(
                externalUrl = "http://invalid.com",
            ),
            session = ServerSessionInfo(),
            user = ServerUserInfo(
                id = null,
                name = null,
                isOwner = false,
                isAdmin = false,
            ),
        )
        val connectedServer = Server(
            id = 2,
            _name = "Valid Server",
            connection = ServerConnectionInfo(
                externalUrl = "http://valid.com",
            ),
            session = ServerSessionInfo(),
            user = ServerUserInfo(
                id = null,
                name = null,
                isOwner = false,
                isAdmin = false,
            ),
        )
        coEvery { serverManager.servers() } returns listOf(invalidServer, connectedServer)
        coEvery { serverManager.authenticationRepository(invalidServer.id).getSessionState() } returns SessionState.ANONYMOUS
        coEvery { serverManager.authenticationRepository(connectedServer.id).getSessionState() } returns SessionState.CONNECTED

        createViewModel()
        advanceUntilIdle()

        coVerify { serverManager.removeServer(1) }
        coVerify(exactly = 1) { serverManager.removeServer(any()) }
    }

    @Test
    fun `Given Loading state, when calling shouldShowSplashScreen, then return true`() = runTest {
        createViewModel()

        assertTrue(viewModel.shouldShowSplashScreen())
    }

    @Test
    fun `Given Ready state, when calling shouldShowSplashScreen, then return false`() = runTest {
        coEvery { serverManager.getServer(ServerManager.SERVER_ID_ACTIVE) } returns null

        createViewModel()
        advanceUntilIdle()

        assertTrue(viewModel.uiState.value is LaunchUiState.Ready)
        assertFalse(viewModel.shouldShowSplashScreen())
    }

    @ParameterizedTest
    @CsvSource(
        "false, true, false",
        "true, false, false",
        "false, false, true",
        "true, true, true",
    )
    fun `Given initial deep link is OpenOnboarding when creating viewModel, then navigate to onboarding with the server url`(
        hideExistingServers: Boolean,
        skipWelcome: Boolean,
        hasLocationTrackingSupport: Boolean,
    ) = runTest {
        createViewModel(
            initialDeepLink = LaunchActivity.DeepLink.OpenOnboarding(
                "http://homeassistant.io",
                hideExistingServers = hideExistingServers,
                skipWelcome = skipWelcome,
            ),
            hasLocationTrackingSupport = hasLocationTrackingSupport,
        )
        advanceUntilIdle()
        assertEquals(
            LaunchUiState.Ready(
                OnboardingRoute(
                    hasLocationTracking = hasLocationTrackingSupport,
                    urlToOnboard = "http://homeassistant.io",
                    hideExistingServers = hideExistingServers,
                    skipWelcome = skipWelcome,
                ),
            ),
            viewModel.uiState.value,
        )
    }

    @Test
    fun `Given initial deep link is OpenInvitation when creating viewModel, then navigate to onboarding from invitation with the server url`() = runTest {
        createViewModel(
            initialDeepLink = LaunchActivity.DeepLink.OpenInvitation("http://homeassistant.io"),
            hasLocationTrackingSupport = true,
        )
        advanceUntilIdle()
        assertEquals(
            LaunchUiState.Ready(
                OnboardingRoute(
                    hasLocationTracking = true,
                    urlToOnboard = "http://homeassistant.io",
                    fromInvitation = true,
                ),
            ),
            viewModel.uiState.value,
        )
    }

    @Test
    fun `Given initial deep link is NavigateTo when creating viewModel, then navigate to frontend with the server id and path`() = runTest {
        val serverId = 42
        val server = mockk<Server>(relaxed = true)
        every { workManager.enqueue(any<OneTimeWorkRequest>()) } returns mockk()

        coEvery { serverManager.getServer(serverId) } returns server
        coEvery { serverManager.isRegistered() } returns true
        coEvery { serverManager.authenticationRepository().getSessionState() } returns SessionState.CONNECTED
        val networkStateFlow = MutableStateFlow(NetworkState.READY_NET_VALIDATED)
        coEvery { networkStatusMonitor.observeNetworkStatus(any()) } returns networkStateFlow

        createViewModel(LaunchActivity.DeepLink.NavigateTo(FrontendTarget.Path("/path"), serverId))
        advanceUntilIdle()
        assertEquals(
            LaunchUiState.Ready(FrontendRoute(FrontendTarget.Path("/path"), serverId)),
            viewModel.uiState.value,
        )
    }

    @Test
    fun `Given initial deep link is OpenWearOnboarding and full flavor, when creating viewModel, then navigate to wear onboarding`() = runTest {
        createViewModel(
            initialDeepLink = LaunchActivity.DeepLink.OpenWearOnboarding("ha_wear", "http://ha"),
            hasLocationTrackingSupport = true,
        )
        advanceUntilIdle()
        assertEquals(
            LaunchUiState.Ready(WearOnboardingRoute("ha_wear", "http://ha")),
            viewModel.uiState.value,
        )
    }

    @Test
    fun `Given initial deep link is OpenWearOnboarding and minimal flavor, when creating viewModel, then show wear unsupported`() = runTest {
        createViewModel(
            initialDeepLink = LaunchActivity.DeepLink.OpenWearOnboarding("ha_wear", "http://ha"),
            hasLocationTrackingSupport = false,
        )
        advanceUntilIdle()
        assertEquals(
            LaunchUiState.WearUnsupported,
            viewModel.uiState.value,
        )
    }

    @Test
    fun `Given isAutomotive is true, when network is READY, then navigate to automotive route`() = runTest {
        val server = mockk<Server>(relaxed = true)

        every { workManager.enqueue(any<OneTimeWorkRequest>()) } returns mockk()

        coEvery { serverManager.getServer(ServerManager.SERVER_ID_ACTIVE) } returns server
        coEvery { serverManager.isRegistered() } returns true
        coEvery { serverManager.authenticationRepository().getSessionState() } returns SessionState.CONNECTED
        val networkStateFlow = MutableStateFlow(NetworkState.READY_NET_VALIDATED)
        coEvery { networkStatusMonitor.observeNetworkStatus(any()) } returns networkStateFlow

        createViewModel(isAutomotive = true)
        advanceUntilIdle()

        assertEquals(
            LaunchUiState.Ready(AutomotiveRoute),
            viewModel.uiState.value,
        )
    }

    @Test
    fun `Given isAutomotive is true but isFullFlavor is false, when network is READY, then navigate to frontend route`() = runTest {
        val server = mockk<Server>(relaxed = true)

        every { workManager.enqueue(any<OneTimeWorkRequest>()) } returns mockk()

        coEvery { serverManager.getServer(ServerManager.SERVER_ID_ACTIVE) } returns server
        coEvery { serverManager.isRegistered() } returns true
        coEvery { serverManager.authenticationRepository().getSessionState() } returns SessionState.CONNECTED
        val networkStateFlow = MutableStateFlow(NetworkState.READY_NET_VALIDATED)
        coEvery { networkStatusMonitor.observeNetworkStatus(any()) } returns networkStateFlow

        createViewModel(isAutomotive = true, isFullFlavor = false)
        advanceUntilIdle()

        assertEquals(
            LaunchUiState.Ready(FrontendRoute(FrontendTarget.Default, ServerManager.SERVER_ID_ACTIVE)),
            viewModel.uiState.value,
        )
    }

    @Test
    fun `Given network is UNAVAILABLE then READY, when observing network, then navigate to frontend after recovery`() = runTest {
        val server = mockk<Server>(relaxed = true)

        every { workManager.enqueue(any<OneTimeWorkRequest>()) } returns mockk()

        coEvery { serverManager.getServer(ServerManager.SERVER_ID_ACTIVE) } returns server
        coEvery { serverManager.isRegistered() } returns true
        coEvery { serverManager.authenticationRepository().getSessionState() } returns SessionState.CONNECTED
        val networkStateFlow = MutableStateFlow(NetworkState.UNAVAILABLE)
        coEvery { networkStatusMonitor.observeNetworkStatus(any()) } returns networkStateFlow

        createViewModel()
        advanceUntilIdle()

        assertEquals(LaunchUiState.NetworkUnavailable, viewModel.uiState.value)
        assertEquals(1, networkStateFlow.subscriptionCount.value)

        networkStateFlow.emit(NetworkState.READY_INTERNAL)
        advanceUntilIdle()

        assertEquals(
            LaunchUiState.Ready(FrontendRoute(FrontendTarget.Default, ServerManager.SERVER_ID_ACTIVE)),
            viewModel.uiState.value,
        )
        assertEquals(0, networkStateFlow.subscriptionCount.value)

        verify(exactly = 1) {
            workManager.enqueue(any<OneTimeWorkRequest>())
        }
    }

    @Test
    fun `Given initial deep link is OpenOnboarding with null url, when creating viewModel, then navigate to onboarding without url`() = runTest {
        createViewModel(
            initialDeepLink = LaunchActivity.DeepLink.OpenOnboarding(
                urlToOnboard = null,
                hideExistingServers = false,
                skipWelcome = false,
            ),
            hasLocationTrackingSupport = true,
        )
        advanceUntilIdle()

        assertEquals(
            LaunchUiState.Ready(
                OnboardingRoute(
                    hasLocationTracking = true,
                    urlToOnboard = null,
                    hideExistingServers = false,
                    skipWelcome = false,
                ),
            ),
            viewModel.uiState.value,
        )
    }

    @Test
    fun `Given valid connected servers, when cleaning up servers, then do not remove connected servers`() = runTest {
        val connectedServer1 = Server(
            id = 1,
            _name = "Connected Server 1",
            connection = ServerConnectionInfo(externalUrl = "http://server1.com"),
            session = ServerSessionInfo(),
            user = ServerUserInfo(id = null, name = null, isOwner = false, isAdmin = false),
        )
        val connectedServer2 = Server(
            id = 2,
            _name = "Connected Server 2",
            connection = ServerConnectionInfo(externalUrl = "http://server2.com"),
            session = ServerSessionInfo(),
            user = ServerUserInfo(id = null, name = null, isOwner = false, isAdmin = false),
        )

        coEvery { serverManager.servers() } returns listOf(connectedServer1, connectedServer2)
        coEvery { serverManager.authenticationRepository(connectedServer1.id).getSessionState() } returns SessionState.CONNECTED
        coEvery { serverManager.authenticationRepository(connectedServer2.id).getSessionState() } returns SessionState.CONNECTED

        createViewModel()
        advanceUntilIdle()

        coVerify(exactly = 0) { serverManager.removeServer(any()) }
    }

    @Test
    fun `Given initial deep link is NavigateTo with null path, when server is connected, then navigate to frontend without path`() = runTest {
        val serverId = 5
        val server = mockk<Server>(relaxed = true)
        every { workManager.enqueue(any<OneTimeWorkRequest>()) } returns mockk()

        coEvery { serverManager.getServer(serverId) } returns server
        coEvery { serverManager.isRegistered() } returns true
        coEvery { serverManager.authenticationRepository().getSessionState() } returns SessionState.CONNECTED
        val networkStateFlow = MutableStateFlow(NetworkState.READY_NET_VALIDATED)
        coEvery { networkStatusMonitor.observeNetworkStatus(any()) } returns networkStateFlow

        createViewModel(LaunchActivity.DeepLink.NavigateTo(FrontendTarget.Default, serverId))
        advanceUntilIdle()

        assertEquals(
            LaunchUiState.Ready(FrontendRoute(FrontendTarget.Default, serverId)),
            viewModel.uiState.value,
        )
    }

    @Test
    fun `Given initial deep link is OpenWearOnboarding with null url, when full flavor, then navigate to wear onboarding without url`() = runTest {
        createViewModel(
            initialDeepLink = LaunchActivity.DeepLink.OpenWearOnboarding(wearName = "Pixel Watch", urlToOnboard = null),
            hasLocationTrackingSupport = true,
        )
        advanceUntilIdle()

        assertEquals(
            LaunchUiState.Ready(WearOnboardingRoute(wearName = "Pixel Watch", urlToOnboard = null)),
            viewModel.uiState.value,
        )
    }

    @Test
    fun `Given fullscreen enabled when observed then isFullScreen is true`() = runTest {
        fullScreenEnabledFlow.value = true
        createViewModel()
        advanceUntilIdle()

        assertTrue(viewModel.isFullScreen.value)
    }

    @Test
    fun `Given fullscreen disabled when observed then isFullScreen is false`() = runTest {
        fullScreenEnabledFlow.value = false
        createViewModel()
        advanceUntilIdle()

        assertFalse(viewModel.isFullScreen.value)
    }

    @Test
    fun `Given fullscreen preference changes then isFullScreen updates reactively`() = runTest {
        fullScreenEnabledFlow.value = false
        createViewModel()
        advanceUntilIdle()

        assertFalse(viewModel.isFullScreen.value)

        fullScreenEnabledFlow.value = true
        advanceUntilIdle()

        assertTrue(viewModel.isFullScreen.value)
    }

    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun `Given refreshAppLockState when manager reports lock state then appLockState reflects it`(
        locked: Boolean,
    ) = runTest {
        coEvery { appLockStateManager.isAppLocked() } returns locked
        createViewModel()

        viewModel.refreshAppLockState()
        advanceUntilIdle()

        if (locked) {
            assertTrue(viewModel.appLockState.value is AppLockUiState.Locked)
        } else {
            assertEquals(AppLockUiState.Unlocked, viewModel.appLockState.value)
        }
    }

    @Test
    fun `Given a new view model when the lock was never checked then the content is covered until the first check`() = runTest {
        coEvery { appLockStateManager.isAppLocked() } returns false
        createViewModel()
        advanceUntilIdle()
        assertEquals(AppLockUiState.Unknown, viewModel.appLockState.value)

        viewModel.refreshAppLockState()
        advanceUntilIdle()

        assertEquals(AppLockUiState.Unlocked, viewModel.appLockState.value)
    }

    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun `Given unlocked content when refreshAppLockState starts then it is covered before the check returns only with app lock on`(
        lockEnabled: Boolean,
    ) = runTest {
        appLockEnabledFlow.value = lockEnabled
        coEvery { appLockStateManager.isAppLocked() } returns false
        createViewModel()
        viewModel.refreshAppLockState()
        advanceUntilIdle()
        assertEquals(AppLockUiState.Unlocked, viewModel.appLockState.value)

        // The check runs on viewModelScope, so with a StandardTestDispatcher it has not returned yet.
        viewModel.refreshAppLockState()

        val expected = if (lockEnabled) AppLockUiState.Unknown else AppLockUiState.Unlocked
        assertEquals(expected, viewModel.appLockState.value)
    }

    @Test
    fun `Given locked content when refreshAppLockState starts then it stays locked before the check returns`() = runTest {
        appLockEnabledFlow.value = true
        coEvery { appLockStateManager.isAppLocked() } returns true
        createViewModel()
        viewModel.refreshAppLockState()
        advanceUntilIdle()
        val lockedState = viewModel.appLockState.value
        assertTrue(lockedState is AppLockUiState.Locked)

        // The check runs on viewModelScope, so with a StandardTestDispatcher it has not returned yet.
        viewModel.refreshAppLockState()

        assertEquals(lockedState, viewModel.appLockState.value)

        advanceUntilIdle()
        assertEquals(lockedState, viewModel.appLockState.value)
    }

    @Test
    fun `Given locked content when onAppPaused and refreshAppLockState occur during device credential prompt then onAuthenticated with original generation still unlocks`() = runTest {
        appLockEnabledFlow.value = true
        coEvery { appLockStateManager.isAppLocked() } returns true
        createViewModel()
        viewModel.refreshAppLockState()
        advanceUntilIdle()
        val locked = viewModel.appLockState.value as AppLockUiState.Locked

        // ConfirmDeviceCredentialActivity stops and restarts LaunchActivity before returning SUCCESS
        viewModel.onAppPaused()
        viewModel.refreshAppLockState()
        advanceUntilIdle()
        assertEquals(locked, viewModel.appLockState.value)

        viewModel.onAuthenticated(locked.generation)
        advanceUntilIdle()

        coVerify { appLockStateManager.setAppActive(active = true) }
        assertEquals(AppLockUiState.Unlocked, viewModel.appLockState.value)
    }

    @Test
    fun `Given a lock check still running when a newer one ends then its late result is ignored`() = runTest {
        val olderCheck = CompletableDeferred<Boolean>()
        val newerCheck = CompletableDeferred<Boolean>()
        coEvery { appLockStateManager.isAppLocked() } coAnswers { olderCheck.await() } coAndThen { newerCheck.await() }
        createViewModel()
        viewModel.refreshAppLockState()
        advanceUntilIdle()
        viewModel.refreshAppLockState()
        advanceUntilIdle()

        newerCheck.complete(true)
        advanceUntilIdle()
        olderCheck.complete(false)
        advanceUntilIdle()

        assertTrue(viewModel.appLockState.value is AppLockUiState.Locked)
    }

    @Test
    fun `Given app lock enabled flow emits then isAppLockEnabled reflects the change without a refresh`() = runTest {
        createViewModel()
        advanceUntilIdle()
        assertFalse(viewModel.isAppLockEnabled.value)

        appLockEnabledFlow.value = true
        advanceUntilIdle()

        assertTrue(viewModel.isAppLockEnabled.value)
    }

    @Test
    fun `Given onAppPaused when invoked then manager is told app is inactive`() = runTest {
        createViewModel()

        viewModel.onAppPaused()
        advanceUntilIdle()

        coVerify { appLockStateManager.setAppActive(active = false) }
    }

    @Test
    fun `Given onAuthenticated when invoked then manager is told app is active and appLockState is unlocked`() = runTest {
        coEvery { appLockStateManager.isAppLocked() } returns true
        createViewModel()
        viewModel.refreshAppLockState()
        advanceUntilIdle()
        val locked = viewModel.appLockState.value as AppLockUiState.Locked

        viewModel.onAuthenticated(locked.generation)
        advanceUntilIdle()

        coVerify { appLockStateManager.setAppActive(active = true) }
        assertEquals(AppLockUiState.Unlocked, viewModel.appLockState.value)
    }

    @Test
    fun `Given fullscreen preference off when fullscreen is requested then isFullScreen is true`() = runTest {
        fullScreenEnabledFlow.value = false
        createViewModel()
        advanceUntilIdle()

        viewModel.onFullscreenRequested(fullscreen = true)
        advanceUntilIdle()

        assertTrue(viewModel.isFullScreen.value)
    }

    @Test
    fun `Given fullscreen preference off when fullscreen request is cleared then isFullScreen is false`() = runTest {
        fullScreenEnabledFlow.value = false
        createViewModel()
        viewModel.onFullscreenRequested(fullscreen = true)
        advanceUntilIdle()

        viewModel.onFullscreenRequested(fullscreen = false)
        advanceUntilIdle()

        assertFalse(viewModel.isFullScreen.value)
    }

    @Test
    fun `Given fullscreen preference on when fullscreen request is cleared then isFullScreen stays true`() = runTest {
        fullScreenEnabledFlow.value = true
        createViewModel()
        viewModel.onFullscreenRequested(fullscreen = true)
        advanceUntilIdle()

        viewModel.onFullscreenRequested(fullscreen = false)
        advanceUntilIdle()

        assertTrue(viewModel.isFullScreen.value)
    }

    @Test
    fun `Given fullscreen request is active when preference turns off then isFullScreen stays true`() = runTest {
        fullScreenEnabledFlow.value = true
        createViewModel()
        viewModel.onFullscreenRequested(fullscreen = true)
        advanceUntilIdle()

        fullScreenEnabledFlow.value = false
        advanceUntilIdle()

        assertTrue(viewModel.isFullScreen.value)
    }

    @Test
    fun `Given no pip readiness reported when initialized then pipReadiness is null`() = runTest {
        createViewModel()
        advanceUntilIdle()

        assertNull(viewModel.pipReadiness.value)
    }

    @Test
    fun `Given onPipReadinessChanged with non-null when called then pipReadiness reflects it`() = runTest {
        createViewModel()
        advanceUntilIdle()

        val readiness = PipReadiness(
            aspectRatio = Rational(16, 9),
            sourceRect = Rect(0, 0, 1920, 1080),
        )
        viewModel.onPipReadinessChanged(readiness)
        advanceUntilIdle()

        assertEquals(readiness, viewModel.pipReadiness.value)
    }

    @Test
    fun `Given non-null then null when reported then pipReadiness round-trips`() = runTest {
        createViewModel()
        advanceUntilIdle()

        viewModel.onPipReadinessChanged(PipReadiness(aspectRatio = Rational(16, 9)))
        viewModel.onPipReadinessChanged(null)
        advanceUntilIdle()

        assertNull(viewModel.pipReadiness.value)
    }

    @Test
    fun `Given ready state when onNewDeepLink receives NavigateTo then emits navigation event`() = runTest {
        val server = mockk<Server>(relaxed = true) { every { id } returns 1 }
        every { workManager.enqueue(any<OneTimeWorkRequest>()) } returns mockk()
        coEvery { serverManager.getServer(any<Int>()) } returns server
        coEvery { serverManager.isRegistered() } returns true
        coEvery { serverManager.authenticationRepository().getSessionState() } returns SessionState.CONNECTED
        coEvery { networkStatusMonitor.observeNetworkStatus(any()) } returns MutableStateFlow(NetworkState.READY_NET_LOCAL)

        createViewModel()
        advanceUntilIdle()
        assertEquals(
            LaunchUiState.Ready(FrontendRoute(FrontendTarget.Default, ServerManager.SERVER_ID_ACTIVE)),
            viewModel.uiState.value,
        )

        val target = FrontendTarget.EntityMoreInfo("media_player.living_room")
        viewModel.navigationEvents.test {
            viewModel.onNewDeepLink(LaunchActivity.DeepLink.NavigateTo(target, serverId = 1))
            advanceUntilIdle()

            assertEquals(FrontendRoute(target, serverId = 1), awaitItem())
            expectNoEvents()
        }
    }

    @Test
    fun `Given ready state when onNewDeepLink receives same NavigateTo twice then emits navigation event both times`() = runTest {
        val server = mockk<Server>(relaxed = true) { every { id } returns 1 }
        every { workManager.enqueue(any<OneTimeWorkRequest>()) } returns mockk()
        coEvery { serverManager.getServer(any<Int>()) } returns server
        coEvery { serverManager.isRegistered() } returns true
        coEvery { serverManager.authenticationRepository().getSessionState() } returns SessionState.CONNECTED
        coEvery { networkStatusMonitor.observeNetworkStatus(any()) } returns MutableStateFlow(NetworkState.READY_NET_LOCAL)

        createViewModel()
        advanceUntilIdle()

        val target = FrontendTarget.EntityMoreInfo("media_player.living_room")
        viewModel.navigationEvents.test {
            viewModel.onNewDeepLink(LaunchActivity.DeepLink.NavigateTo(target, serverId = 1))
            advanceUntilIdle()
            assertEquals(FrontendRoute(target, serverId = 1), awaitItem())

            viewModel.onNewDeepLink(LaunchActivity.DeepLink.NavigateTo(target, serverId = 1))
            advanceUntilIdle()
            assertEquals(FrontendRoute(target, serverId = 1), awaitItem())
            expectNoEvents()
        }
    }

    @Test
    fun `Given loading state when onNewDeepLink receives NavigateTo then replaces initial resolution`() = runTest {
        val server = mockk<Server>(relaxed = true) { every { id } returns 1 }
        every { workManager.enqueue(any<OneTimeWorkRequest>()) } returns mockk()
        coEvery { serverManager.getServer(any<Int>()) } returns server
        coEvery { serverManager.isRegistered() } returns true
        coEvery { serverManager.authenticationRepository().getSessionState() } returns SessionState.CONNECTED
        val networkStateFlow = MutableStateFlow(NetworkState.CONNECTING)
        coEvery { networkStatusMonitor.observeNetworkStatus(any()) } returns networkStateFlow

        createViewModel()
        advanceUntilIdle()
        assertEquals(LaunchUiState.Loading, viewModel.uiState.value)

        val target = FrontendTarget.EntityMoreInfo("media_player.living_room")
        viewModel.navigationEvents.test {
            viewModel.onNewDeepLink(LaunchActivity.DeepLink.NavigateTo(target, serverId = 1))
            networkStateFlow.value = NetworkState.READY_NET_LOCAL
            advanceUntilIdle()

            assertEquals(LaunchUiState.Ready(FrontendRoute(target, serverId = 1)), viewModel.uiState.value)
            expectNoEvents()
        }
    }

    @Test
    fun `Given ready state when onNewDeepLink hits NetworkUnavailable then recovers to Ready`() = runTest {
        val server = mockk<Server>(relaxed = true) { every { id } returns 1 }
        every { workManager.enqueue(any<OneTimeWorkRequest>()) } returns mockk()
        coEvery { serverManager.getServer(any<Int>()) } returns server
        coEvery { serverManager.isRegistered() } returns true
        coEvery { serverManager.authenticationRepository().getSessionState() } returns SessionState.CONNECTED
        val networkStateFlow = MutableStateFlow(NetworkState.READY_NET_LOCAL)
        coEvery { networkStatusMonitor.observeNetworkStatus(any()) } returns networkStateFlow

        createViewModel()
        advanceUntilIdle()

        val target = FrontendTarget.EntityMoreInfo("media_player.living_room")
        networkStateFlow.value = NetworkState.UNAVAILABLE
        viewModel.navigationEvents.test {
            viewModel.onNewDeepLink(LaunchActivity.DeepLink.NavigateTo(target, serverId = 1))
            advanceUntilIdle()
            assertEquals(LaunchUiState.NetworkUnavailable, viewModel.uiState.value)

            networkStateFlow.value = NetworkState.READY_NET_LOCAL
            advanceUntilIdle()

            assertEquals(LaunchUiState.Ready(FrontendRoute(target, serverId = 1)), viewModel.uiState.value)
            assertEquals(FrontendRoute(target, serverId = 1), awaitItem())
            expectNoEvents()
        }
    }

    @Test
    fun `Given ready state when onNewDeepLink receives OpenOnboarding twice then updates uiState then emits navigation event`() = runTest {
        val server = mockk<Server>(relaxed = true) { every { id } returns 1 }
        every { workManager.enqueue(any<OneTimeWorkRequest>()) } returns mockk()
        coEvery { serverManager.getServer(any<Int>()) } returns server
        coEvery { serverManager.isRegistered() } returns true
        coEvery { serverManager.authenticationRepository().getSessionState() } returns SessionState.CONNECTED
        coEvery { networkStatusMonitor.observeNetworkStatus(any()) } returns MutableStateFlow(NetworkState.READY_NET_LOCAL)

        createViewModel(hasLocationTrackingSupport = true)
        advanceUntilIdle()

        val deepLink = LaunchActivity.DeepLink.OpenOnboarding(
            urlToOnboard = "https://ha.local:8123",
            hideExistingServers = true,
            skipWelcome = true,
        )
        val expectedRoute = OnboardingRoute(
            hasLocationTracking = true,
            urlToOnboard = "https://ha.local:8123",
            hideExistingServers = true,
            skipWelcome = true,
            fromInvitation = false,
        )
        viewModel.navigationEvents.test {
            viewModel.onNewDeepLink(deepLink)
            advanceUntilIdle()

            assertEquals(LaunchUiState.Ready(expectedRoute), viewModel.uiState.value)
            assertEquals(expectedRoute, awaitItem())
            expectNoEvents()

            // Repeated identical onboarding request after completing onboarding also emits on navigationEvents
            viewModel.onNewDeepLink(deepLink)
            advanceUntilIdle()

            assertEquals(expectedRoute, awaitItem())
            expectNoEvents()
        }
    }

    @Test
    fun `Given onboarding URL A when onNewDeepLink receives onboarding URL B then updates uiState and emits navigation event`() = runTest {
        val urlA = LaunchActivity.DeepLink.OpenOnboarding(
            urlToOnboard = "https://ha-a.local:8123",
            hideExistingServers = false,
            skipWelcome = true,
        )
        val urlB = LaunchActivity.DeepLink.OpenOnboarding(
            urlToOnboard = "https://ha-b.local:8123",
            hideExistingServers = false,
            skipWelcome = true,
        )
        val expectedRouteB = OnboardingRoute(
            hasLocationTracking = true,
            urlToOnboard = "https://ha-b.local:8123",
            hideExistingServers = false,
            skipWelcome = true,
            fromInvitation = false,
        )

        createViewModel(initialDeepLink = urlA, hasLocationTrackingSupport = true)
        advanceUntilIdle()

        viewModel.navigationEvents.test {
            viewModel.onNewDeepLink(urlB)
            advanceUntilIdle()

            assertEquals(LaunchUiState.Ready(expectedRouteB), viewModel.uiState.value)
            assertEquals(expectedRouteB, awaitItem())
            expectNoEvents()
        }
    }

    @Test
    fun `Given loading unlocked active server when onNewDeepLink targets locked second server then activates and locks target server`() = runTest {
        val server1 = mockk<Server>(relaxed = true) { every { id } returns 1 }
        val server2 = mockk<Server>(relaxed = true) { every { id } returns 2 }
        var activeServer = server1
        val networkStateFlow = MutableStateFlow(NetworkState.CONNECTING)
        every { workManager.enqueue(any<OneTimeWorkRequest>()) } returns mockk()
        coEvery { serverManager.getServer(ServerManager.SERVER_ID_ACTIVE) } answers { activeServer }
        coEvery { serverManager.getServer(2) } returns server2
        coEvery { serverManager.activateServer(2) } answers { activeServer = server2 }
        coEvery { serverManager.isRegistered() } returns true
        coEvery { serverManager.authenticationRepository().getSessionState() } returns SessionState.CONNECTED
        coEvery { networkStatusMonitor.observeNetworkStatus(any()) } returns networkStateFlow
        coEvery { appLockStateManager.isAppLocked(null) } answers { activeServer.id == 2 }

        createViewModel()
        viewModel.refreshAppLockState()
        advanceUntilIdle()
        assertEquals(LaunchUiState.Loading, viewModel.uiState.value)
        assertEquals(AppLockUiState.Unlocked, viewModel.appLockState.value)

        val target = FrontendTarget.EntityMoreInfo("media_player.bedroom")
        viewModel.onNewDeepLink(LaunchActivity.DeepLink.NavigateTo(target, serverId = 2))
        networkStateFlow.value = NetworkState.READY_NET_LOCAL
        advanceUntilIdle()

        coVerify { serverManager.activateServer(2) }
        assertEquals(LaunchUiState.Ready(FrontendRoute(target, serverId = 2)), viewModel.uiState.value)
        assertTrue(viewModel.appLockState.value is AppLockUiState.Locked)
    }

    @Test
    fun `Given unlocked server when warm NavigateTo targets locked server then activates target, updates Recents protection, and re-locks after pause`() = runTest {
        val server1 = mockk<Server>(relaxed = true) { every { id } returns 1 }
        val server2 = mockk<Server>(relaxed = true) { every { id } returns 2 }
        var activeServer = server1
        val lockedByServer = mutableMapOf(1 to false, 2 to true)
        val lockEnabledByServer = mapOf(1 to MutableStateFlow(false), 2 to MutableStateFlow(true))
        every { workManager.enqueue(any<OneTimeWorkRequest>()) } returns mockk()
        coEvery { serverManager.getServer(ServerManager.SERVER_ID_ACTIVE) } answers { activeServer }
        coEvery { serverManager.getServer(2) } returns server2
        coEvery { serverManager.activateServer(2) } answers { activeServer = server2 }
        coEvery { serverManager.isRegistered() } returns true
        coEvery { serverManager.authenticationRepository().getSessionState() } returns SessionState.CONNECTED
        coEvery { networkStatusMonitor.observeNetworkStatus(any()) } returns MutableStateFlow(NetworkState.READY_NET_LOCAL)
        every { appLockStateManager.isAppLockEnabledFlow() } answers { lockEnabledByServer.getValue(activeServer.id) }
        coEvery { appLockStateManager.isAppLocked(null) } answers { lockedByServer.getValue(activeServer.id) }
        coEvery { appLockStateManager.setAppActive(null, true) } answers { lockedByServer[activeServer.id] = false }
        coEvery { appLockStateManager.setAppActive(null, false) } answers { lockedByServer[activeServer.id] = true }

        createViewModel()
        viewModel.refreshAppLockState()
        advanceUntilIdle()
        assertFalse(viewModel.isAppLockEnabled.value)
        assertEquals(AppLockUiState.Unlocked, viewModel.appLockState.value)

        val target = FrontendTarget.EntityMoreInfo("media_player.bedroom")
        viewModel.navigationEvents.test {
            viewModel.onNewDeepLink(LaunchActivity.DeepLink.NavigateTo(target, serverId = 2))
            advanceUntilIdle()

            assertEquals(FrontendRoute(target, serverId = 2), awaitItem())
            assertTrue(viewModel.isAppLockEnabled.value)
            assertTrue(viewModel.appLockState.value is AppLockUiState.Locked)
        }
        coVerify { appLockStateManager.setAppActive(serverId = 1, active = false) }
        coVerify { serverManager.activateServer(2) }

        val locked = viewModel.appLockState.value as AppLockUiState.Locked
        viewModel.onAuthenticated(locked.generation)
        advanceUntilIdle()
        assertEquals(AppLockUiState.Unlocked, viewModel.appLockState.value)

        // Pausing and resuming checks the newly activated server 2 (not old server 1)
        viewModel.onAppPaused()
        advanceUntilIdle()
        viewModel.refreshAppLockState()
        advanceUntilIdle()
        assertTrue(viewModel.appLockState.value is AppLockUiState.Locked)
    }

    @Test
    fun `Given cross-server switch when returning to previous server then covers with Unknown while pending and updates lock state`() = runTest {
        val server1 = mockk<Server>(relaxed = true) { every { id } returns 1 }
        val server2 = mockk<Server>(relaxed = true) { every { id } returns 2 }
        var activeServer = server1
        val lockedByServer = mutableMapOf(1 to false, 2 to false)
        every { workManager.enqueue(any<OneTimeWorkRequest>()) } returns mockk()
        coEvery { serverManager.getServer(ServerManager.SERVER_ID_ACTIVE) } answers { activeServer }
        coEvery { serverManager.getServer(1) } returns server1
        coEvery { serverManager.getServer(2) } returns server2
        coEvery { serverManager.activateServer(1) } answers { activeServer = server1 }
        coEvery { serverManager.activateServer(2) } answers { activeServer = server2 }
        coEvery { serverManager.isRegistered() } returns true
        coEvery { serverManager.authenticationRepository().getSessionState() } returns SessionState.CONNECTED
        coEvery { networkStatusMonitor.observeNetworkStatus(any()) } returns MutableStateFlow(NetworkState.READY_NET_LOCAL)
        coEvery { appLockStateManager.isAppLocked(null) } answers { lockedByServer.getValue(activeServer.id) }
        coEvery { appLockStateManager.setAppActive(serverId = 1, active = false) } answers { lockedByServer[1] = true }

        createViewModel()
        viewModel.refreshAppLockState()
        advanceUntilIdle()
        assertEquals(AppLockUiState.Unlocked, viewModel.appLockState.value)

        viewModel.onNewDeepLink(LaunchActivity.DeepLink.NavigateTo(FrontendTarget.Default, serverId = 2))
        advanceUntilIdle()
        assertEquals(AppLockUiState.Unlocked, viewModel.appLockState.value)

        // Return to server 1 with lock check held pending: must cover with Unknown, then lock
        val returnLockGate = CompletableDeferred<Boolean>()
        coEvery { appLockStateManager.isAppLocked(null) } coAnswers { returnLockGate.await() }
        viewModel.onNewDeepLink(LaunchActivity.DeepLink.NavigateTo(FrontendTarget.Default, serverId = 1))
        runCurrent()
        assertEquals(AppLockUiState.Unknown, viewModel.appLockState.value)

        returnLockGate.complete(true)
        advanceUntilIdle()
        assertTrue(viewModel.appLockState.value is AppLockUiState.Locked)
    }

    @Test
    fun `Given onAuthenticated in flight when cross-server switch arrives then serializes deactivation and does not unlock newer server`() = runTest {
        val server1 = mockk<Server>(relaxed = true) { every { id } returns 1 }
        val server2 = mockk<Server>(relaxed = true) { every { id } returns 2 }
        val server3 = mockk<Server>(relaxed = true) { every { id } returns 3 }
        var activeServer = server1
        val authGate = CompletableDeferred<Unit>()
        every { workManager.enqueue(any<OneTimeWorkRequest>()) } returns mockk()
        coEvery { serverManager.getServer(ServerManager.SERVER_ID_ACTIVE) } answers { activeServer }
        coEvery { serverManager.getServer(2) } returns server2
        coEvery { serverManager.getServer(3) } returns server3
        coEvery { serverManager.activateServer(2) } answers { activeServer = server2 }
        coEvery { serverManager.activateServer(3) } answers { activeServer = server3 }
        coEvery { serverManager.isRegistered() } returns true
        coEvery { serverManager.authenticationRepository().getSessionState() } returns SessionState.CONNECTED
        coEvery { networkStatusMonitor.observeNetworkStatus(any()) } returns MutableStateFlow(NetworkState.READY_NET_LOCAL)
        coEvery { appLockStateManager.isAppLocked(null) } answers { activeServer.id != 1 }
        coEvery { appLockStateManager.setAppActive(null, true) } coAnswers { authGate.await() }

        createViewModel()
        viewModel.refreshAppLockState()
        advanceUntilIdle()

        viewModel.onNewDeepLink(LaunchActivity.DeepLink.NavigateTo(FrontendTarget.Default, serverId = 2))
        advanceUntilIdle()
        val server2Locked = viewModel.appLockState.value as AppLockUiState.Locked

        // Start authenticating server 2 (holds appLockMutex), then switch to locked server 3
        viewModel.onAuthenticated(server2Locked.generation)
        runCurrent()
        viewModel.onNewDeepLink(LaunchActivity.DeepLink.NavigateTo(FrontendTarget.Default, serverId = 3))
        runCurrent()

        authGate.complete(Unit)
        advanceUntilIdle()

        // Server 2 was deactivated after auth completed, server 3 is active and locked
        coVerify { appLockStateManager.setAppActive(serverId = 2, active = false) }
        coVerify { serverManager.activateServer(3) }
        assertTrue(viewModel.appLockState.value is AppLockUiState.Locked)
    }

    @Test
    fun `Given cross-server switch holding mutex when previous server onAuthenticated queues then does not activate new server`() = runTest {
        val server1 = mockk<Server>(relaxed = true) { every { id } returns 1 }
        val server2 = mockk<Server>(relaxed = true) { every { id } returns 2 }
        val server3 = mockk<Server>(relaxed = true) { every { id } returns 3 }
        var activeServer = server1
        val lockedByServer = mutableMapOf(1 to false, 2 to true, 3 to true)
        val activateServer3Gate = CompletableDeferred<Unit>()
        every { workManager.enqueue(any<OneTimeWorkRequest>()) } returns mockk()
        coEvery { serverManager.getServer(ServerManager.SERVER_ID_ACTIVE) } answers { activeServer }
        coEvery { serverManager.getServer(2) } returns server2
        coEvery { serverManager.getServer(3) } returns server3
        coEvery { serverManager.activateServer(2) } answers { activeServer = server2 }
        coEvery { serverManager.activateServer(3) } coAnswers {
            activateServer3Gate.await()
            activeServer = server3
        }
        coEvery { serverManager.isRegistered() } returns true
        coEvery { serverManager.authenticationRepository().getSessionState() } returns SessionState.CONNECTED
        coEvery { networkStatusMonitor.observeNetworkStatus(any()) } returns MutableStateFlow(NetworkState.READY_NET_LOCAL)
        coEvery { appLockStateManager.isAppLocked(null) } answers { lockedByServer.getValue(activeServer.id) }
        coEvery { appLockStateManager.setAppActive(null, true) } answers { lockedByServer[activeServer.id] = false }

        createViewModel()
        viewModel.refreshAppLockState()
        advanceUntilIdle()

        viewModel.onNewDeepLink(LaunchActivity.DeepLink.NavigateTo(FrontendTarget.Default, serverId = 2))
        advanceUntilIdle()
        val server2Locked = viewModel.appLockState.value as AppLockUiState.Locked

        // Start switching to server 3 (holds appLockMutex), then previous server 2's auth completes
        viewModel.appLockState.test {
            assertEquals(server2Locked, awaitItem())

            viewModel.onNewDeepLink(LaunchActivity.DeepLink.NavigateTo(FrontendTarget.Default, serverId = 3))
            runCurrent()
            viewModel.onAuthenticated(server2Locked.generation)
            runCurrent()

            activateServer3Gate.complete(Unit)
            advanceUntilIdle()

            // Transitions through Unknown back to Locked with a new generation so AppLockEffect re-prompts
            assertEquals(AppLockUiState.Unknown, awaitItem())
            val server3Locked = awaitItem() as AppLockUiState.Locked
            assertTrue(server3Locked.generation > server2Locked.generation)
            expectNoEvents()
        }

        // Server 2's stale generation must not mark server 3 active even if delivered after switch finishes
        viewModel.onAuthenticated(server2Locked.generation)
        advanceUntilIdle()
        coVerify(exactly = 0) { appLockStateManager.setAppActive(null, true) }
        assertTrue(viewModel.appLockState.value is AppLockUiState.Locked)
    }

    @Test
    fun `Given deep link cancelled during activateServer when repeated tap targets same server then lock and Recents protection still refresh`() = runTest {
        val server1 = mockk<Server>(relaxed = true) { every { id } returns 1 }
        val server2 = mockk<Server>(relaxed = true) { every { id } returns 2 }
        var activeServer = server1
        val activateGate = CompletableDeferred<Unit>()
        val lockEnabledByServer = mapOf(1 to MutableStateFlow(false), 2 to MutableStateFlow(true))
        every { workManager.enqueue(any<OneTimeWorkRequest>()) } returns mockk()
        coEvery { serverManager.getServer(ServerManager.SERVER_ID_ACTIVE) } answers { activeServer }
        coEvery { serverManager.getServer(2) } returns server2
        coEvery { serverManager.activateServer(2) } coAnswers {
            activateGate.await()
            activeServer = server2
        }
        coEvery { serverManager.isRegistered() } returns true
        coEvery { serverManager.authenticationRepository().getSessionState() } returns SessionState.CONNECTED
        coEvery { networkStatusMonitor.observeNetworkStatus(any()) } returns MutableStateFlow(NetworkState.READY_NET_LOCAL)
        every { appLockStateManager.isAppLockEnabledFlow() } answers { lockEnabledByServer.getValue(activeServer.id) }
        coEvery { appLockStateManager.isAppLocked(null) } answers { activeServer.id == 2 }

        createViewModel()
        viewModel.refreshAppLockState()
        advanceUntilIdle()
        assertFalse(viewModel.isAppLockEnabled.value)
        assertEquals(AppLockUiState.Unlocked, viewModel.appLockState.value)

        // First tap enters activateServer(2), then a repeated tap cancels the first deepLinkJob
        viewModel.onNewDeepLink(LaunchActivity.DeepLink.NavigateTo(FrontendTarget.Default, serverId = 2))
        runCurrent()
        viewModel.onNewDeepLink(LaunchActivity.DeepLink.NavigateTo(FrontendTarget.Default, serverId = 2))
        runCurrent()

        activateGate.complete(Unit)
        advanceUntilIdle()

        assertTrue(viewModel.isAppLockEnabled.value)
        assertTrue(viewModel.appLockState.value is AppLockUiState.Locked)
    }

    @Test
    fun `Given NavigateTo cancelled during activateServer by OpenOnboarding then does not emit stale FrontendRoute`() = runTest {
        val server1 = mockk<Server>(relaxed = true) { every { id } returns 1 }
        val server2 = mockk<Server>(relaxed = true) { every { id } returns 2 }
        var activeServer = server1
        val activateGate = CompletableDeferred<Unit>()
        every { workManager.enqueue(any<OneTimeWorkRequest>()) } returns mockk()
        coEvery { serverManager.getServer(ServerManager.SERVER_ID_ACTIVE) } answers { activeServer }
        coEvery { serverManager.getServer(2) } returns server2
        coEvery { serverManager.activateServer(2) } coAnswers {
            activateGate.await()
            activeServer = server2
        }
        coEvery { serverManager.isRegistered() } returns true
        coEvery { serverManager.authenticationRepository().getSessionState() } returns SessionState.CONNECTED
        coEvery { networkStatusMonitor.observeNetworkStatus(any()) } returns MutableStateFlow(NetworkState.READY_NET_LOCAL)
        coEvery { appLockStateManager.isAppLocked(null) } returns false

        createViewModel()
        advanceUntilIdle()

        viewModel.navigationEvents.test {
            viewModel.onNewDeepLink(LaunchActivity.DeepLink.NavigateTo(FrontendTarget.Default, serverId = 2))
            runCurrent()
            viewModel.onNewDeepLink(
                LaunchActivity.DeepLink.OpenOnboarding(
                    urlToOnboard = "https://example.com",
                    hideExistingServers = false,
                    skipWelcome = false,
                ),
            )
            runCurrent()

            // Waits for the in-flight NonCancellable activation to finish before delivering OnboardingRoute
            expectNoEvents()

            activateGate.complete(Unit)
            advanceUntilIdle()

            assertEquals(
                OnboardingRoute(
                    hasLocationTracking = false,
                    urlToOnboard = "https://example.com",
                    hideExistingServers = false,
                    skipWelcome = false,
                ),
                awaitItem(),
            )
            expectNoEvents()
        }
    }

    @Test
    fun `Given cross-server switch activating server 2 when SERVER_ID_ACTIVE NavigateTo arrives then waits for activation before resolving active server`() = runTest {
        val server1 = mockk<Server>(relaxed = true) { every { id } returns 1 }
        val server2 = mockk<Server>(relaxed = true) { every { id } returns 2 }
        var activeServer = server1
        val activateGate = CompletableDeferred<Unit>()
        val resolvedServerIds = mutableListOf<Int>()
        every { workManager.enqueue(any<OneTimeWorkRequest>()) } returns mockk()
        coEvery { serverManager.getServer(ServerManager.SERVER_ID_ACTIVE) } answers { activeServer }
        coEvery { serverManager.getServer(2) } returns server2
        coEvery { serverManager.activateServer(2) } coAnswers {
            activateGate.await()
            activeServer = server2
        }
        coEvery { serverManager.isRegistered() } returns true
        coEvery { serverManager.authenticationRepository().getSessionState() } returns SessionState.CONNECTED
        coEvery { serverManager.connectionStateProvider(any()) } answers {
            resolvedServerIds += firstArg<Int>()
            mockk(relaxed = true)
        }
        coEvery { networkStatusMonitor.observeNetworkStatus(any()) } returns MutableStateFlow(NetworkState.READY_NET_LOCAL)
        coEvery { appLockStateManager.isAppLocked(null) } answers { activeServer.id == 2 }

        createViewModel()
        viewModel.refreshAppLockState()
        advanceUntilIdle()
        resolvedServerIds.clear()

        val activeTarget = FrontendTarget.EntityMoreInfo("light.kitchen")
        viewModel.navigationEvents.test {
            viewModel.onNewDeepLink(LaunchActivity.DeepLink.NavigateTo(FrontendTarget.Default, serverId = 2))
            runCurrent()
            // Replacement SERVER_ID_ACTIVE link arrives while server 2 activation is still suspended
            viewModel.onNewDeepLink(
                LaunchActivity.DeepLink.NavigateTo(activeTarget, serverId = ServerManager.SERVER_ID_ACTIVE),
            )
            runCurrent()

            // Must not resolve or emit against stale server 1 before server 2 finishes activating
            expectNoEvents()
            assertEquals(listOf(2), resolvedServerIds)

            activateGate.complete(Unit)
            advanceUntilIdle()

            assertEquals(FrontendRoute(activeTarget, serverId = ServerManager.SERVER_ID_ACTIVE), awaitItem())
            expectNoEvents()
        }

        // The replacement SERVER_ID_ACTIVE link resolved against newly activated server 2, not server 1
        assertEquals(listOf(2, 2), resolvedServerIds)
        assertTrue(viewModel.appLockState.value is AppLockUiState.Locked)
    }

    @Test
    fun `Given cross-server switch activating server 2 when two replacement deep links arrive back-to-back then latest waits for activation before resolving`() = runTest {
        val server1 = mockk<Server>(relaxed = true) { every { id } returns 1 }
        val server2 = mockk<Server>(relaxed = true) { every { id } returns 2 }
        var activeServer = server1
        val activateGate = CompletableDeferred<Unit>()
        val resolvedServerIds = mutableListOf<Int>()
        every { workManager.enqueue(any<OneTimeWorkRequest>()) } returns mockk()
        coEvery { serverManager.getServer(ServerManager.SERVER_ID_ACTIVE) } answers { activeServer }
        coEvery { serverManager.getServer(2) } returns server2
        coEvery { serverManager.activateServer(2) } coAnswers {
            activateGate.await()
            activeServer = server2
        }
        coEvery { serverManager.isRegistered() } returns true
        coEvery { serverManager.authenticationRepository().getSessionState() } returns SessionState.CONNECTED
        coEvery { serverManager.connectionStateProvider(any()) } answers {
            resolvedServerIds += firstArg<Int>()
            mockk(relaxed = true)
        }
        coEvery { networkStatusMonitor.observeNetworkStatus(any()) } returns MutableStateFlow(NetworkState.READY_NET_LOCAL)
        coEvery { appLockStateManager.isAppLocked(null) } answers { activeServer.id == 2 }

        createViewModel()
        viewModel.refreshAppLockState()
        advanceUntilIdle()
        resolvedServerIds.clear()

        val finalTarget = FrontendTarget.EntityMoreInfo("light.office")
        viewModel.navigationEvents.test {
            viewModel.onNewDeepLink(LaunchActivity.DeepLink.NavigateTo(FrontendTarget.Default, serverId = 2))
            runCurrent()
            // Two replacement links arrive synchronously while server 2 activation is still suspended
            viewModel.onNewDeepLink(
                LaunchActivity.DeepLink.NavigateTo(
                    FrontendTarget.EntityMoreInfo("light.kitchen"),
                    serverId = ServerManager.SERVER_ID_ACTIVE,
                ),
            )
            viewModel.onNewDeepLink(
                LaunchActivity.DeepLink.NavigateTo(finalTarget, serverId = ServerManager.SERVER_ID_ACTIVE),
            )
            runCurrent()

            // Neither replacement link overtakes server 2's in-flight activation
            expectNoEvents()
            assertEquals(listOf(2), resolvedServerIds)

            activateGate.complete(Unit)
            advanceUntilIdle()

            assertEquals(FrontendRoute(finalTarget, serverId = ServerManager.SERVER_ID_ACTIVE), awaitItem())
            expectNoEvents()
        }

        assertEquals(listOf(2, 2), resolvedServerIds)
        assertTrue(viewModel.appLockState.value is AppLockUiState.Locked)
    }

    @Test
    fun `Given unlocked active server with app lock disabled when warm NavigateTo targets active server concrete ID then stays unlocked without Unknown flash`() = runTest {
        val server = mockk<Server>(relaxed = true) { every { id } returns 1 }
        every { workManager.enqueue(any<OneTimeWorkRequest>()) } returns mockk()
        coEvery { serverManager.getServer(ServerManager.SERVER_ID_ACTIVE) } returns server
        coEvery { serverManager.getServer(1) } returns server
        coEvery { serverManager.isRegistered() } returns true
        coEvery { serverManager.authenticationRepository().getSessionState() } returns SessionState.CONNECTED
        coEvery { networkStatusMonitor.observeNetworkStatus(any()) } returns MutableStateFlow(NetworkState.READY_NET_LOCAL)
        coEvery { appLockStateManager.isAppLocked(null) } returns false

        createViewModel()
        viewModel.refreshAppLockState()
        advanceUntilIdle()
        assertEquals(AppLockUiState.Unlocked, viewModel.appLockState.value)

        val target = FrontendTarget.EntityMoreInfo("media_player.living_room")
        viewModel.navigationEvents.test {
            viewModel.onNewDeepLink(LaunchActivity.DeepLink.NavigateTo(target, serverId = 1))
            advanceUntilIdle()

            assertEquals(FrontendRoute(target, serverId = 1), awaitItem())
            assertEquals(AppLockUiState.Unlocked, viewModel.appLockState.value)
        }
        coVerify(exactly = 1) { appLockStateManager.isAppLocked() }
        coVerify(exactly = 0) { serverManager.activateServer(any()) }
        coVerify(exactly = 0) { appLockStateManager.setAppActive(any(), any()) }
    }

    @Test
    fun `Given onboarding start destination then NetworkUnavailable when identical OpenOnboarding arrives then restores Ready and emits navigation event`() = runTest {
        val server = mockk<Server>(relaxed = true) { every { id } returns 1 }
        every { workManager.enqueue(any<OneTimeWorkRequest>()) } returns mockk()
        coEvery { serverManager.getServer(any<Int>()) } returns server
        coEvery { serverManager.isRegistered() } returns true
        coEvery { serverManager.authenticationRepository().getSessionState() } returns SessionState.CONNECTED
        coEvery { networkStatusMonitor.observeNetworkStatus(any()) } returns MutableStateFlow(NetworkState.UNAVAILABLE)

        val deepLink = LaunchActivity.DeepLink.OpenOnboarding(
            urlToOnboard = "https://ha.local:8123",
            hideExistingServers = false,
            skipWelcome = true,
        )
        val expectedRoute = OnboardingRoute(
            hasLocationTracking = true,
            urlToOnboard = "https://ha.local:8123",
            hideExistingServers = false,
            skipWelcome = true,
            fromInvitation = false,
        )

        createViewModel(initialDeepLink = deepLink, hasLocationTrackingSupport = true)
        advanceUntilIdle()
        assertEquals(LaunchUiState.Ready(expectedRoute), viewModel.uiState.value)

        viewModel.onNewDeepLink(LaunchActivity.DeepLink.NavigateTo(FrontendTarget.Default, serverId = 1))
        advanceUntilIdle()
        assertEquals(LaunchUiState.NetworkUnavailable, viewModel.uiState.value)

        viewModel.navigationEvents.test {
            viewModel.onNewDeepLink(deepLink)
            advanceUntilIdle()

            assertEquals(LaunchUiState.Ready(expectedRoute), viewModel.uiState.value)
            assertEquals(expectedRoute, awaitItem())
            expectNoEvents()
        }
    }

    @Test
    fun `Given buffered frontend route when OpenOnboarding arrives before collection then stale route is drained`() = runTest {
        val server = mockk<Server>(relaxed = true) { every { id } returns 1 }
        every { workManager.enqueue(any<OneTimeWorkRequest>()) } returns mockk()
        coEvery { serverManager.getServer(any<Int>()) } returns server
        coEvery { serverManager.isRegistered() } returns true
        coEvery { serverManager.authenticationRepository().getSessionState() } returns SessionState.CONNECTED
        coEvery { networkStatusMonitor.observeNetworkStatus(any()) } returns MutableStateFlow(NetworkState.READY_NET_LOCAL)

        createViewModel()
        advanceUntilIdle()

        // Emit a warm frontend route without an active collector so it buffers in the channel
        viewModel.onNewDeepLink(
            LaunchActivity.DeepLink.NavigateTo(FrontendTarget.EntityMoreInfo("media_player.living_room"), serverId = 1),
        )
        advanceUntilIdle()

        // Supersede with OpenOnboarding; the stale buffered frontend route must be discarded
        val expectedOnboarding = OnboardingRoute(
            hasLocationTracking = false,
            urlToOnboard = "https://ha.local:8123",
            hideExistingServers = false,
            skipWelcome = false,
            fromInvitation = false,
        )
        viewModel.onNewDeepLink(
            LaunchActivity.DeepLink.OpenOnboarding(
                urlToOnboard = "https://ha.local:8123",
                hideExistingServers = false,
                skipWelcome = false,
            ),
        )
        advanceUntilIdle()

        viewModel.navigationEvents.test {
            assertEquals(expectedOnboarding, awaitItem())
            expectNoEvents()
        }
    }

    @Test
    fun `Given startup cleanup in progress when onNewDeepLink arrives then cleanup completes once and new deep link resolves`() = runTest {
        val invalidServer = mockk<Server>(relaxed = true) { every { id } returns 99 }
        val activeServer = mockk<Server>(relaxed = true) { every { id } returns 1 }
        val cleanupGate = CompletableDeferred<SessionState>()
        every { workManager.enqueue(any<OneTimeWorkRequest>()) } returns mockk()
        coEvery { serverManager.servers() } returns listOf(invalidServer)
        coEvery { serverManager.authenticationRepository(99).getSessionState() } coAnswers { cleanupGate.await() }
        coEvery { serverManager.getServer(any<Int>()) } returns activeServer
        coEvery { serverManager.isRegistered() } returns true
        coEvery { serverManager.authenticationRepository().getSessionState() } returns SessionState.CONNECTED
        coEvery { networkStatusMonitor.observeNetworkStatus(any()) } returns MutableStateFlow(NetworkState.READY_NET_LOCAL)

        createViewModel()
        advanceUntilIdle()
        assertEquals(LaunchUiState.Loading, viewModel.uiState.value)

        val target = FrontendTarget.EntityMoreInfo("media_player.living_room")
        viewModel.onNewDeepLink(LaunchActivity.DeepLink.NavigateTo(target, serverId = 1))
        advanceUntilIdle()
        assertEquals(LaunchUiState.Loading, viewModel.uiState.value)

        cleanupGate.complete(SessionState.ANONYMOUS)
        advanceUntilIdle()

        coVerify(exactly = 1) { serverManager.removeServer(99) }
        assertEquals(LaunchUiState.Ready(FrontendRoute(target, serverId = 1)), viewModel.uiState.value)
    }

    @Test
    fun `Given in-flight session state check when onNewDeepLink cancels it then does not redirect to onboarding`() = runTest {
        val server = mockk<Server>(relaxed = true) { every { id } returns 1 }
        val firstCheckGate = CompletableDeferred<SessionState>()
        var checkCalls = 0
        every { workManager.enqueue(any<OneTimeWorkRequest>()) } returns mockk()
        coEvery { serverManager.getServer(any<Int>()) } returns server
        coEvery { serverManager.isRegistered() } returns true
        coEvery { serverManager.authenticationRepository().getSessionState() } coAnswers {
            checkCalls++
            if (checkCalls == 1) firstCheckGate.await() else SessionState.CONNECTED
        }
        coEvery { networkStatusMonitor.observeNetworkStatus(any()) } returns MutableStateFlow(NetworkState.READY_NET_LOCAL)

        createViewModel()
        advanceUntilIdle()
        assertEquals(LaunchUiState.Loading, viewModel.uiState.value)

        val target = FrontendTarget.EntityMoreInfo("media_player.living_room")
        viewModel.onNewDeepLink(LaunchActivity.DeepLink.NavigateTo(target, serverId = 1))
        advanceUntilIdle()

        assertEquals(LaunchUiState.Ready(FrontendRoute(target, serverId = 1)), viewModel.uiState.value)
    }
}
