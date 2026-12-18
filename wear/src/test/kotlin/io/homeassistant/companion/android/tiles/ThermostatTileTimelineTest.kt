package io.homeassistant.companion.android.tiles

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.wear.protolayout.DimensionBuilders.DpProp
import androidx.wear.protolayout.LayoutElementBuilders.Arc
import androidx.wear.protolayout.LayoutElementBuilders.ArcAdapter
import androidx.wear.protolayout.LayoutElementBuilders.ArcText
import androidx.wear.protolayout.LayoutElementBuilders.Box
import androidx.wear.protolayout.LayoutElementBuilders.Column
import androidx.wear.protolayout.LayoutElementBuilders.LayoutElement
import androidx.wear.protolayout.LayoutElementBuilders.Row
import androidx.wear.protolayout.LayoutElementBuilders.Text
import dagger.hilt.android.testing.HiltTestApplication
import io.homeassistant.companion.android.common.data.integration.ClimateControls
import io.homeassistant.companion.android.common.data.integration.display.EntityDisplay
import io.homeassistant.companion.android.common.data.integration.display.EntityDisplayWithoutContext
import io.mockk.mockk
import org.junit.Test
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class)
class ThermostatTileTimelineTest {

    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test
    fun `Given a small screen when showing thermostat name then controls take priority`() {
        assertFalse(shouldShowThermostatName(true, 192, 192))
        assertFalse(shouldShowThermostatName(true, 180, 180))
        assertFalse(shouldShowThermostatName(true, 220, 192))
        assertTrue(shouldShowThermostatName(true, 193, 193))
        assertTrue(shouldShowThermostatName(true, 220, 220))
        assertFalse(shouldShowThermostatName(false, 220, 220))
        assertFalse(shouldShowThermostatName(null, 220, 220))
        assertTrue(shouldShowThermostatName(true, 0, 0))
    }

    private fun thermostat(
        rawState: String,
        hvacAction: String?,
        modes: List<String> = listOf("off", "heat"),
    ) = EntityDisplayWithoutContext(
        entityId = "climate.living_room",
        name = "Living Room",
        icon = mockk(),
        rawState = rawState,
        climateControls = ClimateControls(
            currentTemperature = 19.4f,
            targetTemperature = 19.5f,
            targetTemperatureStep = 0.5f,
            hvacAction = hvacAction,
            minTemperature = 5f,
            maxTemperature = 30f,
            temperatureUnit = "°C",
            hvacModes = modes,
            supportsTargetTemperature = true,
        ),
    )

    private fun layout(
        entity: EntityDisplay,
        entityName: String? = null,
        targetTemperature: Float? = 19.5f,
        showPowerButton: Boolean = true,
        targetRange: Pair<Float, Float>? = null,
        modePage: Int? = null,
        interaction: ThermostatInteraction = ThermostatInteraction(),
    ): List<LayoutElement> = thermostatTimeline(
        context,
        ThermostatTileContent(
            entity,
            entityName,
            targetTemperature,
            "°C",
            showPowerButton,
            targetRange = targetRange,
            interaction = interaction,
            modePage = modePage,
        ),
    ).timelineEntries.first().layout!!.root!!.withDescendants()

    private fun LayoutElement.withDescendants(): List<LayoutElement> = listOf(this) + children().flatMap {
        it.withDescendants()
    }

    private fun LayoutElement.children(): List<LayoutElement> = when (this) {
        is Box -> contents
        is Column -> contents
        is Row -> contents
        is Arc -> contents.filterIsInstance<ArcAdapter>().mapNotNull { it.content }
        else -> emptyList()
    }

    private fun List<LayoutElement>.tappableIds(): Set<String> = mapNotNull { (it as? Box)?.modifiers?.clickable?.id }
        .filter { it.isNotEmpty() }
        .toSet()

    private fun List<LayoutElement>.texts(): List<String> = mapNotNull { (it as? Text)?.text?.value }

    private fun List<LayoutElement>.arcTexts(): List<String> = filterIsInstance<Arc>()
        .flatMap { it.contents.filterIsInstance<ArcText>() }
        .mapNotNull { it.text?.value }

