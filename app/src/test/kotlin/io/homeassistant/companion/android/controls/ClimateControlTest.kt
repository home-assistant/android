package io.homeassistant.companion.android.controls

import android.app.PendingIntent
import android.content.Intent
import android.service.controls.Control
import android.service.controls.actions.BooleanAction
import android.service.controls.actions.FloatAction
import android.service.controls.templates.RangeTemplate
import android.service.controls.templates.TemperatureControlTemplate
import android.service.controls.templates.ToggleRangeTemplate
import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.HiltTestApplication
import io.github.timoptr.mdiicons.Mdi
import io.github.timoptr.mdiicons.generated.Bookmark
import io.homeassistant.companion.android.common.data.integration.ClimateControls
import io.homeassistant.companion.android.common.data.integration.IntegrationRepository
import io.homeassistant.companion.android.common.data.integration.display.EntityDisplayWithContext
import io.homeassistant.companion.android.common.data.integration.display.EntityDisplayWithoutContext
import io.mockk.coVerify
import io.mockk.mockk
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

private val entityCounter = AtomicInteger(0)

@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class)
class ClimateControlTest {
    private val entityId = "climate.hvac_${entityCounter.incrementAndGet()}"

    @Test
    fun `Given a climate entity with unsupported HVAC modes when providing the features then the template is a thermostat`() = runTest {
        val template = templateFor(
            rawState = "cool",
            hvacModes = listOf("off", "heat", "cool", "auto", "dry", "fan_only"),
        )

        assertTrue(template is TemperatureControlTemplate)
        val thermostat = template as TemperatureControlTemplate
        assertTrue(thermostat.template is ToggleRangeTemplate)
        assertEquals(TemperatureControlTemplate.MODE_COOL, thermostat.currentMode)
        assertEquals(TemperatureControlTemplate.MODE_COOL, thermostat.currentActiveMode)

        val expectedModes = TemperatureControlTemplate.FLAG_MODE_OFF or
            TemperatureControlTemplate.FLAG_MODE_HEAT or
            TemperatureControlTemplate.FLAG_MODE_COOL

        assertEquals(expectedModes, thermostat.modes)
    }

    @Test
    fun `Given an unsupported current HVAC mode when providing the features then the current mode is unknown`() = runTest {
        val template = templateFor(
            rawState = "foobar",
            hvacModes = listOf("off", "heat", "cool", "auto", "dry", "fan_only", "foobar"),
        )

        assertTrue(template is TemperatureControlTemplate)
        val thermostat = template as TemperatureControlTemplate
        assertTrue(thermostat.template is ToggleRangeTemplate)
        assertEquals(TemperatureControlTemplate.MODE_UNKNOWN, thermostat.currentMode)
        assertEquals(TemperatureControlTemplate.MODE_UNKNOWN, thermostat.currentActiveMode)
    }

    @Test
    fun `Given no recognized HVAC modes when providing the features then the template is a range`() = runTest {
        val template = templateFor(
            rawState = "foobar",
            hvacModes = listOf("foobar", "baz"),
        )

        assertTrue(template is RangeTemplate)
    }

    @Test
    fun `Given a current mode not in the supported HVAC modes when providing the features then the template is a range`() = runTest {
        val template = templateFor(
            rawState = "cool",
            hvacModes = listOf("off", "heat"),
        )

        assertTrue(template is RangeTemplate)
    }

    @Test
    fun `Given an empty HVAC modes list when providing the features then the template is a range`() = runTest {
        val template = templateFor(
            rawState = "off",
            hvacModes = emptyList(),
        )

        assertTrue(template is RangeTemplate)
    }

    @Test
    fun `Given all HVAC modes are recognized when providing the features then the template is a thermostat`() = runTest {
        val template = templateFor(
            rawState = "heat",
            hvacModes = listOf("heat", "off"),
        )

        assertTrue(template is TemperatureControlTemplate)
        val thermostat = template as TemperatureControlTemplate
        assertTrue(thermostat.template is ToggleRangeTemplate)
        assertEquals(TemperatureControlTemplate.MODE_HEAT, thermostat.currentMode)
        assertEquals(TemperatureControlTemplate.MODE_HEAT, thermostat.currentActiveMode)

        val expectedModes = TemperatureControlTemplate.FLAG_MODE_HEAT or
            TemperatureControlTemplate.FLAG_MODE_OFF

        assertEquals(expectedModes, thermostat.modes)
    }

    @Test
    fun `Given no target temperature support when providing the features then the template is a range`() = runTest {
        val template = templateFor(
            rawState = "heat",
            hvacModes = listOf("heat", "off"),
            supportsTargetTemperature = false,
        )

        assertTrue(template is RangeTemplate)
    }

    @Test
    fun `Given mixed HVAC modes when toggling then unsupported modes are skipped`() = runTest {
        assertToggleMode(
            rawState = "heat",
            hvacModes = listOf("off", "heat", "foobar", "cool"),
            expectedMode = "cool",
        )
    }

