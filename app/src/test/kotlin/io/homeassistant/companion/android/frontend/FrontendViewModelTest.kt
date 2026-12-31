package io.homeassistant.companion.android.frontend

import android.net.Uri
import android.view.View
import android.webkit.HttpAuthHandler
import android.webkit.JsResult
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import androidx.compose.ui.graphics.Color
import androidx.lifecycle.ViewModel
import androidx.media3.common.Player
import app.cash.turbine.ReceiveTurbine
import app.cash.turbine.test
import com.google.zxing.BarcodeFormat
import io.homeassistant.companion.android.common.R as commonR
import io.homeassistant.companion.android.common.data.HomeAssistantVersion
import io.homeassistant.companion.android.common.data.connectivity.ConnectivityCheckRepository
import io.homeassistant.companion.android.common.data.connectivity.ConnectivityCheckResult
import io.homeassistant.companion.android.common.data.connectivity.ConnectivityCheckState
import io.homeassistant.companion.android.common.data.integration.IntegrationRepository
import io.homeassistant.companion.android.common.data.keychain.ClientCertProvider
import io.homeassistant.companion.android.common.data.keychain.ClientCertificate
import io.homeassistant.companion.android.common.data.keychain.KeyChainRepository
import io.homeassistant.companion.android.common.data.prefs.NightModeTheme
import io.homeassistant.companion.android.common.data.prefs.PrefsRepository
import io.homeassistant.companion.android.common.data.prefs.ScreenOrientation
import io.homeassistant.companion.android.common.data.prefs.ZoomSettings
import io.homeassistant.companion.android.common.data.servers.ServerManager
import io.homeassistant.companion.android.common.data.servers.UrlState
import io.homeassistant.companion.android.common.util.GestureDirection
import io.homeassistant.companion.android.database.authentication.Authentication
import io.homeassistant.companion.android.database.authentication.AuthenticationDao
import io.homeassistant.companion.android.database.server.Server
import io.homeassistant.companion.android.frontend.WebViewAction.ApplySafeAreaInsets.Companion.SafeAreaInsets
import io.homeassistant.companion.android.frontend.auth.FrontendHttpAuthHandler
import io.homeassistant.companion.android.frontend.barcode.FrontendBarcodeScannerHandler
import io.homeassistant.companion.android.frontend.dialog.FrontendDialog
import io.homeassistant.companion.android.frontend.dialog.FrontendDialogManager
import io.homeassistant.companion.android.frontend.download.DownloadResult
import io.homeassistant.companion.android.frontend.download.FrontendDownloadManager
import io.homeassistant.companion.android.frontend.error.ErrorActionIntent
import io.homeassistant.companion.android.frontend.error.FrontendConnectionError
import io.homeassistant.companion.android.frontend.error.errorActions
import io.homeassistant.companion.android.frontend.error.whileRetrying
import io.homeassistant.companion.android.frontend.exoplayer.ExoPlayerUiState
import io.homeassistant.companion.android.frontend.exoplayer.FrontendExoPlayerManager
import io.homeassistant.companion.android.frontend.externalbus.FrontendExternalBusRepository
import io.homeassistant.companion.android.frontend.externalbus.incoming.HapticType
import io.homeassistant.companion.android.frontend.externalbus.incoming.MatterShareDevicePayload
import io.homeassistant.companion.android.frontend.externalbus.incoming.WebRtcStreamType
import io.homeassistant.companion.android.frontend.externalbus.outgoing.SuccessResultMessage
import io.homeassistant.companion.android.frontend.filechooser.FileChooserResult
import io.homeassistant.companion.android.frontend.filechooser.FrontendFileChooserHandler
import io.homeassistant.companion.android.frontend.gesture.FrontendGestureManager
import io.homeassistant.companion.android.frontend.gesture.GestureResult
import io.homeassistant.companion.android.frontend.handler.FrontendBusObserver
import io.homeassistant.companion.android.frontend.handler.FrontendHandlerEvent
import io.homeassistant.companion.android.frontend.improv.FrontendImprovHandler
import io.homeassistant.companion.android.frontend.improv.ImprovUIState
import io.homeassistant.companion.android.frontend.js.FrontendJsBridgeFactory
import io.homeassistant.companion.android.frontend.matterthread.FrontendMatterThreadHandler
import io.homeassistant.companion.android.frontend.navigation.FrontendEvent
import io.homeassistant.companion.android.frontend.navigation.FrontendTarget
import io.homeassistant.companion.android.frontend.permissions.PermissionManager
import io.homeassistant.companion.android.frontend.session.ServerSessionManager
import io.homeassistant.companion.android.frontend.url.FrontendUrlManager
import io.homeassistant.companion.android.frontend.url.ServerPathType
import io.homeassistant.companion.android.frontend.url.UrlLoadResult
import io.homeassistant.companion.android.frontend.webrtc.FrontendWebRtcHandler
import io.homeassistant.companion.android.testing.unit.FakeClock
import io.homeassistant.companion.android.testing.unit.MainDispatcherJUnit5Extension
import io.homeassistant.companion.android.themes.NightModeManager
import io.homeassistant.companion.android.util.HAWebViewClientFactory
import io.homeassistant.companion.android.util.LifecycleHandler
import io.homeassistant.companion.android.util.compose.webview.BLANK_URL
import io.homeassistant.companion.android.util.hasSameOrigin
import io.homeassistant.companion.android.util.mockServer
import io.mockk.clearMocks
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.runs
import io.mockk.unmockkStatic
import io.mockk.verify
import java.net.URL
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertNotNull
import org.junit.jupiter.api.assertNull
import org.junit.jupiter.api.extension.RegisterExtension
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import org.junit.jupiter.params.provider.ValueSource

@OptIn(ExperimentalCoroutinesApi::class)
class FrontendViewModelTest {
    @RegisterExtension
    val mainDispatcherExtension = MainDispatcherJUnit5Extension(UnconfinedTestDispatcher())

    private val webViewClientFactory: HAWebViewClientFactory = mockk(relaxed = true)
    private val frontendBusObserver: FrontendBusObserver = mockk(relaxed = true)
    private val externalBusRepository: FrontendExternalBusRepository = mockk(relaxed = true)
    private val urlManager: FrontendUrlManager = mockk(relaxed = true)
    private val connectivityCheckRepository: ConnectivityCheckRepository = mockk(relaxed = true)
    private val permissionManager: PermissionManager = mockk(relaxed = true)
    private val frontendJsBridgeFactory: FrontendJsBridgeFactory = mockk(relaxed = true)
    private val downloadManager: FrontendDownloadManager = mockk(relaxed = true)
    private val gestureManager: FrontendGestureManager = mockk(relaxed = true)
    private val serverManager: ServerManager = mockk(relaxed = true)
    private val keyChainRepository: KeyChainRepository = mockk(relaxed = true)
    private val nightModeManager: NightModeManager = mockk(relaxed = true)
    private val sessionManager: ServerSessionManager = mockk()
    private val zoomSettingsFlow = MutableStateFlow(ZoomSettings())
    private val autoPlayVideoFlow = MutableStateFlow(false)
    private val screenOrientationFlow = MutableStateFlow(ScreenOrientation.SYSTEM)
    private val keepScreenOnFlow = MutableStateFlow(false)
    private val prefsRepository: PrefsRepository = mockk(relaxed = true) {
        coEvery { this@mockk.zoomSettingsFlow() } returns this@FrontendViewModelTest.zoomSettingsFlow
        coEvery { this@mockk.autoPlayVideoFlow() } returns this@FrontendViewModelTest.autoPlayVideoFlow
        coEvery { this@mockk.screenOrientationFlow() } returns this@FrontendViewModelTest.screenOrientationFlow
        coEvery { this@mockk.keepScreenOnFlow() } returns this@FrontendViewModelTest.keepScreenOnFlow
    }

    private val serverId = 1
    private val testUrlWithAuth = "https://example.com?external_auth=1"

    @BeforeEach
    fun setUp() {
        every { frontendBusObserver.messageResults() } returns emptyFlow()
        every { frontendBusObserver.webViewActions() } returns emptyFlow()
        every { connectivityCheckRepository.runChecks(any()) } returns flowOf(ConnectivityCheckState())
        // Default: storage permission available so download tests don't bail out at the permission gate.
        // Tests that exercise the deny path override this explicitly.
        coEvery { permissionManager.checkStoragePermissionForDownload() } returns true
    }

    private val exoPlayerManager: FrontendExoPlayerManager = mockk(relaxed = true) {
        every { state } returns MutableStateFlow(null)
    }
    private val matterThreadHandler: FrontendMatterThreadHandler = mockk(relaxed = true) {
        every { events } returns MutableSharedFlow()
    }

    private val webRtcHandler: FrontendWebRtcHandler = mockk(relaxed = true)

    private val improvUiStateFlow = MutableStateFlow<ImprovUIState?>(null)
    private val improvEventsFlow = MutableSharedFlow<FrontendImprovHandler.Event>(extraBufferCapacity = 1)
    private val improvScanRequestedFlow = MutableStateFlow(false)
    private val improvHandler: FrontendImprovHandler = mockk(relaxed = true) {
        every { uiState } returns improvUiStateFlow
        every { events } returns improvEventsFlow
        every { scanRequested } returns improvScanRequestedFlow
    }

    private fun createViewModel(
        serverId: Int = this.serverId,
        path: String? = null,
        dialogManager: FrontendDialogManager = FrontendDialogManager(mockk(relaxed = true)),
        fileChooserHandler: FrontendFileChooserHandler = FrontendFileChooserHandler(
            cameraCaptureRepository = mockk(relaxed = true),
            permissionManager = permissionManager,
        ),
        httpAuthHandler: FrontendHttpAuthHandler = FrontendHttpAuthHandler(
            authenticationDao = mockk(relaxed = true),
            clock = FakeClock(),
            dialogManager = dialogManager,
        ),
        improvHandler: FrontendImprovHandler = this.improvHandler,
    ): FrontendViewModel {
        return FrontendViewModel(
            initialServerId = serverId,
            initialTarget = FrontendTarget.fromRawPath(path),
            webViewClientFactory = webViewClientFactory,
            frontendBusObserver = frontendBusObserver,
            externalBusRepository = externalBusRepository,
            serverManager = serverManager,
            urlManager = urlManager,
            connectivityCheckRepository = connectivityCheckRepository,
            permissionManager = permissionManager,
            frontendJsBridgeFactory = frontendJsBridgeFactory,
            downloadManager = downloadManager,
            gestureManager = gestureManager,
            prefsRepository = prefsRepository,
            dialogManager = dialogManager,
            fileChooserHandler = fileChooserHandler,
            httpAuthHandler = httpAuthHandler,
            exoPlayerManager = exoPlayerManager,
            improvHandler = improvHandler,
            barcodeScannerHandler = FrontendBarcodeScannerHandler(externalBusRepository, dialogManager),
            matterThreadHandler = matterThreadHandler,
            webRtcHandler = webRtcHandler,
            keyChainRepository = keyChainRepository,
            nightModeManager = nightModeManager,
            sessionManager = sessionManager,
        )
    }

    @Nested
    inner class UrlInterception {

        /**
         * Captures the `onUrlIntercepted` callback the ViewModel wires into the WebView client and returns a
         * lambda that drives it as a main frame navigation unless told otherwise (the `false`
         * TLS-client-auth flag is irrelevant to scheme handling).
         *
         * The external/same-origin branch relies on [hasSameOrigin], which parses URLs via real
         * `android.net.Uri` (unavailable on the plain JVM these tests run on); tests covering that branch
         * mock [hasSameOrigin] directly. The origin parsing itself is covered by `UrlUtilTest`.
         */
        private suspend fun createViewModelWithUrlInterceptCapture(
            isForMainFrame: Boolean = true,
        ): Pair<FrontendViewModel, (Uri) -> Boolean> {
            var capturedCallback: ((Uri, Boolean, Boolean) -> Boolean)? = null
            coEvery {
                webViewClientFactory.create(
                    currentUrlFlow = any(),
                    onFrontendError = any(),
                    onCrash = any(),
                    onUrlIntercepted = any(),
                    onPageFinished = any(),
                    onPageStarted = any(),
                    onReceivedHttpAuthRequest = any(),
                    onCanGoBackChanged = any(),
                    onSubresourceSslError = any(),
                )
            } answers {
                // onUrlIntercepted is at parameter index 3 in HAWebViewClientFactory.create
                capturedCallback = arg(3)
                mockk(relaxed = true)
            }

            val viewModel = createViewModel()
            viewModel.getWebViewClient()
            return viewModel to { uri ->
                val callback = capturedCallback
                assertNotNull(callback)
                callback.invoke(uri, false, isForMainFrame)
            }
        }

        private fun uri(value: String): Uri = mockk {
            every { this@mockk.toString() } returns value
        }

        @Test
        fun `Given app scheme url when intercepted then sends LaunchApp event and intercepts`() = runTest {
            val (viewModel, intercept) = createViewModelWithUrlInterceptCapture()

            viewModel.events.test {
                val handled = intercept(uri("app://com.example.app"))

                assertTrue(handled)
                assertEquals(FrontendEvent.LaunchApp("com.example.app"), awaitItem())
                cancelAndIgnoreRemainingEvents()
            }
        }

        @Test
        fun `Given intent scheme url when intercepted then sends LaunchIntent event and intercepts`() = runTest {
            val intentUri = "intent://scan/#Intent;scheme=zxing;package=com.google.zxing;end"
            val (viewModel, intercept) = createViewModelWithUrlInterceptCapture()

            viewModel.events.test {
                val handled = intercept(uri(intentUri))

                assertTrue(handled)
                assertEquals(FrontendEvent.LaunchIntent(intentUri), awaitItem())
                cancelAndIgnoreRemainingEvents()
            }
        }

        @Test
        fun `Given external url not matching server origin when intercepted then sends OpenExternalLink and intercepts`() = runTest {
            mockkStatic("io.homeassistant.companion.android.util.UrlUtilKt")
            try {
                every { any<Uri>().hasSameOrigin(any<String>()) } returns false
                val externalUri = uri("https://external.example.org/page")
                val (viewModel, intercept) = createViewModelWithUrlInterceptCapture()

                viewModel.events.test {
                    val handled = intercept(externalUri)

                    assertTrue(handled)
                    assertEquals(FrontendEvent.OpenExternalLink(externalUri), awaitItem())
                    cancelAndIgnoreRemainingEvents()
                }
            } finally {
                unmockkStatic("io.homeassistant.companion.android.util.UrlUtilKt")
            }
        }

        @ParameterizedTest(name = "{0}")
        @ValueSource(strings = ["https://example.com", "https://example.com/", "https://example.com/?external_auth=1"])
        fun `Given root url of the server when intercepted then lets WebView load without classifying`(
            url: String,
        ) = runTest {
            withSameOrigin {
                val (viewModel, intercept) = createViewModelWithUrlInterceptCapture()

                viewModel.events.test {
                    assertFalse(intercept(uri(url)))
                    advanceUntilIdle()
                    expectNoEvents()
                }
                coVerify(exactly = 0) { urlManager.classifyServerUrl(any(), any()) }
            }
        }

        @Test
        fun `Given server url loaded in an iframe when intercepted then lets WebView load without classifying`() = runTest {
            withSameOrigin {
                val (viewModel, intercept) = createViewModelWithUrlInterceptCapture(isForMainFrame = false)

                viewModel.events.test {
                    assertFalse(intercept(uri("https://example.com/local/page.html")))
                    advanceUntilIdle()
                    expectNoEvents()
                }
                coVerify(exactly = 0) { urlManager.classifyServerUrl(any(), any()) }
            }
        }

        @Test
        fun `Given server url not served by the frontend when intercepted then opens it in a custom tab and keeps the page`() = runTest {
            withSameOrigin {
                val fileUri = uri("https://example.com/local/page.html")
                coEvery { urlManager.classifyServerUrl(serverId, any()) } returns ServerPathType.NotFrontend
                val (viewModel, intercept) = createViewModelWithUrlInterceptCapture()
                advanceUntilIdle()
                val stateBefore = viewModel.viewState.value

                viewModel.events.test {
                    assertTrue(intercept(fileUri))

                    assertEquals(FrontendEvent.OpenCustomTab(fileUri), awaitItem())
                    expectNoEvents()
                }
                assertEquals(stateBefore, viewModel.viewState.value)
                coVerify { urlManager.classifyServerUrl(serverId, "https://example.com/local/page.html".toHttpUrl()) }
            }
        }

        @Test
        fun `Given frontend server url when intercepted then loads it as a frontend target`() = runTest {
            assertLoadedAsFrontendTarget(ServerPathType.Frontend)
        }

        @Test
        fun `Given unknown server url when intercepted then loads it as a frontend target`() = runTest {
            assertLoadedAsFrontendTarget(ServerPathType.Unknown)
        }

        @Test
        fun `Given server url with panels unavailable when intercepted then loads it as a frontend target`() = runTest {
            assertLoadedAsFrontendTarget(ServerPathType.PanelsUnavailable)
        }

        @Test
        fun `Given server url with access token rejected when intercepted then loads it as a frontend target`() = runTest {
            assertLoadedAsFrontendTarget(ServerPathType.Unauthorized)
        }

        private suspend fun TestScope.assertLoadedAsFrontendTarget(pathType: ServerPathType) {
            withSameOrigin {
                val panelUrl = "https://example.com/lovelace/0"
                coEvery { urlManager.classifyServerUrl(serverId, any()) } returns pathType
                val (viewModel, intercept) = createViewModelWithUrlInterceptCapture()
                advanceUntilIdle()

                viewModel.events.test {
                    assertTrue(intercept(uri(panelUrl)))
                    advanceUntilIdle()
                    expectNoEvents()
                }
                verify { urlManager.serverUrlFlow(serverId, FrontendTarget.Path(panelUrl)) }
            }
        }

        @Test
        fun `Given frontend url being classified when switching server then stays on the new server`() = runTest {
            assertClassificationIgnoredAfterSwitchingServer(ServerPathType.Frontend)
        }

        @Test
        fun `Given non frontend url being classified when switching server then does not open it`() = runTest {
            assertClassificationIgnoredAfterSwitchingServer(ServerPathType.NotFrontend)
        }

        private suspend fun TestScope.assertClassificationIgnoredAfterSwitchingServer(pathType: ServerPathType) {
            withSameOrigin {
                val newServerId = serverId + 1
                val classification = CompletableDeferred<ServerPathType>()
                coEvery { urlManager.classifyServerUrl(serverId, any()) } coAnswers { classification.await() }
                val (viewModel, intercept) = createViewModelWithUrlInterceptCapture()
                runCurrent()

                viewModel.events.test {
                    assertTrue(intercept(uri("https://example.com/lovelace/0")))
                    runCurrent()
                    viewModel.switchServer(newServerId)
                    runCurrent()
                    classification.complete(pathType)
                    runCurrent()

                    expectNoEvents()
                }
                assertEquals(newServerId, viewModel.viewState.value.serverId)
            }
        }

        @ParameterizedTest(name = "{0}")
        @ValueSource(strings = ["https://example.com/", "https://example.com/lovelace/new"])
        fun `Given frontend url being classified when another server url is intercepted then the first one is not loaded`(
            newUrl: String,
        ) = runTest {
            withSameOrigin {
                val staleUrl = "https://example.com/lovelace/old"
                val staleClassification = CompletableDeferred<ServerPathType>()
                coEvery { urlManager.classifyServerUrl(serverId, any()) } returns ServerPathType.Frontend
                coEvery {
                    urlManager.classifyServerUrl(serverId, staleUrl.toHttpUrl())
                } coAnswers { staleClassification.await() }
                val (_, intercept) = createViewModelWithUrlInterceptCapture()
                runCurrent()

                assertTrue(intercept(uri(staleUrl)))
                runCurrent()
                intercept(uri(newUrl))
                runCurrent()
                staleClassification.complete(ServerPathType.Frontend)
                runCurrent()

                verify(exactly = 0) { urlManager.serverUrlFlow(serverId, FrontendTarget.Path(staleUrl)) }
            }
        }

        private inline fun withSameOrigin(block: () -> Unit) {
            mockkStatic("io.homeassistant.companion.android.util.UrlUtilKt")
            try {
                every { any<Uri>().hasSameOrigin(any<String>()) } returns true
                block()
            } finally {
                unmockkStatic("io.homeassistant.companion.android.util.UrlUtilKt")
            }
        }
    }

