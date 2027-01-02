package io.homeassistant.companion.android.widgets.grid

import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.glance.appwidget.testing.unit.isIndeterminateCircularProgressIndicator
import androidx.glance.appwidget.testing.unit.runGlanceAppWidgetUnitTest
import androidx.glance.testing.unit.hasClickAction
import androidx.glance.testing.unit.hasContentDescriptionEqualTo
import androidx.glance.testing.unit.hasTestTag
import androidx.glance.testing.unit.hasTextEqualTo
import dagger.hilt.android.testing.HiltTestApplication
import io.homeassistant.companion.android.common.R as commonR
import kotlinx.collections.immutable.persistentListOf
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class)
class GridGlanceAppWidgetTest {
    private val context = RuntimeEnvironment.getApplication()

    @Test
    fun `Given LoadingState when GridWidgetContent then it displays CircularProgressIndicator`() = runGlanceAppWidgetUnitTest {
        setContext(context)

        provideComposable {
            GridWidgetContent(LoadingGridState)
        }

        onNode(hasTestTag("LoadingScreen"))
            .assertExists()

        onNode(isIndeterminateCircularProgressIndicator())
            .assertExists()
    }

    @Test
    fun `Given GridStateWithData when GridWidgetContent then it displays items`() = runGlanceAppWidgetUnitTest {
        setContext(context)

        val items = persistentListOf(
            GridButtonData("1", "Light", "mdi:lightbulb", "On", true),
            GridButtonData("2", "Switch", "mdi:toggle-switch", "Off", false),
        )
        val state = GridStateWithData(serverId = 1, label = "My Grid", items = items)

        provideComposable {
            GridWidgetContent(state)
        }

        onNode(hasTextEqualTo("Light")).assertExists()
        onNode(hasTextEqualTo("On")).assertExists()

        onNode(hasTextEqualTo("Switch")).assertExists()
        onNode(hasTextEqualTo("Off")).assertExists()
    }

    @Test
    fun `Given GridStateWithData with label when GridWidgetContent then title bar and refresh button are displayed`() = runGlanceAppWidgetUnitTest {
        setContext(context)
        setAppWidgetSize(DpSize(400.dp, 400.dp))

        val state = GridStateWithData(serverId = 1, label = "My Grid", items = persistentListOf())

        provideComposable {
            GridWidgetContent(state)
        }

        onNode(hasTextEqualTo("My Grid")).assertExists()
        onNode(hasContentDescriptionEqualTo(context.getString(commonR.string.refresh)))
            .assertExists()
    }

    @Test
    fun `Given GridStateWithData in small width when GridWidgetContent then title bar and refresh button are displayed`() = runGlanceAppWidgetUnitTest {
        setContext(context)
        setAppWidgetSize(DpSize(100.dp, 400.dp))

        val state = GridStateWithData(serverId = 1, label = "My Grid", items = persistentListOf())

        provideComposable {
            GridWidgetContent(state)
        }

        onNode(hasTextEqualTo("My Grid")).assertExists()
        onNode(hasContentDescriptionEqualTo(context.getString(commonR.string.refresh)))
            .assertExists()
    }

    @Test
    fun `Given GridStateWithData in small height when GridWidgetContent then title bar and refresh button are displayed`() = runGlanceAppWidgetUnitTest {
        setContext(context)
        setAppWidgetSize(DpSize(200.dp, 100.dp))

        val state = GridStateWithData(serverId = 1, label = "My Grid", items = persistentListOf())

        provideComposable {
            GridWidgetContent(state)
        }

        onNode(hasTextEqualTo("My Grid")).assertExists()
        onNode(hasContentDescriptionEqualTo(context.getString(commonR.string.refresh)))
            .assertExists()
    }

    @Test
    fun `Given GridStateWithData without label when GridWidgetContent then title bar refresh button is displayed`() = runGlanceAppWidgetUnitTest {
        setContext(context)
        setAppWidgetSize(DpSize(400.dp, 400.dp))

        val state = GridStateWithData(serverId = 1, label = null, items = persistentListOf())

        provideComposable {
            GridWidgetContent(state)
        }

        onNode(hasContentDescriptionEqualTo(context.getString(commonR.string.refresh)))
            .assertExists()
    }

    @Test
    fun `Given GridStateWithData in narrow width then items show labels in a list`() = runGlanceAppWidgetUnitTest {
        setContext(context)
        setAppWidgetSize(DpSize(100.dp, 400.dp)) // Narrow width -> single-column list

        val items = persistentListOf(
            GridButtonData("1", "Light", "mdi:lightbulb", "On", true),
        )
        val state = GridStateWithData(serverId = 1, label = "My Grid", items = items)

        provideComposable {
            GridWidgetContent(state)
        }

        onNode(hasTextEqualTo("Light")).assertExists()
        onNode(hasTextEqualTo("On")).assertExists()
    }

    @Test
    fun `Given interactive and non-interactive items when GridWidgetContent then both have click actions`() = runGlanceAppWidgetUnitTest {
        setContext(context)
        setAppWidgetSize(DpSize(400.dp, 400.dp))

        val items = persistentListOf(
            GridButtonData("switch.living_room", "Switch", "mdi:toggle-switch", "Off", false),
            GridButtonData("sensor.temperature", "Temp", "mdi:thermometer", "21 °C", false),
        )
        val state = GridStateWithData(serverId = 1, label = null, items = items)

        provideComposable {
            GridWidgetContent(state)
        }

        onNode(hasTextEqualTo("Switch")).assertExists()
        onNode(hasTextEqualTo("Temp")).assertExists()
        // 2 tiles + 1 refresh button
        onAllNodes(hasClickAction()).assertCountEquals(3)
    }
}
