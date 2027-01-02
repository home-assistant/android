package io.homeassistant.companion.android.frontend

import android.net.Uri
import android.view.View
import androidx.activity.result.ActivityResult
import androidx.annotation.VisibleForTesting
import androidx.core.net.toUri
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.navigation.toRoute
import com.google.zxing.BarcodeFormat
import dagger.hilt.android.lifecycle.HiltViewModel
import io.homeassistant.companion.android.common.R as commonR
import io.homeassistant.companion.android.common.data.connectivity.ConnectivityCheckRepository
import io.homeassistant.companion.android.common.data.connectivity.ConnectivityCheckState
import io.homeassistant.companion.android.common.data.keychain.KeyChainRepository
import io.homeassistant.companion.android.common.data.prefs.NightModeTheme
import io.homeassistant.companion.android.common.data.prefs.PrefsRepository
import io.homeassistant.companion.android.common.data.prefs.ScreenOrientation
import io.homeassistant.companion.android.common.data.servers.ServerManager
import io.homeassistant.companion.android.common.data.servers.firstUrlOrNull
import io.homeassistant.companion.android.common.util.GestureDirection
import io.homeassistant.companion.android.common.util.SuspendLazy
import io.homeassistant.companion.android.frontend.WebViewAction.ApplySafeAreaInsets.Companion.SafeAreaInsets
import io.homeassistant.companion.android.frontend.auth.FrontendHttpAuthHandler
import io.homeassistant.companion.android.frontend.auth.HttpAuthResult
import io.homeassistant.companion.android.frontend.barcode.FrontendBarcodeScannerHandler
import io.homeassistant.companion.android.frontend.dialog.FrontendDialogManager
import io.homeassistant.companion.android.frontend.download.DownloadResult
import io.homeassistant.companion.android.frontend.download.FrontendDownloadManager
import io.homeassistant.companion.android.frontend.error.ErrorActionIntent
import io.homeassistant.companion.android.frontend.error.FrontendConnectionError
import io.homeassistant.companion.android.frontend.error.FrontendConnectionErrorStateProvider
import io.homeassistant.companion.android.frontend.error.errorActions
import io.homeassistant.companion.android.frontend.error.whileRetrying
import io.homeassistant.companion.android.frontend.exoplayer.FrontendExoPlayerManager
import io.homeassistant.companion.android.frontend.externalbus.FrontendExternalBusRepository
import io.homeassistant.companion.android.frontend.externalbus.outgoing.NavigateToMessage
import io.homeassistant.companion.android.frontend.externalbus.outgoing.SuccessResultMessage
import io.homeassistant.companion.android.frontend.filechooser.FileChooserRequest
import io.homeassistant.companion.android.frontend.filechooser.FrontendFileChooserHandler
import io.homeassistant.companion.android.frontend.gesture.FrontendGestureManager
import io.homeassistant.companion.android.frontend.gesture.GestureResult
import io.homeassistant.companion.android.frontend.handler.FrontendBusObserver
import io.homeassistant.companion.android.frontend.handler.FrontendHandlerEvent
import io.homeassistant.companion.android.frontend.improv.FrontendImprovHandler
import io.homeassistant.companion.android.frontend.js.BridgeState
import io.homeassistant.companion.android.frontend.js.FrontendJsBridgeFactory
import io.homeassistant.companion.android.frontend.js.FrontendJsCallback
import io.homeassistant.companion.android.frontend.matterthread.FrontendMatterThreadHandler
import io.homeassistant.companion.android.frontend.navigation.FrontendEvent
import io.homeassistant.companion.android.frontend.navigation.FrontendRoute
import io.homeassistant.companion.android.frontend.navigation.FrontendTarget
import io.homeassistant.companion.android.frontend.permissions.PermissionManager
import io.homeassistant.companion.android.frontend.session.ServerSessionManager
import io.homeassistant.companion.android.frontend.url.FrontendUrlManager
import io.homeassistant.companion.android.frontend.url.ServerPathType
import io.homeassistant.companion.android.frontend.url.UrlLoadResult
import io.homeassistant.companion.android.frontend.webrtc.FrontendWebRtcHandler
import io.homeassistant.companion.android.themes.NightModeManager
import io.homeassistant.companion.android.util.HAWebChromeClient
import io.homeassistant.companion.android.util.HAWebViewClient
import io.homeassistant.companion.android.util.HAWebViewClientFactory
import io.homeassistant.companion.android.util.LifecycleHandler
import io.homeassistant.companion.android.util.hasSameOrigin
import javax.inject.Inject
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.ExperimentalForInheritanceCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.dropWhile
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.lastOrNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import timber.log.Timber

/** Maximum time to wait for the frontend to load before showing a timeout error. */
@VisibleForTesting
val CONNECTION_TIMEOUT = 10.seconds

private const val APP_PREFIX = "app://"
private const val INTENT_PREFIX = "intent:"
private const val SECURITY_ALERT_URL = "https://www.home-assistant.io/latest-security-alert/"

/**
 * URLs that must NOT trigger the "always show first view on app start" navigation.
 *
 * Matches the Home Assistant settings area — paths under `/config` (except `/config/dashboard`,
 * which is a regular dashboard) and under `/hassio` (apps).
 */
private val FIRST_VIEW_EXCLUDED_URL_REGEX =
    """.*://.*/(config/(?!\bdashboard\b)|hassio)/*.*""".toRegex()

/**
 * ViewModel for frontend screen.
 *
 * Handles loading the Home Assistant WebView, authentication, external bus communication,
 * and error handling. Implements [FrontendConnectionErrorStateProvider] to enable use of the shared error screen.
 *
 * This ViewModel acts as an orchestrator that delegates to specialized managers.
 */
