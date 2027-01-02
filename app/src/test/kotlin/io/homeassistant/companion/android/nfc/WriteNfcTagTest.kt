package io.homeassistant.companion.android.nfc

import android.app.Activity
import android.content.Intent
import dagger.hilt.android.testing.HiltTestApplication
import org.junit.Test
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

private const val MESSAGE_ID = 42

@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class)
class WriteNfcTagTest {

    private val contract = WriteNfcTag()

    @Test
    fun `Given the written result when parsing then the tag is written with its message id`() {
        val result = contract.parseResult(Activity.RESULT_OK, WriteNfcTag.Result.Written(MESSAGE_ID).toIntent())

        assertEquals(WriteNfcTag.Result.Written(MESSAGE_ID), result)
    }

    @Test
    fun `Given the setup left without a result when parsing then the write is canceled`() {
        assertEquals(WriteNfcTag.Result.Canceled, contract.parseResult(Activity.RESULT_CANCELED, null))
    }

    @Test
    fun `Given a result without the written data when parsing then the write is canceled`() {
        assertEquals(WriteNfcTag.Result.Canceled, contract.parseResult(Activity.RESULT_OK, Intent()))
    }

    @Test
    fun `Given the written data with a canceled result code when parsing then the write is canceled`() {
        val result = contract.parseResult(Activity.RESULT_CANCELED, WriteNfcTag.Result.Written(MESSAGE_ID).toIntent())

        assertEquals(WriteNfcTag.Result.Canceled, result)
    }
}
