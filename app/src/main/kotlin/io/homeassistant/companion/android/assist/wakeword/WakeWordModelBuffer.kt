package io.homeassistant.companion.android.assist.wakeword

import android.content.Context
import java.io.File
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel

/**
 * Load the TFLite model of [modelConfig] into a direct [ByteBuffer] suitable for JNI.
 *
 * Models bundled with the app are read from the assets, models imported by the user from
 * [MicroWakeWordModelConfig.customModelFilePath].
 */
internal fun loadModelBuffer(context: Context, modelConfig: MicroWakeWordModelConfig): ByteBuffer {
    val customPath = modelConfig.customModelFilePath
    return if (customPath != null) {
        loadModelFile(File(customPath))
    } else {
        loadModelAsset(context, modelConfig.modelAssetPath)
    }
}

/**
 * Load a model file from storage into a direct [ByteBuffer] suitable for JNI.
 */
internal fun loadModelFile(file: File): ByteBuffer {
    val mappedBuffer = FileInputStream(file).use { inputStream ->
        inputStream.channel.use { channel ->
            channel.map(FileChannel.MapMode.READ_ONLY, 0, channel.size())
        }
    }
    // Ensure native byte order for direct buffer passed to JNI
    mappedBuffer.order(ByteOrder.nativeOrder())
    return mappedBuffer
}

/**
 * Load a model file from assets into a direct [ByteBuffer] suitable for JNI.
 */
private fun loadModelAsset(context: Context, assetPath: String): ByteBuffer {
    val assetFileDescriptor = context.assets.openFd(assetPath)
    val mappedBuffer = assetFileDescriptor.use { fd ->
        fd.createInputStream().use { inputStream ->
            val fileChannel = inputStream.channel
            fileChannel.map(FileChannel.MapMode.READ_ONLY, fd.startOffset, fd.declaredLength)
        }
    }
    // Ensure native byte order for direct buffer passed to JNI
    mappedBuffer.order(ByteOrder.nativeOrder())
    return mappedBuffer
}
