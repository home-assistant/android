package io.homeassistant.companion.android.widgets.template

import android.content.Context
import io.homeassistant.companion.android.common.R as commonR
import io.homeassistant.companion.android.common.data.dashboards.Dashboard
import io.homeassistant.companion.android.common.data.dashboards.DashboardTitle
import io.homeassistant.companion.android.common.data.dashboards.GetDashboardsUseCase
import io.homeassistant.companion.android.common.data.integration.IntegrationRepository
import io.homeassistant.companion.android.common.data.servers.ServerManager
import io.homeassistant.companion.android.database.server.Server
import io.homeassistant.companion.android.database.widget.TemplateWidgetDao
import io.homeassistant.companion.android.database.widget.TemplateWidgetEntity
import io.homeassistant.companion.android.database.widget.WidgetBackgroundType
import io.homeassistant.companion.android.database.widget.WidgetTapAction
import io.homeassistant.companion.android.testing.unit.MainDispatcherJUnit5Extension
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith

/** Hex of `colorWidgetButtonLabelBlack`, which is what the widget persists. */
private const val BLACK_HEX = "#3A3A3A"
private const val ENERGY_URL_PATH = "energy"

@OptIn(ExperimentalCoroutinesApi::class)
@ExtendWith(MainDispatcherJUnit5Extension::class)
class TemplateWidgetConfigureViewModelTest {

    private val dao = mockk<TemplateWidgetDao>(relaxUnitFun = true)
    private val integrationRepository = mockk<IntegrationRepository>()
    private val serverManager = mockk<ServerManager>()
    private val getDashboards = mockk<GetDashboardsUseCase>()
    private val dashboards = listOf(
        Dashboard("home", DashboardTitle.Resource(commonR.string.dashboard_overview)),
        Dashboard(ENERGY_URL_PATH, DashboardTitle.Resource(commonR.string.dashboard_energy)),
    )
    private val widgetContext = mockk<Context>(relaxed = true)

    private val widgetId = 42
    private val serverId = 1
    private val server = mockk<Server> {
        every { id } returns serverId
        every { friendlyName } returns "Home"
    }

    @BeforeEach
    fun setUp() {
        every { serverManager.serversFlow } returns flowOf(listOf(server))
        coEvery { serverManager.integrationRepository(any()) } returns integrationRepository
        coEvery { serverManager.getServer() } returns server
        coEvery { dao.get(any()) } returns null
        every { dao.getWidgetCountFlow() } returns flowOf(0)
        coEvery { getDashboards(any()) } returns dashboards
    }

    @Test
    fun `Given an existing widget when created then persisted configuration is restored`() = runTest {
        coEvery { dao.get(widgetId) } returns createWidgetEntity()
        coEvery { integrationRepository.renderTemplate("{{ states('sensor.temp') }}", emptyMap()) } returns "21.5"

        val viewModel = createViewModel()
        advanceUntilIdle()

        val state = viewModel.state.value
        assertTrue(state.isUpdateWidget)
        assertEquals(serverId, state.selectedServerId)
        assertEquals("{{ states('sensor.temp') }}", state.template)
        assertEquals("21", state.textSize)
        assertEquals(WidgetBackgroundType.TRANSPARENT, state.selectedBackgroundType)
        assertEquals(BLACK_HEX, state.textColorHex)
        assertEquals(WidgetTapAction.OPEN_DASHBOARD, state.selectedTapAction)
        assertEquals(ENERGY_URL_PATH, state.selectedDashboardUrlPath)
        assertEquals(DashboardsState.Loaded(dashboards), state.dashboards)
        assertEquals(TemplatePreview.Rendered("21.5"), state.preview)
        assertTrue(state.isActionEnabled)
    }

    @Test
    fun `Given an existing widget with a blank template when created then nothing is rendered`() = runTest {
        coEvery { dao.get(widgetId) } returns createWidgetEntity(template = "")

        val viewModel = createViewModel()
        advanceUntilIdle()

        assertEquals(TemplatePreview.Empty, viewModel.state.value.preview)
        assertFalse(viewModel.state.value.isActionEnabled)
        coVerify(exactly = 0) { integrationRepository.renderTemplate(any(), any()) }
    }