    @Nested
    inner class UrlLoading {

        @Test
        fun `Given url manager returns success when initialized then state is Loading with url`() = runTest {
            every { urlManager.serverUrlFlow(any(), any()) } returns flowOf(
                UrlLoadResult.Success(url = testUrlWithAuth, serverId = serverId),
            )

            val viewModel = createViewModel()
            advanceTimeBy(CONNECTION_TIMEOUT - 1.seconds)

            val state = assertInstanceOf(FrontendViewState.Loading::class.java, viewModel.viewState.value)
            assertEquals(serverId, state.serverId)
            assertEquals(testUrlWithAuth, state.url)
        }

        @Test
        fun `Given url manager returns session not connected when initialized then error state`() = runTest {
            every { urlManager.serverUrlFlow(any(), any()) } returns flowOf(
                UrlLoadResult.SessionNotConnected(serverId),
            )

            val viewModel = createViewModel()
            advanceUntilIdle()

            val state = assertInstanceOf(FrontendViewState.Error::class.java, viewModel.viewState.value)
            assertInstanceOf(FrontendConnectionError.SessionRevoked::class.java, state.error)
        }

        @Test
        fun `Given url manager returns server not found when initialized then error state`() = runTest {
            every { urlManager.serverUrlFlow(any(), any()) } returns flowOf(
                UrlLoadResult.ServerNotFound(serverId),
            )

            val viewModel = createViewModel()
            advanceUntilIdle()

            val state = assertInstanceOf(FrontendViewState.Error::class.java, viewModel.viewState.value)
            assertInstanceOf(FrontendConnectionError.Unreachable::class.java, state.error)
        }

        @Test
        fun `Given url manager returns success with path when initialized then loading state includes path`() = runTest {
            val urlWithPath = "https://example.com/dashboard?external_auth=1"
            every { urlManager.serverUrlFlow(serverId, FrontendTarget.Path("/dashboard")) } returns flowOf(
                UrlLoadResult.Success(url = urlWithPath, serverId = serverId),
            )

            val viewModel = createViewModel(path = "/dashboard")
            advanceTimeBy(CONNECTION_TIMEOUT - 1.seconds)

            val state = assertInstanceOf(FrontendViewState.Loading::class.java, viewModel.viewState.value)
            assertEquals(urlWithPath, state.url)
        }

        @Test
        fun `Given url manager returns insecure blocked when initialized then insecure state`() = runTest {
            every { urlManager.serverUrlFlow(any(), any()) } returns flowOf(
                UrlLoadResult.InsecureBlocked(
                    serverId = serverId,
                    missingHomeSetup = false,
                    missingLocation = false,
                ),
            )

            val viewModel = createViewModel()
            advanceUntilIdle()

            val state = assertInstanceOf(FrontendViewState.Insecure::class.java, viewModel.viewState.value)
            assertEquals(serverId, state.serverId)
        }

        @Test
        fun `Given url manager returns no url available when collecting then error state`() = runTest {
            every { urlManager.serverUrlFlow(any(), any()) } returns flowOf(
                UrlLoadResult.NoUrlAvailable(serverId),
            )

            val viewModel = createViewModel()
            advanceUntilIdle()

            val state = assertInstanceOf(FrontendViewState.Error::class.java, viewModel.viewState.value)
            assertInstanceOf(FrontendConnectionError.Unreachable::class.java, state.error)
            assertEquals(errorActions(state.error), state.actions)
        }

        @Test
        fun `Given url manager returns panels unavailable when collecting then error state shows the target url`() = runTest {
            val serverRootUrl = "https://home.example.com/"
            val targetUrl = "https://home.example.com/dashboard"
            every { urlManager.serverUrlFlow(any(), any()) } returns flowOf(
                UrlLoadResult.PanelsUnavailable(url = serverRootUrl, targetUrl = targetUrl, serverId = serverId),
            )

            val viewModel = createViewModel()
            advanceUntilIdle()

            val state = assertInstanceOf(FrontendViewState.Error::class.java, viewModel.viewState.value)
            assertEquals(serverRootUrl, state.url)
            assertEquals(targetUrl, state.displayUrl)
            assertEquals(targetUrl, viewModel.urlFlow.value)
            assertInstanceOf(FrontendConnectionError.Unreachable::class.java, state.error)
            assertEquals(errorActions(state.error), state.actions)
        }

        @Test
        fun `Given active server when panels are unavailable then error state has the resolved server id`() = runTest {
            every { urlManager.serverUrlFlow(any(), any()) } returns flowOf(
                UrlLoadResult.PanelsUnavailable(
                    url = "https://home.example.com/",
                    targetUrl = "https://home.example.com/dashboard",
                    serverId = serverId,
                ),
            )

            val viewModel = createViewModel(serverId = ServerManager.SERVER_ID_ACTIVE)
            advanceUntilIdle()

            val state = assertInstanceOf(FrontendViewState.Error::class.java, viewModel.viewState.value)
            assertEquals(serverId, state.serverId)
        }

        @Test
        fun `Given panels unavailable when the WebView fails to load the server url then the target url is still shown`() = runTest {
            val serverRootUrl = "https://home.example.com/"
            val targetUrl = "https://home.example.com/dashboard"
            every { urlManager.serverUrlFlow(any(), any()) } returns flowOf(
                UrlLoadResult.PanelsUnavailable(url = serverRootUrl, targetUrl = targetUrl, serverId = serverId),
            )
            var onFrontendError: ((FrontendConnectionError) -> Unit)? = null
            coEvery {
                webViewClientFactory.create(
                    currentUrlFlow = any(),
                    onFrontendError = any(),
                    onCrash = any(),
                    onUrlIntercepted = any(),
                    onPageFinished = any(),
                    onPageStarted = any(),
                    onReceivedHttpAuthRequest = any(),
                    onCanGoBackChanged = any(),
                    onSubresourceSslError = any(),
                )
            } answers {
                // onFrontendError is at parameter index 1 in HAWebViewClientFactory.create
                onFrontendError = arg(1)
                mockk(relaxed = true)
            }

            val viewModel = createViewModel()
            viewModel.getWebViewClient()
            advanceUntilIdle()

            val webViewError = FrontendConnectionError.Unreachable(
                message = commonR.string.error_connection_failed,
                errorDetails = "Connection refused",
                rawErrorType = "ERROR_CONNECT",
            )
            onFrontendError!!.invoke(webViewError)
            advanceUntilIdle()

            val state = assertInstanceOf(FrontendViewState.Error::class.java, viewModel.viewState.value)
            assertEquals(webViewError, state.error)
            assertEquals(serverRootUrl, state.url)
            assertEquals(targetUrl, state.displayUrl)
            assertEquals(targetUrl, viewModel.urlFlow.value)
        }

        @Test
        fun `Given external url target when loading then sends OpenExternalLink and loads the server without it`() = runTest {
            val externalUrl = "https://example.com/"
            val externalTarget = FrontendTarget.Path(externalUrl)
            val externalUri: Uri = mockk()
            mockkStatic(Uri::class) {
                every { Uri.parse(externalUrl) } returns externalUri
                val externalTargetUrlFlow = MutableSharedFlow<UrlLoadResult>()
                every { urlManager.serverUrlFlow(serverId, externalTarget) } returns externalTargetUrlFlow
                every { urlManager.serverUrlFlow(serverId, FrontendTarget.Default) } returns flowOf(
                    UrlLoadResult.Success(url = testUrlWithAuth, serverId = serverId),
                )

                val viewModel = createViewModel(path = externalUrl)
                viewModel.events.test {
                    externalTargetUrlFlow.emit(UrlLoadResult.ExternalUrl(url = externalUrl, serverId = serverId))
                    advanceTimeBy(1.seconds)
                    assertEquals(FrontendEvent.OpenExternalLink(externalUri), awaitItem())
                    val state = assertInstanceOf(FrontendViewState.Loading::class.java, viewModel.viewState.value)
                    // A restart of the load (e.g. on resume) uses this target, it must not reopen the external URL
                    assertEquals(FrontendTarget.Default, state.target)
                }
            }
        }

        @Test
        fun `Given non frontend url target when loading then sends OpenCustomTab and loads the server without it`() = runTest {
            val nonFrontendUrl = "https://example.com/local/video.mp4"
            val nonFrontendTarget = FrontendTarget.Path("/local/video.mp4")
            val nonFrontendUri: Uri = mockk()
            mockkStatic(Uri::class) {
                every { Uri.parse(nonFrontendUrl) } returns nonFrontendUri
                val nonFrontendTargetUrlFlow = MutableSharedFlow<UrlLoadResult>()
                every { urlManager.serverUrlFlow(serverId, nonFrontendTarget) } returns nonFrontendTargetUrlFlow
                every { urlManager.serverUrlFlow(serverId, FrontendTarget.Default) } returns flowOf(
                    UrlLoadResult.Success(url = testUrlWithAuth, serverId = serverId),
                )

                val viewModel = createViewModel(path = "/local/video.mp4")
                viewModel.events.test {
                    nonFrontendTargetUrlFlow.emit(
                        UrlLoadResult.NonFrontendUrl(url = nonFrontendUrl, serverId = serverId),
                    )
                    advanceTimeBy(1.seconds)
                    assertEquals(FrontendEvent.OpenCustomTab(nonFrontendUri), awaitItem())
                    val state = assertInstanceOf(FrontendViewState.Loading::class.java, viewModel.viewState.value)
                    // A restart of the load (e.g. on resume) uses this target, it must not reopen the Custom Tab
                    assertEquals(FrontendTarget.Default, state.target)
                }
            }
        }
    }

    @Nested
    inner class StateTransitions {

        @Test
        fun `Given url state changes from success to insecure when collecting then insecure state`() = runTest {
            val urlFlow = MutableSharedFlow<UrlLoadResult>(replay = 1)
            every { urlManager.serverUrlFlow(any(), any()) } returns urlFlow

            // Emit initial success before creating ViewModel so it's available when collection starts
            urlFlow.emit(UrlLoadResult.Success(url = testUrlWithAuth, serverId = serverId))

            val viewModel = createViewModel()
            // Advance time but not past the timeout
            advanceTimeBy(CONNECTION_TIMEOUT - 2.seconds)

            // Verify initial loading state
            assertInstanceOf(FrontendViewState.Loading::class.java, viewModel.viewState.value)

            // Emit insecure state - this simulates switching from internal to external network
            urlFlow.emit(
                UrlLoadResult.InsecureBlocked(
                    serverId = serverId,
                    missingHomeSetup = false,
                    missingLocation = false,
                ),
            )
            // Advance a bit more but still not past the original timeout
            advanceTimeBy(1.seconds)

            assertInstanceOf(FrontendViewState.Insecure::class.java, viewModel.viewState.value)
        }

        @Test
        fun `Given error state when onRetry called then state transitions to LoadServer then Loading`() = runTest {
            val urlFlow = MutableSharedFlow<UrlLoadResult>()
            every { urlManager.serverUrlFlow(any(), any()) } returns urlFlow

            val viewModel = createViewModel()
            advanceUntilIdle()

            // Initial state is LoadServer while waiting for URL
            assertInstanceOf(FrontendViewState.LoadServer::class.java, viewModel.viewState.value)

            // Emit error result
            urlFlow.emit(UrlLoadResult.NoUrlAvailable(serverId))
            advanceUntilIdle()

            // Verify error state
            assertInstanceOf(FrontendViewState.Error::class.java, viewModel.viewState.value)

            // Retry - this should first go to LoadServer
            viewModel.onRetry()
            advanceUntilIdle()

            // After retry, state should be LoadServer again while waiting for URL
            assertInstanceOf(FrontendViewState.LoadServer::class.java, viewModel.viewState.value)

            // Now emit success
            urlFlow.emit(UrlLoadResult.Success(url = testUrlWithAuth, serverId = serverId))
            advanceTimeBy(CONNECTION_TIMEOUT - 1.seconds)

            assertInstanceOf(FrontendViewState.Loading::class.java, viewModel.viewState.value)
        }

        @Test
        fun `Given multiple servers when switchServer called then state updates to new server`() = runTest {
            val urlFlow1 = flowOf(UrlLoadResult.Success(url = "https://server1.com?external_auth=1", serverId = 1))
            val urlFlow2 = flowOf(UrlLoadResult.Success(url = "https://server2.com?external_auth=1", serverId = 2))

            every { urlManager.serverUrlFlow(1, any()) } returns urlFlow1
            every { urlManager.serverUrlFlow(2, any()) } returns urlFlow2

            val viewModel = createViewModel(serverId = 1)
            advanceTimeBy(CONNECTION_TIMEOUT - 1.seconds)

            // Verify initial server
            assertEquals(1, viewModel.viewState.value.serverId)
            assertTrue(viewModel.viewState.value.url.contains("server1.com"))

            // Switch to server 2
            viewModel.switchServer(2)
            advanceTimeBy(CONNECTION_TIMEOUT - 1.seconds)

            assertEquals(2, viewModel.viewState.value.serverId)
            assertTrue(viewModel.viewState.value.url.contains("server2.com"))
        }
    }

    @Nested
    inner class DerivedFlows {

        @Test
        fun `Given url manager returns success then urlFlow value matches viewState url without subscribers`() = runTest {
            every { urlManager.serverUrlFlow(any(), any()) } returns flowOf(
                UrlLoadResult.Success(url = testUrlWithAuth, serverId = serverId),
            )

            val viewModel = createViewModel()
            advanceTimeBy(CONNECTION_TIMEOUT - 1.seconds)

            // No collector on urlFlow — value must still be up to date (SharingStarted.Eagerly)
            assertEquals(testUrlWithAuth, viewModel.urlFlow.value)
        }

        @Test
        fun `Given error state then errorFlow value matches viewState error without subscribers`() = runTest {
            every { urlManager.serverUrlFlow(any(), any()) } returns flowOf(
                UrlLoadResult.ServerNotFound(serverId),
            )

            val viewModel = createViewModel()
            advanceUntilIdle()

            assertInstanceOf(FrontendConnectionError.Unreachable::class.java, viewModel.errorFlow.value)
        }
    }

    @Nested
    inner class ErrorFlow {

        @Test
        fun `Given loading state when error occurs then error flow is updated`() = runTest {
            every { urlManager.serverUrlFlow(any(), any()) } returns flowOf(
                UrlLoadResult.ServerNotFound(serverId),
            )

            val viewModel = createViewModel()
            advanceUntilIdle()

            assertInstanceOf(FrontendConnectionError.Unreachable::class.java, viewModel.errorFlow.value)
        }

        @Test
        fun `Given error state when onRetry called then error flow is cleared if no error`() = runTest {
            val urlResults = MutableStateFlow<UrlLoadResult>(UrlLoadResult.ServerNotFound(serverId))
            every { urlManager.serverUrlFlow(any(), any()) } returns urlResults

            val viewModel = createViewModel()
            advanceUntilIdle()

            // Verify error exists
            assertTrue(viewModel.errorFlow.value != null)

            // Setup successful response for retry
            urlResults.value = UrlLoadResult.Success(url = testUrlWithAuth, serverId = serverId)

            viewModel.onRetry()
            advanceTimeBy(CONNECTION_TIMEOUT - 1.seconds)

            // Error should be cleared
            assertEquals(null, viewModel.errorFlow.value)
        }

        @Test
        fun `Given loading state when onWebViewCreationFailed called then state transitions to Error with WebViewCreationError`() = runTest {
            every { urlManager.serverUrlFlow(any(), any()) } returns flowOf(
                UrlLoadResult.Success(url = testUrlWithAuth, serverId = serverId),
            )

            val viewModel = createViewModel()
            advanceTimeBy(CONNECTION_TIMEOUT - 1.seconds)

            // Verify initial loading state
            assertInstanceOf(FrontendViewState.Loading::class.java, viewModel.viewState.value)

            // When
            val exception = UnsatisfiedLinkError("dlopen failed: libwebviewchromium.so is 32-bit")
            viewModel.onWebViewCreationFailed(exception)
            advanceUntilIdle()

            // Then
            val state = assertInstanceOf(FrontendViewState.Error::class.java, viewModel.viewState.value)
            val error = assertInstanceOf(FrontendConnectionError.Unrecoverable.WebViewCreationError::class.java, state.error)
            assertEquals(io.homeassistant.companion.android.common.R.string.webview_creation_failed, error.message)
            assertEquals("dlopen failed: libwebviewchromium.so is 32-bit", error.errorDetails)
            assertEquals("class java.lang.UnsatisfiedLinkError", error.rawErrorType)
        }

        @Test
        fun `Given WebViewCreationError state when url flow emits new url then error state is preserved`() = runTest {
            val urlFlow = MutableSharedFlow<UrlLoadResult>(replay = 1)
            every { urlManager.serverUrlFlow(any(), any()) } returns urlFlow

            // Emit initial URL
            urlFlow.emit(UrlLoadResult.Success(url = testUrlWithAuth, serverId = serverId))

            val viewModel = createViewModel()
            advanceTimeBy(CONNECTION_TIMEOUT - 1.seconds)

            // Verify initial loading state
            assertInstanceOf(FrontendViewState.Loading::class.java, viewModel.viewState.value)

            // Simulate WebView creation failure
            viewModel.onWebViewCreationFailed(RuntimeException("WebView broken"))
            advanceUntilIdle()

            // Verify error state
            val errorState = assertInstanceOf(FrontendViewState.Error::class.java, viewModel.viewState.value)
            assertInstanceOf(FrontendConnectionError.Unrecoverable.WebViewCreationError::class.java, errorState.error)

            // Now emit a new URL (e.g., switching from external to internal network)
            urlFlow.emit(UrlLoadResult.Success(url = "https://internal.example.com?external_auth=1", serverId = serverId))
            advanceTimeBy(CONNECTION_TIMEOUT - 1.seconds)

            // The error state should be preserved — new URL cannot fix a broken WebView
            val finalState = assertInstanceOf(FrontendViewState.Error::class.java, viewModel.viewState.value)
            assertInstanceOf(FrontendConnectionError.Unrecoverable.WebViewCreationError::class.java, finalState.error)
        }
    }

