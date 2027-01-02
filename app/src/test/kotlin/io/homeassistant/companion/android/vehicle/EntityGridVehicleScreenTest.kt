package io.homeassistant.companion.android.vehicle

import android.content.Context
import androidx.car.app.CarContext
import androidx.car.app.constraints.ConstraintManager
import androidx.car.app.model.GridItem
import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.HiltTestApplication
import io.github.timoptr.mdiicons.Mdi
import io.github.timoptr.mdiicons.generated.ArrowDownBox
import io.github.timoptr.mdiicons.generated.ArrowUpBox
import io.github.timoptr.mdiicons.generated.Garage
import io.github.timoptr.mdiicons.generated.Lock
import io.homeassistant.companion.android.common.R
import io.homeassistant.companion.android.common.data.integration.FriendlyState
import io.homeassistant.companion.android.common.data.integration.display.EntityDisplayWithoutContext
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import org.junit.Test
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class)
class EntityGridVehicleScreenTest {

    private val garage = EntityDisplayWithoutContext("cover.garage", "Garage", Mdi.Garage)

    @Test
    fun `Given a moving cover when the grid is built then its icon and state are visible without a click action`() {
        val opening = garage.copy(icon = Mdi.ArrowUpBox, state = FriendlyState.Literal("Opening"), isExecuting = true)
        val closing = garage.copy(icon = Mdi.ArrowDownBox, state = FriendlyState.Literal("Closing"), isExecuting = true)

        val items = gridItems(opening, closing)

        assertEquals(listOf("Opening", "Closing"), items.map { it.text.toString() })
        items.forEach {
            assertFalse(it.isLoading)
            assertNotNull(it.image)
            assertNull(it.onClickDelegate)
        }
    }

    @Test
    fun `Given a stopped cover and a locking lock when the grid is built then only the cover is clickable`() {
        val lock = EntityDisplayWithoutContext("lock.front", "Front door", Mdi.Lock, isExecuting = true)

        val (coverItem, lockItem) = gridItems(garage, lock)

        assertFalse(coverItem.isLoading)
        assertNotNull(coverItem.image)
        assertNotNull(coverItem.onClickDelegate)
        assertTrue(lockItem.isLoading)
        assertNull(lockItem.image)
        assertNull(lockItem.onClickDelegate)
    }

    private fun gridItems(vararg entities: EntityDisplayWithoutContext): List<GridItem> {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val constraints = mockk<ConstraintManager>()
        every { constraints.getContentLimit(ConstraintManager.CONTENT_LIMIT_TYPE_GRID) } returns entities.size
        val carContext = mockk<CarContext>()
        every { carContext.resources } returns context.resources
        every { carContext.getString(R.string.favorites) } returns "Favorites"
        every { carContext.getCarService(ConstraintManager::class.java) } returns constraints
        val screen = EntityGridVehicleScreen(
            carContext = carContext,
            serverManager = mockk(),
            serverId = MutableStateFlow(1),
            prefsRepository = mockk(),
            integrationRepositoryProvider = { error("Unexpected service call") },
            title = "Devices",
            domains = mutableSetOf(),
            entitiesFlow = emptyFlow(),
            entitiesState = emptyFlow(),
        )

        val grid = screen.getEntityGridItems(entities.toList(), canSwitchServers = false).build()
        return grid.items.map { it as GridItem }
    }
}
