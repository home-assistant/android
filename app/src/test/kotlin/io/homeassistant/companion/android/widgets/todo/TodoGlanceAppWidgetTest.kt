package io.homeassistant.companion.android.widgets.todo

import android.text.format.DateFormat
import androidx.glance.appwidget.testing.unit.GlanceAppWidgetUnitTest
import androidx.glance.appwidget.testing.unit.assertIsChecked
import androidx.glance.appwidget.testing.unit.assertIsNotChecked
import androidx.glance.appwidget.testing.unit.isIndeterminateCircularProgressIndicator
import androidx.glance.appwidget.testing.unit.runGlanceAppWidgetUnitTest
import androidx.glance.testing.unit.assertHasClickAction
import androidx.glance.testing.unit.assertHasNoClickAction
import androidx.glance.testing.unit.hasContentDescriptionEqualTo
import androidx.glance.testing.unit.hasTestTag
import androidx.glance.testing.unit.hasTextEqualTo
import dagger.hilt.android.testing.HiltTestApplication
import io.homeassistant.companion.android.common.R
import io.homeassistant.companion.android.common.compose.theme.DarkHAColorScheme
import io.homeassistant.companion.android.common.compose.theme.LightHAColorScheme
import io.homeassistant.companion.android.common.util.TodoDueDateFormatter
import io.homeassistant.companion.android.database.widget.WidgetBackgroundType
import io.homeassistant.companion.android.testing.unit.FakeClock
import io.homeassistant.companion.android.widgets.configure.WidgetTextColor
import io.homeassistant.companion.android.widgets.todo.TodoState.Companion.getWarningColor
import java.time.ZoneId
import kotlin.time.Instant
import org.junit.Test
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.assertNotNull
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class)
class TodoGlanceAppWidgetTest {
    private val context = RuntimeEnvironment.getApplication()
    private val fixedClock = FakeClock().apply { currentInstant = Instant.parse("2026-09-17T10:41:35Z") }

    @Test
    fun `Given LoadingState when ScreenForState then it displays CircularProgressIndicator`() = runGlanceAppWidgetUnitTest {
        setContext(context)

        provideComposable {
            ScreenForState(LoadingTodoState, clock = fixedClock)
        }

        // Verify nothing else exists
        onNode(hasTestTag("Screen"))
            .assertDoesNotExist()
        onNode(hasTestTag("EmptyScreen"))
            .assertDoesNotExist()

        onNode(isIndeterminateCircularProgressIndicator())
            .assertHasNoClickAction()
            .assertExists()
    }

    @Test
    fun `Given preview state when ScreenForState then it displays the sample list`() = runGlanceAppWidgetUnitTest {
        setContext(context)

        val state = previewTodoState(context)

        provideComposable {
            ScreenForState(state, clock = fixedClock)
        }

        onNode(hasTestTag("Screen")).assertExists()
        onNode(hasTextEqualTo(context.getString(R.string.widget_todo_preview_list_name))).assertExists()
        state.todoItems.forEach { item ->
            onNode(hasTextEqualTo(item.name)).assertExists()
        }
    }

    @Test
    fun `Given EmptyState when ScreenForState then it displays EmptyScreen`() = runGlanceAppWidgetUnitTest {
        setContext(context)

        provideComposable {
            ScreenForState(EmptyTodoState, clock = fixedClock)
        }

        // Verify nothing else exists
        onNode(hasTestTag("LoadingScreen"))
            .assertDoesNotExist()
        onNode(hasTestTag("Screen"))
            .assertDoesNotExist()

        onNode(hasTestTag("EmptyScreen"))
            .assertExists()

        onNode(hasTextEqualTo(context.getString(R.string.widget_no_configuration)))
    }

    @Test
    fun `Given TodoState with empty items when ScreenForState then it displays the empty data`() = runGlanceAppWidgetUnitTest {
        setContext(context)

        val expectedTitle = "Hello world HA"

        provideComposable {
            ScreenForState(
                TodoStateWithData(
                    backgroundType = WidgetBackgroundType.DYNAMICCOLOR,
                    textColor = null,
                    serverId = 1,
                    listEntityId = "",
                    listName = expectedTitle,
                    todoItems = emptyList(),
                    outOfSync = true,
                    showComplete = true,
                ),
                clock = fixedClock,
            )
        }

        // Verify nothing else exists
        onNode(hasTestTag("EmptyScreen"))
            .assertDoesNotExist()
        onNode(hasTestTag("LoadingScreen"))
            .assertDoesNotExist()

        onNode(hasTestTag("Screen"))
            .assertExists()

        assertTitleBar(expectedTitle)

        onNode(hasTextEqualTo(context.getString(R.string.widget_todo_empty)))
            .assertExists()
    }