    @Test
    fun `Given selected range targets when adjusting then change only the intended endpoints`() {
        for (lowSelected in listOf(false, true)) {
            for (highSelected in listOf(false, true)) {
                for (delta in listOf(-1f, 1f, -0.5f, 0.5f)) {
                    val expected = when {
                        lowSelected && !highSelected -> (70f + delta) to 76f
                        highSelected && !lowSelected -> 70f to (76f + delta)
                        else -> (70f + delta) to (76f + delta)
                    }
                    assertEquals(
                        expected,
                        adjustTemperatureRange(70f to 76f, delta, 50f..90f, lowSelected, highSelected),
                    )
                }
            }
        }
    }

    @Test
    fun `Given a range at a limit when adjusting then keep valid targets and separation`() {
        val limits = 50f..90f
        assertEquals(50f to 56f, adjustTemperatureRange(50f to 56f, -1f, limits, false, false))
        assertEquals(84f to 90f, adjustTemperatureRange(84f to 90f, 1f, limits, true, true))
        assertEquals(69f to 70f, adjustTemperatureRange(69f to 70f, 1f, limits, true, false))
        assertEquals(69f to 70f, adjustTemperatureRange(69f to 70f, -1f, limits, false, true))
        assertEquals(69f to 70f, adjustTemperatureRange(69f to 70f, Float.NaN, limits, true, true))
    }

    @Test
    fun `Given decimal steps when adjusting then accept exact minimum separation`() {
        val limits = 15f..30f
        assertEquals(20.2f to 20.3f, adjustTemperatureRange(20.1f to 20.3f, 0.1f, limits, true, false))
        assertEquals(20.1f to 20.2f, adjustTemperatureRange(20.1f to 20.3f, -0.1f, limits, false, true))
        assertEquals(20.2f to 20.4f, adjustTemperatureRange(20.1f to 20.3f, 0.1f, limits, false, false))
        assertEquals(20f to 20.2f, adjustTemperatureRange(20.1f to 20.3f, -0.1f, limits, true, true))
        assertEquals(20.1f to 20.3f, adjustTemperatureRange(20.2f to 20.3f, -0.1f, limits, true, false))
    }

    @Test
    fun `Given decimal limits when adjusting then reject crossing limits or narrowing too far`() {
        val limits = 20.1f..20.4f
        val range = 20.2f to 20.3f
        assertEquals(range, adjustTemperatureRange(range, 0.1f, limits, true, false))
        assertEquals(range, adjustTemperatureRange(range, -0.1f, limits, false, true))
        assertEquals(20.3f to 20.4f, adjustTemperatureRange(range, 0.1f, limits, true, true))
        assertEquals(20.1f to 20.2f, adjustTemperatureRange(range, -0.1f, limits, false, false))
        assertEquals(20.3f to 20.4f, adjustTemperatureRange(20.3f to 20.4f, 0.1f, limits, true, true))
        assertEquals(20.1f to 20.2f, adjustTemperatureRange(20.1f to 20.2f, -0.1f, limits, false, false))
    }

    @Test
    fun `Given a narrow range or unspecified limits when adjusting then preserve range behavior`() {
        val limits = Float.NEGATIVE_INFINITY..Float.POSITIVE_INFINITY
        val range = 20.1f to 20.15f
        assertEquals(20.2f to 20.25f, adjustTemperatureRange(range, 0.1f, limits, false, false))
        assertEquals(range, adjustTemperatureRange(range, 0.1f, limits, true, false))
        assertEquals(range, adjustTemperatureRange(range, Float.POSITIVE_INFINITY, limits, false, false))
    }

    @Test
    fun `Given pending range or mode state when reloaded then preserve only matching fresh state`() {
        val scope = "1:climate.living_room:heat_cool"
        for (interaction in listOf(
            ThermostatInteraction(1, 71f to 76f, pendingAt = 1000L),
            ThermostatInteraction(pendingMode = "heat", pendingAt = 1000L),
        )) {
            val state = interaction.toState(scope)
            assertEquals(interaction, ThermostatInteraction.fromState(state, scope, 1001L))
            assertEquals(
                ThermostatInteraction(selection = interaction.selection),
                ThermostatInteraction.fromState(state, scope, 31000L),
            )
            for (otherScope in listOf("2:climate.living_room:heat_cool", "1:climate.other:heat_cool", "1:climate.living_room:heat")) {
                assertEquals(ThermostatInteraction(), ThermostatInteraction.fromState(state, otherScope, 1001L))
            }
        }
    }