    @Nested
    inner class MessageHandling {

        @Test
        fun `Given connected message result when collected then state transitions to Content`() = runTest {
            val messageFlow = MutableSharedFlow<FrontendHandlerEvent>()
            every { frontendBusObserver.messageResults() } returns messageFlow
            every { urlManager.serverUrlFlow(any(), any()) } returns flowOf(
                UrlLoadResult.Success(url = testUrlWithAuth, serverId = serverId),
            )

            val viewModel = createViewModel()
            advanceTimeBy(CONNECTION_TIMEOUT - 1.seconds)

            // Verify initial loading state
            assertInstanceOf(FrontendViewState.Loading::class.java, viewModel.viewState.value)

            // Emit connected message
            messageFlow.emit(FrontendHandlerEvent.Connected)
            advanceUntilIdle()

            val state = assertInstanceOf(FrontendViewState.Content::class.java, viewModel.viewState.value)
            assertEquals(serverId, state.serverId)
        }

        @Test
        fun `Given a server reporting the loaded event when connected then the loading screen stays until Loaded`() = runTest {
            val messageFlow = MutableSharedFlow<FrontendHandlerEvent>()
            every { frontendBusObserver.messageResults() } returns messageFlow
            every { urlManager.serverUrlFlow(any(), any()) } returns flowOf(
                UrlLoadResult.Success(url = testUrlWithAuth, serverId = serverId),
            )
            coEvery { serverManager.getServer(serverId) } returns mockServer(
                url = "https://ha.test",
                name = "t",
                haVersion = HomeAssistantVersion(2026, 8, 0),
                serverId = serverId,
            )

            val viewModel = createViewModel()
            advanceTimeBy(CONNECTION_TIMEOUT - 1.seconds)

            messageFlow.emit(FrontendHandlerEvent.Connected)
            advanceTimeBy(1.seconds)
            assertInstanceOf(FrontendViewState.Loading::class.java, viewModel.viewState.value)

            messageFlow.emit(FrontendHandlerEvent.Loaded)
            advanceUntilIdle()
            assertInstanceOf(FrontendViewState.Content::class.java, viewModel.viewState.value)
        }

        @Test
        fun `Given loading when the screen is backgrounded and resumed then the load is restarted`() = runTest {
            every { urlManager.serverUrlFlow(any(), any()) } returns flowOf(
                UrlLoadResult.Success(url = testUrlWithAuth, serverId = serverId),
            )

            val viewModel = createViewModel()
            advanceTimeBy(1.seconds)
            assertInstanceOf(FrontendViewState.Loading::class.java, viewModel.viewState.value)

            // Backgrounded mid-load. The watchdog is cancelled, so the state simply stays Loading
            // however long the app stays away.
            val interruptedRequest = viewModel.viewState.value.loadRequest
            viewModel.onScreenStartedChanged(false)
            advanceTimeBy(5.minutes)
            assertInstanceOf(FrontendViewState.Loading::class.java, viewModel.viewState.value)

            viewModel.onScreenStartedChanged(true)
            runCurrent()
            assertNotEquals(interruptedRequest, viewModel.viewState.value.loadRequest)
            advanceTimeBy(CONNECTION_TIMEOUT + 1.seconds)

            // Resuming restarts the timeout countdown, so it must also restart the load. The paused
            // WebView never resumes a navigation on its own, and the already-loaded frontend never
            // repeats its external-bus handshake, so without a reload the countdown can only expire.
            verify(exactly = 2) { urlManager.serverUrlFlow(any(), any()) }
        }

        @Test
        fun `Given revoked session replaced while away when the screen resumes then the load is restarted`() = runTest {
            every { urlManager.serverUrlFlow(any(), any()) } returns flowOf(UrlLoadResult.SessionNotConnected(serverId))
            val viewModel = createViewModel()
            advanceUntilIdle()
            assertInstanceOf(FrontendConnectionError.SessionRevoked::class.java, (viewModel.viewState.value as FrontendViewState.Error).error)

            viewModel.onScreenStartedChanged(false)
            coEvery { sessionManager.isSessionConnected(serverId) } returns true
            every { urlManager.serverUrlFlow(any(), any()) } returns flowOf(
                UrlLoadResult.Success(url = testUrlWithAuth, serverId = serverId),
            )
            viewModel.onScreenStartedChanged(true)
            advanceTimeBy(1.seconds)

            assertInstanceOf(FrontendViewState.Loading::class.java, viewModel.viewState.value)
        }

        @Test
        fun `Given revoked session still missing when the screen resumes then the error stays without reloading`() = runTest {
            every { urlManager.serverUrlFlow(any(), any()) } returns flowOf(UrlLoadResult.SessionNotConnected(serverId))
            coEvery { sessionManager.isSessionConnected(serverId) } returns false
            val viewModel = createViewModel()
            advanceUntilIdle()

            viewModel.onScreenStartedChanged(false)
            viewModel.onScreenStartedChanged(true)
            advanceUntilIdle()

            assertInstanceOf(FrontendConnectionError.SessionRevoked::class.java, (viewModel.viewState.value as FrontendViewState.Error).error)
            verify(exactly = 1) { urlManager.serverUrlFlow(any(), any()) }
        }

        @Test
        fun `Given loading a deep link when the screen is backgrounded and resumed then the load is restarted at the same target`() = runTest {
            val target = FrontendTarget.Path("/dashboard")
            every { urlManager.serverUrlFlow(serverId, target) } returns flowOf(
                UrlLoadResult.Success(url = "https://example.com/dashboard?external_auth=1", serverId = serverId),
            )

            val viewModel = createViewModel(path = "/dashboard")
            advanceTimeBy(1.seconds)
            assertInstanceOf(FrontendViewState.Loading::class.java, viewModel.viewState.value)

            viewModel.onScreenStartedChanged(false)
            viewModel.onScreenStartedChanged(true)
            advanceTimeBy(1.seconds)

            verify(exactly = 2) { urlManager.serverUrlFlow(serverId, target) }
        }

        @Test
        fun `Given an error on a deep link when onRetry then the same target is loaded again`() = runTest {
            val target = FrontendTarget.Path("/dashboard")
            every { urlManager.serverUrlFlow(serverId, target) } returns flowOf(
                UrlLoadResult.PanelsUnavailable(
                    url = "https://example.com/",
                    targetUrl = "https://example.com/dashboard",
                    serverId = serverId,
                ),
            )

            val viewModel = createViewModel(path = "/dashboard")
            advanceUntilIdle()
            assertInstanceOf(FrontendViewState.Error::class.java, viewModel.viewState.value)

            viewModel.onRetry()
            advanceUntilIdle()

            verify(exactly = 2) { urlManager.serverUrlFlow(serverId, target) }
        }

        @Test
        fun `Given panels unavailable on a deep link when the url changes and the load is interrupted then the same target is loaded again`() = runTest {
            assertInterruptedLoadRestartsTarget(
                UrlLoadResult.PanelsUnavailable(
                    url = "https://example.com/",
                    targetUrl = "https://example.com/dashboard",
                    serverId = serverId,
                ),
            )
        }

        @Test
        fun `Given insecure state on a deep link when the url changes and the load is interrupted then the same target is loaded again`() = runTest {
            assertInterruptedLoadRestartsTarget(
                UrlLoadResult.InsecureBlocked(serverId = serverId, missingHomeSetup = false, missingLocation = false),
            )
        }

        /** Asserts that a load succeeding after [firstResult] keeps the target when resuming the app restarts it. */
        private fun TestScope.assertInterruptedLoadRestartsTarget(firstResult: UrlLoadResult) {
            val target = FrontendTarget.Path("/dashboard")
            every { urlManager.serverUrlFlow(serverId, target) } returns flow {
                emit(firstResult)
                delay(1.seconds)
                emit(
                    UrlLoadResult.Success(
                        url = "https://internal.example.com/dashboard?external_auth=1",
                        serverId = serverId,
                    ),
                )
            }

            val viewModel = createViewModel(path = "/dashboard")
            advanceTimeBy(2.seconds)
            assertInstanceOf(FrontendViewState.Loading::class.java, viewModel.viewState.value)

            viewModel.onScreenStartedChanged(false)
            viewModel.onScreenStartedChanged(true)
            advanceTimeBy(1.seconds)

            verify(exactly = 2) { urlManager.serverUrlFlow(serverId, target) }
            verify(exactly = 0) { urlManager.serverUrlFlow(serverId, FrontendTarget.Default) }
        }

        @Test
        fun `Given a timeout on a deep link when waiting and the load is interrupted then the same target is loaded again`() = runTest {
            val target = FrontendTarget.Path("/dashboard")
            every { urlManager.serverUrlFlow(serverId, target) } returns flowOf(
                UrlLoadResult.Success(url = "https://example.com/dashboard?external_auth=1", serverId = serverId),
            )

            val viewModel = createViewModel(path = "/dashboard")
            advanceTimeBy(CONNECTION_TIMEOUT + 1.seconds)
            assertInstanceOf(FrontendViewState.Error::class.java, viewModel.viewState.value)

            viewModel.onErrorAction(ErrorActionIntent.Wait)
            viewModel.onScreenStartedChanged(false)
            viewModel.onScreenStartedChanged(true)
            advanceTimeBy(1.seconds)

            verify(exactly = 2) { urlManager.serverUrlFlow(serverId, target) }
            verify(exactly = 0) { urlManager.serverUrlFlow(serverId, FrontendTarget.Default) }
        }

        @Test
        fun `Given a deep link retried while the content is about to be shown then the retried load keeps the target`() = runTest {
            val target = FrontendTarget.Path("/dashboard")
            val messageFlow = MutableSharedFlow<FrontendHandlerEvent>()
            every { frontendBusObserver.messageResults() } returns messageFlow
            val urlResults = MutableSharedFlow<UrlLoadResult>()
            every { urlManager.serverUrlFlow(serverId, target) } returns urlResults
            val success = UrlLoadResult.Success(
                url = "https://example.com/dashboard?external_auth=1",
                serverId = serverId,
            )

            val viewModel = createViewModel(path = "/dashboard")
            runCurrent()
            urlResults.emit(success)
            advanceTimeBy(CONNECTION_TIMEOUT + 1.seconds)
            assertInstanceOf(FrontendViewState.Error::class.java, viewModel.viewState.value)

            // A late handshake starts showing the content, suspended in the server lookup
            val serverLookup = CompletableDeferred<Server?>()
            coEvery { serverManager.getServer(serverId) } coAnswers { serverLookup.await() }
            messageFlow.emit(FrontendHandlerEvent.Loaded)
            runCurrent()
            viewModel.onRetry()
            runCurrent()
            serverLookup.complete(null)
            runCurrent()
            assertInstanceOf(FrontendViewState.LoadServer::class.java, viewModel.viewState.value)

            urlResults.emit(success)
            runCurrent()

            val state = assertInstanceOf(FrontendViewState.Loading::class.java, viewModel.viewState.value)
            assertEquals(target, state.target)
        }

        @Test
        fun `Given the content of a deep link shown when onRetry then the server is loaded without the target`() = runTest {
            val target = FrontendTarget.Path("/dashboard")
            val messageFlow = MutableSharedFlow<FrontendHandlerEvent>()
            every { frontendBusObserver.messageResults() } returns messageFlow
            every { urlManager.serverUrlFlow(serverId, target) } returns flowOf(
                UrlLoadResult.Success(url = "https://example.com/dashboard?external_auth=1", serverId = serverId),
            )
            every { urlManager.serverUrlFlow(serverId, FrontendTarget.Default) } returns flowOf(
                UrlLoadResult.Success(url = testUrlWithAuth, serverId = serverId),
            )

            val viewModel = createViewModel(path = "/dashboard")
            advanceTimeBy(1.seconds)
            messageFlow.emit(FrontendHandlerEvent.Connected)
            advanceTimeBy(1.seconds)
            assertInstanceOf(FrontendViewState.Content::class.java, viewModel.viewState.value)

            viewModel.onRetry()
            advanceTimeBy(1.seconds)

            verify(exactly = 1) { urlManager.serverUrlFlow(serverId, target) }
            verify(exactly = 1) { urlManager.serverUrlFlow(serverId, FrontendTarget.Default) }
        }

        @Test
        fun `Given loading with the handshake done when the screen is backgrounded and resumed then the load is not restarted`() = runTest {
            val messageFlow = MutableSharedFlow<FrontendHandlerEvent>()
            every { frontendBusObserver.messageResults() } returns messageFlow
            every { urlManager.serverUrlFlow(any(), any()) } returns flowOf(
                UrlLoadResult.Success(url = testUrlWithAuth, serverId = serverId),
            )
            coEvery { serverManager.getServer(serverId) } returns mockServer(
                url = "https://ha.test",
                name = "t",
                haVersion = HomeAssistantVersion(2026, 8, 0),
                serverId = serverId,
            )

            val viewModel = createViewModel()
            advanceTimeBy(1.seconds)
            messageFlow.emit(FrontendHandlerEvent.Connected)
            advanceTimeBy(1.seconds)
            val state = assertInstanceOf(FrontendViewState.Loading::class.java, viewModel.viewState.value)
            assertTrue(state.connected)

            // The frontend reconnects on its own once the handshake is done, so restarting would
            // only discard a finished load.
            viewModel.onScreenStartedChanged(false)
            viewModel.onScreenStartedChanged(true)
            advanceTimeBy(1.seconds)

            verify(exactly = 1) { urlManager.serverUrlFlow(any(), any()) }
        }

        @Test
        fun `Given a server reporting the loaded event when Loaded never arrives then the content is shown after the timeout`() = runTest {
            val messageFlow = MutableSharedFlow<FrontendHandlerEvent>()
            every { frontendBusObserver.messageResults() } returns messageFlow
            every { urlManager.serverUrlFlow(any(), any()) } returns flowOf(
                UrlLoadResult.Success(url = testUrlWithAuth, serverId = serverId),
            )
            coEvery { serverManager.getServer(serverId) } returns mockServer(
                url = "https://ha.test",
                name = "t",
                haVersion = HomeAssistantVersion(2026, 8, 0),
                serverId = serverId,
            )

            val viewModel = createViewModel()
            advanceTimeBy(1.seconds)
            messageFlow.emit(FrontendHandlerEvent.Connected)
            advanceTimeBy(CONNECTION_TIMEOUT + 1.seconds)

            assertInstanceOf(FrontendViewState.Content::class.java, viewModel.viewState.value)
        }

        @Test
        fun `Given content when ShowBarcodeScanner then Content barcodeScanner is set`() = runTest {
            val messageFlow = MutableSharedFlow<FrontendHandlerEvent>()
            every { frontendBusObserver.messageResults() } returns messageFlow
            every { urlManager.serverUrlFlow(any(), any()) } returns flowOf(
                UrlLoadResult.Success(url = testUrlWithAuth, serverId = serverId),
            )
            val viewModel = createViewModel()
            advanceTimeBy(CONNECTION_TIMEOUT - 1.seconds)
            messageFlow.emit(FrontendHandlerEvent.Connected)
            advanceUntilIdle()

            messageFlow.emit(
                FrontendHandlerEvent.ShowBarcodeScanner(
                    messageId = 7,
                    title = "Scan",
                    description = "Point camera",
                    alternativeOptionLabel = "Manual",
                ),
            )
            advanceUntilIdle()

            val barcode = assertInstanceOf(FrontendViewState.Content::class.java, viewModel.viewState.value).barcodeScanner
            assertEquals(7, barcode?.messageId)
            assertEquals("Scan", barcode?.title)
            assertEquals("Point camera", barcode?.description)
            assertEquals("Manual", barcode?.alternativeOptionLabel)
        }

        @Test
        fun `Given an active barcode scan when NotifyBarcodeScanner then an information dialog is shown`() = runTest {
            val messageFlow = MutableSharedFlow<FrontendHandlerEvent>()
            every { frontendBusObserver.messageResults() } returns messageFlow
            every { urlManager.serverUrlFlow(any(), any()) } returns flowOf(
                UrlLoadResult.Success(url = testUrlWithAuth, serverId = serverId),
            )
            val viewModel = createViewModel()
            advanceTimeBy(CONNECTION_TIMEOUT - 1.seconds)
            messageFlow.emit(FrontendHandlerEvent.Connected)
            messageFlow.emit(
                FrontendHandlerEvent.ShowBarcodeScanner(1, "Scan", "Point", alternativeOptionLabel = null),
            )
            messageFlow.emit(FrontendHandlerEvent.NotifyBarcodeScanner("Already paired"))
            advanceUntilIdle()

            val dialog = assertInstanceOf(FrontendDialog.Information::class.java, viewModel.pendingDialog.value)
            assertEquals("Already paired", dialog.message)
        }

        @Test
        fun `Given an active barcode scan when CloseBarcodeScanner then barcodeScanner is cleared`() = runTest {
            val messageFlow = MutableSharedFlow<FrontendHandlerEvent>()
            every { frontendBusObserver.messageResults() } returns messageFlow
            every { urlManager.serverUrlFlow(any(), any()) } returns flowOf(
                UrlLoadResult.Success(url = testUrlWithAuth, serverId = serverId),
            )
            val viewModel = createViewModel()
            advanceTimeBy(CONNECTION_TIMEOUT - 1.seconds)
            messageFlow.emit(FrontendHandlerEvent.Connected)
            messageFlow.emit(
                FrontendHandlerEvent.ShowBarcodeScanner(1, "Scan", "Point", alternativeOptionLabel = null),
            )
            messageFlow.emit(FrontendHandlerEvent.CloseBarcodeScanner)
            advanceUntilIdle()

            val state = assertInstanceOf(FrontendViewState.Content::class.java, viewModel.viewState.value)
            assertNull(state.barcodeScanner)
        }

        @Test
        fun `Given an active barcode scan when onBarcodeScanned then result is sent and scanner stays open`() = runTest {
            val messageFlow = MutableSharedFlow<FrontendHandlerEvent>()
            every { frontendBusObserver.messageResults() } returns messageFlow
            every { urlManager.serverUrlFlow(any(), any()) } returns flowOf(
                UrlLoadResult.Success(url = testUrlWithAuth, serverId = serverId),
            )
            val viewModel = createViewModel()
            advanceTimeBy(CONNECTION_TIMEOUT - 1.seconds)
            messageFlow.emit(FrontendHandlerEvent.Connected)
            messageFlow.emit(
                FrontendHandlerEvent.ShowBarcodeScanner(7, "Scan", "Point", alternativeOptionLabel = null),
            )
            advanceUntilIdle()

            viewModel.onBarcodeScanned(rawValue = "HA-12345", format = BarcodeFormat.QR_CODE)
            advanceUntilIdle()

            coVerify { externalBusRepository.send(any()) }
            // The scanner stays open until the frontend sends bar_code/close.
            val state = assertInstanceOf(FrontendViewState.Content::class.java, viewModel.viewState.value)
            assertEquals(7, state.barcodeScanner?.messageId)
        }

        @Test
        fun `Given auth error message result when collected then state transitions to Error`() = runTest {
            val messageFlow = MutableSharedFlow<FrontendHandlerEvent>()
            every { frontendBusObserver.messageResults() } returns messageFlow
            every { urlManager.serverUrlFlow(any(), any()) } returns flowOf(
                UrlLoadResult.Success(url = testUrlWithAuth, serverId = serverId),
            )

            val viewModel = createViewModel()
            advanceTimeBy(CONNECTION_TIMEOUT - 1.seconds)

            // Verify initial loading state
            assertInstanceOf(FrontendViewState.Loading::class.java, viewModel.viewState.value)

            // Emit auth error message
            val authError = FrontendConnectionError.AuthRevoked(
                message = io.homeassistant.companion.android.common.R.string.error_connection_failed,
                errorDetails = "Token expired",
                rawErrorType = "AuthError",
            )
            messageFlow.emit(FrontendHandlerEvent.AuthError(authError))
            advanceUntilIdle()

            val state = assertInstanceOf(FrontendViewState.Error::class.java, viewModel.viewState.value)
            assertEquals(authError, state.error)
        }

        @Test
        fun `Given a loaded page when the session is revoked then the WebView is cleared and the URL stays displayed`() = runTest {
            val messageFlow = MutableSharedFlow<FrontendHandlerEvent>()
            every { frontendBusObserver.messageResults() } returns messageFlow
            every { urlManager.serverUrlFlow(any(), any()) } returns flowOf(
                UrlLoadResult.Success(url = testUrlWithAuth, serverId = serverId),
            )
            val viewModel = createViewModel()
            advanceTimeBy(CONNECTION_TIMEOUT - 1.seconds)

            messageFlow.emit(
                FrontendHandlerEvent.AuthError(
                    FrontendConnectionError.SessionRevoked(errorDetails = "Token revoked", rawErrorType = "ExternalAuthFailed"),
                ),
            )
            advanceTimeBy(1.seconds)

            val state = assertInstanceOf(FrontendViewState.Error::class.java, viewModel.viewState.value)
            assertEquals(BLANK_URL, state.url)
            assertEquals(testUrlWithAuth, state.displayUrl)
            assertEquals(testUrlWithAuth, viewModel.urlFlow.value)
        }

        @Test
        fun `Given show assist message result when collected then NavigateToAssist event is sent`() = runTest {
            val messageFlow = MutableSharedFlow<FrontendHandlerEvent>()
            every { frontendBusObserver.messageResults() } returns messageFlow
            every { urlManager.serverUrlFlow(any(), any()) } returns flowOf(
                UrlLoadResult.Success(url = testUrlWithAuth, serverId = serverId),
            )

            val viewModel = createViewModel()

            // Collect events
            val events = mutableListOf<FrontendEvent>()
            val job = backgroundScope.launch { viewModel.events.collect { events.add(it) } }

            advanceTimeBy(CONNECTION_TIMEOUT - 1.seconds)

            // Emit show assist message
            messageFlow.emit(FrontendHandlerEvent.ShowAssist(pipelineId = "abc", startListening = false))
            advanceUntilIdle()

            val event = events.filterIsInstance<FrontendEvent.NavigateToAssist>().firstOrNull()
            assertTrue(event != null, "Expected NavigateToAssist event")
            assertEquals(serverId, event!!.serverId)
            assertEquals("abc", event.pipelineId)
            assertEquals(false, event.startListening)
            job.cancel()
        }

        @Test
        fun `Given open settings message result when collected then NavigateToSettings event is sent`() = runTest {
            val messageFlow = MutableSharedFlow<FrontendHandlerEvent>()
            every { frontendBusObserver.messageResults() } returns messageFlow
            every { urlManager.serverUrlFlow(any(), any()) } returns flowOf(
                UrlLoadResult.Success(url = testUrlWithAuth, serverId = serverId),
            )

            val viewModel = createViewModel()

            // Collect events
            val events = mutableListOf<FrontendEvent>()
            val job = backgroundScope.launch { viewModel.events.collect { events.add(it) } }

            advanceTimeBy(CONNECTION_TIMEOUT - 1.seconds)

            // Emit open settings message
            messageFlow.emit(FrontendHandlerEvent.OpenSettings)
            advanceUntilIdle()

            assertTrue(events.any { it is FrontendEvent.NavigateToSettings })
            job.cancel()
        }

        @Test
        fun `Given haptic message when collected then webViewActions emits Haptic action`() = runTest {
            val messageFlow = MutableSharedFlow<FrontendHandlerEvent>()
            every { frontendBusObserver.messageResults() } returns messageFlow
            every { urlManager.serverUrlFlow(any(), any()) } returns flowOf(
                UrlLoadResult.Success(url = testUrlWithAuth, serverId = serverId),
            )

            val viewModel = createViewModel()
            fun assertHaptic(expected: HapticType, action: WebViewAction) {
                val action = assertInstanceOf(WebViewAction.Haptic::class.java, action)
                assertEquals(expected, action.type)
            }

            viewModel.webViewActions.test {
                messageFlow.emit(FrontendHandlerEvent.PerformHaptic(HapticType.Success))
                messageFlow.emit(FrontendHandlerEvent.PerformHaptic(HapticType.Light))
                messageFlow.emit(FrontendHandlerEvent.PerformHaptic(HapticType.Heavy))

                assertHaptic(HapticType.Success, awaitItem())
                assertHaptic(HapticType.Light, awaitItem())
                assertHaptic(HapticType.Heavy, awaitItem())
                cancelAndIgnoreRemainingEvents()
            }
        }

        @Test
        fun `Given gesture returns SwitchServer when handled then viewState transitions to new server`() = runTest {
            every { frontendBusObserver.messageResults() } returns emptyFlow()
            every { urlManager.serverUrlFlow(1, any()) } returns flowOf(
                UrlLoadResult.Success(url = "https://server1.com?external_auth=1", serverId = 1),
            )
            every { urlManager.serverUrlFlow(2, any()) } returns flowOf(
                UrlLoadResult.Success(url = "https://server2.com?external_auth=1", serverId = 2),
            )
            coEvery {
                gestureManager.handleGesture(serverId = any(), direction = any(), pointerCount = any())
            } returns GestureResult.SwitchServer(2)

            val viewModel = createViewModel(serverId = 1)
            advanceTimeBy(CONNECTION_TIMEOUT - 1.seconds)

            assertEquals(1, viewModel.viewState.value.serverId)

            viewModel.onGesture(GestureDirection.LEFT, pointerCount = 2)
            advanceTimeBy(CONNECTION_TIMEOUT - 1.seconds)

            assertEquals(2, viewModel.viewState.value.serverId)
            assertTrue(viewModel.viewState.value.url.contains("server2.com"))
        }

        @Test
        fun `Given NAVIGATE_DASHBOARD gesture on 2025_6 server then clears history and sends navigate`() = runTest {
            every { urlManager.serverUrlFlow(any(), any()) } returns flowOf(
                UrlLoadResult.Success(url = testUrlWithAuth, serverId = serverId),
            )
            coEvery {
                gestureManager.handleGesture(serverId = any(), direction = any(), pointerCount = any())
            } returns GestureResult.NavigateToDefaultDashboard
            coEvery { serverManager.getServer(serverId) } returns mockServer(
                url = "https://ha.test",
                name = "t",
                haVersion = HomeAssistantVersion(2025, 6, 0),
                serverId = serverId,
            )

            val viewModel = createViewModel()
            val actions = mutableListOf<WebViewAction>()
            val job = backgroundScope.launch {
                viewModel.webViewActions.collect {
                    actions.add(it)
                    if (it is WebViewAction.ClearHistory) it.result.complete(Unit)
                }
            }
            advanceTimeBy(CONNECTION_TIMEOUT - 1.seconds)

            viewModel.onGesture(GestureDirection.UP, pointerCount = 2)
            advanceUntilIdle()

            assertEquals(1, actions.size)
            assertInstanceOf(WebViewAction.ClearHistory::class.java, actions[0])
            coVerify { externalBusRepository.send(any()) }
            job.cancel()
        }

        @Test
        fun `Given open assist settings message result when collected then NavigateToAssistSettings event is sent`() = runTest {
            val messageFlow = MutableSharedFlow<FrontendHandlerEvent>()
            every { frontendBusObserver.messageResults() } returns messageFlow
            every { urlManager.serverUrlFlow(any(), any()) } returns flowOf(
                UrlLoadResult.Success(url = testUrlWithAuth, serverId = serverId),
            )

            val viewModel = createViewModel()

            // Collect events
            val events = mutableListOf<FrontendEvent>()
            val job = backgroundScope.launch { viewModel.events.collect { events.add(it) } }

            advanceTimeBy(CONNECTION_TIMEOUT - 1.seconds)

            messageFlow.emit(FrontendHandlerEvent.OpenAssistSettings)
            advanceUntilIdle()

            assertTrue(events.any { it is FrontendEvent.NavigateToAssistSettings })
            job.cancel()
        }

        @Test
        fun `Given WriteNfcTag handler event when collected then NavigateToNfcWrite is sent`() = runTest {
            val messageFlow = MutableSharedFlow<FrontendHandlerEvent>()
            every { frontendBusObserver.messageResults() } returns messageFlow
            every { urlManager.serverUrlFlow(any(), any()) } returns flowOf(
                UrlLoadResult.Success(url = testUrlWithAuth, serverId = serverId),
            )

            val viewModel = createViewModel()

            viewModel.events.test {
                advanceTimeBy(CONNECTION_TIMEOUT - 1.seconds)

                messageFlow.emit(FrontendHandlerEvent.WriteNfcTag(messageId = 42, tagId = "tag-abc"))

                assertEquals(FrontendEvent.NavigateToNfcWrite(messageId = 42, tagId = "tag-abc"), awaitItem())
                cancelAndIgnoreRemainingEvents()
            }
        }

        @Test
        fun `Given EntityAddToExecuted with event when collected then event is forwarded`() = runTest {
            val messageFlow = MutableSharedFlow<FrontendHandlerEvent>()
            every { frontendBusObserver.messageResults() } returns messageFlow
            every { urlManager.serverUrlFlow(any(), any()) } returns flowOf(
                UrlLoadResult.Success(url = testUrlWithAuth, serverId = serverId),
            )

            val viewModel = createViewModel()

            viewModel.events.test {
                advanceTimeBy(CONNECTION_TIMEOUT - 1.seconds)

                messageFlow.emit(
                    FrontendHandlerEvent.EntityAddToExecuted(
                        FrontendEvent.NavigateToWidgetConfig(
                            entityId = "light.test",
                            widgetType = io.homeassistant.companion.android.frontend.navigation.WidgetType.Entity,
                        ),
                    ),
                )

                val event = assertInstanceOf(FrontendEvent.NavigateToWidgetConfig::class.java, awaitItem())
                assertEquals("light.test", event.entityId)
                cancelAndIgnoreRemainingEvents()
            }
        }

        @Test
        fun `Given EntityAddToExecuted with null event when collected then no event is sent`() = runTest {
            val messageFlow = MutableSharedFlow<FrontendHandlerEvent>()
            every { frontendBusObserver.messageResults() } returns messageFlow
            every { urlManager.serverUrlFlow(any(), any()) } returns flowOf(
                UrlLoadResult.Success(url = testUrlWithAuth, serverId = serverId),
            )

            val viewModel = createViewModel()

            viewModel.events.test {
                advanceTimeBy(CONNECTION_TIMEOUT - 1.seconds)

                messageFlow.emit(FrontendHandlerEvent.EntityAddToExecuted(event = null))
                advanceUntilIdle()

                expectNoEvents()
                cancelAndIgnoreRemainingEvents()
            }
        }

        @Test
        fun `Given EntityAddToActionsSent when collected then no event is sent`() = runTest {
            val messageFlow = MutableSharedFlow<FrontendHandlerEvent>()
            every { frontendBusObserver.messageResults() } returns messageFlow
            every { urlManager.serverUrlFlow(any(), any()) } returns flowOf(
                UrlLoadResult.Success(url = testUrlWithAuth, serverId = serverId),
            )

            val viewModel = createViewModel()

            viewModel.events.test {
                advanceTimeBy(CONNECTION_TIMEOUT - 1.seconds)

                messageFlow.emit(FrontendHandlerEvent.EntityAddToActionsSent)
                advanceUntilIdle()

                expectNoEvents()
                cancelAndIgnoreRemainingEvents()
            }
        }

        @Test
        fun `Given onNfcWriteCompleted when called then sends empty-result ResultMessage back to frontend`() = runTest {
            every { urlManager.serverUrlFlow(any(), any()) } returns flowOf(
                UrlLoadResult.Success(url = testUrlWithAuth, serverId = serverId),
            )

            val viewModel = createViewModel()

            viewModel.onNfcWriteCompleted(messageId = 42)
            advanceUntilIdle()

            coVerify {
                externalBusRepository.send(SuccessResultMessage(id = 42))
            }
        }
    }

