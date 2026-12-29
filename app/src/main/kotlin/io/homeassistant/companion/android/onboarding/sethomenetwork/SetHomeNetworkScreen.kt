package io.homeassistant.companion.android.onboarding.sethomenetwork

import androidx.annotation.VisibleForTesting
import androidx.compose.foundation.Image
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.timoptr.mdiicons.Mdi
import io.github.timoptr.mdiicons.generated.Close
import io.github.timoptr.mdiicons.generated.Ethernet
import io.github.timoptr.mdiicons.generated.Key
import io.github.timoptr.mdiicons.rememberImageVector
import io.homeassistant.companion.android.R
import io.homeassistant.companion.android.common.R as commonR
import io.homeassistant.companion.android.common.compose.composable.HAAccentButton
import io.homeassistant.companion.android.common.compose.composable.HAHint
import io.homeassistant.companion.android.common.compose.composable.HASwitch
import io.homeassistant.companion.android.common.compose.composable.HATextField
import io.homeassistant.companion.android.common.compose.composable.HATopBar
import io.homeassistant.companion.android.common.compose.theme.HADimens
import io.homeassistant.companion.android.common.compose.theme.HATextStyle
import io.homeassistant.companion.android.common.compose.theme.HAThemeForPreview
import io.homeassistant.companion.android.common.compose.theme.LocalHAColorScheme
import io.homeassistant.companion.android.common.compose.theme.MaxButtonWidth
import io.homeassistant.companion.android.util.compose.HAPreviews

private val MaxContentWidth = MaxButtonWidth

@VisibleForTesting
internal const val ETHERNET_TAG = "ethernet_tag"
internal const val VPN_TAG = "vpn_tag"

@Composable
fun SetHomeNetworkScreen(
    onHelpClick: suspend () -> Unit,
    onBackClick: () -> Unit,
    onGotoNextScreen: () -> Unit,
    viewModel: SetHomeNetworkViewModel,
    modifier: Modifier = Modifier,
) {
    val currentWifiNetwork by viewModel.currentWifiNetwork.collectAsStateWithLifecycle()
    val isUsingVpn by viewModel.isUsingVpn.collectAsStateWithLifecycle()
    val isUsingEthernet by viewModel.isUsingEthernet.collectAsStateWithLifecycle()

    SetHomeNetworkScreen(
        onHelpClick = onHelpClick,
        onBackClick = onBackClick,
        onNextClick = {
            viewModel.onNextClick()
            onGotoNextScreen()
        },
        currentWifiNetwork = currentWifiNetwork,
        onCurrentWifiNetworkChange = viewModel::onCurrentWifiNetworkChange,
        showVpn = viewModel.hasVPNConnection,
        isUsingVpn = isUsingVpn,
        onUsingVpnChange = viewModel::onUsingVpnChange,
        showEthernet = viewModel.hasEthernetConnection,
        isUsingEthernet = isUsingEthernet,
        onUsingEthernetChange = viewModel::onUsingEthernetChange,
        modifier = modifier,
    )
}

@Composable
internal fun SetHomeNetworkScreen(
    onHelpClick: suspend () -> Unit,
    onBackClick: () -> Unit,
    onNextClick: () -> Unit,
    currentWifiNetwork: String,
    onCurrentWifiNetworkChange: (String) -> Unit,
    showVpn: Boolean,
    isUsingVpn: Boolean,
    onUsingVpnChange: (Boolean) -> Unit,
    showEthernet: Boolean,
    isUsingEthernet: Boolean,
    onUsingEthernetChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    Scaffold(
        modifier = modifier,
        topBar = { HATopBar(onHelpClick = onHelpClick, onBackClick = onBackClick) },
        contentWindowInsets = WindowInsets.safeDrawing,
    ) { contentPadding ->
        SetHomeNetworkContent(
            currentWifiNetwork = currentWifiNetwork,
            onCurrentWifiNetworkChange = onCurrentWifiNetworkChange,
            showVpn = showVpn,
            isUsingVpn = isUsingVpn,
            onUsingVpnChange = onUsingVpnChange,
            showEthernet = showEthernet,
            isUsingEthernet = isUsingEthernet,
            onUsingEthernetChange = onUsingEthernetChange,
            onNextClick = onNextClick,
            modifier = Modifier.padding(contentPadding),
        )
    }
}

