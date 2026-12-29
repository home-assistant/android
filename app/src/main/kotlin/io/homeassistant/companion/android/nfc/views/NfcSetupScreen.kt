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
import androidx.navigation.NavController
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import io.homeassistant.companion.android.common.R as commonR
import io.homeassistant.companion.android.common.compose.composable.HATopBar
import io.homeassistant.companion.android.common.compose.theme.HAThemeForPreview
import io.homeassistant.companion.android.common.util.openUri
import io.homeassistant.companion.android.common.util.startActivityOrShowSnackbar
import io.homeassistant.companion.android.nfc.NfcSetupActivity
import io.homeassistant.companion.android.nfc.NfcState
import io.homeassistant.companion.android.nfc.NfcViewModel
import io.homeassistant.companion.android.util.Navigator
import io.homeassistant.companion.android.util.safeBottomWindowInsets
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch

private const val SHARE_MIME_TYPE = "text/plain"
private const val NFC_HELP_URL = "https://companion.home-assistant.io/docs/integrations/universal-links"

@Composable
fun NfcSetupScreen(
    viewModel: NfcViewModel,
    startDestination: String,
    pressedUpAtRoot: () -> Unit,
    modifier: Modifier = Modifier,
    navController: NavHostController = rememberNavController(),
) {
    val context = LocalContext.current
    val canNavigateUp = rememberCanNavigateUp(navController, onDestinationChanged = viewModel::setDestination)
    NfcNavigationEffect(viewModel.navigator.flow, navController)

    val snackbarHostState = remember { SnackbarHostState() }
    val onShowSnackbar: suspend (String, String?) -> Boolean = { message, action ->
        snackbarHostState.showSnackbar(message, action, duration = SnackbarDuration.Short) == ActionPerformed
    }
    NfcResultSnackbarEffect(viewModel.nfcResultSnackbar, snackbarHostState)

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
            nfcState = viewModel.nfcState,
            tagIdentifier = viewModel.nfcTagIdentifier,
            isTagIdentifierEditable = viewModel.nfcIdentifierIsEditable,
            showDeviceSample = viewModel.usesAndroidDeviceId,
            onReadClicked = { viewModel.navigator.navigateTo(NfcSetupActivity.NAV_READ) },
            onWriteClicked = viewModel::writeNewTag,
            onSetTagIdentifier = viewModel::setTagIdentifier,
            onDuplicateClicked = viewModel::duplicateNfcTag,
            onFireEventClicked = viewModel::fireNfcTagEvent,
            onOpenNfcSettings = { coroutineScope.launch { context.openNfcSettings(onShowSnackbar) } },
            onShareExample = { example -> coroutineScope.launch { context.shareText(example, onShowSnackbar) } },
            modifier = Modifier.padding(contentPadding),
        )
    }
}

/** Tracks whether [navController] has a previous entry, reporting each new route to [onDestinationChanged]. */
@Composable
private fun rememberCanNavigateUp(
    navController: NavHostController,
    onDestinationChanged: (String?) -> Unit,
): State<Boolean> {
    val canNavigateUp = remember { mutableStateOf(false) }
    val currentOnDestinationChanged by rememberUpdatedState(onDestinationChanged)
    DisposableEffect(navController) {
        val listener = NavController.OnDestinationChangedListener { controller, destination, _ ->
            canNavigateUp.value = controller.previousBackStackEntry != null
            currentOnDestinationChanged(destination.route)
        }
        navController.addOnDestinationChangedListener(listener)
        onDispose { navController.removeOnDestinationChangedListener(listener) }
    }
    return canNavigateUp
}

@Composable
private fun NfcNavigationEffect(navigationRequests: Flow<Navigator.NavigatorItem>, navController: NavHostController) {
    LaunchedEffect(navigationRequests, navController) {
        navigationRequests.collect {
            navController.navigate(it.id) {
                if (it.popBackstackTo != null) {
                    popUpTo(it.popBackstackTo) { inclusive = it.popBackstackInclusive }
                }
            }
        }
    }
}

@Composable
private fun NfcResultSnackbarEffect(messages: Flow<Int>, snackbarHostState: SnackbarHostState) {
    val resources = LocalResources.current
    LaunchedEffect(messages, snackbarHostState) {
        messages.collect {
            if (it != 0) {
                snackbarHostState.showSnackbar(resources.getString(it))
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
    startDestination: String,
    nfcState: NfcState,
    tagIdentifier: String?,
    isTagIdentifierEditable: Boolean,
    showDeviceSample: Boolean,
    onReadClicked: () -> Unit,
    onWriteClicked: () -> Unit,
    onSetTagIdentifier: (String) -> Unit,
    onDuplicateClicked: () -> Unit,
    onFireEventClicked: () -> Unit,
    onOpenNfcSettings: () -> Unit,
    onShareExample: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    NavHost(
        navController = navController,
        startDestination = startDestination,
        modifier = modifier,
    ) {
        composable(NfcSetupActivity.NAV_WELCOME) {
            NfcWelcomeScreen(
                nfcState = nfcState,
                onReadClicked = onReadClicked,
                onWriteClicked = onWriteClicked,
                onOpenNfcSettings = onOpenNfcSettings,
            )
        }
        composable(NfcSetupActivity.NAV_READ) {
            NfcReadScreen()
        }
        composable(NfcSetupActivity.NAV_WRITE) {
            NfcWriteScreen(
                nfcState = nfcState,
                identifier = tagIdentifier,
                onOpenNfcSettings = onOpenNfcSettings,
                onSetIdentifier = onSetTagIdentifier.takeIf { isTagIdentifierEditable },
            )
        }
        composable(NfcSetupActivity.NAV_EDIT) {
            NfcEditScreen(
                identifier = tagIdentifier,
                showDeviceSample = showDeviceSample,
                onDuplicateClicked = onDuplicateClicked,
                onFireEventClicked = onFireEventClicked,
                onShareExample = onShareExample,
            )
        }
    }
}
