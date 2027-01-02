package io.homeassistant.companion.android.util.compose.panel

import io.github.timoptr.mdiicons.Mdi
import io.github.timoptr.mdiicons.generated.ViewDashboard
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource

class PanelPickerFilterTest {

    private val panels = listOf(
        panel(urlPath = "home", title = "Overview"),
        panel(urlPath = "energy", title = "Energy"),
        panel(urlPath = "dashboard-kitchen", title = "Cooking"),
        panel(urlPath = "dashboard-garden", title = "Garden kitchen"),
    )

    @ParameterizedTest
    @ValueSource(strings = ["", "   ", "e"])
    fun `Given no effective query when filtering then all panels are kept in their original order`(query: String) {
        assertEquals(panels, panels.filterByQuery(query))
    }

    @ParameterizedTest
    @CsvSource(
        "overview, home",
        "OVERVIEW, home",
        "enery, energy",
        "garden kitchen, dashboard-garden",
        "cooking, dashboard-kitchen",
    )
    fun `Given a query when filtering then only the panel matching every term is kept`(query: String, urlPath: String) {
        assertEquals(listOf(urlPath), panels.filterByQuery(query).map { it.urlPath })
    }

    @Test
    fun `Given a query matching titles and paths when filtering then title matches come first`() {
        assertEquals(
            listOf("dashboard-garden", "dashboard-kitchen"),
            panels.filterByQuery("kitchen").map { it.urlPath },
        )
    }

    @ParameterizedTest
    @ValueSource(strings = ["nonexistent", "energy nonexistent"])
    fun `Given a query with an unmatched term when filtering then no panel is kept`(query: String) {
        assertEquals(emptyList<PanelDisplay>(), panels.filterByQuery(query))
    }

    private fun panel(urlPath: String, title: String) = PanelDisplay(urlPath, title, Mdi.ViewDashboard)
}