    @Test
    fun `Given a mode action when validating then only accept an available mode`() {
        val modes = listOf("heat", "off")
        assertEquals("heat", requestedHvacMode("Mode:heat", "off", modes))
        assertEquals("off", requestedHvacMode("Mode:off", "heat", modes))
        assertEquals(null, requestedHvacMode("Mode:cool", "heat", modes))
        assertEquals(null, requestedHvacMode("Mode:heat", "unavailable", modes))
        assertEquals(null, requestedHvacMode("Mode:heat", "unknown", modes))
        assertEquals(null, requestedHvacMode("Up", "heat", modes))
    }

    @Test
    fun `Given a heating thermostat when building the tile then the power and temperature buttons can be tapped`() {
        val elements = layout(thermostat(rawState = "heat", hvacAction = "heating"))

        val ids = elements.tappableIds()

        assertTrue(ids.containsAll(setOf("Down", "Toggle", "Up", "Modes:0", MODIFIER_CLICK_REFRESH)))
    }

    @Test
    fun `Given the power button is hidden when building the tile then the power button is not available`() {
        val elements = layout(thermostat(rawState = "heat", hvacAction = "heating"), showPowerButton = false)

        val ids = elements.tappableIds()

        assertFalse("Toggle" in ids)
        assertTrue(ids.containsAll(setOf("Down", "Up", "Modes:0")))
    }

    @Test
    fun `Given a thermostat that is off when building the tile then power and mode but not temperature controls can be tapped`() {
        val elements = layout(thermostat(rawState = "off", hvacAction = "off"))

        val ids = elements.tappableIds()

        assertTrue(ids.containsAll(setOf("Toggle", "Modes:0")))
        assertFalse("Down" in ids)
        assertFalse("Up" in ids)
    }

    @Test
    fun `Given an unavailable thermostat when building the tile then no control can be tapped`() {
        val elements = layout(thermostat(rawState = "unavailable", hvacAction = null))

        val ids = elements.tappableIds()

        assertFalse("Toggle" in ids)
        assertFalse("Modes:0" in ids)
        assertFalse("Down" in ids)
        assertFalse("Up" in ids)
    }

    @Test
    fun `Given a heating thermostat when building the tile then it shows its action and temperatures`() {
        val elements = layout(thermostat(rawState = "heat", hvacAction = "heating"))

        val texts = elements.texts()

        assertTrue("Heating" in texts)
        assertTrue("19.5°" in texts)
        assertTrue("19.4°C" in texts)
    }

    @Test
    fun `Given an off thermostat with no target temperature then show Off without adjustment controls`() {
        val elements = layout(thermostat(rawState = "off", hvacAction = "off"), targetTemperature = null)

        val texts = elements.texts()

        assertTrue("Off" in texts)
        assertFalse("Down" in elements.tappableIds())
        assertFalse("Up" in elements.tappableIds())
    }

    @Test
    fun `Given a range thermostat then both target selectors and one adjustment pair are available`() {
        val entity = thermostat("heat_cool", "idle", listOf("heat", "cool", "heat_cool", "off"))
        for (showPower in listOf(false, true)) {
            val elements = layout(entity, showPowerButton = showPower, targetRange = 19.5f to 24f)
            val ids = elements.tappableIds()
            assertTrue(ids.containsAll(setOf("SelectLow", "SelectHigh", "RangeDown", "RangeUp", "Modes:0")))
            assertEquals(showPower, "Toggle" in ids)
            assertFalse("Down" in ids || "Up" in ids)
            assertFalse("± adjusts selected temp/s" in elements.texts())
            assertTrue("19.5°" in elements.texts() && "24°" in elements.texts())
            assertTrue("19.4°C" in elements.texts())
            assertTrue(MODIFIER_CLICK_REFRESH in ids)
        }
    }

