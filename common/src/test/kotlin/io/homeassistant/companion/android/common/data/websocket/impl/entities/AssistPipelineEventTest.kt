package io.homeassistant.companion.android.common.data.websocket.impl.entities

import io.homeassistant.companion.android.common.util.kotlinJsonMapper
import kotlin.time.Duration.Companion.seconds
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class AssistPipelineEventTest {

    @Test
    fun `Given a voice run-start payload with runner data and tts output when decoding then all fields are mapped`() {
        val rawData = """
            {
                "pipeline": "01GX8Z",
                "language": "en",
                "runner_data": {
                    "stt_binary_handler_id": 7,
                    "timeout": 300,
                    "extra_field": true
                },
                "tts_output": {
                    "mime_type": "audio/mpeg",
                    "url": "/api/tts_proxy/sample.mp3",
                    "stream_response": true
                }
            }
        """.trimIndent()

        val expected = AssistPipelineRunStart(
            pipeline = "01GX8Z",
            language = "en",
            runnerData = AssistPipelineRunnerData(
                sttBinaryHandlerId = 7,
                timeout = 300.seconds,
            ),
            ttsOutput = StreamTtsOutputResponse(
                mimeType = "audio/mpeg",
                url = "/api/tts_proxy/sample.mp3",
                streamResponse = true,
            ),
        )

        assertEquals(expected, kotlinJsonMapper.decodeFromString<AssistPipelineRunStart>(rawData))
    }

    @Test
    fun `Given a run-start payload with floating-point timeout when decoding then timeout is mapped`() {
        val rawData = """
            {
                "pipeline": "01GX8Z",
                "language": "en",
                "runner_data": {
                    "stt_binary_handler_id": 2,
                    "timeout": 30.5
                }
            }
        """.trimIndent()

        val expected = AssistPipelineRunStart(
            pipeline = "01GX8Z",
            language = "en",
            runnerData = AssistPipelineRunnerData(
                sttBinaryHandlerId = 2,
                timeout = 30.5.seconds,
            ),
            ttsOutput = null,
        )

        assertEquals(expected, kotlinJsonMapper.decodeFromString<AssistPipelineRunStart>(rawData))
    }

    @Test
    fun `Given a text-only run-start payload with null binary handler id when decoding then optional fields are null`() {
        val rawData = """
            {
                "pipeline": "01GX8Z",
                "language": "en",
                "runner_data": {
                    "stt_binary_handler_id": null
                }
            }
        """.trimIndent()

        val expected = AssistPipelineRunStart(
            pipeline = "01GX8Z",
            language = "en",
            runnerData = AssistPipelineRunnerData(
                sttBinaryHandlerId = null,
                timeout = null,
            ),
            ttsOutput = null,
        )

        assertEquals(expected, kotlinJsonMapper.decodeFromString<AssistPipelineRunStart>(rawData))
    }

    @Test
    fun `Given an stt-end payload with transcribed text when decoding then text is mapped`() {
        val rawData = """
            {
                "stt_output": {
                    "text": "Turn on the living room lights",
                    "extra_metadata": "ignored"
                }
            }
        """.trimIndent()

        val expected = AssistPipelineSttEnd(
            sttOutput = AssistPipelineSttOutput(
                text = "Turn on the living room lights",
            ),
        )

        assertEquals(expected, kotlinJsonMapper.decodeFromString<AssistPipelineSttEnd>(rawData))
    }

    @Test
    fun `Given an stt-end payload with null transcribed text when decoding then text is null`() {
        val rawData = """
            {
                "stt_output": {
                    "text": null
                }
            }
        """.trimIndent()

        val expected = AssistPipelineSttEnd(
            sttOutput = AssistPipelineSttOutput(text = null),
        )

        assertEquals(expected, kotlinJsonMapper.decodeFromString<AssistPipelineSttEnd>(rawData))
    }

    @Test
    fun `Given an stt-end payload with omitted text field when decoding then text defaults to null`() {
        val rawData = """
            {
                "stt_output": {}
            }
        """.trimIndent()

        val expected = AssistPipelineSttEnd(
            sttOutput = AssistPipelineSttOutput(text = null),
        )

        assertEquals(expected, kotlinJsonMapper.decodeFromString<AssistPipelineSttEnd>(rawData))
    }
}