    @Nested
    inner class SecurityLevel {

        @Test
        fun `Given security level required when url result received then show security level state`() = runTest {
            every { urlManager.serverUrlFlow(any(), any()) } returns flowOf(
                UrlLoadResult.SecurityLevelRequired(serverId),
            )

            val viewModel = createViewModel()
            advanceUntilIdle()

            val state = assertInstanceOf(FrontendViewState.SecurityLevelRequired::class.java, viewModel.viewState.value)
            assertEquals(serverId, state.serverId)
        }

        @Test
        fun `Given security level configured when called then url manager is notified and server reloads`() = runTest {
            val urlResults = MutableStateFlow<UrlLoadResult>(UrlLoadResult.SecurityLevelRequired(serverId))
            every { urlManager.serverUrlFlow(any(), any()) } returns urlResults
            every { urlManager.onSecurityLevelShown(any()) } just runs

            val viewModel = createViewModel()
            advanceUntilIdle()

            // Verify security level required state
            assertInstanceOf(FrontendViewState.SecurityLevelRequired::class.java, viewModel.viewState.value)

            // Configure security level
            urlResults.value = UrlLoadResult.Success(url = testUrlWithAuth, serverId = serverId)
            viewModel.onSecurityLevelDone()
            advanceTimeBy(CONNECTION_TIMEOUT - 1.seconds)

            verify { urlManager.onSecurityLevelShown(serverId) }
            assertInstanceOf(FrontendViewState.Loading::class.java, viewModel.viewState.value)
        }

        @Test
        fun `Given insecure state when onShowSecurityLevelScreen called then state transitions to SecurityLevelRequired`() = runTest {
            every { urlManager.serverUrlFlow(any(), any()) } returns flowOf(
                UrlLoadResult.InsecureBlocked(
                    serverId = serverId,
                    missingHomeSetup = true,
                    missingLocation = false,
                ),
            )

            val viewModel = createViewModel()
            advanceUntilIdle()

            // Verify insecure state
            assertInstanceOf(FrontendViewState.Insecure::class.java, viewModel.viewState.value)

            // Call onShowSecurityLevelScreen
            viewModel.onShowSecurityLevelScreen()
            advanceUntilIdle()

            val state = assertInstanceOf(FrontendViewState.SecurityLevelRequired::class.java, viewModel.viewState.value)
            assertEquals(serverId, state.serverId)
        }
    }

    @Nested
    inner class ConnectivityChecks {

        private val passingChecks = ConnectivityCheckState(
            dnsResolution = ConnectivityCheckResult.Success(commonR.string.connection_check_dns),
            portReachability = ConnectivityCheckResult.Success(commonR.string.connection_check_port),
            tlsCertificate = ConnectivityCheckResult.NotApplicable(commonR.string.connection_check_tls_not_applicable),
            serverConnection = ConnectivityCheckResult.Success(commonR.string.connection_check_server_success),
            homeAssistantVerification = ConnectivityCheckResult.Success(
                commonR.string.connection_check_home_assistant_success,
            ),
        )
        private val failingChecks = passingChecks.copy(
            serverConnection = ConnectivityCheckResult.Failure(commonR.string.connection_check_error_server),
        )

        private fun TestScope.createViewModelWithUnreachableError(): FrontendViewModel {
            every { urlManager.serverUrlFlow(any(), any()) } returns flowOf(UrlLoadResult.ServerNotFound(serverId))
            val viewModel = createViewModel()
            advanceUntilIdle()
            assertInstanceOf(FrontendViewState.Error::class.java, viewModel.viewState.value)
            return viewModel
        }

        @Test
        fun `Given an error when refreshing when reachable and checks fail then error stays without reloading`() = runTest {
            every { connectivityCheckRepository.runChecks(any()) } returns flowOf(failingChecks)
            val viewModel = createViewModelWithUnreachableError()
            val errorState = viewModel.viewState.value

            viewModel.onErrorAction(ErrorActionIntent.RefreshWhenReachable)
            advanceUntilIdle()

            assertEquals(errorState, viewModel.viewState.value)
            assertEquals(failingChecks, viewModel.connectivityCheckState.value)
            verify(exactly = 1) { urlManager.serverUrlFlow(any(), any()) }
        }

        @Test
        fun `Given an error when refreshing when reachable and checks pass then server is loaded again`() = runTest {
            every { connectivityCheckRepository.runChecks(any()) } returns flowOf(passingChecks)
            val viewModel = createViewModelWithUnreachableError()

            viewModel.onErrorAction(ErrorActionIntent.RefreshWhenReachable)
            advanceUntilIdle()

            verify(exactly = 2) { urlManager.serverUrlFlow(any(), any()) }
        }

        @Test
        fun `Given automatic retries to the same URL when checks pass then each issues a new load request`() = runTest {
            val messages = MutableSharedFlow<FrontendHandlerEvent>()
            every { frontendBusObserver.messageResults() } returns messages
            every { urlManager.serverUrlFlow(any(), any()) } returns flowOf(
                UrlLoadResult.Success(url = testUrlWithAuth, serverId = serverId),
            )
            every { connectivityCheckRepository.runChecks(any()) } returns flowOf(passingChecks)
            val viewModel = createViewModel()
            runCurrent()
            var previousLoad = assertInstanceOf(FrontendViewState.Loading::class.java, viewModel.viewState.value)

            repeat(2) {
                messages.emit(
                    FrontendHandlerEvent.AuthError(
                        FrontendConnectionError.Timeout(errorDetails = null, rawErrorType = "ExternalAuthTimeout"),
                    ),
                )
                runCurrent()
                val error = assertInstanceOf(FrontendViewState.Error::class.java, viewModel.viewState.value)
                val automaticAction = error.actions.single { it.autoTriggerAfter != null }

                viewModel.onErrorAction(automaticAction.intent)
                runCurrent()

                val retry = assertInstanceOf(FrontendViewState.Loading::class.java, viewModel.viewState.value)
                assertEquals(previousLoad.url, retry.url)
                assertNotEquals(previousLoad.loadRequest, retry.loadRequest)
                previousLoad = retry
            }

            verify(exactly = 3) { urlManager.serverUrlFlow(any(), any()) }
        }

        @Test
        fun `Given an error on a deep link when refreshing when reachable then the same target is loaded again`() = runTest {
            val target = FrontendTarget.Path("/dashboard")
            every { connectivityCheckRepository.runChecks(any()) } returns flowOf(passingChecks)
            every { urlManager.serverUrlFlow(serverId, target) } returns flowOf(
                UrlLoadResult.PanelsUnavailable(
                    url = "https://example.com/",
                    targetUrl = "https://example.com/dashboard",
                    serverId = serverId,
                ),
            )
            val viewModel = createViewModel(path = "/dashboard")
            advanceUntilIdle()
            assertInstanceOf(FrontendViewState.Error::class.java, viewModel.viewState.value)

            viewModel.onErrorAction(ErrorActionIntent.RefreshWhenReachable)
            advanceUntilIdle()

            verify(exactly = 2) { urlManager.serverUrlFlow(serverId, target) }
        }

        @Test
        fun `Given an error when checks are running for a refresh then actions show retrying until they complete`() = runTest {
            val checks = MutableSharedFlow<ConnectivityCheckState>()
            every { connectivityCheckRepository.runChecks(any()) } returns checks.takeWhile { !it.isComplete }
            val viewModel = createViewModelWithUnreachableError()
            val errorState = assertInstanceOf(FrontendViewState.Error::class.java, viewModel.viewState.value)

            viewModel.onErrorAction(ErrorActionIntent.RefreshWhenReachable)
            runCurrent()

            assertEquals(errorState.copy(actions = errorState.actions.whileRetrying()), viewModel.viewState.value)

            checks.emit(failingChecks)
            runCurrent()

            assertEquals(errorState, viewModel.viewState.value)
        }

        @Test
        fun `Given a refresh waiting for checks when checks are requested again then actions are restored`() = runTest {
            every { connectivityCheckRepository.runChecks(any()) } returns MutableSharedFlow()
            val viewModel = createViewModelWithUnreachableError()
            val errorState = viewModel.viewState.value
            viewModel.onErrorAction(ErrorActionIntent.RefreshWhenReachable)
            runCurrent()

            viewModel.runConnectivityChecks()
            runCurrent()

            assertEquals(errorState, viewModel.viewState.value)
        }

        @Test
        fun `Given connectivity checks requested when error occurs then repository is called`() = runTest {
            every { urlManager.serverUrlFlow(any(), any()) } returns flowOf(
                UrlLoadResult.ServerNotFound(serverId),
            )

            createViewModel()
            advanceUntilIdle()

            verify { connectivityCheckRepository.runChecks(any()) }
        }

        @Test
        fun `Given connectivity checks running when repository emits state then viewModel updates state`() = runTest {
            val inProgressState = ConnectivityCheckState(
                dnsResolution = ConnectivityCheckResult.InProgress,
            )
            val completedState = ConnectivityCheckState(
                dnsResolution = ConnectivityCheckResult.Success(
                    messageResId = io.homeassistant.companion.android.common.R.string.connection_check_dns,
                    details = "192.168.1.1",
                ),
                portReachability = ConnectivityCheckResult.Success(
                    messageResId = io.homeassistant.companion.android.common.R.string.connection_check_port,
                    details = "8123",
                ),
                tlsCertificate = ConnectivityCheckResult.NotApplicable(
                    messageResId = io.homeassistant.companion.android.common.R.string.connection_check_tls_not_applicable,
                ),
                serverConnection = ConnectivityCheckResult.Success(
                    messageResId = io.homeassistant.companion.android.common.R.string.connection_check_server_success,
                ),
                homeAssistantVerification = ConnectivityCheckResult.Success(
                    messageResId = io.homeassistant.companion.android.common.R.string.connection_check_home_assistant_success,
                ),
            )
            every { connectivityCheckRepository.runChecks(any()) } returns flowOf(inProgressState, completedState)
            every { urlManager.serverUrlFlow(any(), any()) } returns flowOf(
                UrlLoadResult.ServerNotFound(serverId),
            )

            val viewModel = createViewModel()
            advanceUntilIdle()

            // Verify connectivity check state is updated to completed state
            assertEquals(completedState, viewModel.connectivityCheckState.value)
        }

        @Test
        fun `Given connectivity checks with failure when repository emits state then viewModel has failure state`() = runTest {
            val failedState = ConnectivityCheckState(
                dnsResolution = ConnectivityCheckResult.Failure(
                    messageResId = io.homeassistant.companion.android.common.R.string.connection_check_error_dns,
                ),
                portReachability = ConnectivityCheckResult.Failure(
                    messageResId = io.homeassistant.companion.android.common.R.string.connection_check_skipped,
                ),
                tlsCertificate = ConnectivityCheckResult.Failure(
                    messageResId = io.homeassistant.companion.android.common.R.string.connection_check_skipped,
                ),
                serverConnection = ConnectivityCheckResult.Failure(
                    messageResId = io.homeassistant.companion.android.common.R.string.connection_check_skipped,
                ),
                homeAssistantVerification = ConnectivityCheckResult.Failure(
                    messageResId = io.homeassistant.companion.android.common.R.string.connection_check_skipped,
                ),
            )
            every { connectivityCheckRepository.runChecks(any()) } returns flowOf(failedState)
            every { urlManager.serverUrlFlow(any(), any()) } returns flowOf(
                UrlLoadResult.ServerNotFound(serverId),
            )

            val viewModel = createViewModel()
            advanceUntilIdle()

            // Verify connectivity check state has failure
            assertEquals(failedState, viewModel.connectivityCheckState.value)
            assertTrue(viewModel.connectivityCheckState.value.hasFailure)
        }
    }

    @Nested
    inner class NotificationPermission {

        @Test
        fun `Given connected then checks notification permission via permission manager`() = runTest {
            val messageFlow = MutableSharedFlow<FrontendHandlerEvent>()
            every { frontendBusObserver.messageResults() } returns messageFlow
            every { urlManager.serverUrlFlow(any(), any()) } returns flowOf(
                UrlLoadResult.Success(url = testUrlWithAuth, serverId = serverId),
            )

            createViewModel()
            advanceTimeBy(CONNECTION_TIMEOUT - 1.seconds)

            messageFlow.emit(FrontendHandlerEvent.Connected)
            advanceUntilIdle()

            coVerify { permissionManager.checkNotificationPermission(serverId) }
        }

        @Test
        fun `Given a server reporting the loaded event then checks notification permission only once Loaded`() = runTest {
            val messageFlow = MutableSharedFlow<FrontendHandlerEvent>()
            every { frontendBusObserver.messageResults() } returns messageFlow
            every { urlManager.serverUrlFlow(any(), any()) } returns flowOf(
                UrlLoadResult.Success(url = testUrlWithAuth, serverId = serverId),
            )
            coEvery { serverManager.getServer(serverId) } returns mockServer(
                url = "https://ha.test",
                name = "t",
                haVersion = HomeAssistantVersion(2026, 8, 0),
                serverId = serverId,
            )

            createViewModel()
            advanceTimeBy(CONNECTION_TIMEOUT - 1.seconds)

            messageFlow.emit(FrontendHandlerEvent.Connected)
            advanceTimeBy(1.seconds)
            coVerify(exactly = 0) { permissionManager.checkNotificationPermission(any()) }

            messageFlow.emit(FrontendHandlerEvent.Loaded)
            advanceUntilIdle()
            coVerify { permissionManager.checkNotificationPermission(serverId) }
        }
    }

    @Nested
    inner class Permission {

        @Test
        fun `Given pending permission then viewModel exposes it from permission manager`() = runTest {
            every { urlManager.serverUrlFlow(any(), any()) } returns flowOf(
                UrlLoadResult.Success(url = testUrlWithAuth, serverId = serverId),
            )

            val viewModel = createViewModel()
            advanceUntilIdle()

            assertEquals(permissionManager.pendingPermissionRequest, viewModel.pendingPermissionRequest)
        }
    }

    @Nested
    inner class Zoom {

        private suspend fun createViewModelWithPageFinishedCapture(): Pair<FrontendViewModel, () -> Unit> {
            var capturedPageFinished: ((String?) -> Unit)? = null
            coEvery {
                webViewClientFactory.create(
                    currentUrlFlow = any(),
                    onFrontendError = any(),
                    onCrash = any(),
                    onUrlIntercepted = any(),
                    onPageFinished = any(),
                    onPageStarted = any(),
                    onReceivedHttpAuthRequest = any(),
                    onCanGoBackChanged = any(),
                    onSubresourceSslError = any(),
                )
            } answers {
                // onPageFinished is at parameter index 4 in HAWebViewClientFactory.create
                capturedPageFinished = arg(4)
                mockk(relaxed = true)
            }

            val viewModel = createViewModel()
            viewModel.getWebViewClient()
            return viewModel to { capturedPageFinished!!.invoke(null) }
        }

        @Test
        fun `Given page finishes then ApplyZoom action is emitted with current settings`() = runTest {
            every { urlManager.serverUrlFlow(any(), any()) } returns flowOf(
                UrlLoadResult.Success(url = testUrlWithAuth, serverId = serverId),
            )
            zoomSettingsFlow.value = ZoomSettings(zoomLevel = 150, pinchToZoomEnabled = true)

            val (viewModel, triggerPageFinished) = createViewModelWithPageFinishedCapture()

            viewModel.webViewActions.test {
                triggerPageFinished()

                val action = assertInstanceOf(WebViewAction.ApplyZoom::class.java, awaitItem())
                assertEquals(150, action.zoomLevel)
                assertEquals(true, action.pinchToZoomEnabled)
                cancelAndIgnoreRemainingEvents()
            }
        }

        @Test
        fun `Given older-server more-info deep link when page finishes then OpenMoreInfo is dispatched`() = runTest {
            every { urlManager.serverUrlFlow(any(), any()) } returns flowOf(
                UrlLoadResult.Success(url = testUrlWithAuth, serverId = serverId, moreInfoEntityId = "light.kitchen"),
            )

            val (viewModel, triggerPageFinished) = createViewModelWithPageFinishedCapture()

            viewModel.webViewActions.test {
                triggerPageFinished()

                assertEquals(WebViewAction.OpenMoreInfo("light.kitchen"), awaitItem())
                cancelAndIgnoreRemainingEvents()
            }
        }

        @Test
        fun `Given more-info dispatched when page finishes again then OpenMoreInfo is not repeated`() = runTest {
            every { urlManager.serverUrlFlow(any(), any()) } returns flowOf(
                UrlLoadResult.Success(url = testUrlWithAuth, serverId = serverId, moreInfoEntityId = "light.kitchen"),
            )

            val (viewModel, triggerPageFinished) = createViewModelWithPageFinishedCapture()

            viewModel.webViewActions.test {
                triggerPageFinished()
                assertEquals(WebViewAction.OpenMoreInfo("light.kitchen"), awaitItem())
                awaitItem() // ApplyZoom from the first page load

                triggerPageFinished()
                // Only the zoom action repeats; the more-info dialog must not be reopened.
                assertInstanceOf(WebViewAction.ApplyZoom::class.java, awaitItem())
                cancelAndIgnoreRemainingEvents()
            }
        }

        @Test
        fun `Given page loaded when settings change then ApplyZoom action is emitted without page finish`() = runTest {
            every { urlManager.serverUrlFlow(any(), any()) } returns flowOf(
                UrlLoadResult.Success(url = testUrlWithAuth, serverId = serverId),
            )

            val (viewModel, triggerPageFinished) = createViewModelWithPageFinishedCapture()

            viewModel.webViewActions.test {
                triggerPageFinished()
                awaitItem() // consume initial emission

                zoomSettingsFlow.value = ZoomSettings(zoomLevel = 150, pinchToZoomEnabled = true)

                val action = assertInstanceOf(WebViewAction.ApplyZoom::class.java, awaitItem())
                assertEquals(150, action.zoomLevel)
                assertEquals(true, action.pinchToZoomEnabled)
                cancelAndIgnoreRemainingEvents()
            }
        }

        @Test
        fun `Given page finishes again then observer restarts with fresh values`() = runTest {
            every { urlManager.serverUrlFlow(any(), any()) } returns flowOf(
                UrlLoadResult.Success(url = testUrlWithAuth, serverId = serverId),
            )
            zoomSettingsFlow.value = ZoomSettings(zoomLevel = 100, pinchToZoomEnabled = false)

            val (viewModel, triggerPageFinished) = createViewModelWithPageFinishedCapture()

            viewModel.webViewActions.test {
                triggerPageFinished()
                val first = assertInstanceOf(WebViewAction.ApplyZoom::class.java, awaitItem())
                assertEquals(100, first.zoomLevel)

                // Settings changed between page loads
                zoomSettingsFlow.value = ZoomSettings(zoomLevel = 200, pinchToZoomEnabled = true)

                triggerPageFinished()
                val second = assertInstanceOf(WebViewAction.ApplyZoom::class.java, awaitItem())
                assertEquals(200, second.zoomLevel)
                assertEquals(true, second.pinchToZoomEnabled)

                cancelAndIgnoreRemainingEvents()
            }
        }
    }

