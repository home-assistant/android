package io.homeassistant.companion.android.settings.assist

import android.Manifest
import android.content.res.Resources
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.google.accompanist.permissions.ExperimentalPermissionsApi
import com.google.accompanist.permissions.PermissionState
import com.google.accompanist.permissions.isGranted
import com.google.accompanist.permissions.rememberPermissionState
import io.github.timoptr.mdiicons.Mdi
import io.github.timoptr.mdiicons.generated.Check
import io.github.timoptr.mdiicons.generated.Close
import io.github.timoptr.mdiicons.generated.Microphone
import io.github.timoptr.mdiicons.rememberImageVector
import io.homeassistant.companion.android.assist.wakeword.MicroWakeWordModelConfig
import io.homeassistant.companion.android.common.R as commonR
import io.homeassistant.companion.android.common.compose.composable.ButtonVariant
import io.homeassistant.companion.android.common.compose.composable.HADropdownItem
import io.homeassistant.companion.android.common.compose.composable.HADropdownMenu
import io.homeassistant.companion.android.common.compose.composable.HAFilledButton
import io.homeassistant.companion.android.common.compose.composable.HAHint
import io.homeassistant.companion.android.common.compose.composable.HAIconButton
import io.homeassistant.companion.android.common.compose.composable.HALabel
import io.homeassistant.companion.android.common.compose.composable.HALoading
import io.homeassistant.companion.android.common.compose.composable.HAPlainButton
import io.homeassistant.companion.android.common.compose.composable.HASettingsCard
import io.homeassistant.companion.android.common.compose.composable.HASwitch
import io.homeassistant.companion.android.common.compose.composable.LabelVariant
import io.homeassistant.companion.android.common.compose.theme.HADimens
import io.homeassistant.companion.android.common.compose.theme.HARadius
import io.homeassistant.companion.android.common.compose.theme.HATextStyle
import io.homeassistant.companion.android.common.compose.theme.HAThemeForPreview
import io.homeassistant.companion.android.common.compose.theme.LocalHAColorScheme
import io.homeassistant.companion.android.common.util.openSystemAppSettings
import io.homeassistant.companion.android.util.plus
import io.homeassistant.companion.android.util.safeBottomPaddingValues
import kotlinx.coroutines.launch
import org.jetbrains.annotations.VisibleForTesting

@OptIn(ExperimentalPermissionsApi::class)
@Composable
private fun rememberRecordAudioPermissionState(
    snackbarHostState: SnackbarHostState,
    onGranted: () -> Unit,
): PermissionState {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val message = stringResource(commonR.string.assist_permission_microphone_required)
    val actionLabel = stringResource(commonR.string.open_settings)
    return rememberPermissionState(Manifest.permission.RECORD_AUDIO) { granted ->
        if (granted) {
            onGranted()
        } else {
            scope.launch {
                val result = snackbarHostState.showSnackbar(
                    message = message,
                    actionLabel = actionLabel,
                    duration = SnackbarDuration.Long,
                )
                if (result == SnackbarResult.ActionPerformed) {
                    context.openSystemAppSettings()
                }
            }
        }
    }
}