    @Test
    fun `Given TodoState with item complete and active and showComplete when ScreenForState then it displays everything`() = runGlanceAppWidgetUnitTest {
        setContext(context)
        val expectedTitle = "Hello world HA"

        provideComposable {
            ScreenForState(
                TodoStateWithData(
                    backgroundType = WidgetBackgroundType.DYNAMICCOLOR,
                    textColor = null,
                    serverId = 1,
                    listEntityId = "",
                    listName = expectedTitle,
                    todoItems = listOf(
                        TodoItemState(
                            uid = "",
                            name = "Hello",
                            done = false,
                        ),
                        TodoItemState(
                            uid = "",
                            name = "World",
                            done = true,
                        ),
                    ),
                    outOfSync = true,
                    showComplete = true,
                ),
                clock = fixedClock,
            )
        }

        // Verify nothing else exists
        onNode(hasTestTag("EmptyScreen"))
            .assertDoesNotExist()
        onNode(hasTestTag("LoadingScreen"))
            .assertDoesNotExist()

        onNode(hasTestTag("Screen"))
            .assertExists()

        assertTitleBar(expectedTitle)

        onNode(hasTextEqualTo(context.getString(R.string.widget_todo_empty)))
            .assertDoesNotExist()
        onNode(hasTextEqualTo("Hello")).assertExists()
        onNode(hasContentDescriptionEqualTo("Hello"))
            .assertExists()
            .assertIsNotChecked()
        onNode(hasTextEqualTo("World")).assertExists()
        onNode(hasContentDescriptionEqualTo("World"))
            .assertExists()
            .assertIsChecked()
    }

    @Test
    fun `Given TodoState with only active items and showComplete when ScreenForState then it displays only active`() = runGlanceAppWidgetUnitTest {
        setContext(context)
        val expectedTitle = "Hello world HA"

        provideComposable {
            ScreenForState(
                TodoStateWithData(
                    backgroundType = WidgetBackgroundType.DYNAMICCOLOR,
                    textColor = null,
                    serverId = 1,
                    listEntityId = "",
                    listName = expectedTitle,
                    todoItems = listOf(
                        TodoItemState(
                            uid = "",
                            name = "Hello",
                            done = false,
                        ),
                        TodoItemState(
                            uid = "",
                            name = "World",
                            done = false,
                        ),
                    ),
                    outOfSync = true,
                    showComplete = true,
                ),
                clock = fixedClock,
            )
        }

        // Verify nothing else exists
        onNode(hasTestTag("EmptyScreen"))
            .assertDoesNotExist()
        onNode(hasTestTag("LoadingScreen"))
            .assertDoesNotExist()

        onNode(hasTestTag("Screen"))
            .assertExists()

        assertTitleBar(expectedTitle)

        onNode(hasTextEqualTo(context.getString(R.string.widget_todo_empty)))
            .assertDoesNotExist()
        onNode(hasTextEqualTo("Hello")).assertExists()
        onNode(hasContentDescriptionEqualTo("Hello"))
            .assertExists()
            .assertIsNotChecked()
        onNode(hasTextEqualTo("World")).assertExists()
        onNode(hasContentDescriptionEqualTo("World"))
            .assertExists()
            .assertIsNotChecked()
    }

    @Test
    fun `Given TodoState with item complete and active and not showComplete when ScreenForState then it displays only active`() = runGlanceAppWidgetUnitTest {
        setContext(context)
        val expectedTitle = "Hello world HA"

        provideComposable {
            ScreenForState(
                TodoStateWithData(
                    backgroundType = WidgetBackgroundType.DYNAMICCOLOR,
                    textColor = null,
                    serverId = 1,
                    listEntityId = "",
                    listName = expectedTitle,
                    todoItems = listOf(
                        TodoItemState(
                            uid = "",
                            name = "Hello",
                            done = false,
                        ),
                        TodoItemState(
                            uid = "",
                            name = "World",
                            done = true,
                        ),
                    ),
                    outOfSync = true,
                    showComplete = false,
                ),
                clock = fixedClock,
            )
        }

        // Verify nothing else exists
        onNode(hasTestTag("EmptyScreen"))
            .assertDoesNotExist()
        onNode(hasTestTag("LoadingScreen"))
            .assertDoesNotExist()

        onNode(hasTestTag("Screen"))
            .assertExists()

        assertTitleBar(expectedTitle)

        onNode(hasTextEqualTo(context.getString(R.string.widget_todo_empty)))
            .assertDoesNotExist()
        onNode(hasTextEqualTo("Hello")).assertExists()
        onNode(hasContentDescriptionEqualTo("Hello"))
            .assertExists()
            .assertIsNotChecked()
        onNode(hasTextEqualTo("World"))
            .assertDoesNotExist()
    }