    @Nested
    inner class HttpAuth {

        private val authenticationDao: AuthenticationDao = mockk(relaxed = true)
        private val dialogManager = FrontendDialogManager(mockk(relaxed = true))
        private val httpAuthHandler = FrontendHttpAuthHandler(
            authenticationDao = authenticationDao,
            clock = FakeClock(),
            dialogManager = dialogManager,
        )

        private suspend fun createViewModelWithAuthCapture(): Pair<FrontendViewModel, (HttpAuthHandler, String, String, String) -> Unit> {
            var capturedCallback: ((HttpAuthHandler, String, String, String) -> Unit)? = null
            coEvery {
                webViewClientFactory.create(
                    currentUrlFlow = any(),
                    onFrontendError = any(),
                    onCrash = any(),
                    onUrlIntercepted = any(),
                    onPageFinished = any(),
                    onPageStarted = any(),
                    onReceivedHttpAuthRequest = any(),
                    onCanGoBackChanged = any(),
                    onSubresourceSslError = any(),
                )
            } answers {
                capturedCallback = arg(5)
                mockk(relaxed = true)
            }

            val viewModel = createViewModel(httpAuthHandler = httpAuthHandler, dialogManager = dialogManager)
            viewModel.getWebViewClient()
            val callback = capturedCallback
            assertNotNull(callback)
            return viewModel to callback
        }

        @Test
        fun `Given stored credentials when auth requested then auto-proceeds without dialog`() = runTest {
            val messageFlow = MutableSharedFlow<FrontendHandlerEvent>()
            every { frontendBusObserver.messageResults() } returns messageFlow
            every { urlManager.serverUrlFlow(any(), any()) } returns flowOf(
                UrlLoadResult.Success(url = testUrlWithAuth, serverId = serverId),
            )
            coEvery { authenticationDao.get(any()) } returns Authentication("key", "user", "pass")

            val (viewModel, triggerAuth) = createViewModelWithAuthCapture()
            advanceTimeBy(CONNECTION_TIMEOUT - 1.seconds)

            // Transition to Content
            messageFlow.emit(FrontendHandlerEvent.Connected)
            advanceUntilIdle()

            val handler = mockk<HttpAuthHandler>(relaxed = true)
            triggerAuth(handler, "example.com", "https://example.com/", "realm")
            advanceUntilIdle()

            verify { handler.proceed("user", "pass") }
            assertEquals(null, viewModel.pendingDialog.value)
        }

        @Test
        fun `Given no stored credentials when auth requested then dialog is shown`() = runTest {
            val messageFlow = MutableSharedFlow<FrontendHandlerEvent>()
            every { frontendBusObserver.messageResults() } returns messageFlow
            every { urlManager.serverUrlFlow(any(), any()) } returns flowOf(
                UrlLoadResult.Success(url = testUrlWithAuth, serverId = serverId),
            )
            coEvery { authenticationDao.get(any()) } returns null

            val (viewModel, triggerAuth) = createViewModelWithAuthCapture()
            advanceTimeBy(CONNECTION_TIMEOUT - 1.seconds)

            messageFlow.emit(FrontendHandlerEvent.Connected)
            advanceUntilIdle()

            triggerAuth(mockk(relaxed = true), "example.com", "https://example.com/", "realm")
            advanceUntilIdle()

            assertInstanceOf(FrontendDialog.HttpAuth::class.java, viewModel.pendingDialog.value)
        }

        @Test
        fun `Given auth dialog shown when cancel then snackbar event sent`() = runTest {
            val messageFlow = MutableSharedFlow<FrontendHandlerEvent>()
            every { frontendBusObserver.messageResults() } returns messageFlow
            every { urlManager.serverUrlFlow(any(), any()) } returns flowOf(
                UrlLoadResult.Success(url = testUrlWithAuth, serverId = serverId),
            )
            coEvery { authenticationDao.get(any()) } returns null

            val (viewModel, triggerAuth) = createViewModelWithAuthCapture()
            advanceTimeBy(CONNECTION_TIMEOUT - 1.seconds)

            messageFlow.emit(FrontendHandlerEvent.Connected)
            advanceUntilIdle()

            val handler = mockk<HttpAuthHandler>(relaxed = true)
            triggerAuth(handler, "example.com", "https://example.com/", "realm")
            advanceUntilIdle()

            viewModel.events.test {
                val dialog = assertInstanceOf(FrontendDialog.HttpAuth::class.java, viewModel.pendingDialog.value)
                dialog.onCancel()
                advanceUntilIdle()

                verify { handler.cancel() }
                assertInstanceOf(FrontendEvent.ShowSnackbar::class.java, awaitItem())
                cancelAndIgnoreRemainingEvents()
            }
        }
    }

    @Nested
    inner class SubresourceSslError {

        private suspend fun createViewModelWithSubresourceSslErrorCapture(): Pair<FrontendViewModel, (String?) -> Unit> {
            var capturedCallback: ((String?) -> Unit)? = null
            coEvery {
                webViewClientFactory.create(
                    currentUrlFlow = any(),
                    onFrontendError = any(),
                    onCrash = any(),
                    onUrlIntercepted = any(),
                    onPageFinished = any(),
                    onPageStarted = any(),
                    onReceivedHttpAuthRequest = any(),
                    onCanGoBackChanged = any(),
                    onSubresourceSslError = any(),
                )
            } answers {
                // onSubresourceSslError is at parameter index 7 in HAWebViewClientFactory.create
                capturedCallback = arg(7)
                mockk(relaxed = true)
            }

            val viewModel = createViewModel()
            viewModel.getWebViewClient()
            val callback = capturedCallback
            assertNotNull(callback)
            return viewModel to callback
        }

        @Test
        fun `Given SSL error on a subresource when reported then snackbar names its host`() = runTest {
            val (viewModel, reportSslError) = createViewModelWithSubresourceSslErrorCapture()

            viewModel.events.test {
                reportSslError("https://analytics.example.com/beacon.min.js")
                advanceUntilIdle()

                assertEquals(
                    FrontendEvent.ShowSnackbar(
                        commonR.string.error_ssl_subresource_host,
                        formatArgs = listOf("analytics.example.com"),
                    ),
                    awaitItem(),
                )
                cancelAndIgnoreRemainingEvents()
            }
        }

        @Test
        fun `Given SSL error on a subresource without parsable url when reported then snackbar is generic`() = runTest {
            val (viewModel, reportSslError) = createViewModelWithSubresourceSslErrorCapture()

            viewModel.events.test {
                reportSslError(null)
                advanceUntilIdle()

                assertEquals(FrontendEvent.ShowSnackbar(commonR.string.error_ssl_subresource), awaitItem())
                cancelAndIgnoreRemainingEvents()
            }
        }
    }

    @Nested
    inner class BackNavigation {

        private suspend fun createViewModelWithCanGoBackCapture(): Pair<FrontendViewModel, (Boolean) -> Unit> {
            var capturedCanGoBackChanged: ((Boolean) -> Unit)? = null
            coEvery {
                webViewClientFactory.create(
                    currentUrlFlow = any(),
                    onFrontendError = any(),
                    onCrash = any(),
                    onUrlIntercepted = any(),
                    onPageFinished = any(),
                    onPageStarted = any(),
                    onReceivedHttpAuthRequest = any(),
                    onCanGoBackChanged = any(),
                    onSubresourceSslError = any(),
                )
            } answers {
                // onCanGoBackChanged is at parameter index 6 in HAWebViewClientFactory.create
                capturedCanGoBackChanged = arg(6)
                mockk(relaxed = true)
            }

            val viewModel = createViewModel()
            viewModel.getWebViewClient()
            return viewModel to {
                val callback = capturedCanGoBackChanged
                assertNotNull(callback)
                callback.invoke(it)
            }
        }

        /** Reads the back-navigation flag from the current state (only the dashboard carries it). */
        private fun FrontendViewModel.canGoBack(): Boolean = (viewState.value as? FrontendViewState.Content)?.canGoBack == true

        @Test
        fun `Given Content state when WebView reports back availability then canGoBack reflects it`() = runTest {
            val messageFlow = MutableSharedFlow<FrontendHandlerEvent>()
            every { frontendBusObserver.messageResults() } returns messageFlow
            every { urlManager.serverUrlFlow(any(), any()) } returns flowOf(
                UrlLoadResult.Success(url = testUrlWithAuth, serverId = serverId),
            )

            val (viewModel, reportCanGoBack) = createViewModelWithCanGoBackCapture()
            advanceTimeBy(CONNECTION_TIMEOUT - 1.seconds)
            messageFlow.emit(FrontendHandlerEvent.Connected)
            advanceUntilIdle()

            assertFalse(viewModel.canGoBack())

            reportCanGoBack(true)
            assertTrue(viewModel.canGoBack())

            reportCanGoBack(false)
            assertFalse(viewModel.canGoBack())
        }

        @Test
        fun `Given WebView covered by an overlay when it can go back then canGoBack is false`() = runTest {
            val messageFlow = MutableSharedFlow<FrontendHandlerEvent>()
            every { frontendBusObserver.messageResults() } returns messageFlow
            every { urlManager.serverUrlFlow(any(), any()) } returns flowOf(
                UrlLoadResult.Success(url = testUrlWithAuth, serverId = serverId),
            )

            val (viewModel, reportCanGoBack) = createViewModelWithCanGoBackCapture()
            advanceTimeBy(CONNECTION_TIMEOUT - 1.seconds)
            messageFlow.emit(FrontendHandlerEvent.Connected)
            advanceUntilIdle()
            reportCanGoBack(true)
            assertTrue(viewModel.canGoBack())

            // An overlay (here the unrecoverable error screen) now covers the WebView: back must not
            // drive the hidden WebView's history.
            viewModel.onWebViewCreationFailed(RuntimeException("WebView unavailable"))
            advanceUntilIdle()

            assertFalse(viewModel.canGoBack())
        }

        @Test
        fun `Given the frontend connects when content is shown then webViewActions emits ClearHistory`() = runTest {
            val messageFlow = MutableSharedFlow<FrontendHandlerEvent>()
            every { frontendBusObserver.messageResults() } returns messageFlow
            every { urlManager.serverUrlFlow(any(), any()) } returns flowOf(
                UrlLoadResult.Success(url = testUrlWithAuth, serverId = serverId),
            )

            val (viewModel, _) = createViewModelWithCanGoBackCapture()

            viewModel.webViewActions.test {
                advanceTimeBy(CONNECTION_TIMEOUT - 1.seconds)
                // Connecting makes the dashboard the current page; clearing history drops the
                // intermediate about:blank placeholder so it is not a reachable back entry.
                messageFlow.emit(FrontendHandlerEvent.Connected)
                advanceUntilIdle()

                assertInstanceOf(WebViewAction.ClearHistory::class.java, awaitItem())
                cancelAndIgnoreRemainingEvents()
            }
        }

        @Test
        fun `Given a connected server with back history when switching servers then history is cleared and canGoBack is false`() = runTest {
            val messageFlow = MutableSharedFlow<FrontendHandlerEvent>()
            every { frontendBusObserver.messageResults() } returns messageFlow
            every { urlManager.serverUrlFlow(1, any()) } returns flowOf(
                UrlLoadResult.Success(url = "https://server1.com?external_auth=1", serverId = 1),
            )
            every { urlManager.serverUrlFlow(2, any()) } returns flowOf(
                UrlLoadResult.Success(url = "https://server2.com?external_auth=1", serverId = 2),
            )

            val (viewModel, reportCanGoBack) = createViewModelWithCanGoBackCapture()

            // Connect to server 1 and let it accrue in-dashboard back history.
            advanceTimeBy(CONNECTION_TIMEOUT - 1.seconds)
            messageFlow.emit(FrontendHandlerEvent.Connected)
            advanceUntilIdle()
            reportCanGoBack(true)
            assertTrue(viewModel.canGoBack())

            viewModel.webViewActions.test {
                viewModel.switchServer(2)
                advanceTimeBy(CONNECTION_TIMEOUT - 1.seconds)
                messageFlow.emit(FrontendHandlerEvent.Connected)
                advanceUntilIdle()

                // The new server's history is cleared so back cannot return to the previous server.
                assertInstanceOf(WebViewAction.ClearHistory::class.java, awaitItem())
                cancelAndIgnoreRemainingEvents()
            }

            assertEquals(2, viewModel.viewState.value.serverId)
            assertFalse(viewModel.canGoBack())
        }
    }

    @Nested
    inner class SystemBarTheming {

        private fun connectedMessageFlow(): MutableSharedFlow<FrontendHandlerEvent> {
            val messageFlow = MutableSharedFlow<FrontendHandlerEvent>()
            every { frontendBusObserver.messageResults() } returns messageFlow
            every { urlManager.serverUrlFlow(any(), any()) } returns flowOf(
                UrlLoadResult.Success(url = testUrlWithAuth, serverId = serverId),
            )
            return messageFlow
        }

        /**
         * Consumes the actions emitted while connecting (the history reset and the theme color read),
         * completing the [WebViewAction.ReadThemeColors] with [themeColors] so the ViewModel applies
         * them, and returns once the resulting state update has been processed.
         */
        private suspend fun ReceiveTurbine<WebViewAction>.completeConnect(
            scope: TestScope,
            themeColors: WebViewAction.ReadThemeColors.Companion.ThemeColors?,
        ) {
            assertInstanceOf(WebViewAction.ClearHistory::class.java, awaitItem())
            val readThemeColors = assertInstanceOf(WebViewAction.ReadThemeColors::class.java, awaitItem())
            readThemeColors.result.complete(themeColors)
            scope.advanceUntilIdle()
        }

        @Test
        fun `Given the frontend returns theme colors when connected then content colors are applied`() = runTest {
            val statusBarColor = Color(0xFF123456)
            val backgroundColor = Color(0xFF654321)
            val messageFlow = connectedMessageFlow()
            val viewModel = createViewModel()

            viewModel.webViewActions.test {
                advanceTimeBy(CONNECTION_TIMEOUT - 1.seconds)
                messageFlow.emit(FrontendHandlerEvent.Connected)
                advanceUntilIdle()

                completeConnect(this@runTest, WebViewAction.ReadThemeColors.Companion.ThemeColors(statusBarColor, backgroundColor))
                cancelAndIgnoreRemainingEvents()
            }

            val state = assertInstanceOf(FrontendViewState.Content::class.java, viewModel.viewState.value)
            assertEquals(statusBarColor, state.statusBarColor)
            assertEquals(backgroundColor, state.backgroundColor)
        }

        @Test
        fun `Given a theme update then the frontend theme colors are re-read`() = runTest {
            val messageFlow = connectedMessageFlow()
            val viewModel = createViewModel()

            viewModel.webViewActions.test {
                advanceTimeBy(CONNECTION_TIMEOUT - 1.seconds)
                messageFlow.emit(FrontendHandlerEvent.Connected)
                advanceUntilIdle()
                completeConnect(this@runTest, themeColors = null)

                messageFlow.emit(FrontendHandlerEvent.ThemeUpdated)
                advanceUntilIdle()

                assertInstanceOf(WebViewAction.ReadThemeColors::class.java, awaitItem())
                cancelAndIgnoreRemainingEvents()
            }
        }

        @Test
        fun `Given the frontend colors cannot be read when connected then content colors stay null`() = runTest {
            val messageFlow = connectedMessageFlow()
            val viewModel = createViewModel()

            viewModel.webViewActions.test {
                advanceTimeBy(CONNECTION_TIMEOUT - 1.seconds)
                messageFlow.emit(FrontendHandlerEvent.Connected)
                advanceUntilIdle()

                completeConnect(this@runTest, themeColors = null)
                cancelAndIgnoreRemainingEvents()
            }

            val state = assertInstanceOf(FrontendViewState.Content::class.java, viewModel.viewState.value)
            assertNull(state.statusBarColor)
            assertNull(state.backgroundColor)
        }

        @Test
        fun `Given a server supporting edge-to-edge when connected then content handles insets`() = runTest {
            val messageFlow = connectedMessageFlow()
            coEvery { serverManager.getServer(serverId) } returns mockServer(
                url = "https://example.com",
                name = "test",
                haVersion = HomeAssistantVersion(2026, 6, 0),
                serverId = serverId,
            )
            val viewModel = createViewModel()

            viewModel.webViewActions.test {
                advanceTimeBy(CONNECTION_TIMEOUT - 1.seconds)
                messageFlow.emit(FrontendHandlerEvent.Connected)
                advanceUntilIdle()

                completeConnect(this@runTest, themeColors = null)
                cancelAndIgnoreRemainingEvents()
            }

            val state = assertInstanceOf(FrontendViewState.Content::class.java, viewModel.viewState.value)
            assertTrue(state.serverHandleInsets)
        }

        @Test
        fun `Given a server without edge-to-edge support when connected then content does not handle insets`() = runTest {
            val messageFlow = connectedMessageFlow()
            coEvery { serverManager.getServer(serverId) } returns mockServer(
                url = "https://example.com",
                name = "test",
                haVersion = HomeAssistantVersion(2025, 1, 1),
                serverId = serverId,
            )
            val viewModel = createViewModel()

            viewModel.webViewActions.test {
                advanceTimeBy(CONNECTION_TIMEOUT - 1.seconds)
                messageFlow.emit(FrontendHandlerEvent.Connected)
                advanceUntilIdle()

                completeConnect(this@runTest, themeColors = null)
                cancelAndIgnoreRemainingEvents()
            }

            val state = assertInstanceOf(FrontendViewState.Content::class.java, viewModel.viewState.value)
            assertFalse(state.serverHandleInsets)
        }

        @Test
        fun `Given a server supporting top insets when connected then content handles top insets`() = runTest {
            val messageFlow = connectedMessageFlow()
            coEvery { serverManager.getServer(serverId) } returns mockServer(
                url = "https://example.com",
                name = "test",
                haVersion = HomeAssistantVersion(year = 2026, month = 10, release = 0),
                serverId = serverId,
            )
            val viewModel = createViewModel()

            viewModel.webViewActions.test {
                advanceTimeBy(CONNECTION_TIMEOUT - 1.seconds)
                messageFlow.emit(FrontendHandlerEvent.Connected)
                advanceUntilIdle()

                completeConnect(this@runTest, themeColors = null)
                cancelAndIgnoreRemainingEvents()
            }

            val state = assertInstanceOf(FrontendViewState.Content::class.java, viewModel.viewState.value)
            assertTrue(state.serverHandleTopInsets)
        }

        @Test
        fun `Given a server without top insets support when connected then content does not handle top insets`() = runTest {
            val messageFlow = connectedMessageFlow()
            coEvery { serverManager.getServer(serverId) } returns mockServer(
                url = "https://example.com",
                name = "test",
                haVersion = HomeAssistantVersion(year = 2026, month = 9, release = 0),
                serverId = serverId,
            )
            val viewModel = createViewModel()

            viewModel.webViewActions.test {
                advanceTimeBy(CONNECTION_TIMEOUT - 1.seconds)
                messageFlow.emit(FrontendHandlerEvent.Connected)
                advanceUntilIdle()

                completeConnect(this@runTest, themeColors = null)
                cancelAndIgnoreRemainingEvents()
            }

            val state = assertInstanceOf(FrontendViewState.Content::class.java, viewModel.viewState.value)
            assertFalse(state.serverHandleTopInsets)
        }

        @Test
        fun `Given a server handling insets when safe area insets change then they are applied to the frontend`() = runTest {
            val messageFlow = connectedMessageFlow()
            coEvery { serverManager.getServer(serverId) } returns mockServer(
                url = "https://example.com",
                name = "test",
                haVersion = HomeAssistantVersion(2026, 2, 0),
                serverId = serverId,
            )
            val viewModel = createViewModel()
            val insets = SafeAreaInsets(top = 10f, bottom = 20f, left = 5f, right = 8f)

            viewModel.webViewActions.test {
                advanceTimeBy(CONNECTION_TIMEOUT - 1.seconds)
                messageFlow.emit(FrontendHandlerEvent.Connected)
                advanceUntilIdle()
                completeConnect(this@runTest, themeColors = null)

                viewModel.onSafeAreaInsetsChanged(insets)
                advanceUntilIdle()

                val action = assertInstanceOf(WebViewAction.ApplySafeAreaInsets::class.java, awaitItem())
                assertEquals(insets, action.insets)
                cancelAndIgnoreRemainingEvents()
            }
        }

        @Test
        fun `Given a server not handling insets when safe area insets change then nothing is applied`() = runTest {
            val messageFlow = connectedMessageFlow()
            coEvery { serverManager.getServer(serverId) } returns mockServer(
                url = "https://example.com",
                name = "test",
                haVersion = HomeAssistantVersion(2025, 1, 1),
                serverId = serverId,
            )
            val viewModel = createViewModel()

            viewModel.webViewActions.test {
                advanceTimeBy(CONNECTION_TIMEOUT - 1.seconds)
                messageFlow.emit(FrontendHandlerEvent.Connected)
                advanceUntilIdle()
                completeConnect(this@runTest, themeColors = null)

                viewModel.onSafeAreaInsetsChanged(SafeAreaInsets(top = 10f, bottom = 20f, left = 5f, right = 8f))
                advanceUntilIdle()

                expectNoEvents()
                cancelAndIgnoreRemainingEvents()
            }
        }
    }

    @Nested
    inner class JsConfirm {

        private fun captureJsConfirmCallback(): Pair<FrontendViewModel, (String, JsResult) -> Boolean> {
            val viewModel = createViewModel()
            val client = viewModel.createWebChromeClient(onShowCustomView = {}, onHideCustomView = {})
            val callback: (String, JsResult) -> Boolean = { message, result ->
                // view and url are unused by HAWebChromeClient when message and result are non-null
                client.onJsConfirm(null, null, message, result)
            }
            return viewModel to callback
        }

        @Test
        fun `Given JS confirm received then dialog is exposed via pendingDialog`() = runTest {
            every { urlManager.serverUrlFlow(any(), any()) } returns flowOf(
                UrlLoadResult.Success(url = testUrlWithAuth, serverId = serverId),
            )

            val (viewModel, triggerJsConfirm) = captureJsConfirmCallback()
            advanceUntilIdle()

            triggerJsConfirm("Are you sure?", mockk(relaxed = true))
            advanceUntilIdle()

            val dialog = assertInstanceOf(FrontendDialog.Confirm::class.java, viewModel.pendingDialog.value)
            assertEquals("Are you sure?", dialog.message)
        }

        @Test
        fun `Given dialog confirmed then JsResult is confirmed and slot clears`() = runTest {
            every { urlManager.serverUrlFlow(any(), any()) } returns flowOf(
                UrlLoadResult.Success(url = testUrlWithAuth, serverId = serverId),
            )

            val (viewModel, triggerJsConfirm) = captureJsConfirmCallback()
            advanceUntilIdle()
            val jsResult: JsResult = mockk(relaxed = true)

            triggerJsConfirm("Are you sure?", jsResult)
            advanceUntilIdle()
            assertInstanceOf(FrontendDialog.Confirm::class.java, viewModel.pendingDialog.value).onConfirm()
            advanceUntilIdle()

            verify { jsResult.confirm() }
            assertEquals(null, viewModel.pendingDialog.value)
        }

        @Test
        fun `Given dialog cancelled then JsResult is cancelled and slot clears`() = runTest {
            every { urlManager.serverUrlFlow(any(), any()) } returns flowOf(
                UrlLoadResult.Success(url = testUrlWithAuth, serverId = serverId),
            )

            val (viewModel, triggerJsConfirm) = captureJsConfirmCallback()
            advanceUntilIdle()
            val jsResult: JsResult = mockk(relaxed = true)

            triggerJsConfirm("Are you sure?", jsResult)
            advanceUntilIdle()
            assertInstanceOf(FrontendDialog.Confirm::class.java, viewModel.pendingDialog.value).onCancel()
            advanceUntilIdle()

            verify { jsResult.cancel() }
            assertEquals(null, viewModel.pendingDialog.value)
        }

        @Test
        fun `Given a dialog already shown when second JS confirm arrives then it queues until first is resolved`() = runTest {
            every { urlManager.serverUrlFlow(any(), any()) } returns flowOf(
                UrlLoadResult.Success(url = testUrlWithAuth, serverId = serverId),
            )

            val (viewModel, triggerJsConfirm) = captureJsConfirmCallback()
            advanceUntilIdle()
            val firstResult: JsResult = mockk(relaxed = true)
            val secondResult: JsResult = mockk(relaxed = true)

            triggerJsConfirm("first", firstResult)
            advanceUntilIdle()
            triggerJsConfirm("second", secondResult)
            advanceUntilIdle()

            // Slot is still holding the first dialog; the second has not overwritten it.
            val firstMessage = assertInstanceOf(FrontendDialog.Confirm::class.java, viewModel.pendingDialog.value).message
            assertEquals("first", firstMessage)

            assertInstanceOf(FrontendDialog.Confirm::class.java, viewModel.pendingDialog.value).onConfirm()
            advanceUntilIdle()
            verify { firstResult.confirm() }

            val secondMessage = assertInstanceOf(FrontendDialog.Confirm::class.java, viewModel.pendingDialog.value).message
            assertEquals("second", secondMessage)
            verify(exactly = 0) { secondResult.confirm() }
            verify(exactly = 0) { secondResult.cancel() }
        }
    }