@Composable
private fun SetHomeNetworkContent(
    currentWifiNetwork: String,
    onCurrentWifiNetworkChange: (String) -> Unit,
    showVpn: Boolean,
    isUsingVpn: Boolean,
    onUsingVpnChange: (Boolean) -> Unit,
    showEthernet: Boolean,
    isUsingEthernet: Boolean,
    onUsingEthernetChange: (Boolean) -> Unit,
    onNextClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = HADimens.SPACE4)
            .verticalScroll(rememberScrollState()),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(HADimens.SPACE6),
    ) {
        Header()

        WifiNetworkSSIDTextField(currentWifiNetwork, onCurrentWifiNetworkChange)

        if (showVpn) {
            SelectableOption(
                isUsingVpn,
                onUsingVpnChange,
                text = stringResource(commonR.string.manage_ssids_vpn),
                icon = Mdi.Key.rememberImageVector(),
                testTag = VPN_TAG,
            )
        }

        if (showEthernet) {
            SelectableOption(
                isUsingEthernet,
                onUsingEthernetChange,
                text = stringResource(commonR.string.manage_ssids_ethernet),
                icon = Mdi.Ethernet.rememberImageVector(),
                testTag = ETHERNET_TAG,
            )
        }

        HAHint(text = stringResource(commonR.string.manage_ssids_warning), modifier = Modifier.width(MaxContentWidth))
        Spacer(modifier = Modifier.weight(1f))

        HAAccentButton(
            text = stringResource(commonR.string.set_home_network_next),
            onClick = onNextClick,
            modifier = Modifier.fillMaxWidth().padding(bottom = HADimens.SPACE6),
        )
    }
}

@Composable
private fun ColumnScope.Header() {
    Image(
        modifier = Modifier
            .padding(top = HADimens.SPACE6),
        // Use painterResource instead of vector resource for API < 24 since it has gradients
        painter = painterResource(R.drawable.ic_location_secure),
        contentDescription = null,
    )
    Text(
        text = stringResource(commonR.string.set_home_network_title),
        style = HATextStyle.Headline,
    )
    Text(
        text = stringResource(commonR.string.set_home_network_content),
        style = HATextStyle.Body,
        modifier = Modifier.widthIn(max = MaxContentWidth),
    )
}

@Composable
private fun WifiNetworkSSIDTextField(currentWifiNetwork: String, onCurrentWifiNetworkChange: (String) -> Unit) {
    HATextField(
        value = currentWifiNetwork,
        onValueChange = onCurrentWifiNetworkChange,
        label = {
            Text(text = stringResource(commonR.string.set_home_network_wifi_name))
        },
        trailingIcon = {
            if (currentWifiNetwork.isNotEmpty()) {
                IconButton(onClick = { onCurrentWifiNetworkChange("") }) {
                    Icon(
                        imageVector = Mdi.Close.rememberImageVector(),
                        contentDescription = stringResource(commonR.string.clear_text),
                    )
                }
            }
        },
    )
}

@Composable
private fun SelectableOption(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    text: String,
    testTag: String,
    icon: ImageVector,
) {
    // Shared with the switch so presses anywhere on the row drive its press animation.
    val interactionSource = remember { MutableInteractionSource() }
    Row(
        horizontalArrangement = Arrangement.spacedBy(HADimens.SPACE4),
        verticalAlignment = Alignment.CenterVertically,
        // One accessibility node announcing the label and the on/off state together
        modifier = Modifier
            .widthIn(max = MaxContentWidth)
            .testTag(testTag)
            .toggleable(
                value = checked,
                interactionSource = interactionSource,
                indication = null,
                role = Role.Switch,
                onValueChange = onCheckedChange,
            )
            .minimumInteractiveComponentSize(),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = LocalHAColorScheme.current.colorOnPrimaryNormal,
        )

        Text(
            text = text,
            style = HATextStyle.Body.copy(textAlign = TextAlign.Start),
            modifier = Modifier.weight(1f),
        )
        HASwitch(
            checked = checked,
            onCheckedChange = null,
            interactionSource = interactionSource,
        )
    }
}

@HAPreviews
@Composable
private fun SetHomeNetworkScreenPreview() {
    HAThemeForPreview {
        SetHomeNetworkScreen(
            onHelpClick = {},
            onBackClick = {},
            showEthernet = true,
            showVpn = true,
            isUsingVpn = true,
            isUsingEthernet = true,
            currentWifiNetwork = "SSID",
            onCurrentWifiNetworkChange = {},
            onUsingVpnChange = {},
            onUsingEthernetChange = {},
            onNextClick = {},
        )
    }
}