    @Test
    fun `Given a template when changed then it is rendered against the selected server`() = runTest {
        coEvery { integrationRepository.renderTemplate("{{ 1 + 1 }}", emptyMap()) } returns "2"
        val viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.onTemplateChanged("{{ 1 + 1 }}")
        advanceUntilIdle()

        assertEquals(TemplatePreview.Rendered("2"), viewModel.state.value.preview)
        assertTrue(viewModel.state.value.isActionEnabled)
        coVerify(exactly = 1) { integrationRepository.renderTemplate("{{ 1 + 1 }}", emptyMap()) }
    }

    @Test
    fun `Given a rendered template with an emptied text size then the action is disabled`() = runTest {
        coEvery { integrationRepository.renderTemplate("{{ 1 }}", emptyMap()) } returns "1"
        val viewModel = createViewModel()
        advanceUntilIdle()
        viewModel.onTemplateChanged("{{ 1 }}")
        advanceUntilIdle()
        assertTrue(viewModel.state.value.isActionEnabled)

        viewModel.onTextSizeChanged("")

        assertFalse(viewModel.state.value.isActionEnabled)
    }

    @Test
    fun `Given an invalid text size when state is read then the error is set and the action is disabled`() = runTest {
        val viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.onTextSizeChanged("")

        val state = viewModel.state.value
        assertEquals(commonR.string.widget_text_size_error, state.textSizeError)
        assertFalse(state.isActionEnabled)
    }

    @Test
    fun `Given a valid text size when state is read then no error is reported`() = runTest {
        val viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.onTextSizeChanged("24")

        assertNull(viewModel.state.value.textSizeError)
    }

    @Test
    fun `Given a template cleared when changed then no render is invoked`() = runTest {
        val viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.onTemplateChanged("")
        advanceUntilIdle()

        coVerify(exactly = 0) { integrationRepository.renderTemplate(any(), any()) }
    }

    @Test
    fun `Given a rendered template when changed again then action is disabled until the new render completes`() = runTest {
        coEvery { integrationRepository.renderTemplate("{{ 1 }}", emptyMap()) } returns "1"
        val viewModel = createViewModel()
        advanceUntilIdle()
        viewModel.onTemplateChanged("{{ 1 }}")
        advanceUntilIdle()
        assertTrue(viewModel.state.value.isActionEnabled)

        coEvery { integrationRepository.renderTemplate("{{ 2 }}", emptyMap()) } returns "2"
        viewModel.onTemplateChanged("{{ 2 }}")

        // The new render hasn't completed yet: the stale "1" preview must not keep the action enabled.
        assertEquals(TemplatePreview.Rendered("1"), viewModel.state.value.preview)
        assertFalse(viewModel.state.value.isActionEnabled)

        advanceUntilIdle()

        assertEquals(TemplatePreview.Rendered("2"), viewModel.state.value.preview)
        assertTrue(viewModel.state.value.isActionEnabled)
        // The stale "1" render must not be re-collected once superseded, i.e. it was cancelled
        // rather than left to complete and race with the new one.
        coVerify(exactly = 1) { integrationRepository.renderTemplate("{{ 1 }}", emptyMap()) }
        coVerify(exactly = 1) { integrationRepository.renderTemplate("{{ 2 }}", emptyMap()) }
    }

    @Test
    fun `Given a template cleared when changed then the preview goes back to empty`() = runTest {
        coEvery { integrationRepository.renderTemplate("{{ 1 }}", emptyMap()) } returns "1"
        val viewModel = createViewModel()
        advanceUntilIdle()
        viewModel.onTemplateChanged("{{ 1 }}")
        advanceUntilIdle()

        viewModel.onTemplateChanged("")

        assertEquals(TemplatePreview.Empty, viewModel.state.value.preview)
        assertFalse(viewModel.state.value.isActionEnabled)
        // Only the earlier "{{ 1 }}" render happened; clearing the template didn't trigger another.
        coVerify(exactly = 1) { integrationRepository.renderTemplate(any(), any()) }
    }

    @Test
    fun `Given a whitespace-only template when changed then the preview goes back to empty`() = runTest {
        coEvery { integrationRepository.renderTemplate("{{ 1 }}", emptyMap()) } returns "1"
        val viewModel = createViewModel()
        advanceUntilIdle()
        viewModel.onTemplateChanged("{{ 1 }}")
        advanceUntilIdle()

        viewModel.onTemplateChanged("   ")

        assertEquals(TemplatePreview.Empty, viewModel.state.value.preview)
        assertFalse(viewModel.state.value.isActionEnabled)
        // Only the earlier "{{ 1 }}" render happened; the whitespace-only change didn't trigger another.
        coVerify(exactly = 1) { integrationRepository.renderTemplate(any(), any()) }
    }