@OptIn(ExperimentalPermissionsApi::class)
@Composable
fun AssistSettingsScreen(viewModel: AssistSettingsViewModel, modifier: Modifier = Modifier) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }

    val togglePermissionState = rememberRecordAudioPermissionState(snackbarHostState) {
        viewModel.onToggleWakeWord(true)
    }

    val roleRequestLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) {
        viewModel.refreshDefaultAssistantStatus()
    }

    val resources = LocalResources.current
    LaunchedEffect(Unit) {
        viewModel.events.collect { event ->
            snackbarHostState.showSnackbar(event.message(resources))
        }
    }

    Scaffold(
        snackbarHost = {
            SnackbarHost(
                hostState = snackbarHostState,
                modifier = Modifier
                    .padding(safeBottomPaddingValues(applyHorizontal = false)),
            )
        },
        contentWindowInsets = WindowInsets(),
    ) { contentPadding ->
        AssistSettingsContent(
            uiState = uiState,
            hasAudioPermission = togglePermissionState.status.isGranted,
            onSetDefaultAssistant = {
                roleRequestLauncher.launch(viewModel.getSetDefaultAssistantIntent())
            },
            onToggleListeningChime = viewModel::onToggleListeningChime,
            onToggleWakeWord = { enabled ->
                if (enabled && !togglePermissionState.status.isGranted) {
                    togglePermissionState.launchPermissionRequest()
                } else {
                    viewModel.onToggleWakeWord(enabled)
                }
            },
            onSelectWakeWord = viewModel::onSelectWakeWordModel,
            onStartTestWakeWord = { viewModel.setTestingWakeWord(true) },
            onStopTestWakeWord = { viewModel.setTestingWakeWord(false) },
            onAddCustomWakeWord = viewModel::onOpenAddCustomWakeWord,
            onDeleteCustomWakeWord = viewModel::onDeleteCustomWakeWord,
            modifier = Modifier.padding(contentPadding),
        )
    }

    AddCustomWakeWordSheetHost(
        state = uiState.addCustomWakeWord,
        onDismiss = viewModel::onDismissAddCustomWakeWord,
        onConfigFilePicked = viewModel::onCustomWakeWordConfigFilePicked,
        onModelFilePicked = viewModel::onCustomWakeWordModelFilePicked,
    )
}

private fun AssistSettingsEvent.message(resources: Resources): String = when (this) {
    is AssistSettingsEvent.CustomWakeWordImported ->
        resources.getString(commonR.string.assist_wake_word_import_success, wakeWord)
    is AssistSettingsEvent.CustomWakeWordDeleted ->
        resources.getString(commonR.string.assist_wake_word_delete_success, wakeWord)
    is AssistSettingsEvent.CustomWakeWordDeleteFailed ->
        resources.getString(commonR.string.assist_wake_word_delete_error, wakeWord)
    is AssistSettingsEvent.CustomWakeWordImportFailed -> resources.getString(error.messageRes())
}

@Composable
@VisibleForTesting
internal fun AssistSettingsContent(
    uiState: AssistSettingsUiState,
    hasAudioPermission: Boolean,
    onSetDefaultAssistant: () -> Unit,
    onToggleListeningChime: (Boolean) -> Unit,
    onToggleWakeWord: (Boolean) -> Unit,
    onSelectWakeWord: (MicroWakeWordModelConfig) -> Unit,
    onStartTestWakeWord: () -> Unit,
    onStopTestWakeWord: () -> Unit,
    onAddCustomWakeWord: () -> Unit,
    onDeleteCustomWakeWord: (MicroWakeWordModelConfig) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(PaddingValues(all = HADimens.SPACE4) + safeBottomPaddingValues(applyHorizontal = false)),
        verticalArrangement = Arrangement.spacedBy(HADimens.SPACE4),
    ) {
        if (uiState.isLoading) {
            HALoading(modifier = Modifier.align(Alignment.CenterHorizontally))
        } else {
            // Default Assistant Section
            SectionHeader(
                text = stringResource(commonR.string.assist_default_assistant_title),
                modifier = Modifier.padding(bottom = HADimens.SPACE1),
            )
            DefaultAssistantCard(
                isDefault = uiState.isDefaultAssistant,
                onSetDefault = onSetDefaultAssistant,
            )

            Spacer(modifier = Modifier.height(HADimens.SPACE2))

            SettingsSwitchRow(
                text = stringResource(commonR.string.assist_listening_chime_enable),
                checked = uiState.isListeningChimeEnabled,
                canToggle = true,
                onToggle = onToggleListeningChime,
            )

            Spacer(modifier = Modifier.height(HADimens.SPACE2))

            // Wake Word Section
            Row(
                horizontalArrangement = Arrangement.spacedBy(HADimens.SPACE2),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(bottom = HADimens.SPACE1),
            ) {
                SectionHeader(text = stringResource(commonR.string.assist_wake_word_title))
                HALabel(stringResource(commonR.string.experimental), variant = LabelVariant.WARNING)
            }

            WakeWordSection(
                uiState = uiState,
                hasAudioPermission = hasAudioPermission,
                onToggleWakeWord = onToggleWakeWord,
                onSelectWakeWord = onSelectWakeWord,
                onStartTestWakeWord = onStartTestWakeWord,
                onStopTestWakeWord = onStopTestWakeWord,
                onAddCustomWakeWord = onAddCustomWakeWord,
                onDeleteCustomWakeWord = onDeleteCustomWakeWord,
            )
        }
    }
}

