package io.homeassistant.companion.android.nfc.views

import androidx.compose.runtime.Composable
import com.android.tools.screenshot.PreviewTest
import io.homeassistant.companion.android.util.compose.HAPreviews

class NfcReadScreenScreenshotTest {
    @PreviewTest
    @HAPreviews
    @Composable
    fun `NfcReadScreen instructions`() {
        NfcSetupScaffoldForPreview { modifier ->
            NfcReadScreen(modifier = modifier)
        }
    }
}
