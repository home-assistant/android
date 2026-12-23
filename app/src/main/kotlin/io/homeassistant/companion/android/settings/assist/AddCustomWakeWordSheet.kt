package io.homeassistant.companion.android.settings.assist

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.annotation.VisibleForTesting
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withLink
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import io.github.timoptr.mdiicons.Mdi
import io.github.timoptr.mdiicons.generated.CheckCircle
import io.github.timoptr.mdiicons.generated.FileDocumentOutline
import io.github.timoptr.mdiicons.rememberImageVector
import io.homeassistant.companion.android.assist.wakeword.CustomWakeWordImportResult
import io.homeassistant.companion.android.common.R as commonR
import io.homeassistant.companion.android.common.compose.composable.HAFilledButton
import io.homeassistant.companion.android.common.compose.composable.HALoading
import io.homeassistant.companion.android.common.compose.composable.HAModalBottomSheet
import io.homeassistant.companion.android.common.compose.composable.rememberHAModalBottomSheetState
import io.homeassistant.companion.android.common.compose.theme.HADimens
import io.homeassistant.companion.android.common.compose.theme.HATextStyle
import io.homeassistant.companion.android.common.compose.theme.HAThemeForPreview
import io.homeassistant.companion.android.common.compose.theme.LocalHAColorScheme

/** Documentation of the microWakeWord model format, shared with ESPHome. */
private const val MICRO_WAKE_WORD_DOCS_URL = "https://esphome.io/components/micro_wake_word/"

/**
 * The `.tflite` model has no registered MIME type and `.json` files are often not typed as JSON, so
 * the pickers must allow any file. The import validates them.
 */
private const val ANY_MIME_TYPE = "*/*"

@VisibleForTesting
internal const val ADD_CUSTOM_WAKE_WORD_ERROR_TAG = "add_custom_wake_word_error"

@VisibleForTesting
internal const val ADD_CUSTOM_WAKE_WORD_LOADING_TAG = "add_custom_wake_word_loading"

/**
 * Shows [AddCustomWakeWordSheet] while [state] is not `null`. The file pickers stay registered while the
 * sheet is closed, so a picked file is still delivered if the activity was recreated meanwhile.
 */
@Composable
internal fun AddCustomWakeWordSheetHost(
    state: AddCustomWakeWordUiState?,
    onDismiss: () -> Unit,
    onConfigFilePicked: (Uri?) -> Unit,
    onModelFilePicked: (Uri?) -> Unit,
) {
    val pickConfigFileLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
        onConfigFilePicked,
    )
    val pickModelFileLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
        onModelFilePicked,
    )
    state?.let {
        AddCustomWakeWordSheet(
            state = it,
            onDismiss = onDismiss,
            onPickConfigFile = { pickConfigFileLauncher.launch(arrayOf(ANY_MIME_TYPE)) },
            onPickModelFile = { pickModelFileLauncher.launch(arrayOf(ANY_MIME_TYPE)) },
        )
    }
}

/**
 * Bottom sheet to add a custom wake word from its `.json` and `.tflite` files on the device.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AddCustomWakeWordSheet(
    state: AddCustomWakeWordUiState,
    onDismiss: () -> Unit,
    onPickConfigFile: () -> Unit,
    onPickModelFile: () -> Unit,
) {
    HAModalBottomSheet(
        bottomSheetState = rememberHAModalBottomSheetState(skipPartiallyExpanded = true),
        onDismissRequest = onDismiss,
    ) {
        AddCustomWakeWordContent(
            state = state,
            onPickConfigFile = onPickConfigFile,
            onPickModelFile = onPickModelFile,
        )
    }
}

/**
 * Content of [AddCustomWakeWordSheet].
 */