    @Nested
    inner class FileChooser {

        @Test
        fun `Given file chooser triggered then pendingFileChooser exposes the params`() = runTest {
            every { urlManager.serverUrlFlow(any(), any()) } returns flowOf(
                UrlLoadResult.Success(url = testUrlWithAuth, serverId = serverId),
            )

            val viewModel = createViewModel(
                fileChooserHandler = FrontendFileChooserHandler(
                    cameraCaptureRepository = mockk(relaxed = true),
                    permissionManager = permissionManager,
                    backgroundDispatcher = StandardTestDispatcher(testScheduler),
                ),
            )

            val filePathCallback = mockk<ValueCallback<Array<Uri>>>(relaxed = true)
            val fileChooserParams = mockk<WebChromeClient.FileChooserParams>(relaxed = true)

            val client = viewModel.createWebChromeClient(onShowCustomView = {}, onHideCustomView = {})

            val handled = client.onShowFileChooser(
                mockk(relaxed = true),
                filePathCallback,
                fileChooserParams,
            )
            advanceUntilIdle()

            assertTrue(handled)
            val pending = viewModel.pendingFileChooser.value
            assertNotNull(pending)
            assertTrue(pending.input.params === fileChooserParams)
        }

        @Test
        fun `Given pending file chooser when result delivered then filePathCallback receives uris and slot clears`() = runTest {
            every { urlManager.serverUrlFlow(any(), any()) } returns flowOf(
                UrlLoadResult.Success(url = testUrlWithAuth, serverId = serverId),
            )

            val viewModel = createViewModel(
                fileChooserHandler = FrontendFileChooserHandler(
                    cameraCaptureRepository = mockk(relaxed = true),
                    permissionManager = permissionManager,
                    backgroundDispatcher = StandardTestDispatcher(testScheduler),
                ),
            )
            val filePathCallback = mockk<ValueCallback<Array<Uri>>>(relaxed = true)

            val client = viewModel.createWebChromeClient(onShowCustomView = {}, onHideCustomView = {})

            client.onShowFileChooser(
                mockk(relaxed = true),
                filePathCallback,
                mockk(relaxed = true),
            )
            advanceUntilIdle()

            val pending = viewModel.pendingFileChooser.value
            assertNotNull(pending)

            val uris = arrayOf(mockk<Uri>())
            pending.onResult(FileChooserResult.Selected(uris.toList()))
            advanceUntilIdle()

            verify { filePathCallback.onReceiveValue(uris) }
            assertNull(viewModel.pendingFileChooser.value)
        }

        @Test
        fun `Given pending file chooser when user cancels then filePathCallback receives null and slot clears`() = runTest {
            every { urlManager.serverUrlFlow(any(), any()) } returns flowOf(
                UrlLoadResult.Success(url = testUrlWithAuth, serverId = serverId),
            )

            val viewModel = createViewModel(
                fileChooserHandler = FrontendFileChooserHandler(
                    cameraCaptureRepository = mockk(relaxed = true),
                    permissionManager = permissionManager,
                    backgroundDispatcher = StandardTestDispatcher(testScheduler),
                ),
            )
            val filePathCallback = mockk<ValueCallback<Array<Uri>>>(relaxed = true)

            val client = viewModel.createWebChromeClient(onShowCustomView = {}, onHideCustomView = {})

            client.onShowFileChooser(
                mockk(relaxed = true),
                filePathCallback,
                mockk(relaxed = true),
            )
            advanceUntilIdle()
            val request = viewModel.pendingFileChooser.value
            assertNotNull(request)
            request.onResult(FileChooserResult.Cancelled)
            advanceUntilIdle()

            verify { filePathCallback.onReceiveValue(null) }
            assertNull(viewModel.pendingFileChooser.value)
        }
    }

    @Nested
    inner class ConnectionTimeout {

        @Test
        fun `Given loading state when connection times out then error state with timeout error`() = runTest {
            every { urlManager.serverUrlFlow(any(), any()) } returns flowOf(
                UrlLoadResult.Success(url = testUrlWithAuth, serverId = serverId),
            )

            val viewModel = createViewModel()

            // Verify loading state before timeout
            advanceTimeBy(CONNECTION_TIMEOUT - 1.seconds)
            assertInstanceOf(FrontendViewState.Loading::class.java, viewModel.viewState.value)

            // Advance past timeout
            advanceTimeBy(2.seconds)

            val state = assertInstanceOf(FrontendViewState.Error::class.java, viewModel.viewState.value)
            assertInstanceOf(FrontendConnectionError.ExternalBusTimeout::class.java, state.error)
        }

        @Test
        fun `Given loading state when connected before timeout then no timeout error`() = runTest {
            val messageFlow = MutableSharedFlow<FrontendHandlerEvent>()
            every { frontendBusObserver.messageResults() } returns messageFlow
            every { urlManager.serverUrlFlow(any(), any()) } returns flowOf(
                UrlLoadResult.Success(url = testUrlWithAuth, serverId = serverId),
            )

            val viewModel = createViewModel()
            advanceTimeBy(CONNECTION_TIMEOUT - 5.seconds)

            // Verify loading state
            assertInstanceOf(FrontendViewState.Loading::class.java, viewModel.viewState.value)

            // Connect before timeout
            messageFlow.emit(FrontendHandlerEvent.Connected)
            advanceUntilIdle()

            // Verify content state
            assertInstanceOf(FrontendViewState.Content::class.java, viewModel.viewState.value)

            // Advance past when timeout would have fired
            advanceTimeBy(10.seconds)

            // Should still be content state, not error
            assertInstanceOf(FrontendViewState.Content::class.java, viewModel.viewState.value)
        }

        @Test
        fun `Given loading state when screen is stopped then timeout does not fire while stopped`() = runTest {
            every { urlManager.serverUrlFlow(any(), any()) } returns flowOf(
                UrlLoadResult.Success(url = testUrlWithAuth, serverId = serverId),
            )

            val viewModel = createViewModel()
            advanceTimeBy(1.seconds)
            assertInstanceOf(FrontendViewState.Loading::class.java, viewModel.viewState.value)

            // The WebView is frozen while the screen is stopped, so the countdown must not run
            viewModel.onScreenStartedChanged(false)
            advanceTimeBy(CONNECTION_TIMEOUT * 2)

            assertInstanceOf(FrontendViewState.Loading::class.java, viewModel.viewState.value)
        }

        @Test
        fun `Given screen stopped while loading when screen starts again then timeout restarts from zero`() = runTest {
            every { urlManager.serverUrlFlow(any(), any()) } returns flowOf(
                UrlLoadResult.Success(url = testUrlWithAuth, serverId = serverId),
            )

            val viewModel = createViewModel()
            advanceTimeBy(CONNECTION_TIMEOUT - 1.seconds)
            viewModel.onScreenStartedChanged(false)
            advanceTimeBy(CONNECTION_TIMEOUT)
            viewModel.onScreenStartedChanged(true)

            // The countdown restarted on start: just before a full timeout it is still loading
            advanceTimeBy(CONNECTION_TIMEOUT - 1.seconds)
            assertInstanceOf(FrontendViewState.Loading::class.java, viewModel.viewState.value)

            advanceTimeBy(2.seconds)
            val state = assertInstanceOf(FrontendViewState.Error::class.java, viewModel.viewState.value)
            assertEquals(FrontendConnectionError.ExternalBusTimeout, state.error)
        }

        @Test
        fun `Given a retry that times out when the user waits then the same load request continues`() = runTest {
            every { urlManager.serverUrlFlow(any(), any()) } returns flowOf(
                UrlLoadResult.Success(url = testUrlWithAuth, serverId = serverId),
            )
            val viewModel = createViewModel()
            runCurrent()
            val first = viewModel.viewState.value
            viewModel.onRetry()
            runCurrent()
            val retry = assertInstanceOf(FrontendViewState.Loading::class.java, viewModel.viewState.value)
            assertNotEquals(first.loadRequest, retry.loadRequest)
            advanceTimeBy(CONNECTION_TIMEOUT + 1.seconds)
            val error = assertInstanceOf(FrontendViewState.Error::class.java, viewModel.viewState.value)
            assertEquals(FrontendConnectionError.ExternalBusTimeout, error.error)

            viewModel.onErrorAction(ErrorActionIntent.Wait)

            assertEquals(retry, viewModel.viewState.value)
        }

        @Test
        fun `Given external bus timeout error when frontend connects then state recovers to Content`() = runTest {
            val messageFlow = MutableSharedFlow<FrontendHandlerEvent>()
            every { frontendBusObserver.messageResults() } returns messageFlow
            every { urlManager.serverUrlFlow(any(), any()) } returns flowOf(
                UrlLoadResult.Success(url = testUrlWithAuth, serverId = serverId),
            )

            val viewModel = createViewModel()
            advanceTimeBy(CONNECTION_TIMEOUT + 1.seconds)
            val errorState = assertInstanceOf(FrontendViewState.Error::class.java, viewModel.viewState.value)
            assertEquals(FrontendConnectionError.ExternalBusTimeout, errorState.error)

            // The WebView keeps loading under the error overlay and completes the handshake
            messageFlow.emit(FrontendHandlerEvent.Connected)
            advanceUntilIdle()

            val state = assertInstanceOf(FrontendViewState.Content::class.java, viewModel.viewState.value)
            assertEquals(testUrlWithAuth, state.url)
        }

        @Test
        fun `Given a non-timeout error when frontend connects then error state is kept`() = runTest {
            val messageFlow = MutableSharedFlow<FrontendHandlerEvent>()
            every { frontendBusObserver.messageResults() } returns messageFlow
            every { urlManager.serverUrlFlow(any(), any()) } returns flowOf(
                UrlLoadResult.ServerNotFound(serverId),
            )

            val viewModel = createViewModel()
            advanceUntilIdle()
            assertInstanceOf(FrontendViewState.Error::class.java, viewModel.viewState.value)

            messageFlow.emit(FrontendHandlerEvent.Connected)
            advanceUntilIdle()

            assertInstanceOf(FrontendViewState.Error::class.java, viewModel.viewState.value)
        }

        @Test
        fun `Given a non-timeout error on a deep link when frontend connects then onRetry loads the same target`() = runTest {
            val target = FrontendTarget.Path("/dashboard")
            val messageFlow = MutableSharedFlow<FrontendHandlerEvent>()
            every { frontendBusObserver.messageResults() } returns messageFlow
            every { urlManager.serverUrlFlow(serverId, target) } returns flowOf(
                UrlLoadResult.PanelsUnavailable(
                    url = "https://example.com/",
                    targetUrl = "https://example.com/dashboard",
                    serverId = serverId,
                ),
            )

            val viewModel = createViewModel(path = "/dashboard")
            advanceUntilIdle()
            assertInstanceOf(FrontendViewState.Error::class.java, viewModel.viewState.value)

            messageFlow.emit(FrontendHandlerEvent.Connected)
            advanceUntilIdle()
            viewModel.onRetry()
            advanceUntilIdle()

            verify(exactly = 2) { urlManager.serverUrlFlow(serverId, target) }
            verify(exactly = 0) { urlManager.serverUrlFlow(serverId, FrontendTarget.Default) }
        }
    }

    @Nested
    inner class DownloadHandling {

        @Test
        fun `Given download error result when download requested then sends ShowSnackbar UI event`() = runTest {
            every { urlManager.serverUrlFlow(any(), any()) } returns flowOf(
                UrlLoadResult.Success(url = testUrlWithAuth, serverId = serverId),
            )
            coEvery {
                downloadManager.downloadFile(any(), any(), any(), any())
            } returns DownloadResult.Error(messageResId = commonR.string.downloads_failed)

            val viewModel = createViewModel()
            advanceTimeBy(CONNECTION_TIMEOUT - 1.seconds)

            viewModel.events.test {
                viewModel.onDownloadRequested(
                    url = "https://example.com/file.pdf",
                    contentDisposition = "attachment",
                    mimetype = "application/pdf",
                )
                advanceUntilIdle()

                val event = assertInstanceOf(FrontendEvent.ShowSnackbar::class.java, awaitItem())
                assertEquals(commonR.string.downloads_failed, event.messageResId)
                cancelAndIgnoreRemainingEvents()
            }
        }

        @Test
        fun `Given open with system result when download requested then sends OpenExternalLink event`() = runTest {
            val testUri = mockk<Uri> {
                every { this@mockk.toString() } returns "ftp://example.com/file.txt"
            }
            every { urlManager.serverUrlFlow(any(), any()) } returns flowOf(
                UrlLoadResult.Success(url = testUrlWithAuth, serverId = serverId),
            )
            coEvery {
                downloadManager.downloadFile(any(), any(), any(), any())
            } returns DownloadResult.OpenWithSystem(uri = testUri)

            val viewModel = createViewModel()
            advanceTimeBy(CONNECTION_TIMEOUT - 1.seconds)

            viewModel.events.test {
                viewModel.onDownloadRequested(
                    url = "ftp://example.com/file.txt",
                    contentDisposition = "attachment",
                    mimetype = "application/octet-stream",
                )
                advanceUntilIdle()

                val event = assertInstanceOf(FrontendEvent.OpenExternalLink::class.java, awaitItem())
                assertEquals(testUri, event.uri)
                cancelAndIgnoreRemainingEvents()
            }
        }

        @Test
        fun `Given forwarded result when download requested then no UI event sent`() = runTest {
            every { urlManager.serverUrlFlow(any(), any()) } returns flowOf(
                UrlLoadResult.Success(url = testUrlWithAuth, serverId = serverId),
            )
            coEvery {
                downloadManager.downloadFile(any(), any(), any(), any())
            } returns DownloadResult.Forwarded

            val viewModel = createViewModel()
            advanceTimeBy(CONNECTION_TIMEOUT - 1.seconds)

            viewModel.events.test {
                viewModel.onDownloadRequested(
                    url = "https://example.com/file.pdf",
                    contentDisposition = "attachment",
                    mimetype = "application/pdf",
                )
                advanceUntilIdle()

                expectNoEvents()
                cancelAndIgnoreRemainingEvents()
            }
        }

        @Test
        fun `Given download requested when downloadManager called then passes current serverId`() = runTest {
            every { urlManager.serverUrlFlow(any(), any()) } returns flowOf(
                UrlLoadResult.Success(url = testUrlWithAuth, serverId = serverId),
            )
            coEvery {
                downloadManager.downloadFile(any(), any(), any(), any())
            } returns DownloadResult.Forwarded

            val viewModel = createViewModel()
            advanceTimeBy(CONNECTION_TIMEOUT - 1.seconds)

            viewModel.onDownloadRequested(
                url = "https://example.com/file.pdf",
                contentDisposition = "attachment",
                mimetype = "application/pdf",
            )
            advanceUntilIdle()

            coVerify {
                downloadManager.downloadFile(
                    url = "https://example.com/file.pdf",
                    contentDisposition = "attachment",
                    mimetype = "application/pdf",
                    serverId = serverId,
                )
            }
        }

        @Test
        fun `Given storage permission denied when download requested then does not call downloadManager`() = runTest {
            every { urlManager.serverUrlFlow(any(), any()) } returns flowOf(
                UrlLoadResult.Success(url = testUrlWithAuth, serverId = serverId),
            )
            coEvery { permissionManager.checkStoragePermissionForDownload() } returns false

            val viewModel = createViewModel()
            advanceTimeBy(CONNECTION_TIMEOUT - 1.seconds)

            viewModel.onDownloadRequested(
                url = "https://example.com/file.pdf",
                contentDisposition = "attachment",
                mimetype = "application/pdf",
            )
            advanceUntilIdle()

            coVerify(exactly = 0) { downloadManager.downloadFile(any(), any(), any(), any()) }
        }

        @Test
        fun `Given storage permission granted when download requested then proceeds with download`() = runTest {
            every { urlManager.serverUrlFlow(any(), any()) } returns flowOf(
                UrlLoadResult.Success(url = testUrlWithAuth, serverId = serverId),
            )
            coEvery { permissionManager.checkStoragePermissionForDownload() } returns true
            coEvery { downloadManager.downloadFile(any(), any(), any(), any()) } returns DownloadResult.Forwarded

            val viewModel = createViewModel()
            advanceTimeBy(CONNECTION_TIMEOUT - 1.seconds)

            viewModel.onDownloadRequested(
                url = "https://example.com/file.pdf",
                contentDisposition = "attachment",
                mimetype = "application/pdf",
            )
            advanceUntilIdle()

            coVerify {
                downloadManager.downloadFile(
                    url = "https://example.com/file.pdf",
                    contentDisposition = "attachment",
                    mimetype = "application/pdf",
                    serverId = serverId,
                )
            }
        }
    }

    @Nested
    inner class ExoPlayer {

        @Test
        fun `Given fullscreen true when onExoPlayerFullscreenChanged then manager is notified and RequestFullscreen true sent`() = runTest {
            every { urlManager.serverUrlFlow(any(), any()) } returns flowOf(
                UrlLoadResult.Success(url = testUrlWithAuth, serverId = serverId),
            )
            val viewModel = createViewModel()

            viewModel.events.test {
                viewModel.onExoPlayerFullscreenChanged(isFullScreen = true)
                assertEquals(FrontendEvent.RequestFullscreen(fullscreen = true), awaitItem())
                cancelAndIgnoreRemainingEvents()
            }
            verify { exoPlayerManager.onFullscreenChanged(isFullScreen = true) }
        }

        @Test
        fun `Given fullscreen false when onExoPlayerFullscreenChanged then manager is notified and RequestFullscreen false sent`() = runTest {
            every { urlManager.serverUrlFlow(any(), any()) } returns flowOf(
                UrlLoadResult.Success(url = testUrlWithAuth, serverId = serverId),
            )
            val viewModel = createViewModel()

            viewModel.events.test {
                viewModel.onExoPlayerFullscreenChanged(isFullScreen = false)
                assertEquals(FrontendEvent.RequestFullscreen(fullscreen = false), awaitItem())
                cancelAndIgnoreRemainingEvents()
            }
            verify { exoPlayerManager.onFullscreenChanged(isFullScreen = false) }
        }

        @Test
        fun `Given ExoPlayerAction message when handled then manager handle is called`() = runTest {
            val messageFlow = MutableSharedFlow<FrontendHandlerEvent>()
            every { frontendBusObserver.messageResults() } returns messageFlow
            every { urlManager.serverUrlFlow(any(), any()) } returns flowOf(
                UrlLoadResult.Success(url = testUrlWithAuth, serverId = serverId),
            )
            createViewModel()

            val action = FrontendHandlerEvent.ExoPlayerAction.Stop
            messageFlow.emit(action)
            advanceUntilIdle()

            coVerify { exoPlayerManager.handle(action) }
        }

        @Test
        fun `Given player is in fullscreen when player state becomes null then RequestFullscreen false is sent`() = runTest {
            val playerState = MutableStateFlow<ExoPlayerUiState?>(null)
            every { exoPlayerManager.state } returns playerState
            every { urlManager.serverUrlFlow(any(), any()) } returns flowOf(
                UrlLoadResult.Success(url = testUrlWithAuth, serverId = serverId),
            )
            val viewModel = createViewModel()
            advanceUntilIdle()

            viewModel.events.test {
                // Simulate the player entering fullscreen, then being torn down (e.g. via
                // ExoPlayerAction.Stop or a server switch closing the manager).
                playerState.value = ExoPlayerUiState(player = mockk(relaxed = true), isFullScreen = true)
                playerState.value = null

                assertEquals(FrontendEvent.RequestFullscreen(fullscreen = false), awaitItem())
                cancelAndIgnoreRemainingEvents()
            }
        }

        @Test
        fun `Given player never entered fullscreen when player state becomes null then no RequestFullscreen is sent`() = runTest {
            val playerState = MutableStateFlow<ExoPlayerUiState?>(null)
            every { exoPlayerManager.state } returns playerState
            every { urlManager.serverUrlFlow(any(), any()) } returns flowOf(
                UrlLoadResult.Success(url = testUrlWithAuth, serverId = serverId),
            )
            val viewModel = createViewModel()
            advanceUntilIdle()

            viewModel.events.test {
                playerState.value = ExoPlayerUiState(player = mockk<Player>(relaxed = true), isFullScreen = false)
                playerState.value = null
                advanceUntilIdle()

                expectNoEvents()
                cancelAndIgnoreRemainingEvents()
            }
        }

        @Test
        fun `Given Content state when state transitions out of Content then player is closed`() = runTest {
            val messageFlow = MutableSharedFlow<FrontendHandlerEvent>()
            every { frontendBusObserver.messageResults() } returns messageFlow
            every { urlManager.serverUrlFlow(any(), any()) } returns flowOf(
                UrlLoadResult.Success(url = testUrlWithAuth, serverId = serverId),
            )

            every { urlManager.serverUrlFlow(2, any()) } returns flowOf(
                UrlLoadResult.Success(url = "https://example.com/2?external_auth=1", serverId = 2),
            )

            val viewModel = createViewModel()
            advanceTimeBy(CONNECTION_TIMEOUT - 1.seconds)
            messageFlow.emit(FrontendHandlerEvent.Connected)
            advanceUntilIdle()
            assertInstanceOf(FrontendViewState.Content::class.java, viewModel.viewState.value)

            // Reset the recorded calls (without clearing the `state` stub) so we only verify
            // the close() invoked by the transition out of Content.
            clearMocks(exoPlayerManager, answers = false, childMocks = false)

            viewModel.switchServer(serverId = 2)
            advanceUntilIdle()

            verify(atLeast = 1) { exoPlayerManager.close() }
        }

        @Test
        fun `Given ViewModel is cleared when onCleared then manager is closed`() = runTest {
            every { urlManager.serverUrlFlow(any(), any()) } returns flowOf(
                UrlLoadResult.Success(url = testUrlWithAuth, serverId = serverId),
            )
            val viewModel = createViewModel()
            advanceUntilIdle()

            // onCleared is protected on ViewModel; invoke it via reflection to simulate
            // ViewModel lifecycle teardown without pulling in the full ViewModelStore machinery.
            val onCleared = ViewModel::class.java.getDeclaredMethod("onCleared")
            onCleared.isAccessible = true
            onCleared.invoke(viewModel)

            verify { exoPlayerManager.close() }
        }
    }

