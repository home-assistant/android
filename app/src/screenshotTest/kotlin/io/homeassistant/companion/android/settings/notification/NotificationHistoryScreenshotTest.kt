package io.homeassistant.companion.android.settings.notification

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.android.tools.screenshot.PreviewTest
import io.homeassistant.companion.android.common.compose.theme.HAThemeForPreview
import io.homeassistant.companion.android.util.compose.HAPreviews

class NotificationHistoryScreenshotTest {

    @PreviewTest
    @HAPreviews
    @Composable
    fun `Notification history loading`() {
        HistoryScreen(NotificationHistoryUiState.Loading)
    }

    @PreviewTest
    @HAPreviews
    @Composable
    fun `Notification history empty`() {
        HistoryScreen(NotificationHistoryUiState.Empty)
    }

    /** A formatted message, a message with line breaks and one too long to be fully displayed. */
    @PreviewTest
    @HAPreviews
    @Composable
    fun `Notification history with notifications`() {
        HistoryScreen(
            NotificationHistoryUiState.Content(
                notifications = listOf(
                    NotificationHistoryItem(
                        id = 1,
                        title = "Tue Dec 22 08:30:00 GMT 2026 - FCM",
                        message = "The <b>front door</b> is <font color='#D32F2F'>open</font>",
                    ),
                    NotificationHistoryItem(
                        id = 2,
                        title = "Tue Dec 22 07:00:00 GMT 2026 - Websocket",
                        message = "Washing machine done\nDryer done",
                    ),
                    NotificationHistoryItem(
                        id = 3,
                        title = "Mon Dec 21 22:15:00 GMT 2026 - FCM",
                        message = "A very long message that keeps going. ".repeat(40),
                    ),
                ),
                limit = NotificationHistoryLimit.Last25,
                isSearching = false,
            ),
        )
    }

    @PreviewTest
    @HAPreviews
    @Composable
    fun `Notification history search without results`() {
        HistoryScreen(
            NotificationHistoryUiState.Content(
                notifications = emptyList(),
                limit = NotificationHistoryLimit.Last25,
                isSearching = true,
            ),
        )
    }

    @Composable
    private fun HistoryScreen(uiState: NotificationHistoryUiState) {
        HAThemeForPreview {
            Scaffold {
                NotificationHistoryContent(
                    uiState = uiState,
                    onNotificationClick = {},
                    modifier = Modifier.padding(it),
                )
            }
        }
    }
}
