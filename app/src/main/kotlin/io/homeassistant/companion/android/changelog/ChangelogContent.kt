package io.homeassistant.companion.android.changelog

import io.homeassistant.companion.android.common.R as commonR
import io.homeassistant.companion.android.frontend.navigation.WidgetType
import io.homeassistant.companion.android.sensors.FoldableSensorManager
import io.homeassistant.companion.android.sensors.HealthConnectSensorManager
import io.homeassistant.companion.android.settings.SettingsActivity

/**
 * The changelog content of the current release, with the displayed strings in the dedicated
 * `strings_changelog.xml` file of `:common` so they get translated. Entries not yet translated
 * fall back to English.
 *
 * Update this together with the release notes; the changelog screenshot test pins the rendered
 * result.
 */
internal val currentChangelog = Changelog(
    new = listOf(
        ChangelogEntry(
            contentRes = commonR.string.changelog_entry_edge_gestures,
            platforms = setOf(ChangelogPlatform.APP, ChangelogPlatform.AUTOMOTIVE),
            action = ChangelogAction.OpenSettings(SettingsActivity.Deeplink.Gestures),
        ),
        ChangelogEntry(
            contentRes = commonR.string.changelog_entry_assist_listening_chime,
            platforms = setOf(ChangelogPlatform.APP),
            action = ChangelogAction.OpenSettings(SettingsActivity.Deeplink.AssistSettings),
            actionRequiresPlatform = true,
        ),
        ChangelogEntry(
            contentRes = commonR.string.changelog_entry_two_way_audio,
            platforms = setOf(ChangelogPlatform.APP, ChangelogPlatform.AUTOMOTIVE),
        ),
        ChangelogEntry(
            contentRes = commonR.string.changelog_entry_hinge_status_sensor,
            platforms = setOf(ChangelogPlatform.APP),
            action = ChangelogAction.OpenSensor(FoldableSensorManager.hingeStatus.id),
        ),
        ChangelogEntry(
            contentRes = commonR.string.changelog_entry_progress_style_notifications,
            platforms = setOf(ChangelogPlatform.APP),
            action = ChangelogAction.OpenUrl(
                "https://companion.home-assistant.io/docs/notifications/notifications-basic#styling-the-progress-bar",
            ),
        ),
        ChangelogEntry(
            contentRes = commonR.string.changelog_entry_thermostat_tile_power,
            platforms = setOf(ChangelogPlatform.WEAR),
        ),
        ChangelogEntry(
            contentRes = commonR.string.changelog_entry_total_active_calories_burned,
            platforms = setOf(ChangelogPlatform.APP),
            action = ChangelogAction.OpenSensor(HealthConnectSensorManager.totalActiveCaloriesBurned.id),
        ),
        ChangelogEntry(
            contentRes = commonR.string.changelog_entry_home_assistant_mode,
            platforms = setOf(ChangelogPlatform.APP),
            // Removed on devices without Modes, also cars, by ChangelogViewModel.withoutModeAction: remove that
            // function and the HomeAssistantModeManager it injects together with this entry
            action = ChangelogAction.OpenSettings(SettingsActivity.Deeplink.HomeAssistantMode),
        ),
    ),
    improved = listOf(
        ChangelogEntry(
            contentRes = commonR.string.changelog_entry_thread_store,
            platforms = setOf(ChangelogPlatform.APP),
            requiresFlavor = ChangelogFlavor.FULL,
        ),
        ChangelogEntry(
            contentRes = commonR.string.changelog_entry_todo_widget_due_dates,
            platforms = setOf(ChangelogPlatform.APP),
            action = ChangelogAction.OpenWidgetConfig(WidgetType.Todo),
            actionRequiresPlatform = true,
        ),
        ChangelogEntry(
            contentRes = commonR.string.changelog_entry_wear_shortcuts_tile,
            platforms = setOf(ChangelogPlatform.WEAR),
        ),
    ),
    fixed = listOf(
        ChangelogEntry(
            contentRes = commonR.string.changelog_entry_fix_media_player_widget,
            platforms = setOf(ChangelogPlatform.APP),
            action = ChangelogAction.OpenWidgetConfig(WidgetType.MediaPlayer),
        ),
        ChangelogEntry(
            contentRes = commonR.string.changelog_entry_fix_notification_icon_color,
            platforms = setOf(ChangelogPlatform.APP),
        ),
        ChangelogEntry(
            contentRes = commonR.string.changelog_entry_odometer,
            platforms = setOf(ChangelogPlatform.APP),
        ),
        ChangelogEntry(
            contentRes = commonR.string.changelog_entry_bug_fixes,
            platforms = setOf(ChangelogPlatform.APP, ChangelogPlatform.AUTOMOTIVE, ChangelogPlatform.WEAR),
        ),
    ),
)