    @Test
    fun `Given items with due dates and showDueDate enabled when ScreenForState then due dates are displayed for active and completed items`() = runGlanceAppWidgetUnitTest {
        setContext(context)
        val now = fixedClock.now()
        val today = java.time.Instant.ofEpochSecond(now.epochSeconds).atZone(ZoneId.systemDefault()).toLocalDate()
        val locale = context.resources.configuration.locales[0]
        val is24Hour = DateFormat.is24HourFormat(context)
        val expectedToday = TodoDueDateFormatter.format(today.toString(), false, now, locale, is24Hour)
        val expectedOverdue = TodoDueDateFormatter.format(today.minusDays(2).toString(), false, now, locale, is24Hour)
        val expectedCompleted = TodoDueDateFormatter.format(today.plusDays(1).toString(), true, now, locale, is24Hour)
        assertNotNull(expectedToday)
        assertNotNull(expectedOverdue)
        assertNotNull(expectedCompleted)

        provideComposable {
            ScreenForState(
                TodoStateWithData(
                    backgroundType = WidgetBackgroundType.DAYNIGHT,
                    textColor = null,
                    serverId = 1,
                    listEntityId = "",
                    listName = "Tasks",
                    todoItems = listOf(
                        TodoItemState(uid = "1", name = "No due date", done = false, due = null),
                        TodoItemState(uid = "2", name = "Due today", done = false, due = today.toString()),
                        TodoItemState(uid = "3", name = "Passed due date", done = false, due = today.minusDays(2).toString()),
                        TodoItemState(uid = "4", name = "Completed task", done = true, due = today.plusDays(1).toString()),
                    ),
                    outOfSync = false,
                    showComplete = true,
                    showDueDate = true,
                ),
                clock = fixedClock,
            )
        }

        onNode(hasTextEqualTo("No due date")).assertExists()
        onNode(hasTextEqualTo("Due today")).assertExists()
        onNode(hasTextEqualTo(expectedToday.text)).assertExists()
        onNode(hasTextEqualTo("Passed due date")).assertExists()
        onNode(hasTextEqualTo(expectedOverdue.text)).assertExists()
        onNode(hasTextEqualTo("Completed task")).assertExists()
        onNode(hasTextEqualTo(expectedCompleted.text)).assertExists()
    }

    @Test
    fun `Given items with due dates and showDueDate disabled when ScreenForState then due dates are hidden`() = runGlanceAppWidgetUnitTest {
        setContext(context)
        val now = fixedClock.now()
        val today = java.time.Instant.ofEpochSecond(now.epochSeconds).atZone(ZoneId.systemDefault()).toLocalDate()
        val locale = context.resources.configuration.locales[0]
        val is24Hour = DateFormat.is24HourFormat(context)
        val expectedToday = TodoDueDateFormatter.format(today.toString(), false, now, locale, is24Hour)
        assertNotNull(expectedToday)

        provideComposable {
            ScreenForState(
                TodoStateWithData(
                    backgroundType = WidgetBackgroundType.DAYNIGHT,
                    textColor = null,
                    serverId = 1,
                    listEntityId = "",
                    listName = "Tasks",
                    todoItems = listOf(
                        TodoItemState(uid = "1", name = "Due today", done = false, due = today.toString()),
                    ),
                    outOfSync = false,
                    showComplete = true,
                    showDueDate = false,
                ),
                clock = fixedClock,
            )
        }

        onNode(hasTextEqualTo("Due today")).assertExists()
        onNode(hasTextEqualTo(expectedToday.text)).assertDoesNotExist()
    }

    @Test
    fun `Given TRANSPARENT background when getting warning color then matches widget text color`() {
        val baseState = TodoStateWithData(
            backgroundType = WidgetBackgroundType.TRANSPARENT,
            textColor = WidgetTextColor.WHITE.resolve(context),
            serverId = 1,
            listEntityId = "todo.tasks",
            listName = "Tasks",
            todoItems = emptyList(),
            outOfSync = false,
            showComplete = true,
        )

        assertEquals(
            DarkHAColorScheme.colorOnWarningNormal,
            baseState.getWarningColor(context).getColor(context),
        )
        assertEquals(
            LightHAColorScheme.colorOnWarningNormal,
            baseState.copy(textColor = WidgetTextColor.BLACK.resolve(context)).getWarningColor(context).getColor(context),
        )
    }

    private fun GlanceAppWidgetUnitTest.assertTitleBar(title: String) {
        onNode(hasTextEqualTo(title))
            .assertExists()

        onNode(hasContentDescriptionEqualTo(context.getString(R.string.widget_todo_refresh)))
            .assertExists()
        onNode(hasTestTag("Refresh"))
            .assertExists()
            .assertHasClickAction()

        onNode(hasContentDescriptionEqualTo(context.getString(R.string.widget_todo_add)))
            .assertExists()
        onNode(hasTestTag("Add"))
            .assertExists()
            .assertHasClickAction()

        // TODO I don't know how to assert the imageProvider or event if it possible
    }
}