@Composable
private fun SectionHeader(text: String, modifier: Modifier = Modifier) {
    val colorScheme = LocalHAColorScheme.current
    Text(
        text = text,
        style = HATextStyle.BodyMedium,
        color = colorScheme.colorTextSecondary,
        modifier = modifier,
    )
}

@Composable
private fun ColumnScope.WakeWordSection(
    uiState: AssistSettingsUiState,
    hasAudioPermission: Boolean,
    onToggleWakeWord: (Boolean) -> Unit,
    onSelectWakeWord: (MicroWakeWordModelConfig) -> Unit,
    onStartTestWakeWord: () -> Unit,
    onStopTestWakeWord: () -> Unit,
    onAddCustomWakeWord: () -> Unit,
    onDeleteCustomWakeWord: (MicroWakeWordModelConfig) -> Unit,
) {
    val isWakeWordEnabled = uiState.isWakeWordEnabled && hasAudioPermission
    SettingsSwitchRow(
        text = stringResource(commonR.string.assist_wake_word_enable),
        checked = isWakeWordEnabled,
        canToggle = uiState.isDefaultAssistant,
        onToggle = onToggleWakeWord,
    )

    AnimatedVisibility(visible = isWakeWordEnabled) {
        Column(verticalArrangement = Arrangement.spacedBy(HADimens.SPACE4)) {
            val selectedModel = uiState.selectedWakeWordModel
            WakeWordModelSelector(
                selectedModel = selectedModel,
                availableModels = uiState.availableModels,
                onSelectModel = onSelectWakeWord,
                onAddCustomWakeWord = onAddCustomWakeWord,
                onDeleteCustomWakeWord = onDeleteCustomWakeWord,
                modifier = Modifier.fillMaxWidth(),
            )

            HAHint(
                text = stringResource(commonR.string.assist_wake_word_battery_warning),
                modifier = Modifier.fillMaxWidth(),
            )

            WakeWordTestSection(
                wakeWordName = uiState.selectedWakeWordModel?.wakeWord,
                isTesting = uiState.isTestingWakeWord,
                detected = uiState.wakeWordDetected,
                onStartTest = onStartTestWakeWord,
                onStopTest = onStopTestWakeWord,
            )
        }
    }
}

@Composable
private fun DefaultAssistantCard(isDefault: Boolean, onSetDefault: () -> Unit) {
    val colorScheme = LocalHAColorScheme.current

    HASettingsCard {
        Column(
            verticalArrangement = Arrangement.spacedBy(HADimens.SPACE3),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(HADimens.SPACE2),
            ) {
                if (isDefault) {
                    Icon(
                        imageVector = Mdi.Check.rememberImageVector(),
                        contentDescription = null,
                        tint = colorScheme.colorOnSuccessNormal,
                        modifier = Modifier.size(24.dp),
                    )
                }
                Text(
                    text = stringResource(
                        if (isDefault) {
                            commonR.string.assist_default_assistant_enabled
                        } else {
                            commonR.string.assist_default_assistant_disabled
                        },
                    ),
                    style = HATextStyle.Body,
                    color = colorScheme.colorTextPrimary,
                )
            }

            if (!isDefault) {
                HAFilledButton(
                    text = stringResource(commonR.string.assist_set_default),
                    onClick = onSetDefault,
                )
            }
        }
    }
}

@Composable
private fun SettingsSwitchRow(text: String, checked: Boolean, canToggle: Boolean, onToggle: (Boolean) -> Unit) {
    val colorScheme = LocalHAColorScheme.current
    val interactionSource = remember { MutableInteractionSource() }

    HASettingsCard(
        // One accessibility node announcing the label and the on/off state together
        modifier = Modifier.clip(RoundedCornerShape(HARadius.XL))
            .toggleable(
                value = checked && canToggle,
                interactionSource = interactionSource,
                indication = LocalIndication.current,
                enabled = canToggle,
                role = Role.Switch,
                onValueChange = onToggle,
            ),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = text,
                style = HATextStyle.Body,
                modifier = Modifier.weight(1f),
                textAlign = TextAlign.Start,
                color = if (canToggle) colorScheme.colorTextPrimary else colorScheme.colorTextDisabled,
            )
            HASwitch(
                checked = checked && canToggle,
                onCheckedChange = null,
                enabled = canToggle,
                interactionSource = interactionSource,
            )
        }
    }
}

