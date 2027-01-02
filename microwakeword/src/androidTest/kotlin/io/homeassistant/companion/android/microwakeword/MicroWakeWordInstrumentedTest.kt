package io.homeassistant.companion.android.microwakeword

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MicroWakeWordInstrumentedTest {

    @Test
    fun createWithInvalidModelThrows() {
        val invalidModel = ByteBuffer.allocateDirect(64)
        val exception = assertThrows(IllegalStateException::class.java) {
            MicroWakeWord(
                modelBuffer = invalidModel,
                featureStepSizeMs = 10,
                probabilityCutoff = 0.5f,
                slidingWindowSize = 20,
            )
        }
        assertEquals("Failed to create native MicroWakeWord engine", exception.message)
    }

    @Test
    fun createWithEmptyModelThrows() {
        val emptyModel = ByteBuffer.allocateDirect(0)
        val exception = assertThrows(IllegalStateException::class.java) {
            MicroWakeWord(
                modelBuffer = emptyModel,
                featureStepSizeMs = 10,
                probabilityCutoff = 0.5f,
                slidingWindowSize = 20,
            )
        }
        assertEquals("Failed to create native MicroWakeWord engine", exception.message)
    }

    @Test
    fun createWithZeroSlidingWindowSizeThrows() {
        assertThrows(IllegalArgumentException::class.java) {
            MicroWakeWord(
                modelBuffer = ByteBuffer.allocateDirect(64),
                featureStepSizeMs = 10,
                probabilityCutoff = 0.5f,
                slidingWindowSize = 0,
            )
        }
    }

    @Test
    fun createWithTooLargeSlidingWindowSizeThrows() {
        assertThrows(IllegalArgumentException::class.java) {
            MicroWakeWord(
                modelBuffer = ByteBuffer.allocateDirect(64),
                featureStepSizeMs = 10,
                probabilityCutoff = 0.5f,
                slidingWindowSize = MicroWakeWord.MAX_SLIDING_WINDOW_SIZE + 1,
            )
        }
    }

    @Test
    fun createWithTooLargeFeatureStepSizeThrows() {
        assertThrows(IllegalArgumentException::class.java) {
            MicroWakeWord(
                modelBuffer = ByteBuffer.allocateDirect(64),
                featureStepSizeMs = MicroWakeWord.MAX_FEATURE_STEP_SIZE_MS + 1,
                probabilityCutoff = 0.5f,
                slidingWindowSize = 20,
            )
        }
    }

    @Test
    fun createWithNegativeFeatureStepSizeThrows() {
        assertThrows(IllegalArgumentException::class.java) {
            MicroWakeWord(
                modelBuffer = ByteBuffer.allocateDirect(64),
                featureStepSizeMs = -1,
                probabilityCutoff = 0.5f,
                slidingWindowSize = 20,
            )
        }
    }

    @Test
    fun createWithProbabilityCutoffOutOfRangeThrows() {
        assertThrows(IllegalArgumentException::class.java) {
            MicroWakeWord(
                modelBuffer = ByteBuffer.allocateDirect(64),
                featureStepSizeMs = 10,
                probabilityCutoff = 1.5f,
                slidingWindowSize = 20,
            )
        }
    }

    @Test
    fun createWithNonDirectBufferThrows() {
        val heapBuffer = ByteBuffer.allocate(64)
        assertThrows(IllegalArgumentException::class.java) {
            MicroWakeWord(
                modelBuffer = heapBuffer,
                featureStepSizeMs = 10,
                probabilityCutoff = 0.5f,
                slidingWindowSize = 20,
            )
        }
    }

    @Test
    fun modelNeedingMoreThan64KiBLoads() {
        // Untrained test model (mixednet, 1024 filters) that does not fit in a 64 KiB tensor arena.
        // Creating MicroWakeWord throws if the engine cannot find an arena that fits.
        val modelBuffer = directBuffer(readLargeArenaModel())

        MicroWakeWord(
            modelBuffer = modelBuffer,
            featureStepSizeMs = 10,
            probabilityCutoff = 0.97f,
            slidingWindowSize = 5,
        ).use { detector ->
            assertFalse(detector.processAudio(ShortArray(16_000)))
        }
    }

    @Test
    fun createWithZeroStrideModelThrows() {
        // A stride of 0 would make the engine divide by zero when it processes audio.
        val bytes = readLargeArenaModel()
        val strideOffset = findInputStrideOffset(bytes)
        ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).putInt(strideOffset, 0)

        val exception = assertThrows(IllegalStateException::class.java) {
            MicroWakeWord(
                modelBuffer = directBuffer(bytes),
                featureStepSizeMs = 10,
                probabilityCutoff = 0.97f,
                slidingWindowSize = 5,
            )
        }
        assertEquals("Failed to create native MicroWakeWord engine", exception.message)
    }

    @Test
    fun createWithModelWithoutSubgraphsThrows() {
        // A valid TFLite flatbuffer ("TFL3") with only the version set: it has no subgraphs,
        // operator codes or buffers. The flatbuffer verifier accepts it.
        val bytes = "1000000054464c3300000600080004000600000003000000".decodeHex()

        val exception = assertThrows(IllegalStateException::class.java) {
            MicroWakeWord(
                modelBuffer = directBuffer(bytes),
                featureStepSizeMs = 10,
                probabilityCutoff = 0.97f,
                slidingWindowSize = 5,
            )
        }
        assertEquals("Failed to create native MicroWakeWord engine", exception.message)
    }

    @Test
    fun createWithTensorBufferIndexOutOfRangeThrows() {
        // A valid TFLite flatbuffer ("TFL3") with one buffer and one int8 [1, 3, 40] tensor that
        // uses buffer 99. The flatbuffer verifier does not check this index.
        val bytes = (
            "1800000054464c3300000e00140010000c000800000004000e0000001400000018000000080000000300000000000000" +
                "0100000010000000010000001800000004000400040000000c00140010000c00080004000c0000001000000010000000" +
                "14000000180000000000000001000000000000000100000000000000010000001000000000000a0010000c000b000400" +
                "0a00000063000000000000090400000003000000010000000300000028000000"
            ).decodeHex()

        val exception = assertThrows(IllegalStateException::class.java) {
            MicroWakeWord(
                modelBuffer = directBuffer(bytes),
                featureStepSizeMs = 10,
                probabilityCutoff = 0.97f,
                slidingWindowSize = 5,
            )
        }
        assertEquals("Failed to create native MicroWakeWord engine", exception.message)
    }

    @Test
    fun createWithRecursiveCallOnceModelThrows() {
        // The first operator of the test model is CALL_ONCE with init_subgraph_index 1. Set it to 0,
        // so it calls its own subgraph, which would recurse until the native stack overflows.
        val bytes = readLargeArenaModel()
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals("Unexpected test model", 1, buffer.getInt(CALL_ONCE_INIT_SUBGRAPH_OFFSET))
        buffer.putInt(CALL_ONCE_INIT_SUBGRAPH_OFFSET, 0)

        val exception = assertThrows(IllegalStateException::class.java) {
            MicroWakeWord(
                modelBuffer = directBuffer(bytes),
                featureStepSizeMs = 10,
                probabilityCutoff = 0.97f,
                slidingWindowSize = 5,
            )
        }
        assertEquals("Failed to create native MicroWakeWord engine", exception.message)
    }

    @Test
    fun createWithConstantInputModelThrows() {
        // The int8 [1, 3, 40] input tensor uses a constant buffer of 120 bytes. The engine writes the input,
        // so it would write into the model data.
        val bytes = (
            "1800000054464c3300000e00140010000c000800000004000e000000140000001c000000080000000300000000000000" +
                "02000000080100007c00000001000000100000000c00140010000c00080004000c000000100000001000000014000000" +
                "180000000000000001000000000000000100000000000000010000001000000000000a0010000c000b0004000a000000" +
                "010000000000000904000000030000000100000003000000280000000000060008000400060000000400000078000000" +
                "000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000" +
                "000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000" +
                "0000000000000000000000000000000000000000000000000400040004000000"
            ).decodeHex()

        val exception = assertThrows(IllegalStateException::class.java) {
            MicroWakeWord(
                modelBuffer = directBuffer(bytes),
                featureStepSizeMs = 10,
                probabilityCutoff = 0.97f,
                slidingWindowSize = 5,
            )
        }
        assertEquals("Failed to create native MicroWakeWord engine", exception.message)
    }

    @Test
    fun createWithShortConstantModelThrows() {
        // The int8 [10] constant tensor has 1 byte of data, so a kernel would read outside the model.
        val bytes = (
            "1800000054464c3300000e00140010000c000800000004000e000000140000001c000000080000000300000000000000" +
                "02000000b40000009c00000001000000100000000c00140010000c00080004000c000000100000001000000014000000" +
                "18000000000000000100000000000000010000000000000002000000340000001000000000000a0010000c000b000400" +
                "0a000000010000000000000904000000010000000a00000008000c000800070008000000000000090400000003000000" +
                "0100000003000000280000000000060008000400060000000400000001000000070000000400040004000000"
            ).decodeHex()

        val exception = assertThrows(IllegalStateException::class.java) {
            MicroWakeWord(
                modelBuffer = directBuffer(bytes),
                featureStepSizeMs = 10,
                probabilityCutoff = 0.97f,
                slidingWindowSize = 5,
            )
        }
        assertEquals("Failed to create native MicroWakeWord engine", exception.message)
    }

    @Test
    fun createWithZeroInputScaleModelThrows() {
        // The engine divides the features by the input scale, so a scale of 0 must be rejected
        val bytes = readLargeArenaModel()
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals("Unexpected test model", 0.10196079f, buffer.getFloat(INPUT_SCALE_OFFSET), 1e-6f)
        buffer.putFloat(INPUT_SCALE_OFFSET, 0f)

        val exception = assertThrows(IllegalStateException::class.java) {
            MicroWakeWord(
                modelBuffer = directBuffer(bytes),
                featureStepSizeMs = 10,
                probabilityCutoff = 0.97f,
                slidingWindowSize = 5,
            )
        }
        assertEquals("Failed to create native MicroWakeWord engine", exception.message)
    }

    @Test
    fun createWithInputWithoutShapeModelThrows() {
        // The int8 input tensor has no shape. The flatbuffer verifier accepts it, as the shape is optional.
        val bytes = (
            "1800000054464c3300000e00140010000c000800000004000e0000001400000018000000080000000300000000000000" +
                "010000005c00000001000000100000000c00140010000c00080004000c00000010000000100000001400000018000000" +
                "0000000001000000000000000100000000000000010000000c0000000800080000000700080000000000000904000400" +
                "04000000"
            ).decodeHex()

        val exception = assertThrows(IllegalStateException::class.java) {
            MicroWakeWord(
                modelBuffer = directBuffer(bytes),
                featureStepSizeMs = 10,
                probabilityCutoff = 0.97f,
                slidingWindowSize = 5,
            )
        }
        assertEquals("Failed to create native MicroWakeWord engine", exception.message)
    }

    private fun String.decodeHex(): ByteArray = chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    private fun readLargeArenaModel(): ByteArray = InstrumentationRegistry.getInstrumentation().context.assets
        .open("large_arena_model.tflite")
        .use { it.readBytes() }

    private fun directBuffer(bytes: ByteArray): ByteBuffer =
        ByteBuffer.allocateDirect(bytes.size).order(ByteOrder.nativeOrder()).put(bytes).apply { rewind() }

    /**
     * Finds the stride in the input tensor shape `[1, stride, 40]`. The flatbuffer stores the
     * shape as a little-endian int32 vector: its length (3) followed by the three dimensions.
     */
    private fun findInputStrideOffset(bytes: ByteArray): Int {
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val offsets = (0..bytes.size - 16 step 4).filter { offset ->
            buffer.getInt(offset) == 3 &&
                buffer.getInt(offset + 4) == 1 &&
                buffer.getInt(offset + 8) > 0 &&
                buffer.getInt(offset + 12) == 40
        }
        assertEquals("The test model must have exactly one input shape", 1, offsets.size)
        return offsets.single() + 8
    }

    private companion object {
        /** Offset of `init_subgraph_index` in the CALL_ONCE options of large_arena_model.tflite. */
        const val CALL_ONCE_INIT_SUBGRAPH_OFFSET = 84_988

        /** Offset of the input tensor quantization scale in large_arena_model.tflite. */
        const val INPUT_SCALE_OFFSET = 114_968
    }
}
