package io.homeassistant.companion.android.settings.notification

private const val LAST_25 = 25
private const val LAST_50 = 50
private const val LAST_100 = 100

/** What the notification history screen displays. */
internal sealed interface NotificationHistoryUiState {
    data object Loading : NotificationHistoryUiState

    /** The history does not contain any notification. */
    data object Empty : NotificationHistoryUiState

    /**
     * @property limit How many notifications are displayed when not searching
     * @property isSearching Whether [notifications] are the results of a search, which can be empty
     */
    data class Content(
        val notifications: List<NotificationHistoryItem>,
        val limit: NotificationHistoryLimit,
        val isSearching: Boolean,
    ) : NotificationHistoryUiState
}

/**
 * A notification ready to be displayed in the history.
 *
 * @property message Content of the notification, which can contain HTML
 */
internal data class NotificationHistoryItem(val id: Int, val title: String, val message: String)

/** Number of recent notifications that the user can choose to display. */
internal sealed interface NotificationHistoryLimit {
    val count: Int

    data object Last25 : NotificationHistoryLimit {
        override val count = LAST_25
    }

    data object Last50 : NotificationHistoryLimit {
        override val count = LAST_50
    }

    data object Last100 : NotificationHistoryLimit {
        override val count = LAST_100
    }
}

/** One-shot effects of the notification history screen. */
internal sealed interface NotificationHistoryEvent {
    data object NavigateBack : NotificationHistoryEvent
}
