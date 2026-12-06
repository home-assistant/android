package io.homeassistant.companion.android.calendar

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import dagger.hilt.android.AndroidEntryPoint
import io.homeassistant.companion.android.BaseActivity
import io.homeassistant.companion.android.common.R as commonR
import io.homeassistant.companion.android.common.compose.theme.HATheme
import java.time.ZoneId

/**
 * Handles the `ACTION_INSERT` calendar intents other apps send to add an event, letting the user
 * add it to a Home Assistant calendar instead. Reached through the `CalendarInsertIntentActivity`
 * alias, which the user enables in settings.
 */
@AndroidEntryPoint
class CalendarEventActivity : BaseActivity() {

    private val viewModel: CalendarEventViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        if (intent.action != Intent.ACTION_INSERT) {
            finish()
            return
        }
        viewModel.onIntentReceived(intent.toCalendarInsertRequest(), ZoneId.systemDefault())

        setContent {
            HATheme {
                CalendarEventScreen(
                    viewModel = viewModel,
                    onEventAdded = ::onEventAdded,
                    onClose = ::finish,
                )
            }
        }
    }

    private fun onEventAdded(calendarName: String) {
        // The screen closes right away, so a Toast is the only feedback that outlives it
        Toast.makeText(this, getString(commonR.string.calendar_event_added, calendarName), Toast.LENGTH_SHORT).show()
        setResult(Activity.RESULT_OK)
        finish()
    }
}
