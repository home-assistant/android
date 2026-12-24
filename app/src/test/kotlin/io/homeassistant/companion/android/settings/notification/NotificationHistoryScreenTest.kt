package io.homeassistant.companion.android.settings.notification

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.AndroidComposeTestRule
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import io.homeassistant.companion.android.HiltComponentActivity
import io.homeassistant.companion.android.common.R
import io.homeassistant.companion.android.common.compose.theme.HATheme
import io.homeassistant.companion.android.testing.unit.stringResource
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class)
@HiltAndroidTest
class NotificationHistoryScreenTest {

    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeTestRule = createAndroidComposeRule<HiltComponentActivity>()

    private val clickedIds = mutableListOf<Int>()

    private val content = NotificationHistoryUiState.Content(
        notifications = listOf(
            NotificationHistoryItem(id = 1, title = "First title", message = "The <b>front door</b> is open"),
            NotificationHistoryItem(id = 2, title = "Second title", message = "Washing machine done"),
        ),
        limit = NotificationHistoryLimit.Last25,
        isSearching = false,
    )

    @Test
    fun `Given loading when displayed then neither the list nor the empty message is shown`() {
        composeTestRule.apply {
            setScreen(NotificationHistoryUiState.Loading)

            onNodeWithText(stringResource(R.string.notifications)).assertDoesNotExist()
            onNodeWithText(stringResource(R.string.no_notifications)).assertDoesNotExist()
        }
    }

    @Test
    fun `Given an empty history when displayed then the empty message is shown`() {
        composeTestRule.apply {
            setScreen(NotificationHistoryUiState.Empty)

            onNodeWithText(stringResource(R.string.no_notifications)).assertIsDisplayed()
            onNodeWithText(stringResource(R.string.no_notifications_summary)).assertIsDisplayed()
            onNodeWithText(stringResource(R.string.notifications)).assertDoesNotExist()
        }
    }

    @Test
    fun `Given notifications when displayed then titles and messages without HTML tags are shown`() {
        composeTestRule.apply {
            setScreen(content)

            onNodeWithText(stringResource(R.string.notifications)).assertIsDisplayed()
            onNodeWithText("First title").assertIsDisplayed()
            onNodeWithText("The front door is open").assertIsDisplayed()
            onNodeWithText("Second title").assertIsDisplayed()
        }
    }

    @Test
    fun `Given notifications when one is clicked then the callback receives its id`() {
        composeTestRule.apply {
            setScreen(content)

            onNodeWithText("Second title").performClick()

            assertEquals(listOf(2), clickedIds)
        }
    }

    @Test
    fun `Given a search without match when displayed then only the search results header is shown`() {
        composeTestRule.apply {
            setScreen(content.copy(notifications = emptyList(), isSearching = true))

            onNodeWithText(stringResource(R.string.search_results)).assertIsDisplayed()
            onNodeWithText(stringResource(R.string.notifications)).assertDoesNotExist()
            onNodeWithText(stringResource(R.string.no_notifications)).assertDoesNotExist()
        }
    }

    private fun AndroidComposeTestRule<*, *>.setScreen(uiState: NotificationHistoryUiState) {
        setContent {
            HATheme {
                NotificationHistoryContent(uiState = uiState, onNotificationClick = { clickedIds += it })
            }
        }
    }
}