/** Key of an entry of the wake word dropdown. */
private sealed interface WakeWordOption {
    /** A wake word model, identified by its wake word. */
    data class Model(val wakeWord: String) : WakeWordOption

    /** The last entry, which opens the sheet to add a custom wake word instead of selecting a model. */
    data object AddCustom : WakeWordOption
}

@Composable
private fun WakeWordModelSelector(
    selectedModel: MicroWakeWordModelConfig?,
    availableModels: List<MicroWakeWordModelConfig>,
    onSelectModel: (MicroWakeWordModelConfig) -> Unit,
    onAddCustomWakeWord: () -> Unit,
    onDeleteCustomWakeWord: (MicroWakeWordModelConfig) -> Unit,
    modifier: Modifier = Modifier,
) {
    // The wake word is unique (imports with an existing name are rejected) and is also what the
    // selection is stored as, while model file names of custom models can clash.
    val modelsByKey = remember(availableModels) {
        availableModels.associateBy<_, WakeWordOption> { WakeWordOption.Model(it.wakeWord) }
    }
    val addCustomLabel = stringResource(commonR.string.assist_wake_word_import)
    val customLabel = stringResource(commonR.string.assist_wake_word_custom)
    val items = remember(modelsByKey, addCustomLabel, customLabel) {
        modelsByKey.map { (key, config) ->
            HADropdownItem(
                key = key,
                label = config.wakeWord,
                supportingText = customLabel.takeIf { config.isCustom },
            )
        } + HADropdownItem<WakeWordOption>(key = WakeWordOption.AddCustom, label = addCustomLabel)
    }
    // Removing deletes the model files, so it is confirmed first. The dialog keeps the word to remove,
    // so it cannot remove another word if the selection changes while it is open.
    var wakeWordToRemove by rememberSaveable { mutableStateOf<String?>(null) }

    HADropdownMenu<WakeWordOption>(
        items = items,
        selectedKey = selectedModel?.let { WakeWordOption.Model(it.wakeWord) },
        onItemSelected = { key ->
            when (key) {
                is WakeWordOption.Model -> modelsByKey[key]?.let(onSelectModel)
                WakeWordOption.AddCustom -> onAddCustomWakeWord()
            }
        },
        modifier = modifier,
        label = stringResource(commonR.string.assist_wake_word_model),
        placeholder = null,
        trailingContent = if (selectedModel?.isCustom == true) {
            {
                HAIconButton(
                    icon = Mdi.Close.rememberImageVector(),
                    onClick = { wakeWordToRemove = selectedModel.wakeWord },
                    contentDescription = stringResource(commonR.string.assist_wake_word_delete),
                    variant = ButtonVariant.NEUTRAL,
                )
            }
        } else {
            null
        },
    )

    val modelToRemove = wakeWordToRemove
        ?.let { modelsByKey[WakeWordOption.Model(it)] }
        ?.takeIf { it.isCustom }
    if (modelToRemove != null) {
        RemoveCustomWakeWordDialog(
            wakeWord = modelToRemove.wakeWord,
            onConfirm = {
                wakeWordToRemove = null
                onDeleteCustomWakeWord(modelToRemove)
            },
            onDismiss = { wakeWordToRemove = null },
        )
    }
}

@Composable
private fun RemoveCustomWakeWordDialog(wakeWord: String, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    // HATheme sets the dialog background only, so the text colors are set here to stay readable in dark mode
    val colorScheme = LocalHAColorScheme.current
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = stringResource(commonR.string.assist_wake_word_delete_title, wakeWord),
                style = HATextStyle.HeadlineMedium,
                color = colorScheme.colorTextPrimary,
            )
        },
        text = {
            Text(
                text = stringResource(commonR.string.assist_wake_word_delete_message),
                style = HATextStyle.Body,
                color = colorScheme.colorTextSecondary,
            )
        },
        confirmButton = {
            HAPlainButton(
                text = stringResource(commonR.string.assist_wake_word_delete),
                onClick = onConfirm,
                variant = ButtonVariant.DANGER,
            )
        },
        dismissButton = {
            HAPlainButton(text = stringResource(commonR.string.cancel), onClick = onDismiss)
        },
    )
}