    @Test
    fun `Given a template that fails to render then the error is exposed`() = runTest {
        coEvery { integrationRepository.renderTemplate("{{ broken", emptyMap()) } throws RuntimeException("boom")
        val viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.onTemplateChanged("{{ broken")
        advanceUntilIdle()

        assertTrue(viewModel.state.value.preview is TemplatePreview.Error)
        assertFalse(viewModel.state.value.isActionEnabled)
    }

    @Test
    fun `Given valid selections when configuration is saved then widget data is persisted`() = runTest {
        coEvery { integrationRepository.renderTemplate("{{ 1 }}", emptyMap()) } returns "1"
        val viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.onTemplateChanged("{{ 1 }}")
        advanceUntilIdle()
        viewModel.onTextSizeChanged("18")
        viewModel.onBackgroundTypeSelected(WidgetBackgroundType.TRANSPARENT)
        viewModel.onTextColorSelected(BLACK_HEX)
        viewModel.onTapActionSelected(WidgetTapAction.OPEN_DASHBOARD)
        advanceUntilIdle()
        viewModel.onDashboardSelected(ENERGY_URL_PATH)

        assertTrue(viewModel.updateWidgetConfiguration(widgetContext))

        coVerify {
            dao.add(
                TemplateWidgetEntity(
                    id = widgetId,
                    serverId = serverId,
                    template = "{{ 1 }}",
                    textSize = 18F,
                    lastUpdate = "Loading",
                    backgroundType = WidgetBackgroundType.TRANSPARENT,
                    textColor = BLACK_HEX,
                    tapAction = WidgetTapAction.OPEN_DASHBOARD,
                    dashboardPath = ENERGY_URL_PATH,
                ),
            )
        }
    }

    @Test
    fun `Given the default tap action when configuration is saved then the widget refreshes on tap`() = runTest {
        val viewModel = createRenderedViewModel()

        assertTrue(viewModel.updateWidgetConfiguration(widgetContext))

        coVerify { dao.add(match { it.tapAction == WidgetTapAction.REFRESH && it.dashboardPath == null }) }
        coVerify(exactly = 0) { getDashboards(any()) }
    }

    @Test
    fun `Given open a dashboard without a dashboard picked then the action is disabled`() = runTest {
        val viewModel = createRenderedViewModel()

        viewModel.onTapActionSelected(WidgetTapAction.OPEN_DASHBOARD)
        advanceUntilIdle()

        assertEquals(DashboardsState.Loaded(dashboards), viewModel.state.value.dashboards)
        assertFalse(viewModel.state.value.isActionEnabled)
        assertFalse(viewModel.updateWidgetConfiguration(widgetContext))
    }

    @Test
    fun `Given the dashboards cannot be loaded when open a dashboard is picked then the failure is shown`() = runTest {
        coEvery { getDashboards(serverId) } returns null
        val viewModel = createRenderedViewModel()

        viewModel.onTapActionSelected(WidgetTapAction.OPEN_DASHBOARD)
        advanceUntilIdle()

        assertEquals(DashboardsState.Error, viewModel.state.value.dashboards)
        assertFalse(viewModel.state.value.isActionEnabled)
    }

    @Test
    fun `Given the dashboards failed to load when retrying then the dashboards are offered`() = runTest {
        coEvery { getDashboards(serverId) } returnsMany listOf(null, dashboards)
        val viewModel = createRenderedViewModel()
        viewModel.onTapActionSelected(WidgetTapAction.OPEN_DASHBOARD)
        advanceUntilIdle()

        viewModel.onRetryLoadDashboards()
        advanceUntilIdle()

        assertEquals(DashboardsState.Loaded(dashboards), viewModel.state.value.dashboards)
    }