@HiltViewModel
internal class FrontendViewModel @VisibleForTesting constructor(
    initialServerId: Int,
    initialTarget: FrontendTarget,
    webViewClientFactory: HAWebViewClientFactory,
    private val frontendBusObserver: FrontendBusObserver,
    private val externalBusRepository: FrontendExternalBusRepository,
    private val serverManager: ServerManager,
    private val urlManager: FrontendUrlManager,
    private val connectivityCheckRepository: ConnectivityCheckRepository,
    private val permissionManager: PermissionManager,
    frontendJsBridgeFactory: FrontendJsBridgeFactory,
    private val downloadManager: FrontendDownloadManager,
    private val gestureManager: FrontendGestureManager,
    private val prefsRepository: PrefsRepository,
    private val dialogManager: FrontendDialogManager,
    private val fileChooserHandler: FrontendFileChooserHandler,
    httpAuthHandler: FrontendHttpAuthHandler,
    private val exoPlayerManager: FrontendExoPlayerManager,
    private val improvHandler: FrontendImprovHandler,
    private val barcodeScannerHandler: FrontendBarcodeScannerHandler,
    private val matterThreadHandler: FrontendMatterThreadHandler,
    private val webRtcHandler: FrontendWebRtcHandler,
    private val keyChainRepository: KeyChainRepository,
    nightModeManager: NightModeManager,
    private val sessionManager: ServerSessionManager,
) : ViewModel(),
    FrontendConnectionErrorStateProvider {

    @Inject
    constructor(
        savedStateHandle: SavedStateHandle,
        webViewClientFactory: HAWebViewClientFactory,
        frontendBusObserver: FrontendBusObserver,
        externalBusRepository: FrontendExternalBusRepository,
        serverManager: ServerManager,
        urlManager: FrontendUrlManager,
        connectivityCheckRepository: ConnectivityCheckRepository,
        permissionManager: PermissionManager,
        frontendJsBridgeFactory: FrontendJsBridgeFactory,
        downloadManager: FrontendDownloadManager,
        gestureManager: FrontendGestureManager,
        prefsRepository: PrefsRepository,
        dialogManager: FrontendDialogManager,
        fileChooserHandler: FrontendFileChooserHandler,
        httpAuthHandler: FrontendHttpAuthHandler,
        exoPlayerManager: FrontendExoPlayerManager,
        improvHandler: FrontendImprovHandler,
        barcodeScannerHandler: FrontendBarcodeScannerHandler,
        matterThreadHandler: FrontendMatterThreadHandler,
        webRtcHandler: FrontendWebRtcHandler,
        keyChainRepository: KeyChainRepository,
        nightModeManager: NightModeManager,
        sessionManager: ServerSessionManager,
    ) : this(
        initialServerId = savedStateHandle.toRoute<FrontendRoute>().serverId,
        initialTarget = savedStateHandle.toRoute<FrontendRoute>().target,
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
        barcodeScannerHandler = barcodeScannerHandler,
        matterThreadHandler = matterThreadHandler,
        webRtcHandler = webRtcHandler,
        keyChainRepository = keyChainRepository,
        nightModeManager = nightModeManager,
        sessionManager = sessionManager,
    )

    /**
     * Manages the frontend view state with protection against transitions out of unrecoverable states.
     *
     * Once a [FrontendConnectionError.Unrecoverable] is set, the current state is
     * fundamentally broken and no state transition can recover from it. All subsequent
     * [update] calls are ignored to prevent URL emissions, message results, or timeouts
     * from hiding the error screen.
     */
    @OptIn(ExperimentalForInheritanceCoroutinesApi::class)
    private class ViewStateManager(
        initialState: FrontendViewState,
        private val _state: MutableStateFlow<FrontendViewState> = MutableStateFlow(initialState),
    ) : StateFlow<FrontendViewState> by _state.asStateFlow() {

        /**
         * Updates the view state using the given [transform] function.
         *
         * If the current state is an [FrontendConnectionError] with an [FrontendConnectionError.Unrecoverable],
         * the update is silently ignored because the state cannot be recovered.
         */
        fun update(transform: (FrontendViewState) -> FrontendViewState) {
            _state.update { currentState ->
                if (currentState is FrontendViewState.Error &&
                    currentState.error is FrontendConnectionError.Unrecoverable
                ) {
                    Timber.w("Ignoring state transition: unrecoverable error present")
                    return
                }
                transform(currentState)
            }
        }
    }

    private val _viewState = ViewStateManager(
        FrontendViewState.LoadServer(
            serverId = initialServerId,
            target = initialTarget,
        ),
    )
    val viewState: StateFlow<FrontendViewState> = _viewState

    private val _connectivityCheckState = MutableStateFlow(ConnectivityCheckState())
    override val connectivityCheckState: StateFlow<ConnectivityCheckState> = _connectivityCheckState.asStateFlow()

    private val _events = Channel<FrontendEvent>(Channel.BUFFERED)
    val events: Flow<FrontendEvent> = _events.receiveAsFlow()

    private val isScreenStarted = MutableStateFlow(true)

    private val _webViewActions = MutableSharedFlow<WebViewAction>(extraBufferCapacity = 1)
    val webViewActions: Flow<WebViewAction> = merge(_webViewActions, frontendBusObserver.webViewActions())

    /**
     * Latest device safe-area insets reported by the screen, reapplied to the frontend on connect and
     * after each page load. Null until the screen first reports them.
     *
     * Only accessed on the main thread: writes come from the Compose reporter effect and reads run in
     * [viewModelScope] (the main dispatcher), so no additional synchronization is needed.
     */
    private var latestSafeAreaInsets: SafeAreaInsets? = null

    /** URL loaded in the WebView. */
    private val webViewUrlFlow: StateFlow<String?> =
        _viewState.map { it.url }
            .distinctUntilChanged()
            .stateIn(viewModelScope, SharingStarted.Eagerly, _viewState.value.url)

    /** URL shown on the error screen, see [FrontendViewState.Error.displayUrl]. */
    override val urlFlow: StateFlow<String?> =
        _viewState.map { it.shownUrl }
            .distinctUntilChanged()
            .stateIn(viewModelScope, SharingStarted.Eagerly, _viewState.value.shownUrl)

    override val errorFlow: StateFlow<FrontendConnectionError?> =
        _viewState.map { state -> (state as? FrontendViewState.Error)?.error }
            .distinctUntilChanged()
            .stateIn(viewModelScope, SharingStarted.Eagerly, (_viewState.value as? FrontendViewState.Error)?.error)

    /**
     * JavaScript bridge for communication between the WebView and native code.
     *
     * Must be attached to the WebView via [io.homeassistant.companion.android.frontend.js.FrontendJsBridge.attachToWebView].
     */
    val frontendJsCallback: FrontendJsCallback = frontendJsBridgeFactory.create(
        scope = viewModelScope,
        stateProvider = { BridgeState(serverId = viewState.value.serverId, url = viewState.value.url) },
    )

    private val webViewClient = SuspendLazy {
        webViewClientFactory.create(
            currentUrlFlow = webViewUrlFlow,
            onFrontendError = ::onError,
            onCrash = ::onRetry,
            onPageFinished = ::onPageFinished,
            onPageStarted = { onPageStarted() },
            onUrlIntercepted = { uri, _, isForMainFrame -> onUrlIntercepted(uri, isForMainFrame) },
            onReceivedHttpAuthRequest = { handler, host, resource, realm ->
                viewModelScope.launch {
                    if (httpAuthHandler.handleAuthRequest(handler, host = host, resource = resource, realm = realm) ==
                        HttpAuthResult.Cancelled
                    ) {
                        _events.send(FrontendEvent.ShowSnackbar(commonR.string.auth_cancel))
                    }
                }
            },
            onCanGoBackChanged = { canGoBack ->
                // Only meaningful while the dashboard is shown; in any other state the WebView is hidden
                // behind an overlay, so the flag is dropped with the state.
                _viewState.update { state ->
                    if (state is FrontendViewState.Content) state.copy(canGoBack = canGoBack) else state
                }
            },
            onSubresourceSslError = { url ->
                // Only the host is shown: it is what the certificate failed for, and the rest of the URL
                // would overflow the snackbar.
                val host = url?.toHttpUrlOrNull()?.host
                _events.trySend(
                    if (host != null) {
                        FrontendEvent.ShowSnackbar(
                            commonR.string.error_ssl_subresource_host,
                            formatArgs = listOf(host),
                        )
                    } else {
                        FrontendEvent.ShowSnackbar(commonR.string.error_ssl_subresource)
                    },
                )
            },
        )
    }

    /**
     * Returns the WebViewClient, creating it on first call.
     */
    suspend fun getWebViewClient(): HAWebViewClient = webViewClient.get()

    /**
     * Primes the TLS client certificate for [url]'s host before the WebView loads it, when a
     * client certificate is configured. No-op for other URLs (e.g. about:blank) or without a
     * certificate.
     *
     * Without priming, on servers requiring a TLS client certificate (mTLS), the first load after
     * a process start always fails and shows the retry screen. Three facts combine into that
     * failure:
     * - On a fresh process the frontend's app shell is served by its service worker without any
     *   network fetch, so loading the page negotiates nothing.
     * - The frontend's WebSocket is then the first connection to reach the server.
     * - Chromium cannot invoke [android.webkit.WebViewClient.onReceivedClientCertRequest] during
     *   a WebSocket handshake, so that connection fails instead of asking for the certificate.
     *
     * Requesting a small resource first ([WebViewAction.PingUrl]) makes the
     * certificate negotiation happen on a regular request, and Chromium caches the selection per
     * host for the rest of the process, so the frontend's WebSocket reuses it.
     *
     * The Screen must call this after setting the WebViewClient and before `loadUrl`: the
     * certificate request must land in [HAWebViewClient], since the default client's cancel would
     * be remembered as a denial for the whole process. Waits at most [WebViewAction.PingUrl.PING_TIMEOUT]
     * so an unreachable server cannot delay the load; every failure mode degrades to loading
     * without priming, which the load's own error handling reports, never to a broken state.
     */
    suspend fun prepareUrlLoad(url: String) {
        val manifestUrl = url.toHttpUrlOrNull()?.resolve("/manifest.json") ?: return
        if (keyChainRepository.getClientCertProvider().certificate == null) return

        val action = WebViewAction.PingUrl(manifestUrl.toString())
        // An emission without subscribers is dropped: on a cold start this can run before the
        // Screen's action collector has subscribed, so wait for the subscription first.
        _webViewActions.subscriptionCount.first { it > 0 }
        _webViewActions.emit(action)
        try {
            action.await()
        } catch (e: TimeoutCancellationException) {
            Timber.w(e, "TLS client certificate priming timed out, loading the frontend anyway")
        }
    }

    /** The current pending file chooser request from the WebView, or null if none. */
    val pendingFileChooser: StateFlow<FileChooserRequest?> = fileChooserHandler.pendingFileChooser

    /** The current pending permission request that needs user approval, or null if none. */
    val pendingPermissionRequest = permissionManager.pendingPermissionRequest

    /** The current pending dialog over the WebView, or null if none. */
    val pendingDialog = dialogManager.pendingDialog

    private var connectivityCheckJob: Job? = null

    /** Job tracking the urlFlow collection - cancelled when switching servers. */
    private var urlFlowJob: Job? = null

    /** Job classifying an intercepted navigation - cancelled by any newer navigation or load. */
    private var interceptedNavigationJob: Job? = null

    /** Job relaunching the app once the displayed server is removed. */
    private var serverRemovalJob: Job? = null

    /** Job tracking the zoom settings flow collection - restarted on each page load. */
    private var zoomObserverJob: Job? = null

    /**
     * Entity whose more-info dialog must be opened via JavaScript once the page finishes loading.
     * Set for servers older than HA 2025.6 (see [UrlLoadResult.Success.moreInfoEntityId]) and
     * cleared after it is dispatched in [onPageFinished].
     */
    private var pendingMoreInfoEntityId: String? = null

    /**
     * Target of the load in progress, opened again when the load is retried or restarted.
     * [FrontendTarget.Default] once the content is shown.
     */
    private var retryTarget: FrontendTarget = FrontendTarget.Default

    /**
     * The [FrontendWebViewSettings] built from the user's preferences, null until they are read.
     *
     * Lives outside [FrontendViewState] because the WebView is rendered during `Loading`,
     * `Content`, and `Error` states, and all three states need the value. The screen holds the
     * first URL load until the value is known and reloads the page when it changes afterwards.
     */
    val webViewSettings: StateFlow<FrontendWebViewSettings?> = flow {
        emitAll(prefsRepository.autoPlayVideoFlow().map { FrontendWebViewSettings(autoPlayVideo = it) })
    }.stateIn(viewModelScope, SharingStarted.Eagerly, initialValue = null)

    /** Whether the WebView is debuggable per the developer setting, null until the pref is read. */
    val webViewDebugEnabled: StateFlow<Boolean?> = flow {
        emitAll(prefsRepository.webViewDebugFlow())
    }.stateIn(viewModelScope, SharingStarted.Eagerly, initialValue = null)

    /** The user's theme preference, null until the pref is read. */
    val nightModeTheme: StateFlow<NightModeTheme?> = flow {
        emitAll(nightModeManager.getCurrentNightModeFlow())
    }.stateIn(viewModelScope, SharingStarted.Eagerly, initialValue = null)

    /**
     * The user's "Screen orientation" preference.
     *
     * Applied by the screen to the hosting activity's `requestedOrientation` so the dashboard
     * obeys the user's portrait/landscape/system preference. Exposed as a [StateFlow] so the
     * screen can read the current value synchronously when first attaching and react to changes.
     */
    val screenOrientation: StateFlow<ScreenOrientation> = flow {
        emitAll(prefsRepository.screenOrientationFlow())
    }.stateIn(viewModelScope, SharingStarted.Eagerly, initialValue = ScreenOrientation.SYSTEM)

    /**
     * The user's "Keep screen on" preference.
     *
     * Applied by the screen to the hosting window so the device does not lock while the
     * WebView is active. Exposed as a [StateFlow] so the screen can read the current value
     * synchronously when first attaching to the window and react to subsequent changes.
     */
    val keepScreenOnEnabled: StateFlow<Boolean> = flow {
        emitAll(prefsRepository.keepScreenOnFlow())
    }.stateIn(viewModelScope, SharingStarted.Eagerly, initialValue = false)

    /**
     * Whether the frontend currently wants the Improv BLE scan running. Observed by
     * [io.homeassistant.companion.android.frontend.FrontendScreen] to drive a lifecycle-bound
     * collect that keeps the scan alive while the screen is RESUMED and tears it down on
     * navigation or pause.
     */
    val improvScanRequested: StateFlow<Boolean> = improvHandler.scanRequested

    init {
        viewModelScope.launch {
            _viewState.collect { state ->
                Timber.d("Frontend state: ${state.logDescription()}")
                if (state is FrontendViewState.LoadServer) loadServer(state.serverId, state.target)
                releaseExoPlayerIfLeavingContent(state)
            }
        }

        viewModelScope.launch {
            // Timeout watcher - collectLatest cancels the countdown when the state leaves Loading
            // or the screen stops, and restarts it from zero when watching resumes.
            combine(_viewState, isScreenStarted) { state, screenStarted ->
                state is FrontendViewState.Loading && screenStarted
            }.collectLatest { watchTimeout ->
                if (watchTimeout) watchLoadingTimeout()
            }
        }

        viewModelScope.launch {
            frontendBusObserver.messageResults().collect { result ->
                handleMessageResult(result)
            }
        }

        viewModelScope.launch {
            var wasFullScreen = false
            exoPlayerManager.state.collect { exoState ->
                if (wasFullScreen && exoState == null) {
                    _events.send(FrontendEvent.RequestFullscreen(fullscreen = false))
                }
                wasFullScreen = exoState?.isFullScreen == true
                _viewState.update { currentState ->
                    if (currentState is FrontendViewState.Content) {
                        currentState.copy(exoPlayerState = exoState)
                    } else {
                        currentState
                    }
                }
            }
        }

        viewModelScope.launch {
            improvHandler.uiState.collect { improvUiState ->
                _viewState.update { currentState ->
                    if (currentState is FrontendViewState.Content) {
                        currentState.copy(improvUiState = improvUiState)
                    } else {
                        currentState
                    }
                }
            }
        }

        viewModelScope.launch {
            improvHandler.events.collect { event ->
                when (event) {
                    is FrontendImprovHandler.Event.ReloadAtPath -> {
                        startLoad(serverId = event.serverId, target = FrontendTarget.Path(event.path))
                    }
                }
            }
        }

        viewModelScope.launch {
            barcodeScannerHandler.state.collect { barcodeState ->
                _viewState.update { currentState ->
                    if (currentState is FrontendViewState.Content) {
                        currentState.copy(barcodeScanner = barcodeState)
                    } else {
                        currentState
                    }
                }
            }
        }

        collectMatterThreadEvents()
        relaunchWhenServerRemoved()
    }

    override fun onCleared() {
        exoPlayerManager.close()
        // viewModelScope is already cancelling, which stops the session collectors but does not
        // release their native peer connections; run the release on a short-lived scope that
        // outlives it.
        val cleanupScope = CoroutineScope(Dispatchers.Main.immediate)
        cleanupScope.launch { webRtcHandler.stopAll() }.invokeOnCompletion { cleanupScope.cancel() }
    }

    /**
     * Runs connectivity checks against the current server URL.
     * Results are emitted to [connectivityCheckState].
     */
    override fun runConnectivityChecks() {
        connectivityCheckJob?.cancel()
        connectivityCheckJob = viewModelScope.launch { collectConnectivityChecks() }
    }

    /** Runs the checks, emitting them to [connectivityCheckState], and returns the final state. */
    private suspend fun collectConnectivityChecks(): ConnectivityCheckState? = connectivityCheckRepository.runChecks(
        _viewState.value.let { state -> (state.loadRequest as? LoadRequest.Frontend)?.url ?: state.shownUrl },
    )
        .onEach { state -> _connectivityCheckState.value = state }
        .lastOrNull()

    /**
     * Runs the connectivity checks and reloads only when they all pass, so the error screen stays
     * in place while the server is still down. The error shows [whileRetrying] actions meanwhile.
     */
    private fun refreshWhenReachable() {
        val errorState = _viewState.value as? FrontendViewState.Error ?: return
        val retryingState = errorState.copy(actions = errorState.actions.whileRetrying())
        connectivityCheckJob?.cancel()
        connectivityCheckJob = viewModelScope.launch {
            _viewState.update { state -> if (state == errorState) retryingState else state }
            try {
                val checks = collectConnectivityChecks()
                val isReachable = checks?.isComplete == true && !checks.hasFailure
                if (isReachable && _viewState.value == retryingState) startLoad(target = retryTarget)
            } finally {
                _viewState.update { state -> if (state == retryingState) errorState else state }
            }
        }
    }

    /**
     * Builds an [HAWebChromeClient] wired to this ViewModel for permission/JS handling, while
     * delegating WebView fullscreen view ownership to the caller.
     *
     * The fullscreen [android.view.View] handed over by `onShowCustomView` is bound to the
     * WebView's Activity context. Holding it in ViewModel state would leak that Activity across
     * configuration changes, so the caller (a Composable) keeps the View in screen-scoped state
     * and supplies setters via [onShowCustomView] and [onHideCustomView]. The ViewModel still
     * owns the system-fullscreen request and emits [FrontendEvent.RequestFullscreen] on the
     * caller's behalf.
     */
    fun createWebChromeClient(onShowCustomView: (View) -> Unit, onHideCustomView: () -> Unit): HAWebChromeClient =
        HAWebChromeClient(
            onPermissionRequest = { request ->
                viewModelScope.launch {
                    permissionManager.onWebViewPermissionRequest(request)
                }
            },
            onJsConfirm = { message, jsResult ->
                viewModelScope.launch {
                    if (dialogManager.showConfirm(message)) jsResult.confirm() else jsResult.cancel()
                }
                true
            },
            onShowFileChooser = { filePathCallback, fileChooserParams ->
                viewModelScope.launch {
                    filePathCallback.onReceiveValue(fileChooserHandler.pickFiles(fileChooserParams))
                }
                true
            },
            onShowCustomView = { view ->
                onShowCustomView(view)
                _events.trySend(FrontendEvent.RequestFullscreen(fullscreen = true))
            },
            onHideCustomView = {
                onHideCustomView()
                _events.trySend(FrontendEvent.RequestFullscreen(fullscreen = false))
            },
        )

    fun onScreenStartedChanged(started: Boolean) {
        Timber.d("Frontend screen started: $started")
        val resumed = started && !isScreenStarted.value
        isScreenStarted.value = started
        if (resumed) reloadOnResume()
    }

    /**
     * Loads again when the screen resumes on a state that cannot recover on its own:
     * - The external-bus handshake is still pending. A frontend whose connection attempt failed
     * while the app was in the background never retries, so only a new navigation to the same
     * [FrontendViewState.Loading.target] can complete it.
     * - The session was revoked and has been replaced in the meantime, which is the case after
     * logging in again.
     */
    private fun reloadOnResume() {
        when (val state = _viewState.value) {
            is FrontendViewState.Loading if !state.connected -> {
                startLoad(serverId = state.serverId, target = state.target)
            }

            is FrontendViewState.Error if state.error is FrontendConnectionError.SessionRevoked -> {
                viewModelScope.launch {
                    if (sessionManager.isSessionConnected(state.serverId) && _viewState.value == state) onRetry()
                }
            }

            else -> Unit
        }
    }

    fun onRetry() {
        startLoad(target = retryTarget)
    }

    /**
     * Handles a tap on a recovery action of the connection-error screen (see `errorActions`).
     */
    fun onErrorAction(intent: ErrorActionIntent) {
        when (intent) {
            ErrorActionIntent.RemoveServerAndRelaunch -> viewModelScope.launch {
                // we can relaunch right away no need of the serverRemovalJob
                serverRemovalJob?.cancel()
                serverManager.removeServer(_viewState.value.serverId)
                _events.send(FrontendEvent.Relaunch)
            }

            ErrorActionIntent.ClearKeychainAndRelaunch -> viewModelScope.launch {
                keyChainRepository.clear()
                _events.send(FrontendEvent.Relaunch)
            }

            ErrorActionIntent.LogInAgain -> viewModelScope.launch { navigateToReauthentication() }

            ErrorActionIntent.GoToSettings -> _events.trySend(FrontendEvent.NavigateToSettings)

            ErrorActionIntent.OpenSecuritySettings -> _events.trySend(FrontendEvent.OpenSecuritySettings)

            ErrorActionIntent.UpdateWebView -> _events.trySend(FrontendEvent.UpdateWebView)

            ErrorActionIntent.Refresh -> onRetry()

            ErrorActionIntent.RefreshWhenReachable -> refreshWhenReachable()

            ErrorActionIntent.Wait -> _viewState.update { state ->
                val loadRequest = state.loadRequest
                if (state is FrontendViewState.Error && loadRequest is LoadRequest.Frontend) {
                    FrontendViewState.Loading(
                        serverId = state.serverId,
                        loadRequest = loadRequest,
                        target = retryTarget,
                    )
                } else {
                    state
                }
            }
        }
    }

    /**
     * Called when the system WebView fails to initialize.
     *
     * Transitions to [FrontendViewState.Error] with a [FrontendConnectionError.Unrecoverable.WebViewCreationError]
     * so the error screen is displayed with guidance to update the system WebView.
     */
    fun onWebViewCreationFailed(throwable: Throwable) {
        onError(FrontendConnectionError.Unrecoverable.WebViewCreationError(throwable = throwable))
    }

    fun onShowSecurityLevelScreen() {
        _viewState.update {
            FrontendViewState.SecurityLevelRequired(serverId = it.serverId)
        }
    }

    fun switchServer(serverId: Int) {
        startLoad(serverId = serverId)
    }

    /**
     * Called from the security level configuration screen after the user makes a choice or discard.
     * The actual saving of the preference is handled by [io.homeassistant.companion.android.onboarding.locationforsecureconnection.LocationForSecureConnectionViewModel].
     */
    fun onSecurityLevelDone() {
        val serverId = _viewState.value.serverId
        urlManager.onSecurityLevelShown(serverId)
        startLoad(serverId = serverId)
    }

    /**
     * Handles a download request from the WebView.
     *
     * On pre-Q devices, awaits the storage permission via [PermissionManager.checkStoragePermissionForDownload]
     * before proceeding. If the user declines, the download is silently dropped.
     *
     * Delegates to [FrontendDownloadManager] to dispatch the download based on URI scheme, then
     * processes the [DownloadResult] to emit appropriate UI events.
     *
     * @param url The URL of the file to download
     * @param contentDisposition The Content-Disposition header value
     * @param mimetype The MIME type of the file
     */
    fun onDownloadRequested(url: String, contentDisposition: String, mimetype: String) {
        viewModelScope.launch {
            if (!permissionManager.checkStoragePermissionForDownload()) return@launch

            val result = downloadManager.downloadFile(
                url = url,
                contentDisposition = contentDisposition,
                mimetype = mimetype,
                serverId = viewState.value.serverId,
            )
            handleDownloadResult(result)
        }
    }

    /**
     * Called by the host after the NFC tag-write flow completes.
     *
     * Sends a `result` response back to the frontend correlated by [messageId]. Matches the legacy
     * behavior of always reporting `success = true` with an empty payload: the underlying
     * `NfcSetupActivity` only returns a non-zero result code on successful write, and the frontend
     * silently ignores responses whose id it no longer tracks.
     *
     * @param messageId The correlation id received back from the activity result. Corresponds to
     *   the id of the originating `tag/write` request on success, or `0` (`RESULT_CANCELED`) on
     *   cancellation.
     */
    fun onNfcWriteCompleted(messageId: Int) {
        viewModelScope.launch {
            externalBusRepository.send(SuccessResultMessage(messageId))
        }
    }

    /**
     * Handles a swipe gesture detected on the WebView.
     *
     * @param direction The swipe direction
     * @param pointerCount Number of pointers in the gesture
     */
    fun onGesture(direction: GestureDirection, pointerCount: Int) {
        viewModelScope.launch {
            val result = gestureManager.handleGesture(
                serverId = _viewState.value.serverId,
                direction = direction,
                pointerCount = pointerCount,
            )
            handleGestureResult(result)
        }
    }

    /**
     * Called when the ExoPlayer fullscreen state changes.
     *
     * Updates the player UI state and emits a [FrontendEvent.RequestFullscreen] so the
     * host activity can decide the actual system bar visibility.
     */
    fun onExoPlayerFullscreenChanged(isFullScreen: Boolean) {
        exoPlayerManager.onFullscreenChanged(isFullScreen)
        _events.trySend(FrontendEvent.RequestFullscreen(isFullScreen))
    }

    /**
     * Forwards a scanned code to the manager, which replies to the frontend.
     * The scanner stays open until the frontend sends bar_code/close.
     */
    fun onBarcodeScanned(rawValue: String, format: BarcodeFormat) {
        viewModelScope.launch { barcodeScannerHandler.onScanned(rawValue, format) }
    }

    /** Forwards a scanner cancellation (close icon / back press = false, alternative option = true). */
    fun onBarcodeCancelled(forAction: Boolean) {
        viewModelScope.launch { barcodeScannerHandler.onCancelled(forAction) }
    }

    /**
     * Called when the host activity stops (the frontend leaves the foreground). Ends any mic talk-back
     * session. When the user enabled "always show first view on app start", resets the frontend to its
     * default dashboard — unless the user is in the Home Assistant settings or add-ons area.
     *
     * Dispatched on the non-immediate Main dispatcher on purpose: this runs during the activity's
     * `ON_STOP`, before [LifecycleHandler.onActivityStopped] has decremented its activity count, so
     * posting the work lets those stop callbacks finish first and [LifecycleHandler.isAppInBackground]
     * reads an up-to-date value for the dashboard reset. The mic teardown does not need that value: it
     * happens on any stop, so opening another of our own activities (e.g. NFC write) still ends it.
     */
    fun onLeavingApp(currentUrl: String?) {
        viewModelScope.launch(Dispatchers.Main) {
            webRtcHandler.stopAll(notifyFrontend = true)

            if (!LifecycleHandler.isAppInBackground()) return@launch
            if (!prefsRepository.isAlwaysShowFirstViewOnAppStartEnabled()) return@launch
            if (!shouldShowFirstView(currentUrl)) return@launch
            navigateToDefaultDashboard(_viewState.value.serverId)
        }
    }

    /**
     * Forwarded ActivityResult after a Matter/Thread Play Services
     * intent completes.
     */
    fun onMatterThreadIntentResult(result: ActivityResult) {
        viewModelScope.launch { matterThreadHandler.onMatterThreadIntentResult(result) }
    }

    private suspend fun handleGestureResult(result: GestureResult) {
        when (result) {
            is GestureResult.Navigate -> _events.send(result.event)
            is GestureResult.PerformWebViewAction -> _webViewActions.emit(result.action)
            is GestureResult.SwitchServer -> switchServer(result.serverId)
            is GestureResult.NavigateToDefaultDashboard -> navigateToDefaultDashboard(_viewState.value.serverId)
            is GestureResult.OpenInBrowser -> openCurrentPageInBrowser()
            is GestureResult.Forwarded, is GestureResult.Ignored -> { /* no-op */ }
        }
    }

    /** Get the webview's current URL, and open it in the device's browser app. */
    private suspend fun openCurrentPageInBrowser() {
        val getCurrentUri = WebViewAction.ReadCurrentUriForExternal()
        _webViewActions.emit(getCurrentUri)
        val uri = getCurrentUri.await()

        if (uri != null) {
            val openEvent = FrontendEvent.OpenExternalLink(uri)
            _events.send(openEvent)
        } else {
            Timber.w("Open in browser requested but current URI couldn't be read")
        }
    }

    /**
     * Clears the WebView history and navigates the frontend to the server's default dashboard.
     *
     * Uses the `navigate` external bus command on Home Assistant 2025.6+, falling back to a
     * sidebar-click script ([WebViewAction.NavigateToDefaultPanelViaSidebar]) on older servers that
     * do not support it. History is cleared first (and awaited) so the back stack is reset before
     * the navigation lands.
     */
    private suspend fun navigateToDefaultDashboard(serverId: Int) {
        val clearHistory = WebViewAction.ClearHistory()
        _webViewActions.emit(clearHistory)
        clearHistory.await()

        val version = serverManager.getServer(serverId)?.version
        if (NavigateToMessage.isAvailable(version)) {
            externalBusRepository.send(NavigateToMessage(path = "/", replace = true))
        } else {
            // Deliberate use of the deprecated legacy fallback for servers without `navigate` support.
            @Suppress("DEPRECATION")
            _webViewActions.emit(WebViewAction.NavigateToDefaultPanelViaSidebar())
        }
    }

    /**
     * Returns `true` when, on leaving the app, the frontend should be reset to its default dashboard
     * (the "first view"). Returns `false` for a missing URL and for the Home Assistant settings and
     * add-ons areas, where the user should return to where they were.
     */
    private fun shouldShowFirstView(url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        return !url.matches(FIRST_VIEW_EXCLUDED_URL_REGEX)
    }

    /**
     * Releases the ExoPlayer whenever the view state is anything other than [FrontendViewState.Content].
     *
     * The overlay only makes sense while the frontend WebView is interactive, so leaving
     * Content (server switch, error, retry) must tear the player down to avoid stale audio
     * or network usage.
     */
    private fun releaseExoPlayerIfLeavingContent(state: FrontendViewState) {
        if (state !is FrontendViewState.Content) {
            exoPlayerManager.close()
        }
    }

    /**
     * Awaits the [CONNECTION_TIMEOUT] and emits a [FrontendConnectionError.ExternalBusTimeout] if the
     * frontend has not completed its external-bus handshake (left [FrontendViewState.Loading]) by then.
     * When the handshake is done ([FrontendViewState.Loading.connected]) but the frontend never reports
     * that it finished rendering, the content is shown anyway.
     */
    private suspend fun watchLoadingTimeout() {
        delay(CONNECTION_TIMEOUT)

        val state = _viewState.value
        if (state !is FrontendViewState.Loading) return

        if (state.connected) {
            showContent()
        } else {
            onError(FrontendConnectionError.ExternalBusTimeout)
        }
    }

    private fun startLoad(serverId: Int = _viewState.value.serverId, target: FrontendTarget = FrontendTarget.Default) {
        interceptedNavigationJob?.cancel()
        _viewState.update { FrontendViewState.LoadServer(serverId = serverId, target = target) }
    }

    private fun loadServer(serverId: Int, target: FrontendTarget) {
        retryTarget = target
        urlFlowJob?.cancel()
        urlFlowJob = viewModelScope.launch {
            permissionManager.checkLocalNetworkPermission()
            urlManager.serverUrlFlow(serverId = serverId, target = target).collect { result ->
                handleUrlResult(result)
            }
        }
    }

    /** Opens the authentication flow on the current URL of the displayed server. */
    private suspend fun navigateToReauthentication() {
        // The displayed server can be removed in the meantime
        val serverId = serverManager.getServer(_viewState.value.serverId)?.id
        val url = serverId?.let { serverManager.connectionStateProvider(it).urlFlow().firstUrlOrNull() }
        val event = if (serverId == null || url == null) {
            Timber.w("No URL to log in again to the displayed server")
            FrontendEvent.ShowSnackbar(commonR.string.error_connection_failed)
        } else {
            FrontendEvent.NavigateToReauthentication(serverId = serverId, url = url.toString())
        }
        _events.send(event)
    }

    /**
     * Relaunches the app when the displayed server gets removed, for instance from the settings.
     * Waits for the screen to be started to not take the user out of the screen covering this one.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    private fun relaunchWhenServerRemoved() {
        serverRemovalJob = viewModelScope.launch {
            val isServerRemoved = _viewState.map { it.serverId }
                .distinctUntilChanged()
                .flatMapLatest { serverId ->
                    serverManager.serversFlow
                        .map { servers -> servers.none { it.id == serverId } }
                        // A server that never existed is reported by the URL loading
                        .dropWhile { isMissing -> isMissing }
                        .onStart { emit(false) }
                }

            combine(isServerRemoved, isScreenStarted) { removed, started -> removed && started }.first { it }
            Timber.i("Displayed server has been removed, relaunching")
            _events.send(FrontendEvent.Relaunch)
        }
    }

    /**
     * Bridges [matterThreadHandler] events onto the ViewModel's [FrontendEvent] stream so
     * the screen only has one event flow to collect.
     */
    private fun collectMatterThreadEvents() {
        viewModelScope.launch {
            matterThreadHandler.events.collect { event ->
                _events.send(
                    when (event) {
                        is FrontendMatterThreadHandler.Event.LaunchIntent ->
                            FrontendEvent.LaunchMatterThreadIntent(event.intentSender)
                        is FrontendMatterThreadHandler.Event.ShowSnackbar ->
                            FrontendEvent.ShowSnackbar(
                                messageResId = event.snackbar.messageRes,
                                action = event.snackbar.helpUrl?.let { url ->
                                    FrontendEvent.ShowSnackbar.Action(
                                        labelResId = commonR.string.get_help,
                                        event = FrontendEvent.OpenExternalLink(url.toUri()),
                                    )
                                },
                            )
                    },
                )
            }
        }
    }

    private suspend fun handleMessageResult(result: FrontendHandlerEvent) {
        when (result) {
            is FrontendHandlerEvent.Connected -> onConnected()

            is FrontendHandlerEvent.Disconnected -> {
                Timber.d("Frontend external bus disconnected")
                // Frontend WebSocket disconnected, stopping the WebRTC stream and notify the frontend.
                webRtcHandler.stopAll(notifyFrontend = true)
                // TODO Proper handling of disconnection is not yet implemented https://github.com/home-assistant/android/issues/7899
            }

            is FrontendHandlerEvent.StartWebRtcStream -> viewModelScope.launch {
                webRtcHandler.start(
                    scope = viewModelScope,
                    serverId = viewState.value.serverId,
                    messageId = result.messageId,
                    streamType = result.streamType,
                    entityId = result.entityId,
                )
            }

            is FrontendHandlerEvent.StopWebRtcStream ->
                viewModelScope.launch { webRtcHandler.stop(result.sessionId) }

            is FrontendHandlerEvent.Loaded -> showContent()

            is FrontendHandlerEvent.ThemeUpdated -> {
                viewModelScope.launch { updateThemeColors() }
            }

            is FrontendHandlerEvent.OpenSettings -> {
                _events.send(FrontendEvent.NavigateToSettings)
            }

            is FrontendHandlerEvent.OpenAssistSettings -> {
                _events.send(FrontendEvent.NavigateToAssistSettings)
            }

            is FrontendHandlerEvent.ShowAssist -> {
                _events.send(
                    FrontendEvent.NavigateToAssist(
                        serverId = _viewState.value.serverId,
                        pipelineId = result.pipelineId,
                        startListening = result.startListening,
                    ),
                )
            }

            is FrontendHandlerEvent.PerformHaptic -> {
                _webViewActions.emit(WebViewAction.Haptic(result.hapticType))
            }

            is FrontendHandlerEvent.AuthError -> {
                onError(result.error)
            }

            is FrontendHandlerEvent.DownloadCompleted -> {
                handleDownloadResult(result.result)
            }

            is FrontendHandlerEvent.WriteNfcTag -> {
                _events.send(FrontendEvent.NavigateToNfcWrite(messageId = result.messageId, tagId = result.tagId))
            }

            is FrontendHandlerEvent.ExoPlayerAction -> {
                exoPlayerManager.handle(result)
            }

            is FrontendHandlerEvent.StartImprovScan -> improvHandler.onStartImprovScan()

            is FrontendHandlerEvent.ConfigureImprovDevice ->
                improvHandler.onConfigureImprovDevice(result.deviceName)

            is FrontendHandlerEvent.EntityAddToExecuted -> {
                result.event?.let { _events.send(it) }
            }

            is FrontendHandlerEvent.StartMatterCommissioning -> {
                viewModelScope.launch { matterThreadHandler.onStartMatterCommissioning() }
            }

            is FrontendHandlerEvent.StartMatterSharing -> {
                viewModelScope.launch {
                    matterThreadHandler.onStartMatterSharing(messageId = result.messageId, payload = result.payload)
                }
            }

            is FrontendHandlerEvent.ImportThreadCredentials -> {
                viewModelScope.launch {
                    matterThreadHandler.onImportThreadCredentials(serverId = _viewState.value.serverId)
                }
            }

            is FrontendHandlerEvent.StoreThreadCredentialsInPlatformKeychain -> {
                viewModelScope.launch {
                    matterThreadHandler.onStoreThreadCredentialsInPlatformKeychain(
                        serverId = _viewState.value.serverId,
                        borderAgentId = result.borderAgentId,
                        tlv = result.tlv,
                    )
                }
            }

            is FrontendHandlerEvent.ShowBarcodeScanner -> barcodeScannerHandler.show(
                messageId = result.messageId,
                title = result.title,
                description = result.description,
                alternativeOptionLabel = result.alternativeOptionLabel,
            )

            is FrontendHandlerEvent.NotifyBarcodeScanner -> viewModelScope.launch {
                barcodeScannerHandler.notify(result.message)
            }

            FrontendHandlerEvent.CloseBarcodeScanner -> barcodeScannerHandler.close()

            is FrontendHandlerEvent.ConfigSent,
            is FrontendHandlerEvent.UnknownMessage,
            is FrontendHandlerEvent.EntityAddToActionsSent,
            -> {
                // No-op
            }
        }
    }

    /**
     * Forwards user-entered Wi-Fi credentials to the device on the handler's current
     * [io.homeassistant.companion.android.frontend.improv.ImprovUIState.ConfiguringDevice] —
     * no-ops if no Improv session is active or the BLE address hasn't been resolved yet.
     */
    fun onImprovConnectDevice(ssid: String, password: String) {
        viewModelScope.launch {
            improvHandler.onConnectDevice(scope = viewModelScope, ssid = ssid, password = password)
        }
    }

    /** Re-arms scanning after an Improv error — wired to the sheet's "Try again" button. */
    fun onImprovRestart() {
        viewModelScope.launch { improvHandler.onRestart() }
    }

    /** Closes the Improv bottom sheet and, if successful, navigates the frontend to the matching config flow. */
    fun onImprovSheetDismissed() {
        viewModelScope.launch { improvHandler.onDismissed(serverId = _viewState.value.serverId) }
    }

    /**
     * Hosts the discovered-device forwarder on the caller's coroutine — suspends until cancelled.
     * Intended to be invoked from `FrontendScreen` inside a `repeatOnLifecycle(RESUMED)` block so
     * the BLE scan's lifetime is bound to the route's visibility.
     */
    suspend fun processImprovScanRequests() = improvHandler.processImprovScanRequests()

    /**
     * Handles URL load results from the URL manager.
     *
     * @param result The URL load result to handle
     */
    private suspend fun handleUrlResult(result: UrlLoadResult) {
        when (result) {
            is UrlLoadResult.Success -> {
                pendingMoreInfoEntityId = result.moreInfoEntityId
                val request = LoadRequest.Frontend(result.url)
                _viewState.update {
                    FrontendViewState.Loading(serverId = result.serverId, loadRequest = request, target = retryTarget)
                }
            }

            is UrlLoadResult.ServerNotFound -> {
                onError(
                    unreachableError(errorDetails = "Server not found", rawErrorType = "ServerNotFound"),
                    serverId = result.serverId,
                )
            }

            is UrlLoadResult.SessionNotConnected -> {
                onError(
                    FrontendConnectionError.SessionRevoked(
                        errorDetails = "Session not authenticated",
                        rawErrorType = "SessionNotConnected",
                    ),
                    serverId = result.serverId,
                )
            }

            is UrlLoadResult.InsecureBlocked -> {
                _viewState.update {
                    FrontendViewState.Insecure(
                        serverId = result.serverId,
                        missingHomeSetup = result.missingHomeSetup,
                        missingLocation = result.missingLocation,
                    )
                }
            }

            is UrlLoadResult.SecurityLevelRequired -> {
                onShowSecurityLevelScreen()
            }

            is UrlLoadResult.NoUrlAvailable -> {
                onError(
                    unreachableError(errorDetails = "No URL available", rawErrorType = "NoUrlAvailable"),
                    serverId = result.serverId,
                )
            }

            is UrlLoadResult.ExternalUrl -> {
                openOutsideWebView(FrontendEvent.OpenExternalLink(result.url.toUri()), result.serverId)
            }

            is UrlLoadResult.NonFrontendUrl -> {
                openOutsideWebView(FrontendEvent.OpenCustomTab(result.url.toUri()), result.serverId)
            }

            is UrlLoadResult.PanelsUnavailable -> {
                onError(
                    error = unreachableError(errorDetails = "Panels not available", rawErrorType = "PanelsUnavailable"),
                    url = result.url,
                    displayUrl = result.targetUrl,
                    serverId = result.serverId,
                )
            }
        }
    }

    private fun unreachableError(errorDetails: String, rawErrorType: String) = FrontendConnectionError.Unreachable(
        message = commonR.string.error_connection_failed,
        errorDetails = errorDetails,
        rawErrorType = rawErrorType,
    )

    /** Sends [event] to open a rejected target outside of the WebView, then loads the server without it. */
    private suspend fun openOutsideWebView(event: FrontendEvent, serverId: Int) {
        // Suspends while the screen is busy with a previous event instead of dropping this one
        _events.send(event)
        // Without the rejected target no later restart can reopen it
        startLoad(serverId = serverId)
    }

    private suspend fun handleDownloadResult(result: DownloadResult) {
        when (result) {
            is DownloadResult.Forwarded -> {
                // No UI feedback needed — success notification is handled by
                // the system DownloadManager or DataUriDownloadManager
            }

            is DownloadResult.OpenWithSystem -> {
                _events.send(FrontendEvent.OpenExternalLink(result.uri))
            }

            is DownloadResult.Error -> {
                _events.send(FrontendEvent.ShowSnackbar(result.messageResId))
            }
        }
    }

    /**
     * Handles a URL the WebView is about to load.
     *
     * Custom schemes (`app://`, `intent:`) and URLs that do not match the current server origin are
     * routed to the host through [FrontendEvent]s. Same-origin URLs are left for the WebView when
     * they are loaded in an iframe, a main frame navigation is only left for it on the frontend
     * (see [interceptServerNavigation]). The origin comparison uses scheme, host and port
     * (see [hasSameOrigin]).
     *
     * @return `true` when the URL was intercepted (the host will handle it), `false` to let the WebView load it.
     */
    private fun onUrlIntercepted(uri: Uri, isForMainFrame: Boolean): Boolean {
        val rawUrl = uri.toString()
        return when {
            rawUrl.startsWith(APP_PREFIX) -> {
                _events.trySend(FrontendEvent.LaunchApp(rawUrl.substringAfter(APP_PREFIX)))
                true
            }

            rawUrl.startsWith(INTENT_PREFIX) -> {
                _events.trySend(FrontendEvent.LaunchIntent(rawUrl))
                true
            }

            uri.hasSameOrigin(webViewUrlFlow.value) -> isForMainFrame && interceptServerNavigation(uri)

            else -> {
                _events.trySend(FrontendEvent.OpenExternalLink(uri))
                true
            }
        }
    }

    /**
     * Intercepts a main frame navigation to [uri], on the server origin, unless it targets the
     * root, which is always the frontend.
     *
     * The page of the main frame has access to the JavaScript bridge, so any other path is
     * classified first: what is not the frontend is opened outside of the WebView, the rest is
     * loaded again as a frontend target.
     */
    private fun interceptServerNavigation(uri: Uri): Boolean {
        interceptedNavigationJob?.cancel()
        val url = uri.toString().toHttpUrlOrNull()
        if (url == null || url.pathSegments.first().isEmpty()) return false

        val serverId = _viewState.value.serverId
        interceptedNavigationJob = viewModelScope.launch {
            when (urlManager.classifyServerUrl(serverId = serverId, url = url)) {
                ServerPathType.NotFrontend -> _events.send(FrontendEvent.OpenCustomTab(uri))

                // The load classifies the target again and shows the error when it cannot be classified
                ServerPathType.Frontend,
                ServerPathType.Unknown,
                ServerPathType.PanelsUnavailable,
                ServerPathType.Unauthorized,
                -> {
                    startLoad(serverId = serverId, target = FrontendTarget.Path(uri.toString()))
                }
            }
        }
        return true
    }

    /** The URL shown to the user for this state. */
    private val FrontendViewState.shownUrl: String
        get() = (this as? FrontendViewState.Error)?.displayUrl ?: url

    /**
     * Short description of a state for logging. Deliberately omits the URL, which carries the
     * server address.
     */
    private fun FrontendViewState.logDescription(): String = when (this) {
        is FrontendViewState.Loading -> "Loading(connected=$connected)"
        is FrontendViewState.Error -> "Error(${error::class.simpleName})"
        else -> this::class.simpleName.orEmpty()
    }

    private fun onError(
        error: FrontendConnectionError,
        url: String? = null,
        displayUrl: String? = null,
        serverId: Int? = null,
    ) {
        Timber.w("Frontend error: ${error::class.simpleName}")
        val actions = errorActions(error)
        _viewState.update { currentState ->
            val loadedUrl = url ?: currentState.url
            // Without a session the page left behind the error would keep loading and asking for one
            val clearsWebView = error is FrontendConnectionError.SessionRevoked
            FrontendViewState.Error(
                serverId = serverId ?: currentState.serverId,
                loadRequest = if (clearsWebView) {
                    LoadRequest.Blank
                } else {
                    url?.let { LoadRequest.Frontend(it) } ?: currentState.loadRequest
                },
                error = error,
                actions = actions,
                // The WebView can fail in turn on the URL loaded behind the error
                displayUrl = displayUrl
                    ?: (currentState as? FrontendViewState.Error)?.displayUrl
                    ?: loadedUrl.takeIf { clearsWebView },
            )
        }
        // Automatically run connectivity checks when an error occurs
        runConnectivityChecks()
    }

    /**
     * Warns the user via a snackbar when the connected server runs a version that predates the
     * security fixes (and the server still asks clients to notify). Ports the legacy
     * `checkSecurityVersion`; the working frontend is never blocked.
     */
    private suspend fun checkSecurityVersion(serverId: Int) {
        val shouldWarn = try {
            val integrationRepository = serverManager.integrationRepository(serverId)
            !integrationRepository.isHomeAssistantVersionAtLeast(2021, 1, 5) &&
                integrationRepository.shouldNotifySecurityWarning()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.w(e, "Unable to check server security version")
            false
        }
        if (shouldWarn) {
            _events.send(
                FrontendEvent.ShowSnackbar(
                    messageResId = commonR.string.security_vulnerably_message,
                    action = FrontendEvent.ShowSnackbar.Action(
                        labelResId = commonR.string.security_vulnerably_view,
                        event = FrontendEvent.OpenExternalLink(SECURITY_ALERT_URL.toUri()),
                    ),
                ),
            )
        }
    }

    /**
     * Called when a main-frame load begins, including a same-URL reload the view-state URL never reflects.
     *
     * Stops all active WebRTC sessions as the page that owns any mic session is being replaced and the
     * new one has no session id to stop it.
     */
    private fun onPageStarted() {
        viewModelScope.launch { webRtcHandler.stopAll() }
    }

    /**
     * Called when a page finishes loading in the WebView.
     *
     * Reapplies the frontend safe-area insets, which a full page (re)load resets. Cancels any
     * previous zoom observer and starts a fresh collection of
     * [PrefsRepository.zoomSettingsFlow]. Because the flow emits the current values
     * on start, this immediately applies zoom against the loaded DOM (needed because
     * navigations can reset the viewport meta tag). The collection then stays active
     * to react to settings changes until the next page load restarts it.
     */
    private fun onPageFinished(url: String?) {
        viewModelScope.launch { applySafeAreaInsetsIfHandled() }

        // Open the more-info dialog for an older-server deep link now that the frontend has loaded.
        pendingMoreInfoEntityId?.let { entityId ->
            pendingMoreInfoEntityId = null
            viewModelScope.launch { _webViewActions.emit(WebViewAction.OpenMoreInfo(entityId)) }
        }

        zoomObserverJob?.cancel()
        zoomObserverJob = viewModelScope.launch {
            prefsRepository.zoomSettingsFlow().collect { settings ->
                _webViewActions.emit(
                    WebViewAction.ApplyZoom(
                        zoomLevel = settings.zoomLevel,
                        pinchToZoomEnabled = settings.pinchToZoomEnabled,
                    ),
                )
            }
        }
    }

    /**
     * Whether the server's frontend handles safe-area insets itself,
     * allowing the WebView to be drawn edge-to-edge behind the navigation bar and display cutouts.
     */
    private suspend fun serverHandlesInsets(serverId: Int): Boolean {
        return serverManager.getServer(serverId)?.version?.isAtLeast(2026, 2, 0) == true
    }

    private suspend fun serverHandlesTopInsets(serverId: Int): Boolean {
        return serverManager.getServer(serverId)?.version?.isAtLeast(minYear = 2026, minMonth = 10) == true
    }

    /**
     * Whether the frontend may still complete its external-bus handshake: while [FrontendViewState.Loading],
     * or showing an [FrontendConnectionError.ExternalBusTimeout] error, since the WebView keeps loading
     * under the error overlay and a late handshake should dismiss it.
     */
    private fun FrontendViewState.isAwaitingConnection(): Boolean = this is FrontendViewState.Loading ||
        (this is FrontendViewState.Error && error is FrontendConnectionError.ExternalBusTimeout)

    /**
     * Whether the server's frontend reports the `loaded` external bus event once it has fully
     * rendered, letting the app keep the loading screen up until then instead of hiding it as
     * soon as the connection is established.
     */
    private suspend fun serverReportsLoaded(serverId: Int): Boolean {
        return serverManager.getServer(serverId)?.version?.isAtLeast(2026, 8, 0) == true
    }

    /**
     * Handles the frontend connection: on servers that report the `loaded` event (see
     * [serverReportsLoaded]) the loading screen stays up until [showContent] runs for that event,
     * otherwise the connection is the best available signal and the content is shown right away.
     */
    private suspend fun onConnected() {
        if (serverReportsLoaded(_viewState.value.serverId)) {
            // Keep the loading screen up until the frontend reports Loaded; mark the handshake as
            // done so the loading timeout no longer treats the wait as a connection failure.
            _viewState.update { if (it is FrontendViewState.Loading) it.copy(connected = true) else it }
        } else {
            showContent()
        }
    }

    /**
     * Transitions to [FrontendViewState.Content] (see [isAwaitingConnection]), clearing the
     * intermediate navigation history, syncing the system bar colors to the now-available
     * frontend theme and checking the notification permission once the content is visible.
     * No-op on the state when the content is already shown.
     */
    private suspend fun showContent() {
        val wasAwaitingConnection = _viewState.value.isAwaitingConnection()
        val serverHandleInsets = serverHandlesInsets(_viewState.value.serverId)
        val serverHandleTopInsets = serverHandlesTopInsets(_viewState.value.serverId)
        _viewState.update { currentState ->
            val loadRequest = currentState.loadRequest
            if (currentState.isAwaitingConnection() && loadRequest is LoadRequest.Frontend) {
                FrontendViewState.Content(
                    serverId = currentState.serverId,
                    loadRequest = loadRequest,
                    serverHandleInsets = serverHandleInsets,
                    serverHandleTopInsets = serverHandleTopInsets,
                )
            } else {
                currentState
            }
        }
        // A new load can have started during the server lookups above, leaving the content not shown
        if (wasAwaitingConnection && _viewState.value is FrontendViewState.Content) {
            retryTarget = FrontendTarget.Default
            // Remove any previous navigation
            _webViewActions.emit(WebViewAction.ClearHistory())
            checkSecurityVersion(_viewState.value.serverId)
            permissionManager.checkNotificationPermission(_viewState.value.serverId)
        }
        viewModelScope.launch { updateThemeColors() }
        viewModelScope.launch { applySafeAreaInsetsIfHandled() }
    }

    /**
     * Reports the device safe-area [insets] read from the screen. Reapplied to the frontend whenever
     * they change so it stays laid out edge-to-edge across rotations and display cutout changes.
     */
    fun onSafeAreaInsetsChanged(insets: SafeAreaInsets) {
        if (latestSafeAreaInsets == insets) return
        latestSafeAreaInsets = insets
        viewModelScope.launch { applySafeAreaInsetsIfHandled() }
    }

    /**
     * Pushes the last reported safe-area insets to the frontend, but only when the current server
     * handles its own insets (see [serverHandlesInsets]) and insets have been reported.
     */
    private suspend fun applySafeAreaInsetsIfHandled() {
        val insets = latestSafeAreaInsets ?: return
        if ((_viewState.value as? FrontendViewState.Content)?.serverHandleInsets != true) return
        _webViewActions.emit(WebViewAction.ApplySafeAreaInsets(insets))
    }

    /**
     * Reads the frontend's current theme colors and applies them to the status bar and page
     * background of the [FrontendViewState.Content] state. No-op when not in the content state or
     * when the frontend colors cannot be read.
     */
    private suspend fun updateThemeColors() {
        val action = WebViewAction.ReadThemeColors()
        _webViewActions.emit(action)
        val colors = action.await()
        if (colors == null) {
            Timber.w("Could not read theme colors from the frontend")
            return
        }

        _viewState.update { state ->
            if (state is FrontendViewState.Content) {
                state.copy(statusBarColor = colors.statusBarColor, backgroundColor = colors.backgroundColor)
            } else {
                state
            }
        }
    }
}
