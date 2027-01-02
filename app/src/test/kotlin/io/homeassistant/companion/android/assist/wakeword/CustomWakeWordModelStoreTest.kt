package io.homeassistant.companion.android.assist.wakeword

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.HiltTestApplication
import io.homeassistant.companion.android.microwakeword.MicroWakeWord
import java.io.File
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class)
class CustomWakeWordModelStoreTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val testDispatcher = StandardTestDispatcher()
    private lateinit var sourceDir: File
    private var validatorResult = true
    private var validatedConfig: MicroWakeWordModelConfig? = null
    private lateinit var store: CustomWakeWordModelStore

    @Before
    fun setUp() {
        sourceDir = File(context.cacheDir, "picked").apply {
            deleteRecursively()
            mkdirs()
        }
        File(context.filesDir, "custom_wake_words").deleteRecursively()
        store = CustomWakeWordModelStore(
            context = context,
            rootDir = File(context.filesDir, "custom_wake_words"),
            validator = { modelFile, config ->
                assertTrue("The validator must receive the copied model", modelFile.isFile)
                validatedConfig = config
                validatorResult
            },
            ioDispatcher = testDispatcher,
        )
    }

    @Test
    fun `Given a valid json and tflite when import then the model is stored and listed`() = runTest(testDispatcher) {
        val result = store.import(files(pick("hey_test.json", VALID_CONFIG), pickModel()), emptySet())

        val imported = (result as CustomWakeWordImportResult.Success).model
        assertEquals("Hey Test", imported.wakeWord)
        assertEquals(0.75f, imported.micro.probabilityCutoff)
        assertTrue(imported.isCustom)
        assertTrue(File(imported.customModelFilePath!!).readBytes().contentEquals(MODEL_BYTES))
        assertEquals("Hey Test", validatedConfig?.wakeWord)
        assertEquals(listOf(imported), store.getModels())
    }

    @Test
    fun `Given a json that is not a wake word configuration when import then fail with invalid config`() = runTest(testDispatcher) {
        val invalidConfigs = listOf(
            "not json",
            """{"hello": "world"}""",
            VALID_CONFIG.replace("\"micro\",", "\"openwakeword\","),
            VALID_CONFIG.replace("\"version\": 2", "\"version\": 1"),
            VALID_CONFIG.replace("0.75", "1.5"),
            // Rounded down to 0 by the engine, the model would detect any sound
            VALID_CONFIG.replace("0.75", "0.003"),
            // The engine needs the probabilities to be above the cutoff, which they can never be at 1.0
            VALID_CONFIG.replace("0.75", "1.0"),
            VALID_CONFIG.replace("\"Hey Test\"", "\" \""),
            VALID_CONFIG.replace("\"sliding_window_size\": 5", "\"sliding_window_size\": 0"),
            VALID_CONFIG.replace("\"sliding_window_size\": 5", "\"sliding_window_size\": 2147483647"),
            VALID_CONFIG.replace("\"feature_step_size\": 10", "\"feature_step_size\": 0"),
            VALID_CONFIG.replace("\"feature_step_size\": 10", "\"feature_step_size\": 1000"),
        )

        for (config in invalidConfigs) {
            val result = store.import(files(pick("model.json", config), pickModel()), emptySet())
            assertEquals("Config should be rejected: $config", CustomWakeWordImportResult.InvalidConfig, result)
        }
        assertNull("The model must not be validated when the config is invalid", validatedConfig)
        assertNothingStored()
    }

    @Test
    fun `Given a wake word name already available when import then fail with duplicate name`() = runTest(testDispatcher) {
        val result = store.import(files(pick("hey_test.json", VALID_CONFIG), pickModel()), setOf("hey test"))

        assertEquals(CustomWakeWordImportResult.DuplicateName, result)
        assertNull(validatedConfig)
        assertNothingStored()
    }

    @Test
    fun `Given a model with the same name stored meanwhile when import then fail with duplicate name`() = runTest(testDispatcher) {
        importValidModel()

        // The caller's list of names does not contain the model stored by the other import yet
        val result = store.import(files(pick("hey_test.json", VALID_CONFIG), pickModel()), emptySet())

        assertEquals(CustomWakeWordImportResult.DuplicateName, result)
        assertEquals(1, store.getModels().size)
    }

    @Test
    fun `Given the smallest cutoff the engine supports when import then the model is stored`() = runTest(testDispatcher) {
        val config = VALID_CONFIG.replace("0.75", "0.004")

        val result = store.import(files(pick("hey_test.json", config), pickModel()), emptySet())

        assertTrue(result is CustomWakeWordImportResult.Success)
    }

    @Test
    fun `Given the largest cutoff the engine supports when import then the model is stored`() = runTest(testDispatcher) {
        val config = VALID_CONFIG.replace("0.75", "0.999")

        val result = store.import(files(pick("hey_test.json", config), pickModel()), emptySet())

        assertTrue(result is CustomWakeWordImportResult.Success)
    }

    @Test
    fun `Given a model the engine cannot run when import then fail with incompatible model`() = runTest(testDispatcher) {
        validatorResult = false

        val result = store.import(files(pick("hey_test.json", VALID_CONFIG), pickModel()), emptySet())

        assertEquals(CustomWakeWordImportResult.IncompatibleModel, result)
        assertNothingStored()
    }

    @Test
    fun `Given a model bigger than the limit when import then fail with file too large`() = runTest(testDispatcher) {
        val bigModel = pick("big.tflite", ByteArray((MAX_MODEL_BYTES + 1).toInt()))

        val result = store.import(files(pick("hey_test.json", VALID_CONFIG), bigModel), emptySet())

        assertEquals(CustomWakeWordImportResult.FileTooLarge, result)
        assertNothingStored()
    }

    @Test
    fun `Given a missing file when import then fail with storage error`() = runTest(testDispatcher) {
        val missing = Uri.fromFile(File(sourceDir, "missing.tflite"))

        val result = store.import(files(pick("hey_test.json", VALID_CONFIG), missing), emptySet())

        assertEquals(CustomWakeWordImportResult.StorageError, result)
        assertNothingStored()
    }

    @Test
    fun `Given an imported model when delete then it is no longer listed`() = runTest(testDispatcher) {
        val imported = importValidModel()

        assertTrue(store.delete(imported))

        assertEquals(emptyList<MicroWakeWordModelConfig>(), store.getModels())
        assertFalse(File(imported.customModelFilePath!!).exists())
    }

    @Test
    fun `Given a bundled model when delete then nothing is deleted`() = runTest(testDispatcher) {
        val imported = importValidModel()

        assertFalse(store.delete(imported.copy(customModelFilePath = null)))

        assertEquals(listOf(imported), store.getModels())
    }

    @Test
    fun `Given a model path outside the store when delete then nothing is deleted`() = runTest(testDispatcher) {
        val outside = File(sourceDir, "model.tflite").apply { writeBytes(MODEL_BYTES) }

        assertFalse(store.delete(importValidModel().copy(customModelFilePath = outside.absolutePath)))

        assertTrue(outside.exists())
    }

    @Test
    fun `Given a stored model with a missing file when getModels then it is skipped`() = runTest(testDispatcher) {
        val imported = importValidModel()
        File(imported.customModelFilePath!!).delete()

        assertEquals(emptyList<MicroWakeWordModelConfig>(), store.getModels())
    }

    @Test
    fun `Given an import left behind by a killed process when getModels then it is deleted`() = runTest(testDispatcher) {
        val staleImport = File(context.filesDir, "custom_wake_words/.import-stale").apply {
            mkdirs()
            File(this, "model.tflite").writeBytes(MODEL_BYTES)
        }

        assertEquals(emptyList<MicroWakeWordModelConfig>(), store.getModels())

        assertFalse(staleImport.exists())
        assertNothingStored()
    }

    @Test
    fun `Given the largest supported values when import then the configuration is accepted`() = runTest(testDispatcher) {
        val json = VALID_CONFIG
            .replace("\"sliding_window_size\": 5", "\"sliding_window_size\": ${MicroWakeWord.MAX_SLIDING_WINDOW_SIZE}")
            .replace("\"feature_step_size\": 10", "\"feature_step_size\": ${MicroWakeWord.MAX_FEATURE_STEP_SIZE_MS}")

        store.import(files(pick("hey_test.json", json), pickModel()), emptySet())

        val config = validatedConfig
        assertEquals(MicroWakeWord.MAX_SLIDING_WINDOW_SIZE, config?.micro?.slidingWindowSize)
        assertEquals(MicroWakeWord.MAX_FEATURE_STEP_SIZE_MS, config?.micro?.featureStepSize)
    }

    @Test
    fun `Given a real ESPHome configuration when import then all fields are read`() = runTest(testDispatcher) {
        store.import(files(pick("hey_test.json", VALID_CONFIG), pickModel()), emptySet())

        val config = validatedConfig

        assertEquals("Hey Test", config?.wakeWord)
        assertEquals("tester", config?.author)
        assertEquals(listOf("en"), config?.trainedLanguages)
        assertEquals(10, config?.micro?.featureStepSize)
        assertEquals(5, config?.micro?.slidingWindowSize)
        assertNull("A parsed configuration is not a custom model yet", config?.customModelFilePath)
    }

    @Test
    fun `Given a configuration without the optional website when import then the model is stored`() = runTest(testDispatcher) {
        val json = VALID_CONFIG.replace("  \"website\": \"https://example.com\",\n", "")
        assertFalse(json.contains("website"))

        val result = store.import(files(pick("hey_test.json", json), pickModel()), emptySet())

        val imported = (result as CustomWakeWordImportResult.Success).model
        assertEquals("Hey Test", imported.wakeWord)
        assertEquals("", imported.website)
    }

    private suspend fun importValidModel(): MicroWakeWordModelConfig {
        val result = store.import(files(pick("hey_test.json", VALID_CONFIG), pickModel()), emptySet())
        return (result as CustomWakeWordImportResult.Success).model
    }

    private fun assertNothingStored() {
        val rootDir = File(context.filesDir, "custom_wake_words")
        assertTrue("No file must be left behind", rootDir.listFiles().isNullOrEmpty())
    }

    private fun files(config: Uri, model: Uri) = CustomWakeWordFiles(configUri = config, modelUri = model)

    private fun pick(name: String, content: String): Uri = pick(name, content.toByteArray())

    private fun pick(name: String, content: ByteArray): Uri = Uri.fromFile(File(sourceDir, name).apply { writeBytes(content) })

    private fun pickModel(name: String = "hey_test.tflite"): Uri = pick(name, MODEL_BYTES)

    private companion object {
        val MODEL_BYTES = ByteArray(1024) { it.toByte() }

        // Same format as the models bundled with the app and published by ESPHome
        val VALID_CONFIG = """
            {
              "type": "micro",
              "wake_word": "Hey Test",
              "author": "tester",
              "website": "https://example.com",
              "model": "hey_test.tflite",
              "trained_languages": ["en"],
              "version": 2,
              "micro": {
                "probability_cutoff": 0.75,
                "feature_step_size": 10,
                "sliding_window_size": 5,
                "tensor_arena_size": 30000,
                "minimum_esphome_version": "2024.7.0"
              }
            }
        """.trimIndent()
    }
}
