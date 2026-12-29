package io.homeassistant.companion.android.nfc.views

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import io.homeassistant.companion.android.common.R as commonR
import io.homeassistant.companion.android.common.compose.composable.HAAccentButton
import io.homeassistant.companion.android.common.compose.composable.HAPlainButton
import io.homeassistant.companion.android.common.compose.theme.HADimens
import io.homeassistant.companion.android.common.compose.theme.HATextStyle
import io.homeassistant.companion.android.nfc.NfcState
import io.homeassistant.companion.android.util.plus
import io.homeassistant.companion.android.util.safeBottomPaddingValues

@Composable
fun NfcWelcomeScreen(
    nfcState: NfcState,
    onReadClicked: () -> Unit,
    onWriteClicked: () -> Unit,
    onOpenNfcSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val isNfcEnabled = nfcState == NfcState.Enabled
    LazyColumn(
        modifier = modifier,
        contentPadding = PaddingValues(all = HADimens.SPACE4) + safeBottomPaddingValues(),
    ) {
        item {
            Text(
                text = stringResource(commonR.string.nfc_welcome_message),
                style = HATextStyle.Body.copy(textAlign = TextAlign.Start),
            )
        }
        item {
            Row(
                modifier = Modifier.padding(top = HADimens.SPACE4),
                horizontalArrangement = Arrangement.spacedBy(HADimens.SPACE4),
            ) {
                HAAccentButton(
                    text = stringResource(commonR.string.nfc_btn_read_tag),
                    onClick = onReadClicked,
                    modifier = Modifier.weight(1f),
                    enabled = isNfcEnabled,
                )
                HAAccentButton(
                    text = stringResource(commonR.string.nfc_btn_write_tag),
                    onClick = onWriteClicked,
                    modifier = Modifier.weight(1f),
                    enabled = isNfcEnabled,
                )
            }
        }

        when (nfcState) {
            NfcState.Enabled -> Unit

            NfcState.Disabled -> nfcDisabledItems(onOpenNfcSettings)

            NfcState.Unavailable -> item {
                Text(
                    text = stringResource(commonR.string.nfc_unavailable),
                    style = HATextStyle.Body.copy(textAlign = TextAlign.Start),
                    modifier = Modifier.padding(top = HADimens.SPACE12),
                )
            }
        }
    }
}

private fun LazyListScope.nfcDisabledItems(onOpenNfcSettings: () -> Unit) {
    item {
        Text(
            text = stringResource(commonR.string.nfc_welcome_turnon),
            style = HATextStyle.Body.copy(textAlign = TextAlign.Start),
            modifier = Modifier.padding(top = HADimens.SPACE12),
        )
    }
    item {
        HAPlainButton(text = stringResource(commonR.string.settings), onClick = onOpenNfcSettings)
    }
}

@Preview(showSystemUi = true)
@Composable
private fun NfcWelcomeScreenPreview() {
    NfcSetupScaffoldForPreview { modifier ->
        NfcWelcomeScreen(
            nfcState = NfcState.Enabled,
            onReadClicked = {},
            onWriteClicked = {},
            onOpenNfcSettings = {},
            modifier = modifier,
        )
    }
}

@Preview(showSystemUi = true)
@Composable
private fun NfcWelcomeScreenNfcDisabledPreview() {
    NfcSetupScaffoldForPreview { modifier ->
        NfcWelcomeScreen(
            nfcState = NfcState.Disabled,
            onReadClicked = {},
            onWriteClicked = {},
            onOpenNfcSettings = {},
            modifier = modifier,
        )
    }
}

@Preview(showSystemUi = true)
@Composable
private fun NfcWelcomeScreenNfcUnavailablePreview() {
    NfcSetupScaffoldForPreview { modifier ->
        NfcWelcomeScreen(
            nfcState = NfcState.Unavailable,
            onReadClicked = {},
            onWriteClicked = {},
            onOpenNfcSettings = {},
            modifier = modifier,
        )
    }
}
