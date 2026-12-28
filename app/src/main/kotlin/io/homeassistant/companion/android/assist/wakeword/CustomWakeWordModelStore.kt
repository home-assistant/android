package io.homeassistant.companion.android.assist.wakeword

import android.content.Context
import android.net.Uri
import androidx.annotation.VisibleForTesting
import dagger.hilt.android.qualifiers.ApplicationContext
import io.homeassistant.companion.android.common.util.kotlinJsonMapper
import io.homeassistant.companion.android.microwakeword.MicroWakeWord
import io.homeassistant.companion.android.util.sensitive
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import timber.log.Timber

/** Directory, inside the app files directory, holding one sub-directory per imported model. */
private const val CUSTOM_MODELS_DIR = "custom_wake_words"

/** Prefix of the temporary directory used while a model is being imported. */
private const val IMPORT_DIR_PREFIX = ".import-"

private const val CONFIG_FILE_NAME = "config.json"
private const val MODEL_FILE_NAME = "model.tflite"

/** Value of the `type` field of a microWakeWord model configuration. */
private const val MICRO_MODEL_TYPE = "micro"

/** Version of the microWakeWord model format supported by the native engine. */
@VisibleForTesting
internal const val SUPPORTED_MODEL_VERSION = 2

/** Upper bound for the configuration file; real ones are well under 1 KiB. */
@VisibleForTesting
internal const val MAX_CONFIG_BYTES = 64 * 1024L

/** Upper bound for the model file; microWakeWord models are around 60 KiB. */
@VisibleForTesting
internal const val MAX_MODEL_BYTES = 1024 * 1024L

/**
 * Silence fed to a model once to make sure the engine can run it: 3 seconds at 16kHz. This is enough
 * feature frames for several inferences with any supported feature step size and model stride.
 */
private const val VALIDATION_SAMPLES = 3 * 16_000

/**
 * The native engine stores the probability cutoff as a byte: `cutoff * 255`, rounded down. It detects
 * the wake word when the sum of the recent probabilities is above `cutoff * window size`.
 */
private const val QUANTIZED_PROBABILITY_MAX = 255

/**
 * The `.json` configuration and the `.tflite` model of a custom wake word, picked one after the other on the device.
 */
data class CustomWakeWordFiles(val configUri: Uri, val modelUri: Uri)

/**
 * Checks that the native engine can load and run a model with the given configuration.
 */
internal fun interface CustomWakeWordModelValidator {
    fun canLoad(modelFile: File, config: MicroWakeWordModelConfig): Boolean
}

/**
 * Result of [CustomWakeWordModelStore.import].
 */
sealed interface CustomWakeWordImportResult {
    /** The model was imported and is now available as [model]. */
    data class Success(val model: MicroWakeWordModelConfig) : CustomWakeWordImportResult

    /** The model could not be imported, nothing was stored. */
    sealed interface Failure : CustomWakeWordImportResult

    /** The `.json` file is not a supported microWakeWord model configuration. */
    data object InvalidConfig : Failure

    /** One of the files is bigger than a microWakeWord model can be. */
    data object FileTooLarge : Failure

    /** A wake word with the same name is already available. */
    data object DuplicateName : Failure

    /** The `.tflite` file cannot be run by the wake word engine with this configuration. */
    data object IncompatibleModel : Failure

    /** The files could not be read or stored. */
    data object StorageError : Failure
}

/**
 * Stores the microWakeWord models imported by the user in the app private storage.
 *
 * A model is made of the same two files as the models bundled with the app: a JSON configuration
 * (the format used by [ESPHome](https://github.com/esphome/micro-wake-word-models)) and a `.tflite`
 * model. Each imported model is validated with the native engine before it is stored, so only
 * models that can actually run are offered to the user.
 */
