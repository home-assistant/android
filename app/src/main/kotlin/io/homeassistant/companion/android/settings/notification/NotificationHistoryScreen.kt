package io.homeassistant.companion.android.settings.notification

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.homeassistant.companion.android.R
import io.homeassistant.companion.android.common.R as commonR
import io.homeassistant.companion.android.common.compose.composable.HALoading
import io.homeassistant.companion.android.common.compose.theme.HADimens
import io.homeassistant.companion.android.common.compose.theme.HATextStyle
import io.homeassistant.companion.android.common.compose.theme.HAThemeForPreview
import io.homeassistant.companion.android.common.compose.theme.LocalHAColorScheme
import io.homeassistant.companion.android.util.compose.parseHtml
import io.homeassistant.companion.android.util.safeBottomPaddingValues

private const val MESSAGE_MAX_LINES = 10

/**
 * Displays the history of received notifications, backed by [NotificationHistoryViewModel].
 *
 * @param onNotificationClick Invoked with the id of the notification to open
 */
@Composable
internal fun NotificationHistoryScreen(
    viewModel: NotificationHistoryViewModel,
    onNotificationClick: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    NotificationHistoryContent(
        uiState = uiState,
        onNotificationClick = onNotificationClick,
        modifier = modifier,
    )
}

/** Stateless content of the notification history screen. */
@Composable
internal fun NotificationHistoryContent(
    uiState: NotificationHistoryUiState,
    onNotificationClick: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    // The Box keeps short content at the top when the host makes the screen fill its height
    Box(modifier = modifier.fillMaxSize()) {
        when (uiState) {
            NotificationHistoryUiState.Loading -> LoadingHistory()
            NotificationHistoryUiState.Empty -> EmptyHistory()
            is NotificationHistoryUiState.Content -> NotificationList(
                notifications = uiState.notifications,
                isSearching = uiState.isSearching,
                onNotificationClick = onNotificationClick,
            )
        }
    }
}

@Composable
private fun LoadingHistory() {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(HADimens.SPACE4),
        contentAlignment = Alignment.Center,
    ) {
        HALoading()
    }
}

@Composable
private fun EmptyHistory() {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(HADimens.SPACE4),
        modifier = Modifier
            .fillMaxWidth()
            .padding(HADimens.SPACE4),
    ) {
        Icon(
            painter = painterResource(R.drawable.ic_ringer_mute),
            contentDescription = null,
            tint = LocalHAColorScheme.current.colorTextSecondary,
            modifier = Modifier.size(HADimens.SPACE6),
        )
        TitleAndDescription(
            title = stringResource(commonR.string.no_notifications),
            description = {
                Text(
                    text = stringResource(commonR.string.no_notifications_summary),
                    style = HATextStyle.BodyMedium,
                    textAlign = TextAlign.Start,
                )
            },
        )
    }
}

@Composable
private fun NotificationList(
    notifications: List<NotificationHistoryItem>,
    isSearching: Boolean,
    onNotificationClick: (Int) -> Unit,
) {
    LazyColumn(
        contentPadding = safeBottomPaddingValues(applyHorizontal = false),
        modifier = Modifier.fillMaxSize(),
    ) {
        item {
            ListHeader(isSearching)
        }
        items(items = notifications, key = { it.id }) { notification ->
            NotificationRow(
                notification = notification,
                onClick = { onNotificationClick(notification.id) },
            )
        }
    }
}

@Composable
private fun ListHeader(isSearching: Boolean) {
    Text(
        text = stringResource(if (isSearching) commonR.string.search_results else commonR.string.notifications),
        style = HATextStyle.BodyMedium,
        color = LocalHAColorScheme.current.colorTextLink,
        textAlign = TextAlign.Start,
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = HADimens.SPACE4, end = HADimens.SPACE4, top = HADimens.SPACE4, bottom = HADimens.SPACE2)
            .semantics { heading() },
    )
}

@Composable
private fun NotificationRow(notification: NotificationHistoryItem, onClick: () -> Unit) {
    TitleAndDescription(
        title = notification.title,
        description = {
            Text(
                text = remember(notification.message) { parseHtml(notification.message) },
                style = HATextStyle.BodyMedium,
                textAlign = TextAlign.Start,
                maxLines = MESSAGE_MAX_LINES,
                overflow = TextOverflow.Ellipsis,
            )
        },
        modifier = Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = HADimens.SPACE4, vertical = HADimens.SPACE3),
    )
}

@Composable
private fun TitleAndDescription(title: String, description: @Composable () -> Unit, modifier: Modifier = Modifier) {
    Column(modifier = modifier) {
        Text(
            text = title,
            style = HATextStyle.Body,
            color = LocalHAColorScheme.current.colorTextPrimary,
            textAlign = TextAlign.Start,
        )
        description()
    }
}

@Preview
@Composable
private fun NotificationHistoryContentPreview() {
    HAThemeForPreview {
        NotificationHistoryContent(
            uiState = NotificationHistoryUiState.Content(
                notifications = listOf(
                    NotificationHistoryItem(
                        id = 1,
                        title = "Tue Dec 22 08:30:00 GMT 2026 - FCM",
                        message = "The <b>front door</b> is open",
                    ),
                ),
                limit = NotificationHistoryLimit.Last25,
                isSearching = false,
            ),
            onNotificationClick = {},
        )
    }
}

@Preview
@Composable
private fun NotificationHistoryContentEmptyPreview() {
    HAThemeForPreview {
        NotificationHistoryContent(uiState = NotificationHistoryUiState.Empty, onNotificationClick = {})
    }
}
