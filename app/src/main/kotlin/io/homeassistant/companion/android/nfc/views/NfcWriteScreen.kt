package io.homeassistant.companion.android.nfc.views

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.tooling.preview.Preview
import io.github.timoptr.mdiicons.Mdi
import io.github.timoptr.mdiicons.generated.NfcTap
import io.github.timoptr.mdiicons.rememberImageVector
import io.homeassistant.companion.android.common.R as commonR
import io.homeassistant.companion.android.common.compose.composable.HAPlainButton
import io.homeassistant.companion.android.common.compose.composable.HATextField
import io.homeassistant.companion.android.common.compose.theme.HADimens
import io.homeassistant.companion.android.common.compose.theme.HATextStyle
import io.homeassistant.companion.android.common.compose.theme.HAThemeForPreview
import io.homeassistant.companion.android.common.compose.theme.LocalHAColorScheme
import io.homeassistant.companion.android.nfc.NfcState
import io.homeassistant.companion.android.util.safeBottomWindowInsets

@Composable
fun NfcWriteScreen(
    nfcState: NfcState,
    identifier: String?,
    onOpenNfcSettings: () -> Unit,
    modifier: Modifier = Modifier,
    onSetIdentifier: ((String) -> Unit)? = null,
) {
    var identifierDialog by remember { mutableStateOf(false) }

    if (identifierDialog && onSetIdentifier != null) {
        NfcWriteIdentifierDialog(
            onCancel = { identifierDialog = false },
            onSubmit = {
                onSetIdentifier(it)
                identifierDialog = false
            },
        )
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .windowInsetsPadding(safeBottomWindowInsets())
            .padding(all = HADimens.SPACE4),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(
            imageVector = Mdi.NfcTap.rememberImageVector(),
            contentDescription = null,
            tint = LocalHAColorScheme.current.colorOnNeutralQuiet,
        )
        Text(
            text = when (nfcState) {
                NfcState.Enabled -> stringResource(commonR.string.nfc_write_tag_instructions, identifier.orEmpty())
                NfcState.Disabled -> stringResource(commonR.string.nfc_write_tag_turnon)
                NfcState.Unavailable -> stringResource(commonR.string.nfc_unavailable)
            },
            style = HATextStyle.Body,
            modifier = Modifier
                .fillMaxWidth(NFC_INSTRUCTIONS_WIDTH_FRACTION)
                .padding(top = HADimens.SPACE4),
        )
        when (nfcState) {
            NfcState.Enabled -> if (onSetIdentifier != null) {
                HAPlainButton(
                    text = stringResource(commonR.string.nfc_write_tag_change),
                    onClick = { identifierDialog = true },
                )
            }

            NfcState.Disabled -> HAPlainButton(
                text = stringResource(commonR.string.settings),
                onClick = onOpenNfcSettings,
            )

            NfcState.Unavailable -> Unit
        }
    }
}

@Composable
fun NfcWriteIdentifierDialog(onCancel: () -> Unit, onSubmit: (String) -> Unit, modifier: Modifier = Modifier) {
    var inputValue by remember { mutableStateOf("") }

    AlertDialog(
        modifier = modifier,
        onDismissRequest = onCancel,
        title = {
            Text(
                text = stringResource(commonR.string.nfc_write_tag_enter_identifier),
                style = HATextStyle.HeadlineMedium,
            )
        },
        text = {
            HATextField(
                value = inputValue,
                onValueChange = { inputValue = it },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                singleLine = true,
            )
        },
        confirmButton = {
            HAPlainButton(text = stringResource(commonR.string.save), onClick = { onSubmit(inputValue) })
        },
        dismissButton = {
            HAPlainButton(text = stringResource(commonR.string.cancel), onClick = onCancel)
        },
    )
}

@Preview(showSystemUi = true)
@Composable
private fun NfcWriteScreenNfcDisabledPreview() {
    NfcSetupScaffoldForPreview { modifier ->
        NfcWriteScreen(
            nfcState = NfcState.Disabled,
            identifier = "identifier",
            onOpenNfcSettings = {},
            modifier = modifier,
        )
    }
}

@Preview(showSystemUi = true)
@Composable
private fun NfcWriteScreenNfcEnabledPreview() {
    NfcSetupScaffoldForPreview { modifier ->
        NfcWriteScreen(
            nfcState = NfcState.Enabled,
            identifier = "identifier",
            onOpenNfcSettings = {},
            onSetIdentifier = {},
            modifier = modifier,
        )
    }
}

@Preview(showSystemUi = true)
@Composable
private fun NfcWriteScreenNfcUnavailablePreview() {
    NfcSetupScaffoldForPreview { modifier ->
        NfcWriteScreen(
            nfcState = NfcState.Unavailable,
            identifier = "identifier",
            onOpenNfcSettings = {},
            modifier = modifier,
        )
    }
}

@Preview
@Composable
private fun NfcWriteIdentifierDialogPreview() {
    HAThemeForPreview {
        NfcWriteIdentifierDialog(onCancel = {}, onSubmit = {})
    }
}