    @Nested
    inner class CustomView {

        @Test
        fun `Given factory client when onShowCustomView then provided show callback receives the View`() = runTest {
            every { urlManager.serverUrlFlow(any(), any()) } returns flowOf(
                UrlLoadResult.Success(url = testUrlWithAuth, serverId = serverId),
            )
            val viewModel = createViewModel()
            var capturedView: View? = null
            val client = viewModel.createWebChromeClient(
                onShowCustomView = { capturedView = it },
                onHideCustomView = {},
            )
            val customView = mockk<View>(relaxed = true)

            client.onShowCustomView(customView, mockk(relaxed = true))

            assertSame(customView, capturedView)
        }

        @Test
        fun `Given factory client when onHideCustomView then provided hide callback is invoked`() = runTest {
            every { urlManager.serverUrlFlow(any(), any()) } returns flowOf(
                UrlLoadResult.Success(url = testUrlWithAuth, serverId = serverId),
            )
            val viewModel = createViewModel()
            var hideInvoked = false
            val client = viewModel.createWebChromeClient(
                onShowCustomView = {},
                onHideCustomView = { hideInvoked = true },
            )

            client.onHideCustomView()

            assertTrue(hideInvoked)
        }

        @Test
        fun `Given factory client when onShowCustomView then RequestFullscreen true sent`() = runTest {
            every { urlManager.serverUrlFlow(any(), any()) } returns flowOf(
                UrlLoadResult.Success(url = testUrlWithAuth, serverId = serverId),
            )
            val viewModel = createViewModel()
            val client = viewModel.createWebChromeClient(onShowCustomView = {}, onHideCustomView = {})

            viewModel.events.test {
                client.onShowCustomView(mockk<View>(relaxed = true), mockk(relaxed = true))
                assertEquals(FrontendEvent.RequestFullscreen(fullscreen = true), awaitItem())
                cancelAndIgnoreRemainingEvents()
            }
        }

        @Test
        fun `Given factory client when onHideCustomView then RequestFullscreen false sent`() = runTest {
            every { urlManager.serverUrlFlow(any(), any()) } returns flowOf(
                UrlLoadResult.Success(url = testUrlWithAuth, serverId = serverId),
            )
            val viewModel = createViewModel()
            val client = viewModel.createWebChromeClient(onShowCustomView = {}, onHideCustomView = {})

            viewModel.events.test {
                client.onShowCustomView(mockk<View>(relaxed = true), mockk(relaxed = true))
                assertEquals(FrontendEvent.RequestFullscreen(fullscreen = true), awaitItem())
                client.onHideCustomView()
                assertEquals(FrontendEvent.RequestFullscreen(fullscreen = false), awaitItem())
                cancelAndIgnoreRemainingEvents()
            }
        }
    }

    @Nested
    inner class AutoPlayVideoSetting {

        @Test
        fun `Given pref flow emits new value when collected then exposed StateFlow reflects it`() = runTest {
            val viewModel = createViewModel()
            advanceUntilIdle()

            assertEquals(FrontendWebViewSettings(autoPlayVideo = false), viewModel.webViewSettings.value)

            autoPlayVideoFlow.value = true
            advanceUntilIdle()

            assertEquals(FrontendWebViewSettings(autoPlayVideo = true), viewModel.webViewSettings.value)
        }

        @ParameterizedTest
        @ValueSource(booleans = [true, false])
        fun `Given pref flow seeded with value when ViewModel constructed then exposed StateFlow has that value`(
            value: Boolean,
        ) = runTest {
            autoPlayVideoFlow.value = value

            val viewModel = createViewModel()
            advanceUntilIdle()

            assertEquals(FrontendWebViewSettings(autoPlayVideo = value), viewModel.webViewSettings.value)
        }

        @Test
        fun `Given the setting not read yet when created then webViewSettings is null`() = runTest {
            coEvery { prefsRepository.autoPlayVideoFlow() } returns MutableSharedFlow()

            val viewModel = createViewModel()

            assertNull(viewModel.webViewSettings.value)
        }
    }

    @Nested
    inner class ScreenOrientationSetting {

        @Test
        fun `Given pref flow emits new value when collected then exposed StateFlow reflects it`() = runTest {
            val viewModel = createViewModel()
            advanceUntilIdle()

            assertEquals(ScreenOrientation.SYSTEM, viewModel.screenOrientation.value)

            screenOrientationFlow.value = ScreenOrientation.LANDSCAPE
            advanceUntilIdle()

            assertEquals(ScreenOrientation.LANDSCAPE, viewModel.screenOrientation.value)
        }

        @Test
        fun `Given pref flow seeded with portrait when ViewModel constructed then exposed StateFlow has portrait`() = runTest {
            screenOrientationFlow.value = ScreenOrientation.PORTRAIT

            val viewModel = createViewModel()
            advanceUntilIdle()

            assertEquals(ScreenOrientation.PORTRAIT, viewModel.screenOrientation.value)
        }
    }

    @Nested
    inner class KeepScreenOnSetting {

        @Test
        fun `Given pref flow emits new value when collected then exposed StateFlow reflects it`() = runTest {
            val viewModel = createViewModel()
            advanceUntilIdle()

            assertFalse(viewModel.keepScreenOnEnabled.value)

            keepScreenOnFlow.value = true
            advanceUntilIdle()

            assertTrue(viewModel.keepScreenOnEnabled.value)
        }

        @ParameterizedTest
        @ValueSource(booleans = [true, false])
        fun `Given pref flow seeded with value when ViewModel constructed then exposed StateFlow has that value`(
            value: Boolean,
        ) = runTest {
            keepScreenOnFlow.value = value

            val viewModel = createViewModel()
            advanceUntilIdle()

            assertEquals(value, viewModel.keepScreenOnEnabled.value)
        }
    }

    @Nested
    inner class Improv {

        @Test
        fun `Given StartImprovScan event when received then handler is invoked`() = runTest {
            val messageFlow = MutableSharedFlow<FrontendHandlerEvent>()
            every { frontendBusObserver.messageResults() } returns messageFlow
            every { urlManager.serverUrlFlow(any(), any()) } returns flowOf(
                UrlLoadResult.Success(url = testUrlWithAuth, serverId = serverId),
            )

            createViewModel()
            advanceTimeBy(CONNECTION_TIMEOUT - 1.seconds)
            messageFlow.emit(FrontendHandlerEvent.StartImprovScan)
            advanceTimeBy(1.seconds)

            coVerify { improvHandler.onStartImprovScan() }
        }

        @Test
        fun `Given ConfigureImprovDevice event when received then handler is invoked with name`() = runTest {
            val messageFlow = MutableSharedFlow<FrontendHandlerEvent>()
            every { frontendBusObserver.messageResults() } returns messageFlow
            every { urlManager.serverUrlFlow(any(), any()) } returns flowOf(
                UrlLoadResult.Success(url = testUrlWithAuth, serverId = serverId),
            )

            createViewModel()
            advanceTimeBy(CONNECTION_TIMEOUT - 1.seconds)
            messageFlow.emit(FrontendHandlerEvent.ConfigureImprovDevice(deviceName = "Smart Plug"))
            advanceTimeBy(1.seconds)

            coVerify { improvHandler.onConfigureImprovDevice("Smart Plug") }
        }

        @Test
        fun `Given handler emits uiState when collected then Content improvUiState is updated`() = runTest {
            val messageFlow = MutableSharedFlow<FrontendHandlerEvent>()
            every { frontendBusObserver.messageResults() } returns messageFlow
            every { urlManager.serverUrlFlow(any(), any()) } returns flowOf(
                UrlLoadResult.Success(url = testUrlWithAuth, serverId = serverId),
            )

            val viewModel = createViewModel()
            advanceTimeBy(CONNECTION_TIMEOUT - 1.seconds)
            messageFlow.emit(FrontendHandlerEvent.Connected)
            advanceTimeBy(1.seconds)

            improvUiStateFlow.value = ImprovUIState.SearchingDevice(deviceName = "Smart Plug")
            advanceTimeBy(1.seconds)

            val state = assertInstanceOf(FrontendViewState.Content::class.java, viewModel.viewState.value)
            assertNotNull(state.improvUiState)
        }

        @Test
        fun `Given handler emits ReloadAtPath event when collected then the frontend is reloaded at that path`() = runTest {
            val path = "/_my_redirect/config_flow_start?domain=acme"
            every { urlManager.serverUrlFlow(any(), any()) } returns flowOf(
                UrlLoadResult.Success(url = testUrlWithAuth, serverId = serverId),
            )

            val viewModel = createViewModel()
            advanceTimeBy(CONNECTION_TIMEOUT - 1.seconds)

            improvEventsFlow.emit(
                FrontendImprovHandler.Event.ReloadAtPath(path = path, serverId = serverId),
            )
            advanceTimeBy(1.seconds)

            // Transitioning to LoadServer is not enough: nothing else starts a load, so without
            // this the WebView would sit on the blank URL forever.
            verify { urlManager.serverUrlFlow(serverId, FrontendTarget.Path(path)) }
            assertInstanceOf(FrontendViewState.Loading::class.java, viewModel.viewState.value)
        }

        @Test
        fun `Given onImprovSheetDismissed when called then handler onDismissed is invoked`() = runTest {
            every { urlManager.serverUrlFlow(any(), any()) } returns flowOf(
                UrlLoadResult.Success(url = testUrlWithAuth, serverId = serverId),
            )

            val viewModel = createViewModel()
            advanceTimeBy(CONNECTION_TIMEOUT - 1.seconds)

            viewModel.onImprovSheetDismissed()
            advanceTimeBy(1.seconds)

            coVerify { improvHandler.onDismissed(serverId = any()) }
        }

        @Test
        fun `Given onImprovConnectDevice when called then forwards to handler`() = runTest {
            every { urlManager.serverUrlFlow(any(), any()) } returns flowOf(
                UrlLoadResult.Success(url = testUrlWithAuth, serverId = serverId),
            )

            val viewModel = createViewModel()
            advanceTimeBy(CONNECTION_TIMEOUT - 1.seconds)

            viewModel.onImprovConnectDevice("wifi", "pwd")
            advanceTimeBy(1.seconds)

            coVerify { improvHandler.onConnectDevice(any(), "wifi", "pwd") }
        }

        @Test
        fun `Given onImprovRestart when called then forwards to handler`() = runTest {
            every { urlManager.serverUrlFlow(any(), any()) } returns flowOf(
                UrlLoadResult.Success(url = testUrlWithAuth, serverId = serverId),
            )

            val viewModel = createViewModel()
            advanceTimeBy(CONNECTION_TIMEOUT - 1.seconds)

            viewModel.onImprovRestart()
            advanceTimeBy(1.seconds)

            coVerify { improvHandler.onRestart() }
        }

        @Test
        fun `Given improvScanRequested exposed when collected then mirrors handler scanRequested`() = runTest {
            every { urlManager.serverUrlFlow(any(), any()) } returns flowOf(
                UrlLoadResult.Success(url = testUrlWithAuth, serverId = serverId),
            )

            val viewModel = createViewModel()
            advanceTimeBy(CONNECTION_TIMEOUT - 1.seconds)

            improvScanRequestedFlow.value = true
            assertEquals(true, viewModel.improvScanRequested.value)
            improvScanRequestedFlow.value = false
            assertEquals(false, viewModel.improvScanRequested.value)
        }

        @Test
        fun `Given processImprovScanRequests when called then forwards to handler`() = runTest {
            every { urlManager.serverUrlFlow(any(), any()) } returns flowOf(
                UrlLoadResult.Success(url = testUrlWithAuth, serverId = serverId),
            )

            val viewModel = createViewModel()
            advanceTimeBy(CONNECTION_TIMEOUT - 1.seconds)

            viewModel.processImprovScanRequests()

            coVerify { improvHandler.processImprovScanRequests() }
        }
    }

    @Nested
    inner class FirstViewOnStart {

        @Test
        fun `Given pref on and allowed url on 2025_6 server when onLeavingApp then clears history and sends navigate`() = runTest {
            every { urlManager.serverUrlFlow(any(), any()) } returns flowOf(
                UrlLoadResult.Success(url = testUrlWithAuth, serverId = serverId),
            )
            coEvery { prefsRepository.isAlwaysShowFirstViewOnAppStartEnabled() } returns true
            coEvery { serverManager.getServer(serverId) } returns mockServer(
                url = "https://ha.test",
                name = "t",
                haVersion = HomeAssistantVersion(2025, 6, 0),
                serverId = serverId,
            )

            val viewModel = createViewModel()
            val actions = mutableListOf<WebViewAction>()
            val job = backgroundScope.launch {
                viewModel.webViewActions.collect {
                    actions.add(it)
                    if (it is WebViewAction.ClearHistory) it.result.complete(Unit)
                }
            }
            advanceTimeBy(CONNECTION_TIMEOUT - 1.seconds)

            viewModel.onLeavingApp("https://ha.test/lovelace/0")
            advanceUntilIdle()

            assertEquals(1, actions.size)
            assertInstanceOf(WebViewAction.ClearHistory::class.java, actions[0])
            coVerify { externalBusRepository.send(any()) }
            job.cancel()
        }

        @Suppress("DEPRECATION")
        @Test
        fun `Given pref on and allowed url on old server when onLeavingApp then clears history and emits sidebar fallback`() = runTest {
            every { urlManager.serverUrlFlow(any(), any()) } returns flowOf(
                UrlLoadResult.Success(url = testUrlWithAuth, serverId = serverId),
            )
            coEvery { prefsRepository.isAlwaysShowFirstViewOnAppStartEnabled() } returns true
            coEvery { serverManager.getServer(serverId) } returns mockServer(
                url = "https://ha.test",
                name = "t",
                haVersion = HomeAssistantVersion(2025, 5, 0),
                serverId = serverId,
            )

            val viewModel = createViewModel()
            val actions = mutableListOf<WebViewAction>()
            val job = backgroundScope.launch {
                viewModel.webViewActions.collect {
                    actions.add(it)
                    if (it is WebViewAction.ClearHistory) it.result.complete(Unit)
                }
            }
            advanceTimeBy(CONNECTION_TIMEOUT - 1.seconds)

            viewModel.onLeavingApp("https://ha.test/lovelace/0")
            advanceUntilIdle()

            assertEquals(2, actions.size)
            assertInstanceOf(WebViewAction.ClearHistory::class.java, actions[0])
            assertInstanceOf(WebViewAction.NavigateToDefaultPanelViaSidebar::class.java, actions[1])
            coVerify(exactly = 0) { externalBusRepository.send(any()) }
            job.cancel()
        }

        @Test
        fun `Given pref off when onLeavingApp then does nothing`() = runTest {
            every { urlManager.serverUrlFlow(any(), any()) } returns flowOf(
                UrlLoadResult.Success(url = testUrlWithAuth, serverId = serverId),
            )
            coEvery { prefsRepository.isAlwaysShowFirstViewOnAppStartEnabled() } returns false

            val viewModel = createViewModel()
            val actions = mutableListOf<WebViewAction>()
            val job = backgroundScope.launch { viewModel.webViewActions.collect { actions.add(it) } }
            advanceTimeBy(CONNECTION_TIMEOUT - 1.seconds)

            viewModel.onLeavingApp("https://ha.test/lovelace/0")
            advanceUntilIdle()

            assertTrue(actions.isEmpty())
            coVerify(exactly = 0) { externalBusRepository.send(any()) }
            job.cancel()
        }

        @Test
        fun `Given excluded config url when onLeavingApp then does nothing`() = runTest {
            every { urlManager.serverUrlFlow(any(), any()) } returns flowOf(
                UrlLoadResult.Success(url = testUrlWithAuth, serverId = serverId),
            )
            coEvery { prefsRepository.isAlwaysShowFirstViewOnAppStartEnabled() } returns true

            val viewModel = createViewModel()
            val actions = mutableListOf<WebViewAction>()
            val job = backgroundScope.launch { viewModel.webViewActions.collect { actions.add(it) } }
            advanceTimeBy(CONNECTION_TIMEOUT - 1.seconds)

            viewModel.onLeavingApp("https://ha.test/config/general")
            advanceUntilIdle()

            assertTrue(actions.isEmpty())
            coVerify(exactly = 0) { externalBusRepository.send(any()) }
            job.cancel()
        }

        @Test
        fun `Given excluded hassio url when onLeavingApp then does nothing`() = runTest {
            every { urlManager.serverUrlFlow(any(), any()) } returns flowOf(
                UrlLoadResult.Success(url = testUrlWithAuth, serverId = serverId),
            )
            coEvery { prefsRepository.isAlwaysShowFirstViewOnAppStartEnabled() } returns true

            val viewModel = createViewModel()
            val actions = mutableListOf<WebViewAction>()
            val job = backgroundScope.launch { viewModel.webViewActions.collect { actions.add(it) } }
            advanceTimeBy(CONNECTION_TIMEOUT - 1.seconds)

            viewModel.onLeavingApp("https://ha.test/hassio/dashboard")
            advanceUntilIdle()

            assertTrue(actions.isEmpty())
            coVerify(exactly = 0) { externalBusRepository.send(any()) }
            job.cancel()
        }

        @Test
        fun `Given config dashboard url when onLeavingApp then navigates`() = runTest {
            every { urlManager.serverUrlFlow(any(), any()) } returns flowOf(
                UrlLoadResult.Success(url = testUrlWithAuth, serverId = serverId),
            )
            coEvery { prefsRepository.isAlwaysShowFirstViewOnAppStartEnabled() } returns true
            coEvery { serverManager.getServer(serverId) } returns mockServer(
                url = "https://ha.test",
                name = "t",
                haVersion = HomeAssistantVersion(2025, 6, 0),
                serverId = serverId,
            )

            val viewModel = createViewModel()
            val actions = mutableListOf<WebViewAction>()
            val job = backgroundScope.launch {
                viewModel.webViewActions.collect {
                    actions.add(it)
                    if (it is WebViewAction.ClearHistory) it.result.complete(Unit)
                }
            }
            advanceTimeBy(CONNECTION_TIMEOUT - 1.seconds)

            viewModel.onLeavingApp("https://ha.test/config/dashboard")
            advanceUntilIdle()

            assertEquals(1, actions.size)
            assertInstanceOf(WebViewAction.ClearHistory::class.java, actions[0])
            coVerify { externalBusRepository.send(any()) }
            job.cancel()
        }

        @Test
        fun `Given app not in background when onLeavingApp then does nothing`() = runTest {
            every { urlManager.serverUrlFlow(any(), any()) } returns flowOf(
                UrlLoadResult.Success(url = testUrlWithAuth, serverId = serverId),
            )
            coEvery { prefsRepository.isAlwaysShowFirstViewOnAppStartEnabled() } returns true

            val viewModel = createViewModel()
            val actions = mutableListOf<WebViewAction>()
            val job = backgroundScope.launch { viewModel.webViewActions.collect { actions.add(it) } }
            advanceTimeBy(CONNECTION_TIMEOUT - 1.seconds)

            // Simulate a started activity so LifecycleHandler reports the app is in the foreground.
            val activity = mockk<android.app.Activity>(relaxed = true)
            LifecycleHandler.onActivityStarted(activity)
            try {
                viewModel.onLeavingApp("https://ha.test/lovelace/0")
                advanceUntilIdle()
                assertTrue(actions.isEmpty())
            } finally {
                LifecycleHandler.onActivityStopped(activity) // reset global counter for other tests
            }
            job.cancel()
        }
    }

    @Nested
    inner class WebViewDebugSetting {

        @ParameterizedTest
        @ValueSource(booleans = [true, false])
        fun `Given the developer setting when created then webViewDebugEnabled follows it`(
            enabled: Boolean,
        ) = runTest {
            every { urlManager.serverUrlFlow(any(), any()) } returns flowOf(
                UrlLoadResult.Success(url = testUrlWithAuth, serverId = serverId),
            )
            coEvery { prefsRepository.webViewDebugFlow() } returns flowOf(enabled)

            val viewModel = createViewModel()
            advanceUntilIdle()

            assertEquals(enabled, viewModel.webViewDebugEnabled.value)
        }

        @Test
        fun `Given the setting not read yet when created then webViewDebugEnabled is null`() = runTest {
            every { urlManager.serverUrlFlow(any(), any()) } returns flowOf(
                UrlLoadResult.Success(url = testUrlWithAuth, serverId = serverId),
            )
            coEvery { prefsRepository.webViewDebugFlow() } returns MutableSharedFlow()

            val viewModel = createViewModel()

            assertNull(viewModel.webViewDebugEnabled.value)
        }
    }

    @Nested
    inner class NightModeThemeSetting {

        @ParameterizedTest
        @EnumSource(NightModeTheme::class)
        fun `Given the theme setting when created then nightModeTheme follows it`(
            theme: NightModeTheme,
        ) = runTest {
            every { urlManager.serverUrlFlow(any(), any()) } returns flowOf(
                UrlLoadResult.Success(url = testUrlWithAuth, serverId = serverId),
            )
            coEvery { nightModeManager.getCurrentNightModeFlow() } returns flowOf(theme)

            val viewModel = createViewModel()
            advanceUntilIdle()

            assertEquals(theme, viewModel.nightModeTheme.value)
        }

        @Test
        fun `Given the setting not read yet when created then nightModeTheme is null`() = runTest {
            every { urlManager.serverUrlFlow(any(), any()) } returns flowOf(
                UrlLoadResult.Success(url = testUrlWithAuth, serverId = serverId),
            )
            coEvery { nightModeManager.getCurrentNightModeFlow() } returns MutableSharedFlow()

            val viewModel = createViewModel()

            assertNull(viewModel.nightModeTheme.value)
        }
    }

