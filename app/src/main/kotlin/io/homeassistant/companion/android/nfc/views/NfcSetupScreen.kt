package io.homeassistant.companion.android.nfc.views

import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult.ActionPerformed
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavController
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import io.homeassistant.companion.android.common.R as commonR
import io.homeassistant.companion.android.common.compose.composable.HATopBar
import io.homeassistant.companion.android.common.compose.theme.HAThemeForPreview
import io.homeassistant.companion.android.common.util.openUri
import io.homeassistant.companion.android.common.util.startActivityOrShowSnackbar
import io.homeassistant.companion.android.nfc.NfcSetupEvent
import io.homeassistant.companion.android.nfc.NfcState
import io.homeassistant.companion.android.nfc.NfcTagOperation
import io.homeassistant.companion.android.nfc.NfcViewModel
import io.homeassistant.companion.android.nfc.navigation.NfcEditRoute
import io.homeassistant.companion.android.nfc.navigation.NfcReadRoute
import io.homeassistant.companion.android.nfc.navigation.NfcSetupStartDestinationRoute
import io.homeassistant.companion.android.nfc.navigation.NfcWelcomeRoute
import io.homeassistant.companion.android.nfc.navigation.NfcWriteForCallerRoute
import io.homeassistant.companion.android.nfc.navigation.NfcWriteRoute
import io.homeassistant.companion.android.util.safeBottomWindowInsets
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch

private const val SHARE_MIME_TYPE = "text/plain"
private const val NFC_HELP_URL = "https://companion.home-assistant.io/docs/integrations/universal-links"

/**
 * NFC setup flow, starting on [startDestination].
 *
 * @param onWriteForCallerCompleted invoked once the tag requested by the caller of the setup has been written
 */
@Composable
internal fun NfcSetupScreen(
    viewModel: NfcViewModel,
    startDestination: NfcSetupStartDestinationRoute,
    pressedUpAtRoot: () -> Unit,
    onWriteForCallerCompleted: () -> Unit,
    modifier: Modifier = Modifier,
    navController: NavHostController = rememberNavController(),
) {
    val context = LocalContext.current
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val canNavigateUp = rememberCanNavigateUp(navController, viewModel::onTagOperationChanged)

    val snackbarHostState = remember { SnackbarHostState() }
    val onShowSnackbar: suspend (String, String?) -> Boolean = { message, action ->
        snackbarHostState.showSnackbar(message, action, duration = SnackbarDuration.Short) == ActionPerformed
    }
    NfcSetupEventEffect(viewModel.events, navController, snackbarHostState, onWriteForCallerCompleted)

    val coroutineScope = rememberCoroutineScope()
    NfcSetupScaffold(
        snackbarHostState = snackbarHostState,
        onHelpClick = { context.openUri(NFC_HELP_URL, onShowSnackbar) },
        onBackClick = {
            if (canNavigateUp.value) {
                navController.navigateUp()
            } else {
                pressedUpAtRoot()
            }
        },
        modifier = modifier,
    ) { contentPadding ->
        NfcSetupNavHost(
            navController = navController,
            startDestination = startDestination,
            nfcState = uiState.nfcState,
            showDeviceSample = uiState.showDeviceSample,
            onWriteClicked = viewModel::writeNewTag,
            onSetTagIdentifier = viewModel::setTagIdentifier,
            onFireEventClicked = viewModel::fireNfcTagEvent,
            onOpenNfcSettings = { coroutineScope.launch { context.openNfcSettings(onShowSnackbar) } },
            onShareExample = { example -> coroutineScope.launch { context.shareText(example, onShowSnackbar) } },
            modifier = Modifier.padding(contentPadding),
        )
    }
}

/**
 * Tracks whether [navController] has a previous entry, reporting on each destination change what to do
 * with the next discovered tag: written when the write screen is displayed, read otherwise.
 */
@Composable
private fun rememberCanNavigateUp(
    navController: NavHostController,
    onTagOperationChanged: (NfcTagOperation) -> Unit,
): State<Boolean> {
    val canNavigateUp = remember { mutableStateOf(false) }
    val currentOnTagOperationChanged by rememberUpdatedState(onTagOperationChanged)
    DisposableEffect(navController) {
        val listener = NavController.OnDestinationChangedListener { controller, destination, _ ->
            canNavigateUp.value = controller.previousBackStackEntry != null
            currentOnTagOperationChanged(controller.currentBackStackEntry?.toTagOperation() ?: NfcTagOperation.Read)
        }
        navController.addOnDestinationChangedListener(listener)
        onDispose { navController.removeOnDestinationChangedListener(listener) }
    }
    return canNavigateUp
}

private fun NavBackStackEntry.toTagOperation(): NfcTagOperation = when {
    destination.hasRoute<NfcWriteRoute>() -> NfcTagOperation.Write(toRoute<NfcWriteRoute>().identifier)

    destination.hasRoute<NfcWriteForCallerRoute>() ->
        NfcTagOperation.WriteForCaller(toRoute<NfcWriteForCallerRoute>().identifier)

    else -> NfcTagOperation.Read
}