    @Test
    fun `Given range target selection when building the tile then outline only the selected targets`() {
        val entity = thermostat("heat_cool", "idle", listOf("heat", "cool", "heat_cool", "off"))
        for (selection in 0..3) {
            val interaction = ThermostatInteraction(selection = selection)
            val targets = layout(entity, targetRange = 19.5f to 24f, interaction = interaction)
                .filterIsInstance<Box>()
                .associateBy { it.modifiers?.clickable?.id }
            val low = checkNotNull(targets[TAP_ACTION_SELECT_LOW]?.modifiers)
            val high = checkNotNull(targets[TAP_ACTION_SELECT_HIGH]?.modifiers)
            assertEquals(interaction.lowSelected, low.border != null)
            assertEquals(interaction.highSelected, high.border != null)
            if (interaction.lowSelected) assertEquals(2f, low.border?.width?.value)
            if (interaction.highSelected) assertEquals(2f, high.border?.width?.value)
        }
    }

    @Test
    fun `Given range controls then the three rows have independent 48 dp touch targets`() {
        val entity = thermostat("heat_cool", "idle", listOf("heat", "cool", "heat_cool", "off"))
        for (showPower in listOf(false, true)) {
            val elements = layout(entity, showPowerButton = showPower, targetRange = 19.5f to 24f)
            val rows = elements.filterIsInstance<Row>().map { row ->
                row.contents.mapNotNull { (it as? Box)?.modifiers?.clickable?.id }
            }
            assertTrue(listOf("SelectLow", "SelectHigh") in rows)
            assertTrue(listOf("RangeDown", MODIFIER_CLICK_REFRESH, "RangeUp") in rows)
            assertTrue((if (showPower) listOf("Modes:0", "Toggle") else listOf("Modes:0")) in rows)
            val controls = elements.filterIsInstance<Box>().filter {
                it.modifiers?.clickable?.id in setOf("SelectLow", "SelectHigh", "RangeDown", "RangeUp", "Modes:0", "Toggle", MODIFIER_CLICK_REFRESH) &&
                    it.width is DpProp
            }
            assertEquals(if (showPower) 7 else 6, controls.size)
            controls.forEach {
                assertEquals(48f, (it.width as DpProp).value)
                assertEquals(48f, (it.height as DpProp).value)
            }
            assertTrue(elements.filterIsInstance<Arc>().isEmpty())
        }
    }

    @Test
    fun `Given a mode menu then only reported modes are offered across its pages`() {
        val modes = listOf("heat", "cool", "heat_cool", "off", "auto", "dry", "fan_only")
        for (available in listOf(modes.take(1), listOf("heat", "off"), modes)) {
            val entity = thermostat("heat", "idle", available)
            val offered = available.chunked(4).indices.flatMap { page ->
                layout(entity, modePage = page).tappableIds().filter { it.startsWith(TAP_ACTION_MODE_PREFIX) }
            }
            assertEquals(available.map { TAP_ACTION_MODE_PREFIX + it }.toSet(), offered.toSet())
        }
    }

    @Test
    fun `Given a mode menu when showing the current mode then outline only that mode`() {
        val modes = listOf("heat", "cool", "heat_cool", "off", "auto", "dry", "fan_only")
        for (current in listOf("heat_cool", "auto")) {
            val entity = thermostat(current, "idle", modes)
            val outlined = modes.chunked(4).indices.flatMap { page ->
                layout(entity, modePage = page).filterIsInstance<Box>().filter { it.modifiers?.border != null }
            }
            assertEquals(1, outlined.size)
            val modifiers = checkNotNull(outlined.single().modifiers)
            assertEquals(TAP_ACTION_MODE_PREFIX + current, modifiers.clickable?.id)
            assertEquals(2f, modifiers.border?.width?.value)
            assertEquals(THERMOSTAT_TEXT_COLOR, modifiers.border?.color?.argb)
        }
    }

    @Test
    fun `Given an entity name when building the tile then it is shown on the tile`() {
        val elements = layout(thermostat(rawState = "heat", hvacAction = "heating"), entityName = "Living Room")

        assertEquals(listOf("Living Room"), elements.arcTexts())
    }

    @Test
    fun `Given no entity name when building the tile then no name is shown on the tile`() {
        val elements = layout(thermostat(rawState = "heat", hvacAction = "heating"), entityName = null)

        assertTrue(elements.arcTexts().isEmpty())
    }
}
