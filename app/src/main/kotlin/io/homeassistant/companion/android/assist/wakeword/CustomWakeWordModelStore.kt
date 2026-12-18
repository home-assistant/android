package io.homeassistant.companion.android.assist.wakeword

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.annotation.VisibleForTesting
import dagger.hilt.android.qualifiers.ApplicationContext
import io.homeassistant.companion.android.common.util.kotlinJsonMapper
import io.homeassistant.companion.android.microwakeword.MicroWakeWord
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
private const val CONFIG_EXTENSION = "json"
private const val MODEL_EXTENSION = "tflite"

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

/** The two files of a model selected by the user. */
private data class SelectedModelFiles(val configUri: Uri, val modelUri: Uri)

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

    /** The selection did not contain exactly one `.json` and one `.tflite` file. */
    data object MissingFiles : Failure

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
    private val validator: CustomWakeWordModelValidator,
    private val ioDispatcher: CoroutineDispatcher,
) {
    @Inject
    constructor(@ApplicationContext context: Context) : this(
        context = context,
        validator = ::canLoadWithEngine,
        ioDispatcher = Dispatchers.IO,
    )

    private val rootDir: File
        get() = File(context.filesDir, CUSTOM_MODELS_DIR)

    private val mutex = Mutex()

    /**
     * Returns the imported models. Models whose files are missing or unreadable are skipped.
     */
    suspend fun getModels(): List<MicroWakeWordModelConfig> = withContext(ioDispatcher) {
        mutex.withLock {
            rootDir.listFiles { file -> file.isDirectory && !file.name.startsWith(IMPORT_DIR_PREFIX) }
                .orEmpty()
                .mapNotNull(::readModel)
        }
    }

    /**
     * Imports a model from the files selected by the user.
     *
     * @param uris the selected files, expected to be one `.json` configuration and one `.tflite` model
     * @param existingWakeWords names of the wake words already available, which an imported model may not reuse
     */
    suspend fun import(uris: List<Uri>, existingWakeWords: Set<String>): CustomWakeWordImportResult =
        withContext(ioDispatcher) {
            mutex.withLock {
                val importDir = File(rootDir, "$IMPORT_DIR_PREFIX${UUID.randomUUID()}")
                try {
                    importInto(importDir, uris, existingWakeWords)
                } catch (e: IOException) {
                    Timber.w(e, "Failed to import custom wake word model")
                    CustomWakeWordImportResult.StorageError
                } catch (e: SecurityException) {
                    Timber.w(e, "Failed to read selected files")
                    CustomWakeWordImportResult.StorageError
                } finally {
                    importDir.deleteRecursively()
                }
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

    private fun importInto(
        importDir: File,
        uris: List<Uri>,
        existingWakeWords: Set<String>,
    ): CustomWakeWordImportResult {
        val selectedFiles = selectModelFiles(uris)
        return when {
            selectedFiles == null -> CustomWakeWordImportResult.MissingFiles
            !copySelectedFiles(selectedFiles, importDir) -> CustomWakeWordImportResult.FileTooLarge
            else -> storeIfValid(importDir, existingWakeWords)
        }
    }

    /**
     * Returns the configuration and the model among the selected files, or `null` if the selection
     * is not exactly one `.json` file and one `.tflite` file.
     */
    private fun selectModelFiles(uris: List<Uri>): SelectedModelFiles? {
        val filesByExtension = uris.groupBy { displayName(it).substringAfterLast('.', "").lowercase() }
        val configUri = filesByExtension[CONFIG_EXTENSION]?.singleOrNull()
        val modelUri = filesByExtension[MODEL_EXTENSION]?.singleOrNull()
        return if (uris.size == 2 && configUri != null && modelUri != null) {
            SelectedModelFiles(configUri, modelUri)
        } else {
            null
        }
    }

    /**
     * Copies the selected files into [importDir].
     *
     * @return `false` if one of them is too large to be a wake word model file
     */
    private fun copySelectedFiles(files: SelectedModelFiles, importDir: File): Boolean {
        if (!importDir.mkdirs()) throw IOException("Cannot create $importDir")
        return copyWithLimit(files.configUri, File(importDir, CONFIG_FILE_NAME), MAX_CONFIG_BYTES) &&
            copyWithLimit(files.modelUri, File(importDir, MODEL_FILE_NAME), MAX_MODEL_BYTES)
    }

    /**
     * Validates the files copied in [importDir] and moves them to their own directory in the store.
     */
    private fun storeIfValid(importDir: File, existingWakeWords: Set<String>): CustomWakeWordImportResult {
        val config = parseConfig(File(importDir, CONFIG_FILE_NAME).readText())
        return when {
            config == null -> CustomWakeWordImportResult.InvalidConfig
            existingWakeWords.any { it.equals(config.wakeWord, ignoreCase = true) } ->
                CustomWakeWordImportResult.DuplicateName
            !validator.canLoad(File(importDir, MODEL_FILE_NAME), config) ->
                CustomWakeWordImportResult.IncompatibleModel
            else -> CustomWakeWordImportResult.Success(moveToStore(importDir, config))
        }
    }

    private fun moveToStore(importDir: File, config: MicroWakeWordModelConfig): MicroWakeWordModelConfig {
        val modelDir = File(rootDir, UUID.randomUUID().toString())
        if (!importDir.renameTo(modelDir)) throw IOException("Cannot move imported model to $modelDir")
        Timber.d("Imported custom wake word model: ${config.wakeWord}")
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

    private fun displayName(uri: Uri): String {
        val queriedName = try {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
        } catch (e: IllegalArgumentException) {
            Timber.d(e, "No display name for selected file")
            null
        }
        return queriedName ?: uri.lastPathSegment.orEmpty()
    }

    /**
     * Copies [uri] into [target], stopping as soon as more than [maxBytes] were read.
     *
     * @return `false` if the source is bigger than [maxBytes]
     */
    private fun copyWithLimit(uri: Uri, target: File, maxBytes: Long): Boolean {
        val input: InputStream = context.contentResolver.openInputStream(uri)
            ?: throw IOException("Cannot open selected file")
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
}

/**
 * Parses a microWakeWord configuration, or returns `null` if it is not a supported one.
 */
@VisibleForTesting
internal fun parseConfig(json: String): MicroWakeWordModelConfig? {
    return try {
        val root: JsonObject = kotlinJsonMapper.parseToJsonElement(json).jsonObject
        val type = root["type"]?.jsonPrimitive?.content
        val version = root["version"]?.jsonPrimitive?.intOrNull
        if (type != MICRO_MODEL_TYPE || version != SUPPORTED_MODEL_VERSION) {
            Timber.w("Unsupported wake word model type=$type version=$version")
            return null
        }
        kotlinJsonMapper.decodeFromJsonElement(MicroWakeWordModelConfig.serializer(), root)
            .takeIf { it.isValid() }
    } catch (e: SerializationException) {
        Timber.w(e, "Invalid wake word model configuration")
        null
    } catch (e: IllegalArgumentException) {
        Timber.w(e, "Invalid wake word model configuration")
        null
    }
}

private fun MicroWakeWordModelConfig.isValid(): Boolean = wakeWord.isNotBlank() &&
    micro.probabilityCutoff in 0f..1f &&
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