    @Test
    fun `Given a picked dashboard when another server is selected then the dashboards of that server are offered`() = runTest {
        val otherServerId = 2
        val otherDashboards = listOf(Dashboard("garden", DashboardTitle.Text("Garden")))
        coEvery { getDashboards(otherServerId) } returns otherDashboards
        val viewModel = createRenderedViewModel()
        viewModel.onTapActionSelected(WidgetTapAction.OPEN_DASHBOARD)
        advanceUntilIdle()
        viewModel.onDashboardSelected(ENERGY_URL_PATH)

        viewModel.onServerSelected(otherServerId)
        advanceUntilIdle()

        assertNull(viewModel.state.value.selectedDashboardUrlPath)
        assertEquals(DashboardsState.Loaded(otherDashboards), viewModel.state.value.dashboards)
    }

    @Test
    fun `Given a widget opening a deleted dashboard when created then no dashboard is selected`() = runTest {
        coEvery { dao.get(widgetId) } returns createWidgetEntity()
        coEvery { integrationRepository.renderTemplate(any(), emptyMap()) } returns "21.5"
        coEvery { getDashboards(serverId) } returns dashboards.filterNot { it.urlPath == ENERGY_URL_PATH }

        val viewModel = createViewModel()
        advanceUntilIdle()

        assertEquals(WidgetTapAction.OPEN_DASHBOARD, viewModel.state.value.selectedTapAction)
        assertNull(viewModel.state.value.selectedDashboardUrlPath)
        assertFalse(viewModel.state.value.isActionEnabled)
    }

    @Test
    fun `Given a widget opening a dashboard when its template renders before the dashboards load then the action is disabled`() = runTest {
        val dashboardsLoaded = CompletableDeferred<List<Dashboard>?>()
        coEvery { dao.get(widgetId) } returns createWidgetEntity()
        coEvery { integrationRepository.renderTemplate(any(), emptyMap()) } returns "21.5"
        coEvery { getDashboards(serverId) } coAnswers { dashboardsLoaded.await() }

        val viewModel = createViewModel()
        advanceUntilIdle()

        assertEquals(TemplatePreview.Rendered("21.5"), viewModel.state.value.preview)
        assertEquals(DashboardsState.Loading, viewModel.state.value.dashboards)
        assertFalse(viewModel.state.value.isActionEnabled)
        assertFalse(viewModel.updateWidgetConfiguration(widgetContext))

        dashboardsLoaded.complete(dashboards)
        advanceUntilIdle()

        assertTrue(viewModel.state.value.isActionEnabled)
    }

    @Test
    fun `Given a widget opening a dashboard when the dashboards cannot be loaded then the action is disabled`() = runTest {
        coEvery { dao.get(widgetId) } returns createWidgetEntity()
        coEvery { integrationRepository.renderTemplate(any(), emptyMap()) } returns "21.5"
        coEvery { getDashboards(serverId) } returns null

        val viewModel = createViewModel()
        advanceUntilIdle()

        assertEquals(DashboardsState.Error, viewModel.state.value.dashboards)
        assertEquals(ENERGY_URL_PATH, viewModel.state.value.selectedDashboardUrlPath)
        assertFalse(viewModel.state.value.isActionEnabled)
        assertFalse(viewModel.updateWidgetConfiguration(widgetContext))
    }

    @Test
    fun `Given an invalid configuration when configuration is saved then it is rejected`() = runTest {
        val viewModel = createViewModel()
        advanceUntilIdle()

        assertFalse(viewModel.updateWidgetConfiguration(widgetContext))
    }

    private fun createViewModel() = TemplateWidgetConfigureViewModel(
        templateWidgetDao = dao,
        serverManager = serverManager,
        getDashboards = getDashboards,
        widgetId = widgetId,
    )

    /** Creates the view model of a new widget with a valid, rendered template. */
    private fun TestScope.createRenderedViewModel(): TemplateWidgetConfigureViewModel {
        coEvery { integrationRepository.renderTemplate("{{ 1 }}", emptyMap()) } returns "1"
        val viewModel = createViewModel()
        advanceUntilIdle()
        viewModel.onTemplateChanged("{{ 1 }}")
        advanceUntilIdle()
        return viewModel
    }

    private fun createWidgetEntity(template: String = "{{ states('sensor.temp') }}") = TemplateWidgetEntity(
        id = widgetId,
        serverId = serverId,
        template = template,
        textSize = 21F,
        lastUpdate = "on",
        backgroundType = WidgetBackgroundType.TRANSPARENT,
        textColor = BLACK_HEX,
        tapAction = WidgetTapAction.OPEN_DASHBOARD,
        dashboardPath = ENERGY_URL_PATH,
    )
}