    @Nested
    inner class WebRtcStream {

        private suspend fun TestScope.createConnectedViewModel(
            messageFlow: MutableSharedFlow<FrontendHandlerEvent>,
        ): FrontendViewModel {
            every { frontendBusObserver.messageResults() } returns messageFlow
            every { urlManager.serverUrlFlow(any(), any()) } returns flowOf(
                UrlLoadResult.Success(url = testUrlWithAuth, serverId = serverId),
            )
            val viewModel = createViewModel()
            advanceTimeBy(CONNECTION_TIMEOUT - 1.seconds)
            messageFlow.emit(FrontendHandlerEvent.Connected)
            advanceUntilIdle()
            return viewModel
        }

        @Test
        fun `Given a start stream event when handled then the handler starts it on the current server`() = runTest {
            val messageFlow = MutableSharedFlow<FrontendHandlerEvent>()
            createConnectedViewModel(messageFlow)

            messageFlow.emit(
                FrontendHandlerEvent.StartWebRtcStream(
                    messageId = 7,
                    streamType = WebRtcStreamType.MICROPHONE,
                    entityId = "camera.front_door",
                ),
            )
            advanceUntilIdle()

            coVerify {
                webRtcHandler.start(
                    scope = any(),
                    serverId = serverId,
                    messageId = 7,
                    streamType = WebRtcStreamType.MICROPHONE,
                    entityId = "camera.front_door",
                )
            }
        }

        @Test
        fun `Given a stop stream event when handled then the handler stops that session`() = runTest {
            val messageFlow = MutableSharedFlow<FrontendHandlerEvent>()
            createConnectedViewModel(messageFlow)

            messageFlow.emit(FrontendHandlerEvent.StopWebRtcStream(sessionId = "session-1"))
            advanceUntilIdle()

            coVerify { webRtcHandler.stop("session-1") }
        }

        @Test
        fun `Given the frontend disconnects when handled then streams stop and the frontend is notified`() = runTest {
            val messageFlow = MutableSharedFlow<FrontendHandlerEvent>()
            createConnectedViewModel(messageFlow)

            messageFlow.emit(FrontendHandlerEvent.Disconnected)
            advanceUntilIdle()

            coVerify { webRtcHandler.stopAll(notifyFrontend = true) }
        }

        @Test
        fun `Given the app goes to background when onLeavingApp then streams stop and the frontend is notified`() = runTest {
            val messageFlow = MutableSharedFlow<FrontendHandlerEvent>()
            val viewModel = createConnectedViewModel(messageFlow)

            viewModel.onLeavingApp("https://ha.test/lovelace/0")
            advanceUntilIdle()

            coVerify { webRtcHandler.stopAll(notifyFrontend = true) }
        }

        @Test
        fun `Given another of our activities is in the foreground when onLeavingApp then talk-back still stops`() = runTest {
            val messageFlow = MutableSharedFlow<FrontendHandlerEvent>()
            val viewModel = createConnectedViewModel(messageFlow)

            // The frontend activity stops but the app is not fully backgrounded (e.g. an NFC write
            // activity came to the foreground), so isAppInBackground() is false.
            val activity = mockk<android.app.Activity>(relaxed = true)
            LifecycleHandler.onActivityStarted(activity)
            try {
                viewModel.onLeavingApp("https://ha.test/lovelace/0")
                advanceUntilIdle()

                // Talk-back ends whenever the frontend stops, not only when the whole app backgrounds.
                coVerify { webRtcHandler.stopAll(notifyFrontend = true) }
            } finally {
                LifecycleHandler.onActivityStopped(activity)
            }
        }

        @Test
        fun `Given a page starts loading when handled then streams stop silently`() = runTest {
            var capturedPageStarted: ((String?) -> Unit)? = null
            coEvery {
                webViewClientFactory.create(
                    currentUrlFlow = any(),
                    onFrontendError = any(),
                    onCrash = any(),
                    onUrlIntercepted = any(),
                    onPageFinished = any(),
                    onPageStarted = any(),
                    onReceivedHttpAuthRequest = any(),
                    onCanGoBackChanged = any(),
                    onSubresourceSslError = any(),
                )
            } answers {
                // onPageStarted is at parameter index 8 in HAWebViewClientFactory.create
                capturedPageStarted = arg(8)
                mockk(relaxed = true)
            }
            every { urlManager.serverUrlFlow(any(), any()) } returns flowOf(
                UrlLoadResult.Success(url = testUrlWithAuth, serverId = serverId),
            )
            val viewModel = createViewModel()
            viewModel.getWebViewClient()

            checkNotNull(capturedPageStarted).invoke(null)
            advanceUntilIdle()

            coVerify { webRtcHandler.stopAll(notifyFrontend = false) }
        }
    }

    @Nested
    inner class MatterThreadRouting {

        @Test
        fun `Given StartMatterCommissioning handler event when collected then handler is called`() = runTest {
            val messageFlow = MutableSharedFlow<FrontendHandlerEvent>()
            every { frontendBusObserver.messageResults() } returns messageFlow
            every { urlManager.serverUrlFlow(any(), any()) } returns flowOf(
                UrlLoadResult.Success(url = testUrlWithAuth, serverId = serverId),
            )

            createViewModel()
            advanceUntilIdle()

            messageFlow.emit(FrontendHandlerEvent.StartMatterCommissioning)
            advanceUntilIdle()

            coVerify { matterThreadHandler.onStartMatterCommissioning() }
        }

        @Test
        fun `Given StartMatterSharing handler event when collected then handler is called with its message`() = runTest {
            val messageFlow = MutableSharedFlow<FrontendHandlerEvent>()
            every { frontendBusObserver.messageResults() } returns messageFlow
            every { urlManager.serverUrlFlow(any(), any()) } returns flowOf(
                UrlLoadResult.Success(url = testUrlWithAuth, serverId = serverId),
            )
            val payload = MatterShareDevicePayload(passcode = 20202021, discriminator = 3840, remainingSeconds = 250)

            createViewModel()
            advanceUntilIdle()

            messageFlow.emit(FrontendHandlerEvent.StartMatterSharing(messageId = 7, payload = payload))
            advanceUntilIdle()

            coVerify { matterThreadHandler.onStartMatterSharing(messageId = 7, payload = payload) }
        }

        @Test
        fun `Given ImportThreadCredentials handler event when collected then handler is called with current serverId`() = runTest {
            val messageFlow = MutableSharedFlow<FrontendHandlerEvent>()
            every { frontendBusObserver.messageResults() } returns messageFlow
            every { urlManager.serverUrlFlow(any(), any()) } returns flowOf(
                UrlLoadResult.Success(url = testUrlWithAuth, serverId = serverId),
            )

            createViewModel()
            advanceUntilIdle()

            messageFlow.emit(FrontendHandlerEvent.ImportThreadCredentials)
            advanceUntilIdle()

            coVerify { matterThreadHandler.onImportThreadCredentials(serverId = serverId) }
        }

        @Test
        fun `Given onMatterThreadIntentResult when called then forwards to handler`() = runTest {
            val viewModel = createViewModel()
            val result = androidx.activity.result.ActivityResult(android.app.Activity.RESULT_OK, null)

            viewModel.onMatterThreadIntentResult(result)
            advanceUntilIdle()

            coVerify { matterThreadHandler.onMatterThreadIntentResult(result) }
        }
    }

    @Nested
    inner class ServerRemoval {
        private val otherServerId = 2
        private val serversFlow = MutableStateFlow(listOf(server(serverId), server(otherServerId)))

        private fun server(id: Int): Server = mockk { every { this@mockk.id } returns id }

        @BeforeEach
        fun setUp() {
            every { serverManager.serversFlow } returns serversFlow
            every { urlManager.serverUrlFlow(any(), any()) } answers {
                flowOf(UrlLoadResult.Success(url = testUrlWithAuth, serverId = firstArg()))
            }
        }

        @Test
        fun `Given displayed server when it is removed then sends Relaunch`() = runTest {
            val viewModel = createViewModel()

            viewModel.events.test {
                serversFlow.value = listOf(server(otherServerId))

                assertEquals(FrontendEvent.Relaunch, awaitItem())
                expectNoEvents()
            }
        }

        @Test
        fun `Given screen stopped when displayed server is removed then sends Relaunch once screen starts`() = runTest {
            val viewModel = createViewModel()
            viewModel.onScreenStartedChanged(started = false)

            viewModel.events.test {
                serversFlow.value = listOf(server(otherServerId))
                advanceUntilIdle()
                expectNoEvents()

                viewModel.onScreenStartedChanged(started = true)
                assertEquals(FrontendEvent.Relaunch, awaitItem())
            }
        }

        @Test
        fun `Given server switched when previous server is removed then only relaunches for the displayed one`() = runTest {
            val viewModel = createViewModel()
            viewModel.switchServer(otherServerId)

            viewModel.events.test {
                serversFlow.value = listOf(server(otherServerId))
                advanceUntilIdle()
                expectNoEvents()

                serversFlow.value = emptyList()
                assertEquals(FrontendEvent.Relaunch, awaitItem())
            }
        }

        @Test
        fun `Given server that never existed when servers change then does not relaunch`() = runTest {
            val viewModel = createViewModel(serverId = 42)

            viewModel.events.test {
                serversFlow.value = listOf(server(serverId))
                advanceUntilIdle()
                expectNoEvents()
            }
        }

        @Test
        fun `Given active server failing to load when it is removed then sends Relaunch`() = runTest {
            every { urlManager.serverUrlFlow(any(), any()) } returns flowOf(UrlLoadResult.NoUrlAvailable(serverId))
            val viewModel = createViewModel(serverId = ServerManager.SERVER_ID_ACTIVE)

            viewModel.events.test {
                serversFlow.value = listOf(server(otherServerId))

                assertEquals(FrontendEvent.Relaunch, awaitItem())
            }
        }

        @Test
        fun `Given displayed server when RemoveServerAndRelaunch then sends Relaunch only once`() = runTest {
            coEvery { serverManager.removeServer(serverId) } coAnswers {
                serversFlow.value = listOf(server(otherServerId))
                // Lets observers react to the removal before the caller resumes
                yield()
            }
            val viewModel = createViewModel()

            viewModel.events.test {
                viewModel.onErrorAction(ErrorActionIntent.RemoveServerAndRelaunch)

                assertEquals(FrontendEvent.Relaunch, awaitItem())
                advanceUntilIdle()
                expectNoEvents()
            }
        }
    }

    @Nested
    inner class ErrorActions {

        @Test
        fun `Given RemoveServerAndRelaunch when onErrorAction then removes server and sends Relaunch`() = runTest {
            val viewModel = createViewModel()
            advanceUntilIdle()

            viewModel.events.test {
                viewModel.onErrorAction(ErrorActionIntent.RemoveServerAndRelaunch)
                assertEquals(FrontendEvent.Relaunch, awaitItem())
                cancelAndIgnoreRemainingEvents()
            }
            coVerify { serverManager.removeServer(serverId) }
        }

        @Test
        fun `Given active server without session when RemoveServerAndRelaunch then removes the resolved server`() = runTest {
            every { urlManager.serverUrlFlow(any(), any()) } returns flowOf(UrlLoadResult.SessionNotConnected(serverId))
            val viewModel = createViewModel(serverId = ServerManager.SERVER_ID_ACTIVE)

            viewModel.onErrorAction(ErrorActionIntent.RemoveServerAndRelaunch)
            advanceUntilIdle()

            coVerify(exactly = 1) { serverManager.removeServer(serverId) }
            coVerify(exactly = 0) { serverManager.removeServer(ServerManager.SERVER_ID_ACTIVE) }
        }

        @Test
        fun `Given active server with a URL when LogInAgain then navigates to reauthentication on it`() = runTest {
            coEvery { serverManager.getServer(ServerManager.SERVER_ID_ACTIVE) } returns
                mockk { every { id } returns serverId }
            coEvery { serverManager.connectionStateProvider(serverId).urlFlow(any()) } returns flowOf(
                UrlState.HasUrl(URL("https://home.example.com")),
            )
            val viewModel = createViewModel(serverId = ServerManager.SERVER_ID_ACTIVE)
            advanceUntilIdle()

            viewModel.events.test {
                viewModel.onErrorAction(ErrorActionIntent.LogInAgain)
                assertEquals(
                    FrontendEvent.NavigateToReauthentication(serverId = serverId, url = "https://home.example.com"),
                    awaitItem(),
                )
                cancelAndIgnoreRemainingEvents()
            }
        }

        @Test
        fun `Given server without usable URL when LogInAgain then shows a snackbar`() = runTest {
            coEvery { serverManager.getServer(serverId) } returns mockk { every { id } returns serverId }
            coEvery { serverManager.connectionStateProvider(serverId).urlFlow(any()) } returns flowOf(
                UrlState.InsecureState,
            )
            val viewModel = createViewModel()
            advanceUntilIdle()

            viewModel.events.test {
                viewModel.onErrorAction(ErrorActionIntent.LogInAgain)
                assertEquals(FrontendEvent.ShowSnackbar(commonR.string.error_connection_failed), awaitItem())
                cancelAndIgnoreRemainingEvents()
            }
        }

        @Test
        fun `Given ClearKeychainAndRelaunch when onErrorAction then clears keychain and sends Relaunch`() = runTest {
            val viewModel = createViewModel()
            advanceUntilIdle()

            viewModel.events.test {
                viewModel.onErrorAction(ErrorActionIntent.ClearKeychainAndRelaunch)
                assertEquals(FrontendEvent.Relaunch, awaitItem())
                cancelAndIgnoreRemainingEvents()
            }
            coVerify { keyChainRepository.clear() }
        }

        @Test
        fun `Given GoToSettings when onErrorAction then sends NavigateToSettings`() = runTest {
            val viewModel = createViewModel()
            advanceUntilIdle()

            viewModel.events.test {
                viewModel.onErrorAction(ErrorActionIntent.GoToSettings)
                assertEquals(FrontendEvent.NavigateToSettings, awaitItem())
                cancelAndIgnoreRemainingEvents()
            }
        }

        @Test
        fun `Given events sent before the screen collects when collecting then each is delivered once in order`() = runTest {
            val viewModel = createViewModel()
            advanceUntilIdle()

            viewModel.onErrorAction(ErrorActionIntent.GoToSettings)
            viewModel.onErrorAction(ErrorActionIntent.OpenSecuritySettings)

            viewModel.events.test {
                assertEquals(FrontendEvent.NavigateToSettings, awaitItem())
                assertEquals(FrontendEvent.OpenSecuritySettings, awaitItem())
                cancelAndIgnoreRemainingEvents()
            }
            viewModel.events.test {
                expectNoEvents()
                cancelAndIgnoreRemainingEvents()
            }
        }

        @Test
        fun `Given OpenSecuritySettings when onErrorAction then sends OpenSecuritySettings`() = runTest {
            val viewModel = createViewModel()
            advanceUntilIdle()

            viewModel.events.test {
                viewModel.onErrorAction(ErrorActionIntent.OpenSecuritySettings)
                assertEquals(FrontendEvent.OpenSecuritySettings, awaitItem())
                cancelAndIgnoreRemainingEvents()
            }
        }

        @Test
        fun `Given UpdateWebView when onErrorAction then sends UpdateWebView`() = runTest {
            val viewModel = createViewModel()
            advanceUntilIdle()

            viewModel.events.test {
                viewModel.onErrorAction(ErrorActionIntent.UpdateWebView)
                assertEquals(FrontendEvent.UpdateWebView, awaitItem())
                cancelAndIgnoreRemainingEvents()
            }
        }
    }

    @Nested
    inner class SecurityVersionWarning {

        private fun stubIntegrationRepository(versionAtLeast: Boolean, shouldNotify: Boolean) {
            val integrationRepository = mockk<IntegrationRepository> {
                coEvery { isHomeAssistantVersionAtLeast(2021, 1, 5) } returns versionAtLeast
                coEvery { shouldNotifySecurityWarning() } returns shouldNotify
            }
            coEvery { serverManager.integrationRepository(any()) } returns integrationRepository
        }

        @Test
        fun `Given outdated server when connected then shows security warning snackbar`() = runTest {
            // android.net.Uri is unavailable on the plain JVM; stub parsing for the snackbar link.
            mockkStatic(Uri::class)
            every { Uri.parse(any()) } returns mockk(relaxed = true)
            try {
                val messageFlow = MutableSharedFlow<FrontendHandlerEvent>()
                every { frontendBusObserver.messageResults() } returns messageFlow
                every { urlManager.serverUrlFlow(any(), any()) } returns flowOf(
                    UrlLoadResult.Success(url = testUrlWithAuth, serverId = serverId),
                )
                stubIntegrationRepository(versionAtLeast = false, shouldNotify = true)

                val viewModel = createViewModel()
                viewModel.events.test {
                    advanceTimeBy(CONNECTION_TIMEOUT - 1.seconds)
                    messageFlow.emit(FrontendHandlerEvent.Connected)

                    val event = assertInstanceOf(FrontendEvent.ShowSnackbar::class.java, awaitItem())
                    assertEquals(
                        commonR.string.security_vulnerably_message,
                        event.messageResId,
                    )
                    cancelAndIgnoreRemainingEvents()
                }
            } finally {
                unmockkStatic(Uri::class)
            }
        }

        @Test
        fun `Given up-to-date server when connected then no security warning snackbar`() = runTest {
            val messageFlow = MutableSharedFlow<FrontendHandlerEvent>()
            every { frontendBusObserver.messageResults() } returns messageFlow
            every { urlManager.serverUrlFlow(any(), any()) } returns flowOf(
                UrlLoadResult.Success(url = testUrlWithAuth, serverId = serverId),
            )
            stubIntegrationRepository(versionAtLeast = true, shouldNotify = true)

            val viewModel = createViewModel()
            viewModel.events.test {
                advanceTimeBy(CONNECTION_TIMEOUT - 1.seconds)
                messageFlow.emit(FrontendHandlerEvent.Connected)
                advanceUntilIdle()
                expectNoEvents()
                cancelAndIgnoreRemainingEvents()
            }
        }
    }

    @Nested
    @OptIn(EvaluateJavascriptUsage::class)
    inner class TlsClientCertPriming {
        private fun stubClientCert(certificate: ClientCertificate?) {
            coEvery { keyChainRepository.getClientCertProvider() } returns object : ClientCertProvider {
                override val certificate = certificate
            }
        }

        @Test
        fun `Given a client certificate when preparing a url load then a priming action is emitted and awaited`() = runTest {
            stubClientCert(mockk())
            val viewModel = createViewModel()

            viewModel.webViewActions.test {
                val prepare = launch { viewModel.prepareUrlLoad("https://example.com/?external_auth=1") }
                val action = assertInstanceOf(WebViewAction.PingUrl::class.java, awaitItem())
                assertEquals("https://example.com/manifest.json", action.url)
                runCurrent()
                assertFalse(prepare.isCompleted, "prepareUrlLoad should wait for the priming action")

                action.result.complete(Unit)
                prepare.join()
                cancelAndIgnoreRemainingEvents()
            }
        }

        @Test
        fun `Given the action collector subscribes late when preparing a url load then the priming action is not dropped`() = runTest {
            stubClientCert(mockk())
            val viewModel = createViewModel()

            // Start preparing before anything collects the actions, like a cold start where the
            // Screen's collector is not subscribed yet.
            val prepare = launch { viewModel.prepareUrlLoad("https://example.com/") }
            runCurrent()
            assertFalse(prepare.isCompleted, "prepareUrlLoad should wait for a subscriber")

            viewModel.webViewActions.test {
                val action = assertInstanceOf(WebViewAction.PingUrl::class.java, awaitItem())
                action.result.complete(Unit)
                prepare.join()
                cancelAndIgnoreRemainingEvents()
            }
        }

        @Test
        fun `Given no client certificate when preparing a url load then no priming action is emitted`() = runTest {
            stubClientCert(null)
            val viewModel = createViewModel()

            viewModel.webViewActions.test {
                viewModel.prepareUrlLoad("https://example.com/")
                expectNoEvents()
                cancelAndIgnoreRemainingEvents()
            }
        }

        @Test
        fun `Given a blank url when preparing a url load then no priming action is emitted`() = runTest {
            stubClientCert(mockk())
            val viewModel = createViewModel()

            viewModel.webViewActions.test {
                viewModel.prepareUrlLoad("about:blank")
                expectNoEvents()
                cancelAndIgnoreRemainingEvents()
            }
        }

        @Test
        fun `Given a priming action that never completes when preparing a url load then it times out and cancels the action`() = runTest {
            stubClientCert(mockk())
            val viewModel = createViewModel()

            viewModel.webViewActions.test {
                val prepare = launch { viewModel.prepareUrlLoad("https://example.com/") }
                val action = assertInstanceOf(WebViewAction.PingUrl::class.java, awaitItem())

                advanceTimeBy(WebViewAction.PingUrl.PING_TIMEOUT + 1.seconds)
                prepare.join()
                assertTrue(action.result.isCancelled, "the action's polling should be stopped")
                cancelAndIgnoreRemainingEvents()
            }
        }
    }

    @Nested
    inner class OpenInBrowser {
        @Test
        fun `Given OpenInBrowser gesture when webview has URL then reads current URL and sends OpenExternalLink event`() = runTest {
            coEvery {
                gestureManager.handleGesture(serverId = any(), direction = any(), pointerCount = any())
            } returns GestureResult.OpenInBrowser
            val mockUri = mockk<Uri>()

            val viewModel = createViewModel()
            val webViewActions = mutableListOf<WebViewAction>()
            val webViewJob = backgroundScope.launch {
                viewModel.webViewActions.collect {
                    webViewActions.add(it)
                    if (it is WebViewAction.ReadCurrentUriForExternal) it.result.complete(mockUri)
                }
            }
            val viewModelEvents = mutableListOf<FrontendEvent>()
            val viewModelJob = backgroundScope.launch {
                viewModel.events.collect {
                    viewModelEvents.add(it)
                }
            }
            advanceTimeBy(CONNECTION_TIMEOUT - 1.seconds)

            viewModel.onGesture(GestureDirection.UP, pointerCount = 2)
            advanceTimeBy(CONNECTION_TIMEOUT - 1.seconds)

            assertEquals(1, webViewActions.size)
            assertInstanceOf(WebViewAction.ReadCurrentUriForExternal::class.java, webViewActions[0])
            advanceUntilIdle()

            assertEquals(1, viewModelEvents.size)
            val event = assertInstanceOf(FrontendEvent.OpenExternalLink::class.java, viewModelEvents[0])
            assertEquals(mockUri, event.uri)

            webViewJob.cancel()
            viewModelJob.cancel()
        }

        @Test
        fun `Given OpenInBrowser gesture when webview has no URL then reads current URL and returns early`() = runTest {
            coEvery {
                gestureManager.handleGesture(serverId = any(), direction = any(), pointerCount = any())
            } returns GestureResult.OpenInBrowser

            val viewModel = createViewModel()
            val webViewActions = mutableListOf<WebViewAction>()
            val webViewJob = backgroundScope.launch {
                viewModel.webViewActions.collect {
                    webViewActions.add(it)
                    if (it is WebViewAction.ReadCurrentUriForExternal) it.result.complete(null)
                }
            }
            val viewModelEvents = mutableListOf<FrontendEvent>()
            val viewModelJob = backgroundScope.launch {
                viewModel.events.collect {
                    viewModelEvents.add(it)
                }
            }
            advanceTimeBy(CONNECTION_TIMEOUT - 1.seconds)

            viewModel.onGesture(GestureDirection.UP, pointerCount = 2)
            advanceTimeBy(CONNECTION_TIMEOUT - 1.seconds)

            assertEquals(1, webViewActions.size)
            assertInstanceOf(WebViewAction.ReadCurrentUriForExternal::class.java, webViewActions[0])
            advanceUntilIdle()

            assertEquals(0, viewModelEvents.size)

            webViewJob.cancel()
            viewModelJob.cancel()
        }
    }
}