@Composable
@VisibleForTesting
internal fun AddCustomWakeWordContent(
    state: AddCustomWakeWordUiState,
    onPickConfigFile: () -> Unit,
    onPickModelFile: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = HADimens.SPACE4)
            .padding(top = HADimens.SPACE2, bottom = HADimens.SPACE6),
        verticalArrangement = Arrangement.spacedBy(HADimens.SPACE4),
    ) {
        AddCustomWakeWordHeader()

        FilesSection(
            isConfigFilePicked = state.isConfigFilePicked,
            canPickConfigFile = state.canPickConfigFile,
            canPickModelFile = state.canPickModelFile,
            onPickConfigFile = onPickConfigFile,
            onPickModelFile = onPickModelFile,
        )

        if (state.isImporting) {
            HALoading(modifier = Modifier.align(Alignment.CenterHorizontally).testTag(ADD_CUSTOM_WAKE_WORD_LOADING_TAG))
        }

        state.error?.let { error ->
            Text(
                text = stringResource(error.messageRes()),
                style = HATextStyle.Body.copy(textAlign = TextAlign.Start),
                color = LocalHAColorScheme.current.colorOnDangerNormal,
                // Announced by screen readers when it appears, as the focus stays where it was
                modifier = Modifier
                    .testTag(ADD_CUSTOM_WAKE_WORD_ERROR_TAG)
                    .semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
    }
}

@Composable
private fun AddCustomWakeWordHeader() {
    val colorScheme = LocalHAColorScheme.current
    Column(verticalArrangement = Arrangement.spacedBy(HADimens.SPACE2)) {
        Text(
            text = stringResource(commonR.string.assist_wake_word_add_title),
            style = HATextStyle.HeadlineMedium.copy(textAlign = TextAlign.Start),
            color = colorScheme.colorTextPrimary,
        )
        val description = stringResource(commonR.string.assist_wake_word_add_description)
        val learnMore = stringResource(commonR.string.assist_wake_word_add_learn_more)
        val linkStyles = HATextStyle.Link
        Text(
            text = remember(description, learnMore, linkStyles) {
                buildAnnotatedString {
                    append(description)
                    append(" ")
                    withLink(LinkAnnotation.Url(MICRO_WAKE_WORD_DOCS_URL, linkStyles)) { append(learnMore) }
                }
            },
            style = HATextStyle.Body.copy(textAlign = TextAlign.Start),
            color = colorScheme.colorTextSecondary,
        )
    }
}

@Composable
private fun FilesSection(
    isConfigFilePicked: Boolean,
    canPickConfigFile: Boolean,
    canPickModelFile: Boolean,
    onPickConfigFile: () -> Unit,
    onPickModelFile: () -> Unit,
) {
    val colorScheme = LocalHAColorScheme.current
    Column(verticalArrangement = Arrangement.spacedBy(HADimens.SPACE2)) {
        Text(
            text = stringResource(commonR.string.assist_wake_word_add_files_title),
            style = HATextStyle.BodyMedium.copy(textAlign = TextAlign.Start),
            color = colorScheme.colorTextSecondary,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(HADimens.SPACE2)) {
            PickFileButton(
                text = stringResource(commonR.string.assist_wake_word_add_pick_config),
                isPicked = isConfigFilePicked,
                enabled = canPickConfigFile,
                onClick = onPickConfigFile,
                modifier = Modifier.weight(1f),
            )
            PickFileButton(
                text = stringResource(commonR.string.assist_wake_word_add_pick_model),
                isPicked = false,
                enabled = canPickModelFile,
                onClick = onPickModelFile,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun PickFileButton(
    text: String,
    isPicked: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    // The check icon is decorative: screen readers get the picked state from the button itself
    val pickedDescription = stringResource(commonR.string.assist_wake_word_add_file_picked)
    HAFilledButton(
        text = text,
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.semantics { if (isPicked) stateDescription = pickedDescription },
        prefix = {
            Icon(
                imageVector = if (isPicked) {
                    Mdi.CheckCircle.rememberImageVector()
                } else {
                    Mdi.FileDocumentOutline.rememberImageVector()
                },
                contentDescription = null,
                modifier = Modifier.size(24.dp),
            )
        },
    )
}

/** Message shown to the user for this import failure. */
@StringRes
internal fun CustomWakeWordImportResult.Failure.messageRes(): Int = when (this) {
    CustomWakeWordImportResult.InvalidConfig -> commonR.string.assist_wake_word_import_error_config
    CustomWakeWordImportResult.FileTooLarge -> commonR.string.assist_wake_word_import_error_size
    CustomWakeWordImportResult.DuplicateName -> commonR.string.assist_wake_word_import_error_duplicate
    CustomWakeWordImportResult.IncompatibleModel -> commonR.string.assist_wake_word_import_error_model
    CustomWakeWordImportResult.StorageError -> commonR.string.assist_wake_word_import_error_storage
}

@Preview
@Composable
private fun AddCustomWakeWordContentPreview() {
    HAThemeForPreview {
        AddCustomWakeWordContent(
            state = AddCustomWakeWordUiState(),
            onPickConfigFile = {},
            onPickModelFile = {},
        )
    }
}

@Preview
@Composable
private fun AddCustomWakeWordContentErrorPreview() {
    HAThemeForPreview {
        AddCustomWakeWordContent(
            state = AddCustomWakeWordUiState(
                configFileUri = "content://picked/hey_test.json".toUri(),
                error = CustomWakeWordImportResult.IncompatibleModel,
            ),
            onPickConfigFile = {},
            onPickModelFile = {},
        )
    }
}
