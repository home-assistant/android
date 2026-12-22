package io.homeassistant.companion.android.settings.assist

import androidx.compose.runtime.Composable
import androidx.core.net.toUri
import com.android.tools.screenshot.PreviewTest
import io.homeassistant.companion.android.assist.wakeword.CustomWakeWordImportResult
import io.homeassistant.companion.android.assist.wakeword.MicroWakeWordModelConfig
import io.homeassistant.companion.android.common.compose.theme.HAThemeForPreview
import io.homeassistant.companion.android.util.compose.HAPreviews

class AssistSettingsScreenScreenshotTest {

    private val testModels = listOf(
        MicroWakeWordModelConfig(
            wakeWord = "Okay Nabu",
            author = "test",
            website = "https://test.com",
            model = "okay_nabu.tflite",
            trainedLanguages = listOf("en"),
            version = 1,
            micro = MicroWakeWordModelConfig.MicroFrontendConfig(
                probabilityCutoff = 0.5f,
                featureStepSize = 10,
                slidingWindowSize = 20,
            ),
        ),
        MicroWakeWordModelConfig(
            wakeWord = "Hey Jarvis",
            author = "test",
            website = "https://test.com",
            model = "hey_jarvis.tflite",
            trainedLanguages = listOf("en"),
            version = 1,
            micro = MicroWakeWordModelConfig.MicroFrontendConfig(
                probabilityCutoff = 0.5f,
                featureStepSize = 10,
                slidingWindowSize = 20,
            ),
        ),
    )

    @PreviewTest
    @HAPreviews
    @Composable
    fun `Assist settings is loading`() {
        HAThemeForPreview {
            AssistSettingsContent(
                uiState = AssistSettingsUiState(
                    isLoading = true,
                    isDefaultAssistant = true,
                    isWakeWordEnabled = true,
                    selectedWakeWordModel = testModels[0],
                    availableModels = testModels,
                    isTestingWakeWord = false,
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

    @PreviewTest
    @HAPreviews
    @Composable
    fun `Assist settings as default assistant with wake word enabled`() {
        HAThemeForPreview {
            AssistSettingsContent(
                uiState = AssistSettingsUiState(
                    isLoading = false,
                    isDefaultAssistant = true,
                    isWakeWordEnabled = true,
                    selectedWakeWordModel = testModels[0],
                    availableModels = testModels,
                    isTestingWakeWord = false,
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

    @PreviewTest
    @HAPreviews
    @Composable
    fun `Assist settings with a custom wake word selected`() {
        val customModel = MicroWakeWordModelConfig(
            wakeWord = "Hey Custom",
            author = "test",
            website = "https://test.com",
            model = "hey_custom.tflite",
            trainedLanguages = listOf("en"),
            version = 2,
            micro = MicroWakeWordModelConfig.MicroFrontendConfig(
                probabilityCutoff = 0.75f,
                featureStepSize = 10,
                slidingWindowSize = 5,
            ),
            customModelFilePath = "/data/custom_wake_words/1/model.tflite",
        )
        HAThemeForPreview {
            AssistSettingsContent(
                uiState = AssistSettingsUiState(
                    isLoading = false,
                    isDefaultAssistant = true,
                    isWakeWordEnabled = true,
                    selectedWakeWordModel = customModel,
                    availableModels = testModels + customModel,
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

    @PreviewTest
    @HAPreviews
    @Composable
    fun `Assist settings not default assistant`() {
        HAThemeForPreview {
            AssistSettingsContent(
                uiState = AssistSettingsUiState(
                    isLoading = false,
                    isDefaultAssistant = false,
                    isListeningChimeEnabled = false,
                    isWakeWordEnabled = false,
                    selectedWakeWordModel = testModels[0],
                    availableModels = testModels,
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

    @PreviewTest
    @HAPreviews
    @Composable
    fun `Assist settings testing wake word with detection`() {
        HAThemeForPreview {
            AssistSettingsContent(
                uiState = AssistSettingsUiState(
                    isLoading = false,
                    isDefaultAssistant = true,
                    isWakeWordEnabled = true,
                    selectedWakeWordModel = testModels[0],
                    availableModels = testModels,
                    isTestingWakeWord = true,
                    wakeWordDetected = true,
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

    @PreviewTest
    @HAPreviews
    @Composable
    fun `Assist settings testing wake word with no detection`() {
        HAThemeForPreview {
            AssistSettingsContent(
                uiState = AssistSettingsUiState(
                    isLoading = false,
                    isDefaultAssistant = true,
                    isWakeWordEnabled = true,
                    selectedWakeWordModel = testModels[0],
                    availableModels = testModels,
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

    @PreviewTest
    @HAPreviews
    @Composable
    fun `Add custom wake word sheet`() {
        HAThemeForPreview {
            AddCustomWakeWordContent(
                state = AddCustomWakeWordUiState(),
                onLinkChange = {},
                onAddFromLink = {},
                onPickConfigFile = {},
                onPickModelFile = {},
            )
        }
    }

    @PreviewTest
    @HAPreviews
    @Composable
    fun `Add custom wake word sheet with an error`() {
        HAThemeForPreview {
            AddCustomWakeWordContent(
                state = AddCustomWakeWordUiState(
                    link = "http://homeassistant.local:8123/local/hey_tomi.json",
                    configFileUri = "content://picked/hey_test.json".toUri(),
                    error = CustomWakeWordImportResult.DownloadFailed,
                ),
                onLinkChange = {},
                onAddFromLink = {},
                onPickConfigFile = {},
                onPickModelFile = {},
            )
        }
    }
}
