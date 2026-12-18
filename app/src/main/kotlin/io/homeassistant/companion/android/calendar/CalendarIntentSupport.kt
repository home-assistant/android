package io.homeassistant.companion.android.calendar

import io.homeassistant.companion.android.common.data.HomeAssistantVersion
import io.homeassistant.companion.android.database.server.Server

/**
 * Fully qualified name of the activity alias handling `ACTION_INSERT` calendar intents, declared in
 * the manifest as disabled and enabled from settings.
 */
internal const val CALENDAR_INSERT_INTENT_ALIAS =
    "io.homeassistant.companion.android.calendar.CalendarInsertIntentActivity"

/** Settings key of the switch enabling [CALENDAR_INSERT_INTENT_ALIAS]. */
internal const val CALENDAR_INSERT_INTENT_PREF_KEY = "calendar_insert_intent"

/** First Home Assistant release with a `calendar.create_event` action accepting every field sent by the app. */
private val MIN_CALENDAR_CREATE_EVENT_VERSION = HomeAssistantVersion(year = 2023, month = 3, release = 0)

/** Whether this server can receive calendar events created through `calendar.create_event`. */
internal fun Server.supportsCalendarCreateEvent(): Boolean =
    version?.isAtLeast(MIN_CALENDAR_CREATE_EVENT_VERSION) == true
