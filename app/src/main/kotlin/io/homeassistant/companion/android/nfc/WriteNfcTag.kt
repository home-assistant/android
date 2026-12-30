package io.homeassistant.companion.android.nfc

import android.app.Activity
import android.content.Context
import android.content.Intent
import androidx.activity.result.contract.ActivityResultContract

class WriteNfcTag : ActivityResultContract<WriteNfcTag.Input, WriteNfcTag.Result>() {

    data class Input(val tagId: String? = null, val messageId: Int = -1)

    sealed interface Result {
        /** The tag has been written, [messageId] is the one given in the [Input]. */
        data class Written(val messageId: Int) : Result {
            fun toIntent(): Intent = Intent().putExtra(EXTRA_OUTPUT_MESSAGE_ID, messageId)

            companion object {
                private const val EXTRA_OUTPUT_MESSAGE_ID = "MessageId"
                private const val NO_MESSAGE_ID = -1

                fun fromIntent(intent: Intent): Written? = intent
                    .takeIf { it.hasExtra(EXTRA_OUTPUT_MESSAGE_ID) }
                    ?.let { Written(it.getIntExtra(EXTRA_OUTPUT_MESSAGE_ID, NO_MESSAGE_ID)) }
            }
        }

        data object Canceled : Result
    }

    override fun createIntent(context: Context, input: Input): Intent {
        return NfcSetupActivity.newInstance(context, input.tagId, input.messageId)
    }

    override fun parseResult(resultCode: Int, intent: Intent?): Result {
        if (resultCode != Activity.RESULT_OK || intent == null) return Result.Canceled
        return Result.Written.fromIntent(intent) ?: Result.Canceled
    }
}
