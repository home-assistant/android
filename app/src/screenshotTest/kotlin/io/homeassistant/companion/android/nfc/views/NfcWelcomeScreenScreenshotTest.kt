package io.homeassistant.companion.android.nfc.views

import androidx.compose.runtime.Composable
import com.android.tools.screenshot.PreviewTest
import io.homeassistant.companion.android.nfc.NfcState
import io.homeassistant.companion.android.util.compose.HAPreviews

class NfcWelcomeScreenScreenshotTest {
    @PreviewTest
    @HAPreviews
    @Composable
    fun `NfcWelcomeScreen NFC enabled`() {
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

    @PreviewTest
    @HAPreviews
    @Composable
    fun `NfcWelcomeScreen NFC disabled`() {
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

    @PreviewTest
    @HAPreviews
    @Composable
    fun `NfcWelcomeScreen NFC unavailable`() {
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
}