@Singleton
class CustomWakeWordModelStore @VisibleForTesting internal constructor(
    private val context: Context,
    private val rootDir: File,
    private val validator: CustomWakeWordModelValidator = CustomWakeWordModelValidator(::canLoadWithEngine),
    private val ioDispatcher: CoroutineDispatcher,
) {
    @Inject
    constructor(@ApplicationContext context: Context) : this(
        context = context,
        rootDir = File(context.filesDir, CUSTOM_MODELS_DIR),
        ioDispatcher = Dispatchers.IO,
    )

    /**
     * Guards the stored models. It is only held for short file operations, never while a model is
     * copied or validated, so loading the models for the wake word listener is never blocked.
     */
    private val mutex = Mutex()

    /** Temporary directories of the imports running in this process. Guarded by [mutex]. */
    private val activeImportDirs = mutableSetOf<File>()

    /** Whether the temporary directories left by a process that was killed during an import were deleted. */
    private var staleImportsDeleted = false

    /**
     * Returns the imported models. Models whose files are missing or unreadable are skipped.
     */
    suspend fun getModels(): List<MicroWakeWordModelConfig> = withContext(ioDispatcher) {
        mutex.withLock {
            deleteStaleImports()
            readModels()
        }
    }

    /**
     * Imports a model from the files picked by the user.
     *
     * The files are copied and validated in a temporary directory first. Only the check for
     * a duplicate name and the move into the store run under the lock, so concurrent imports cannot store
     * two models with the same name.
     *
     * @param files the `.json` configuration and the `.tflite` model picked by the user
     * @param existingWakeWords names of the wake words already available, which an imported model may not reuse
     */
    suspend fun import(files: CustomWakeWordFiles, existingWakeWords: Set<String>): CustomWakeWordImportResult =
        withContext(ioDispatcher) {
            val importDir = File(rootDir, "$IMPORT_DIR_PREFIX${UUID.randomUUID()}")
            mutex.withLock {
                deleteStaleImports()
                activeImportDirs += importDir
            }
            try {
                importInto(importDir, files, existingWakeWords)
            } catch (e: IOException) {
                Timber.w("Failed to import custom wake word model: ${e.redactedDetails()}")
                CustomWakeWordImportResult.StorageError
            } catch (e: SecurityException) {
                Timber.w("Failed to read selected files: ${e.redactedDetails()}")
                CustomWakeWordImportResult.StorageError
            } finally {
                importDir.deleteRecursively()
                mutex.withLock { activeImportDirs -= importDir }
            }
        }

    /**
     * Deletes an imported model. Models bundled with the app are ignored.
     *
     * @return `true` if the model was deleted
     */
    suspend fun delete(model: MicroWakeWordModelConfig): Boolean = withContext(ioDispatcher) {
        mutex.withLock {
            val modelDir = model.customModelFilePath?.let { File(it).parentFile } ?: return@withLock false
            // Only delete directories created by this store
            if (modelDir.parentFile?.canonicalPath != rootDir.canonicalPath) {
                Timber.w("Refusing to delete a model outside of the custom models directory")
                return@withLock false
            }
            modelDir.deleteRecursively()
        }
    }

    private suspend fun importInto(
        importDir: File,
        files: CustomWakeWordFiles,
        existingWakeWords: Set<String>,
    ): CustomWakeWordImportResult {
        if (!importDir.mkdirs()) throw IOException("Cannot create $importDir")
        return copyPickedFiles(files, importDir) ?: storeIfValid(importDir, existingWakeWords)
    }

    /**
     * Deletes, once per process, the temporary directories of imports that never completed because Android
     * killed the process. The directories of the imports running now are kept. Must hold [mutex].
     */
    private fun deleteStaleImports() {
        if (staleImportsDeleted) return
        staleImportsDeleted = true
        rootDir.listFiles { file -> file.isDirectory && file.name.startsWith(IMPORT_DIR_PREFIX) }
            .orEmpty()
            .filterNot { it in activeImportDirs }
            .forEach { it.deleteRecursively() }
    }

    private fun readModels(): List<MicroWakeWordModelConfig> =
        rootDir.listFiles { file -> file.isDirectory && !file.name.startsWith(IMPORT_DIR_PREFIX) }
            .orEmpty()
            .mapNotNull(::readModel)

    /**
     * Copies the picked files into [importDir].
     *
     * @return the failure, or `null` if both files were copied
     */
    private fun copyPickedFiles(files: CustomWakeWordFiles, importDir: File): CustomWakeWordImportResult.Failure? {
        val copied =
            copyWithLimit(
                context.openPickedFile(files.configUri),
                File(importDir, CONFIG_FILE_NAME),
                MAX_CONFIG_BYTES,
            ) &&
                copyWithLimit(context.openPickedFile(files.modelUri), File(importDir, MODEL_FILE_NAME), MAX_MODEL_BYTES)
        return if (copied) null else CustomWakeWordImportResult.FileTooLarge
    }

    /**
     * Validates the files copied in [importDir] and moves them to their own directory in the store.
     */
    private suspend fun storeIfValid(importDir: File, existingWakeWords: Set<String>): CustomWakeWordImportResult {
        val config = parseConfig(File(importDir, CONFIG_FILE_NAME).readText())
        return when {
            config == null -> CustomWakeWordImportResult.InvalidConfig
            existingWakeWords.containsWakeWord(config.wakeWord) -> CustomWakeWordImportResult.DuplicateName
            !validator.canLoad(File(importDir, MODEL_FILE_NAME), config) ->
                CustomWakeWordImportResult.IncompatibleModel
            else -> mutex.withLock {
                // Check again with the models stored meanwhile by another import
                if (readModels().map { it.wakeWord }.containsWakeWord(config.wakeWord)) {
                    CustomWakeWordImportResult.DuplicateName
                } else {
                    CustomWakeWordImportResult.Success(moveToStore(importDir, config))
                }
            }
        }
    }

    private fun moveToStore(importDir: File, config: MicroWakeWordModelConfig): MicroWakeWordModelConfig {
        val modelDir = File(rootDir, UUID.randomUUID().toString())
        if (!importDir.renameTo(modelDir)) throw IOException("Cannot move imported model to $modelDir")
        Timber.d("Imported custom wake word model in ${modelDir.name}")
        return config.copy(customModelFilePath = File(modelDir, MODEL_FILE_NAME).absolutePath)
    }

    private fun readModel(modelDir: File): MicroWakeWordModelConfig? {
        val configFile = File(modelDir, CONFIG_FILE_NAME)
        val modelFile = File(modelDir, MODEL_FILE_NAME)
        if (!configFile.isFile || !modelFile.isFile) {
            Timber.w("Skipping incomplete custom wake word model in ${modelDir.name}")
            return null
        }
        val config = try {
            parseConfig(configFile.readText())
        } catch (e: IOException) {
            Timber.w(e, "Cannot read custom wake word model in ${modelDir.name}")
            null
        }
        return config?.copy(customModelFilePath = modelFile.absolutePath)
    }
}

