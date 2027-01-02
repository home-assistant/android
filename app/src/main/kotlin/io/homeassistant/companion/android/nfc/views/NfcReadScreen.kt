package io.homeassistant.companion.android.nfc.views

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import io.github.timoptr.mdiicons.Mdi
import io.github.timoptr.mdiicons.generated.Nfc
import io.github.timoptr.mdiicons.rememberImageVector
import io.homeassistant.companion.android.common.R as commonR
import io.homeassistant.companion.android.common.compose.theme.HADimens
import io.homeassistant.companion.android.common.compose.theme.HATextStyle
import io.homeassistant.companion.android.common.compose.theme.LocalHAColorScheme
import io.homeassistant.companion.android.util.safeBottomWindowInsets

internal const val NFC_INSTRUCTIONS_WIDTH_FRACTION = 0.75f

@Composable
fun NfcReadScreen(modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .windowInsetsPadding(safeBottomWindowInsets())
            .padding(all = HADimens.SPACE4),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(
            imageVector = Mdi.Nfc.rememberImageVector(),
            contentDescription = null,
            tint = LocalHAColorScheme.current.colorOnNeutralQuiet,
        )
        Text(
            text = stringResource(commonR.string.nfc_read_tag_instructions),
            style = HATextStyle.Body,
            modifier = Modifier
                .fillMaxWidth(NFC_INSTRUCTIONS_WIDTH_FRACTION)
                .padding(top = HADimens.SPACE4),
        )
    }
}

@Preview(showSystemUi = true)
@Composable
private fun NfcReadScreenPreview() {
    NfcSetupScaffoldForPreview { modifier ->
        NfcReadScreen(modifier = modifier)
    }
}
