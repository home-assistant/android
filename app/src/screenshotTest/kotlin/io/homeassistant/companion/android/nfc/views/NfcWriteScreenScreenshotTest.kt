package io.homeassistant.companion.android.nfc.views

import androidx.compose.runtime.Composable
import com.android.tools.screenshot.PreviewTest
import io.homeassistant.companion.android.common.compose.theme.HAThemeForPreview
import io.homeassistant.companion.android.nfc.NfcState
import io.homeassistant.companion.android.util.compose.HAPreviews

private const val TAG_IDENTIFIER = "51f64799-2f18-4c6f-be65-48abcd5ea683"

class NfcWriteScreenScreenshotTest {
    @PreviewTest
    @HAPreviews
    @Composable
    fun `NfcWriteScreen NFC enabled with editable identifier`() {
        NfcSetupScaffoldForPreview { modifier ->
            NfcWriteScreen(
                nfcState = NfcState.Enabled,
                identifier = TAG_IDENTIFIER,
                onOpenNfcSettings = {},
                onSetIdentifier = {},
                modifier = modifier,
            )
        }
    }

    @PreviewTest
    @HAPreviews
    @Composable
    fun `NfcWriteScreen NFC enabled`() {
        NfcSetupScaffoldForPreview { modifier ->
            NfcWriteScreen(
                nfcState = NfcState.Enabled,
                identifier = TAG_IDENTIFIER,
                onOpenNfcSettings = {},
                modifier = modifier,
            )
        }
    }

    @PreviewTest
    @HAPreviews
    @Composable
    fun `NfcWriteScreen NFC disabled`() {
        NfcSetupScaffoldForPreview { modifier ->
            NfcWriteScreen(
                nfcState = NfcState.Disabled,
                identifier = TAG_IDENTIFIER,
                onOpenNfcSettings = {},
                modifier = modifier,
            )
        }
    }

    @PreviewTest
    @HAPreviews
    @Composable
    fun `NfcWriteScreen NFC unavailable`() {
        NfcSetupScaffoldForPreview { modifier ->
            NfcWriteScreen(
                nfcState = NfcState.Unavailable,
                identifier = TAG_IDENTIFIER,
                onOpenNfcSettings = {},
                modifier = modifier,
            )
        }
    }

    @PreviewTest
    @HAPreviews
    @Composable
    fun `NfcWriteIdentifierDialog empty`() {
        HAThemeForPreview {
            NfcWriteIdentifierDialog(onCancel = {}, onSubmit = {})
        }
    }
}