/**
 * Describes an exception without its message in release builds: the message of an exception about
 * a picked file can contain its content URI or its original name.
 */
private fun Throwable.redactedDetails(): String = "${javaClass.simpleName}: ${sensitive { message.orEmpty() }}"

private fun Iterable<String>.containsWakeWord(wakeWord: String): Boolean = any {
    it.equals(wakeWord, ignoreCase = true)
}

private fun Context.openPickedFile(uri: Uri): InputStream =
    contentResolver.openInputStream(uri) ?: throw IOException("Cannot open selected file")

/**
 * Copies [input] into [target] and closes it, stopping as soon as more than [maxBytes] were read.
 *
 * @return `false` if the source is bigger than [maxBytes]
 */
private fun copyWithLimit(input: InputStream, target: File, maxBytes: Long): Boolean {
    val copied = input.use { source ->
        target.outputStream().use { sink ->
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            var total = 0L
            while (total <= maxBytes) {
                val read = source.read(buffer)
                if (read < 0) break
                sink.write(buffer, 0, read)
                total += read
            }
            total
        }
    }
    return copied <= maxBytes
}

/**
 * Parses a microWakeWord configuration, or returns `null` if it is not a supported one.
 */
private fun parseConfig(json: String): MicroWakeWordModelConfig? {
    return try {
        val root: JsonObject = kotlinJsonMapper.parseToJsonElement(json).jsonObject
        val type = root["type"]?.jsonPrimitive?.content
        val version = root["version"]?.jsonPrimitive?.intOrNull
        if (type != MICRO_MODEL_TYPE || version != SUPPORTED_MODEL_VERSION) {
            Timber.w("Unsupported wake word model type=${sensitive(type.orEmpty())} version=$version")
            return null
        }
        kotlinJsonMapper.decodeFromJsonElement(MicroWakeWordModelConfig.serializer(), root)
            .takeIf { it.isValid() }
    } catch (e: SerializationException) {
        // The message can contain the content of the file, such as the wake word
        Timber.w("Invalid wake word model configuration: ${sensitive(e.message.orEmpty())}")
        null
    } catch (e: IllegalArgumentException) {
        Timber.w("Invalid wake word model configuration: ${sensitive(e.message.orEmpty())}")
        null
    }
}

private fun MicroWakeWordModelConfig.isValid(): Boolean = wakeWord.isNotBlank() &&
    micro.probabilityCutoff in 0f..1f &&
    // A cutoff that the engine rounds down to 0 detects any sound, and the maximum cutoff can never be
    // exceeded, so the model would never detect the wake word
    (micro.probabilityCutoff * QUANTIZED_PROBABILITY_MAX).toInt() in 1 until QUANTIZED_PROBABILITY_MAX &&
    micro.featureStepSize in 1..MicroWakeWord.MAX_FEATURE_STEP_SIZE_MS &&
    micro.slidingWindowSize in 1..MicroWakeWord.MAX_SLIDING_WINDOW_SIZE

/**
 * Creates the native engine with the model and feeds it a few seconds of silence, the same way
 * [WakeWordListener] does, to make sure the model is a microWakeWord model the engine supports and
 * that inference actually runs. Called on the IO dispatcher of [CustomWakeWordModelStore].
 */
private fun canLoadWithEngine(modelFile: File, config: MicroWakeWordModelConfig): Boolean = try {
    MicroWakeWord(
        modelBuffer = loadModelFile(modelFile),
        featureStepSizeMs = config.micro.featureStepSize,
        probabilityCutoff = config.micro.probabilityCutoff,
        slidingWindowSize = config.micro.slidingWindowSize,
    ).use { engine ->
        engine.processAudio(ShortArray(VALIDATION_SAMPLES))
        val inferences = engine.successfulInferenceCount
        if (inferences == 0L) Timber.w("Wake word model did not run any inference")
        inferences > 0
    }
} catch (e: IllegalStateException) {
    Timber.w(e, "Wake word engine cannot load the model")
    false
} catch (e: IllegalArgumentException) {
    Timber.w(e, "Wake word engine rejected the model configuration")
    false
} catch (e: IOException) {
    Timber.w(e, "Cannot read the model")
    false
}