@Composable
private fun WakeWordTestSection(
    wakeWordName: String?,
    isTesting: Boolean,
    detected: Boolean,
    onStartTest: () -> Unit,
    onStopTest: () -> Unit,
) {
    val colorScheme = LocalHAColorScheme.current

    HASettingsCard {
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(HADimens.SPACE3),
        ) {
            HAFilledButton(
                text = stringResource(
                    if (isTesting) commonR.string.assist_wake_word_stop_test else commonR.string.assist_wake_word_test,
                ),
                onClick = if (isTesting) onStopTest else onStartTest,
                prefix = {
                    Icon(
                        imageVector = Mdi.Microphone.rememberImageVector(),
                        contentDescription = null,
                        modifier = Modifier.size(24.dp),
                    )
                },
            )

            if (isTesting && wakeWordName != null) {
                Text(
                    text = stringResource(commonR.string.assist_wake_word_test_hint, wakeWordName),
                    style = HATextStyle.BodyMedium,
                    color = colorScheme.colorTextSecondary,
                )
            }

            AnimatedVisibility(
                visible = detected,
                enter = fadeIn(),
                exit = fadeOut(),
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(HADimens.SPACE2),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = Mdi.Check.rememberImageVector(),
                        contentDescription = null,
                        tint = colorScheme.colorOnSuccessNormal,
                        modifier = Modifier.size(24.dp),
                    )
                    Text(
                        text = stringResource(commonR.string.assist_wake_word_detected),
                        style = HATextStyle.Body,
                        color = colorScheme.colorOnSuccessNormal,
                    )
                }
            }
        }
    }
}

@Preview
@Composable
private fun AssistSettingsContentPreview() {
    HAThemeForPreview {
        AssistSettingsContent(
            uiState = AssistSettingsUiState(
                isLoading = false,
                isDefaultAssistant = true,
                isWakeWordEnabled = true,
                selectedWakeWordModel = null,
                availableModels = emptyList(),
                isTestingWakeWord = true,
                wakeWordDetected = false,
            ),
            hasAudioPermission = true,
            onSetDefaultAssistant = {},
            onToggleListeningChime = {},
            onToggleWakeWord = {},
            onSelectWakeWord = {},
            onStartTestWakeWord = {},
            onStopTestWakeWord = {},
            onAddCustomWakeWord = {},
            onDeleteCustomWakeWord = {},
        )
    }
}

@Preview
@Composable
private fun AssistSettingsContentNotDefaultPreview() {
    HAThemeForPreview {
        AssistSettingsContent(
            uiState = AssistSettingsUiState(
                isLoading = false,
                isDefaultAssistant = false,
                isWakeWordEnabled = false,
                selectedWakeWordModel = null,
                availableModels = emptyList(),
            ),
            hasAudioPermission = false,
            onSetDefaultAssistant = {},
            onToggleListeningChime = {},
            onToggleWakeWord = {},
            onSelectWakeWord = {},
            onStartTestWakeWord = {},
            onStopTestWakeWord = {},
            onAddCustomWakeWord = {},
            onDeleteCustomWakeWord = {},
        )
    }
}

@Preview
@Composable
private fun AssistSettingsContentUnsupportedDevicePreview() {
    HAThemeForPreview {
        AssistSettingsContent(
            uiState = AssistSettingsUiState(
                isLoading = false,
                isDefaultAssistant = true,
                isWakeWordEnabled = false,
                selectedWakeWordModel = null,
                availableModels = emptyList(),
            ),
            hasAudioPermission = true,
            onSetDefaultAssistant = {},
            onToggleListeningChime = {},
            onToggleWakeWord = {},
            onSelectWakeWord = {},
            onStartTestWakeWord = {},
            onStopTestWakeWord = {},
            onAddCustomWakeWord = {},
            onDeleteCustomWakeWord = {},
        )
    }
}
