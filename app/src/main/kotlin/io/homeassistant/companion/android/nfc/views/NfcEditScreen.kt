package io.homeassistant.companion.android.nfc.views

import android.annotation.SuppressLint
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import io.github.timoptr.mdiicons.Mdi
import io.github.timoptr.mdiicons.generated.ShareVariant
import io.github.timoptr.mdiicons.rememberImageVector
import io.homeassistant.companion.android.common.R as commonR
import io.homeassistant.companion.android.common.compose.composable.HAAccentButton
import io.homeassistant.companion.android.common.compose.composable.HAIconButton
import io.homeassistant.companion.android.common.compose.theme.HADimens
import io.homeassistant.companion.android.common.compose.theme.HARadius
import io.homeassistant.companion.android.common.compose.theme.HATextStyle
import io.homeassistant.companion.android.common.compose.theme.LocalHAColorScheme
import io.homeassistant.companion.android.util.plus
import io.homeassistant.companion.android.util.safeBottomPaddingValues

@Composable
fun NfcEditScreen(
    identifier: String?,
    showDeviceSample: Boolean,
    onDuplicateClicked: () -> Unit,
    onFireEventClicked: () -> Unit,
    onShareExample: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    LazyColumn(
        modifier = modifier,
        contentPadding = PaddingValues(all = HADimens.SPACE4) + safeBottomPaddingValues(),
    ) {
        item {
            Text(
                text = stringResource(commonR.string.nfc_tag_identifier),
                style = HATextStyle.Body.copy(textAlign = TextAlign.Start),
                modifier = Modifier.padding(bottom = HADimens.SPACE2),
            )
        }
        item {
            NfcCodeContainer(text = identifier.orEmpty())
        }
        item {
            NfcTagActions(
                onDuplicateClicked = onDuplicateClicked,
                onFireEventClicked = onFireEventClicked,
                modifier = Modifier.padding(top = HADimens.SPACE2),
            )
        }
        item {
            NfcTriggerExamples(
                identifier = identifier,
                showDeviceSample = showDeviceSample,
                onShareExample = onShareExample,
                modifier = Modifier.padding(top = HADimens.SPACE12),
            )
        }
    }
}

@Composable
private fun NfcTagActions(
    onDuplicateClicked: () -> Unit,
    onFireEventClicked: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(HADimens.SPACE4),
    ) {
        HAAccentButton(
            text = stringResource(commonR.string.nfc_btn_create_duplicate),
            onClick = onDuplicateClicked,
            modifier = Modifier.weight(1f),
        )
        HAAccentButton(
            text = stringResource(commonR.string.nfc_btn_fire_event),
            onClick = onFireEventClicked,
            modifier = Modifier.weight(1f),
        )
    }
}

@SuppressLint("HardwareIds")
@Composable
private fun NfcTriggerExamples(
    identifier: String?,
    showDeviceSample: Boolean,
    onShareExample: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val tagTriggerExample = "- platform: tag\n  tag_id: $identifier"
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(HADimens.SPACE2)) {
        Text(
            text = stringResource(commonR.string.nfc_trigger_summary),
            style = HATextStyle.Body.copy(textAlign = TextAlign.Start),
        )
        NfcTriggerExample(
            description = if (showDeviceSample) stringResource(commonR.string.nfc_trigger_any) else "",
            example = tagTriggerExample,
            onShareExample = onShareExample,
        )
        if (showDeviceSample) {
            val deviceId = Settings.Secure.getString(context.contentResolver, Settings.Secure.ANDROID_ID)
            NfcTriggerExample(
                description = stringResource(commonR.string.nfc_trigger_device),
                example = "$tagTriggerExample\n  device_id: $deviceId",
                onShareExample = onShareExample,
            )
        }
    }
}

@Composable
fun NfcCodeContainer(text: String, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .background(
                color = LocalHAColorScheme.current.colorSurfaceLow,
                shape = RoundedCornerShape(HARadius.M),
            ),
    ) {
        SelectionContainer {
            Text(
                text = text,
                style = HATextStyle.Body.copy(textAlign = TextAlign.Start, fontFamily = FontFamily.Monospace),
                modifier = Modifier.padding(horizontal = HADimens.SPACE1, vertical = HADimens.SPACE2),
            )
        }
    }
}

@Composable
fun NfcTriggerExample(
    description: String,
    example: String,
    onShareExample: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = description,
                style = HATextStyle.Body.copy(textAlign = TextAlign.Start),
                modifier = Modifier.weight(1f),
            )
            HAIconButton(
                icon = Mdi.ShareVariant.rememberImageVector(),
                onClick = { onShareExample(example) },
                contentDescription = stringResource(commonR.string.nfc_btn_share),
                modifier = Modifier.padding(all = HADimens.SPACE2),
            )
        }
        NfcCodeContainer(text = example)
    }
}

@Preview(showSystemUi = true)
@Composable
private fun NfcEditScreenPreview() {
    NfcSetupScaffoldForPreview { modifier ->
        NfcEditScreen(
            identifier = "identifier",
            showDeviceSample = true,
            onDuplicateClicked = {},
            onFireEventClicked = {},
            onShareExample = {},
            modifier = modifier,
        )
    }
}