@Composable
private fun NfcSetupEventEffect(
    events: Flow<NfcSetupEvent>,
    navController: NavHostController,
    snackbarHostState: SnackbarHostState,
    onWriteForCallerCompleted: () -> Unit,
) {
    val resources = LocalResources.current
    val currentOnWriteForCallerCompleted by rememberUpdatedState(onWriteForCallerCompleted)
    LaunchedEffect(events, navController, snackbarHostState) {
        events.collect { event ->
            when (event) {
                is NfcSetupEvent.ShowTag -> navController.navigate(NfcEditRoute(event.identifier)) {
                    popUpTo<NfcWelcomeRoute>()
                }

                // Replaces the write screen when the identifier it displays has been changed
                is NfcSetupEvent.WriteTag -> navController.navigate(
                    NfcWriteRoute(identifier = event.identifier, isIdentifierEditable = true),
                ) {
                    popUpTo<NfcWriteRoute> { inclusive = true }
                }

                NfcSetupEvent.WriteForCallerCompleted -> currentOnWriteForCallerCompleted()

                // Launched so a displayed message does not hold back the next event
                is NfcSetupEvent.ShowMessage -> launch {
                    snackbarHostState.showSnackbar(resources.getString(event.messageRes))
                }
            }
        }
    }
}

private suspend fun Context.openNfcSettings(onShowSnackbar: suspend (String, String?) -> Boolean) {
    startActivityOrShowSnackbar(
        intent = Intent(Settings.ACTION_NFC_SETTINGS),
        target = getString(commonR.string.settings),
        onShowSnackbar = onShowSnackbar,
    )
}

private suspend fun Context.shareText(text: String, onShowSnackbar: suspend (String, String?) -> Boolean) {
    val sendIntent = Intent(Intent.ACTION_SEND).apply {
        putExtra(Intent.EXTRA_TEXT, text)
        type = SHARE_MIME_TYPE
    }
    startActivityOrShowSnackbar(
        intent = Intent.createChooser(sendIntent, null),
        target = getString(commonR.string.nfc_btn_share),
        onShowSnackbar = onShowSnackbar,
    )
}

/** Top bar and snackbar host shared by every NFC setup destination, rendered in [content]. */
@Composable
internal fun NfcSetupScaffold(
    snackbarHostState: SnackbarHostState,
    onHelpClick: suspend () -> Unit,
    onBackClick: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable (PaddingValues) -> Unit,
) {
    Scaffold(
        modifier = modifier,
        // Each destination applies its own insets
        contentWindowInsets = WindowInsets(),
        snackbarHost = {
            SnackbarHost(
                hostState = snackbarHostState,
                modifier = Modifier.windowInsetsPadding(safeBottomWindowInsets()),
            )
        },
        topBar = {
            HATopBar(
                title = { Text(stringResource(commonR.string.nfc_title_settings)) },
                onHelpClick = onHelpClick,
                onBackClick = onBackClick,
            )
        },
        content = content,
    )
}

/** Renders an NFC setup destination inside [NfcSetupScaffold] for previews and screenshot tests. */
@Composable
internal fun NfcSetupScaffoldForPreview(content: @Composable (Modifier) -> Unit) {
    HAThemeForPreview {
        NfcSetupScaffold(
            snackbarHostState = remember { SnackbarHostState() },
            onHelpClick = {},
            onBackClick = {},
        ) { contentPadding ->
            content(Modifier.padding(contentPadding))
        }
    }
}

@Composable
private fun NfcSetupNavHost(
    navController: NavHostController,
    startDestination: NfcSetupStartDestinationRoute,
    nfcState: NfcState,
    showDeviceSample: Boolean,
    onWriteClicked: () -> Unit,
    onSetTagIdentifier: (String) -> Unit,
    onFireEventClicked: (String) -> Unit,
    onOpenNfcSettings: () -> Unit,
    onShareExample: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    NavHost(
        navController = navController,
        startDestination = startDestination,
        modifier = modifier,
    ) {
        composable<NfcWelcomeRoute> {
            NfcWelcomeScreen(
                nfcState = nfcState,
                onReadClicked = { navController.navigate(NfcReadRoute) },
                onWriteClicked = onWriteClicked,
                onOpenNfcSettings = onOpenNfcSettings,
            )
        }
        composable<NfcReadRoute> {
            NfcReadScreen()
        }
        composable<NfcWriteRoute> { backStackEntry ->
            val route = backStackEntry.toRoute<NfcWriteRoute>()
            NfcWriteScreen(
                nfcState = nfcState,
                identifier = route.identifier,
                onOpenNfcSettings = onOpenNfcSettings,
                onSetIdentifier = onSetTagIdentifier.takeIf { route.isIdentifierEditable },
            )
        }
        composable<NfcWriteForCallerRoute> { backStackEntry ->
            NfcWriteScreen(
                nfcState = nfcState,
                identifier = backStackEntry.toRoute<NfcWriteForCallerRoute>().identifier,
                onOpenNfcSettings = onOpenNfcSettings,
            )
        }
        composable<NfcEditRoute> { backStackEntry ->
            val identifier = backStackEntry.toRoute<NfcEditRoute>().identifier
            NfcEditScreen(
                identifier = identifier,
                showDeviceSample = showDeviceSample,
                onDuplicateClicked = {
                    navController.navigate(NfcWriteRoute(identifier = identifier, isIdentifierEditable = false))
                },
                onFireEventClicked = { onFireEventClicked(identifier) },
                onShareExample = onShareExample,
            )
        }
    }
}
