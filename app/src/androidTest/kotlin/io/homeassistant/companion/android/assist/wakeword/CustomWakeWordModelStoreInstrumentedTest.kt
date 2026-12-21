package io.homeassistant.companion.android.assist.wakeword

import android.content.Context
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.homeassistant.companion.android.microwakeword.MicroWakeWord
import java.io.File
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Imports the models bundled with the app as if they were custom models, to validate the import
 * with the real native engine.
 */
@RunWith(AndroidJUnit4::class)
class CustomWakeWordModelStoreInstrumentedTest {

    private val context: Context
        get() = InstrumentationRegistry.getInstrumentation().targetContext

    private lateinit var pickedDir: File
    private lateinit var store: CustomWakeWordModelStore

    @Before
    fun setUp() {
        pickedDir = File(context.cacheDir, "picked_models").apply {
            deleteRecursively()
            mkdirs()
        }
        store = CustomWakeWordModelStore(context) { OkHttpClient() }
    }

    @After
    fun tearDown() = runTest {
        store.getModels().forEach { store.delete(it) }
        pickedDir.deleteRecursively()
    }

    @Test
    fun bundledModels_importedAsCustomModels_loadAndRunInTheEngine() = runTest {
        val bundledModels = MicroWakeWordModelConfig.loadAvailableModels(context)
        assertTrue("Expected bundled models to import", bundledModels.isNotEmpty())

        for (bundled in bundledModels) {
            val result = store.import(pickBundledModel(bundled), existingWakeWords = emptySet())

            val imported = (result as CustomWakeWordImportResult.Success).model
            assertEquals(bundled.wakeWord, imported.wakeWord)
            assertEquals(bundled.micro, imported.micro)
            imported.newEngine().use { engine ->
                assertFalse(
                    "Silence should not trigger '${imported.wakeWord}'",
                    engine.processAudio(ShortArray(SAMPLES_PER_CHUNK)),
                )
            }
            assertTrue(store.delete(imported))
        }
    }

    @Test
    fun invalidModelFile_isRejectedByTheEngine() = runTest {
        val bundled = MicroWakeWordModelConfig.loadAvailableModels(context).first()
        val config = copyAsset("wakeword/${bundled.model.replace(".tflite", ".json")}", "model.json")
        val notAModel = Uri.fromFile(File(pickedDir, "model.tflite").apply { writeBytes(ByteArray(4096) { 7 }) })

        val result = store.import(CustomWakeWordSource.Files(config, notAModel), existingWakeWords = emptySet())

        assertEquals(CustomWakeWordImportResult.IncompatibleModel, result)
        assertTrue(store.getModels().isEmpty())
    }

    private fun pickBundledModel(model: MicroWakeWordModelConfig): CustomWakeWordSource.Files {
        val configAsset = model.modelAssetPath.replace(".tflite", ".json")
        return CustomWakeWordSource.Files(
            copyAsset(configAsset, "${model.model}.json"),
            copyAsset(model.modelAssetPath, model.model),
        )
    }

    private fun copyAsset(assetPath: String, fileName: String): Uri {
        val target = File(pickedDir, fileName)
        context.assets.open(assetPath).use { input -> target.outputStream().use { input.copyTo(it) } }
        return Uri.fromFile(target)
    }

    private fun MicroWakeWordModelConfig.newEngine() = MicroWakeWord(
        modelBuffer = loadModelBuffer(context, this),
        featureStepSizeMs = micro.featureStepSize,
        probabilityCutoff = micro.probabilityCutoff,
        slidingWindowSize = micro.slidingWindowSize,
    )

    private companion object {
        const val SAMPLES_PER_CHUNK = 160
    }
}
