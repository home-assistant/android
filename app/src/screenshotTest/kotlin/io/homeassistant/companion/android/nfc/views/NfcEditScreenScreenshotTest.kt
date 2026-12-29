package io.homeassistant.companion.android.nfc.views

import androidx.compose.runtime.Composable
import com.android.tools.screenshot.PreviewTest
import io.homeassistant.companion.android.util.compose.HAPreviews

private const val TAG_IDENTIFIER = "51f64799-2f18-4c6f-be65-48abcd5ea683"

class NfcEditScreenScreenshotTest {
    @PreviewTest
    @HAPreviews
    @Composable
    fun `NfcEditScreen without device sample`() {
        NfcSetupScaffoldForPreview { modifier ->
            NfcEditScreen(
                identifier = TAG_IDENTIFIER,
                showDeviceSample = false,
                onDuplicateClicked = {},
                onFireEventClicked = {},
                onShareExample = {},
                modifier = modifier,
            )
        }
    }

    @PreviewTest
    @HAPreviews
    @Composable
    fun `NfcEditScreen with device sample`() {
        NfcSetupScaffoldForPreview { modifier ->
            NfcEditScreen(
                identifier = TAG_IDENTIFIER,
                showDeviceSample = true,
                onDuplicateClicked = {},
                onFireEventClicked = {},
                onShareExample = {},
                modifier = modifier,
            )
        }
    }
}