    @Test
    fun `Given the last supported HVAC mode when toggling then the first supported mode is selected`() = runTest {
        assertToggleMode(
            rawState = "cool",
            hvacModes = listOf("off", "heat", "cool", "foobar"),
            expectedMode = "off",
        )
    }

    @Test
    fun `Given an unsupported current mode when toggling then the first supported mode is selected`() = runTest {
        assertToggleMode(
            rawState = "foobar",
            hvacModes = listOf("heat", "off", "foobar"),
            expectedMode = "heat",
        )
    }

    @Test
    fun `Given mixed HVAC modes with only one recognized mode when providing the features then the template is a range`() = runTest {
        val template = templateFor(
            rawState = "off",
            hvacModes = listOf("off", "foobar"),
        )

        assertTrue(template is RangeTemplate)
    }

    @Test
    fun `Given one recognized HVAC mode and an unsupported current mode when providing the features then the template is a range`() = runTest {
        val template = templateFor(
            rawState = "foobar",
            hvacModes = listOf("off", "foobar"),
        )

        assertTrue(template is RangeTemplate)
    }

    @Test
    fun `Given a single supported HVAC mode when providing the features then the template is a range`() = runTest {
        val template = templateFor(
            rawState = "heat",
            hvacModes = listOf("heat"),
        )

        assertTrue(template is RangeTemplate)
    }

    @Test
    fun `Given a thermostat with mixed HVAC modes when adjusting the temperature then the target temperature is set`() = runTest {
        val repository = mockk<IntegrationRepository>(relaxUnitFun = true)
        val expectedTemperature = "79.0"

        val thermostat = templateFor(
            rawState = "heat",
            hvacModes = listOf("off", "heat", "cool", "foobar"),
        ) as TemperatureControlTemplate

        val toggleRange = thermostat.template as ToggleRangeTemplate

        val result = ClimateControl.performAction(
            integrationRepository = repository,
            action = FloatAction(toggleRange.range.templateId, expectedTemperature.toFloat()),
            serverId = 1,
        )

        assertTrue(result)
        coVerify(exactly = 1) {
            repository.callAction(
                "climate",
                "set_temperature",
                mapOf(
                    "entity_id" to entityId,
                    "temperature" to expectedTemperature,
                ),
            )
        }
    }

    @Test
    fun `Given duplicate HVAC modes with only one distinct mode when providing the features then the template is a range`() = runTest {
        val template = templateFor(
            rawState = "heat",
            hvacModes = listOf("heat", "heat"),
        )

        assertTrue(template is RangeTemplate)
    }

    @Test
    fun `Given duplicate HVAC modes when toggling then the next distinct mode is selected`() = runTest {
        assertToggleMode(
            rawState = "heat",
            hvacModes = listOf("heat", "heat", "off"),
            expectedMode = "off",
        )
    }

    private suspend fun assertToggleMode(
        rawState: String,
        hvacModes: List<String>,
        expectedMode: String,
    ) {
        val repository = mockk<IntegrationRepository>(relaxUnitFun = true)

        val template = templateFor(rawState, hvacModes)
        assertTrue(template is TemperatureControlTemplate)

        val result = ClimateControl.performAction(
            integrationRepository = repository,
            action = BooleanAction(template.templateId, false),
            serverId = 1,
        )

        assertTrue(result)
        coVerify(exactly = 1) {
            repository.callAction(
                "climate",
                "set_hvac_mode",
                mapOf(
                    "entity_id" to entityId,
                    "hvac_mode" to expectedMode,
                ),
            )
        }
    }

    private suspend fun templateFor(rawState: String, hvacModes: List<String>, supportsTargetTemperature: Boolean = true) = ClimateControl.provideControlFeatures(
        context = ApplicationProvider.getApplicationContext(),
        control = Control.StatefulBuilder(entityId, pendingIntent()),
        item = EntityDisplayWithContext(
            item = EntityDisplayWithoutContext(
                entityId = entityId,
                name = "Hvac",
                icon = Mdi.Bookmark,
                rawState = rawState,
                climateControls = ClimateControls(
                    currentTemperature = 77f,
                    targetTemperature = 72f,
                    targetTemperatureStep = 1f,
                    hvacAction = null,
                    minTemperature = 45f,
                    maxTemperature = 95f,
                    temperatureUnit = "°F",
                    hvacModes = hvacModes,
                    supportsTargetTemperature = supportsTargetTemperature,
                ),
            ),
        ),
        info = HaControlInfo(systemId = "1.$entityId", entityId = entityId, serverId = 1),
    ).build().controlTemplate

    private fun pendingIntent() = PendingIntent.getActivity(
        ApplicationProvider.getApplicationContext(),
        0,
        Intent(),
        PendingIntent.FLAG_IMMUTABLE,
    )
}
