package io.homeassistant.companion.android.matter

import app.cash.turbine.test
import io.homeassistant.companion.android.common.data.HomeAssistantVersion
import io.homeassistant.companion.android.common.data.servers.ServerManager
import io.homeassistant.companion.android.database.server.Server
import io.homeassistant.companion.android.matter.MatterCommissioningViewModel.CommissioningFlowStep
import io.homeassistant.companion.android.matter.MatterCommissioningViewModel.HandoverEvent
import io.homeassistant.companion.android.testing.unit.MainDispatcherJUnit5Extension
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlin.time.Duration.Companion.minutes
import kotlin.time.TestTimeSource
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith

private const val SERVER_ID = 1

@OptIn(ExperimentalCoroutinesApi::class)
@ExtendWith(MainDispatcherJUnit5Extension::class)
class MatterCommissioningViewModelTest {

    private val matterManager: MatterManager = mockk()
    private val serverManager: ServerManager = mockk()
    private val handover = MatterDeviceHandover()
    private val device = MatterSharedDevice(
        code = "34970112332",
        name = null,
        windowExpiration = TestTimeSource().markNow() + 3.minutes,
    )

    private val viewModel = MatterCommissioningViewModel(
        matterManager = matterManager,
        threadManager = mockk(),
        serverManager = serverManager,
        serverChooserItemsUseCase = mockk(),
        matterDeviceHandover = handover,
        application = mockk(),
    )

    private fun givenServer(version: HomeAssistantVersion, supportsMatter: Boolean = true) {
        val server: Server = mockk {
            every { id } returns SERVER_ID
            every { this@mockk.version } returns version
        }
        coEvery { serverManager.isRegistered() } returns true
        coEvery { serverManager.servers() } returns listOf(server)
        coEvery { serverManager.getServer(any<Int>()) } returns server
        coEvery { matterManager.coreSupportsCommissioning(SERVER_ID) } returns supportsMatter
    }

    @Test
    fun `Given a server which can take over when a device is shared then the frontend gets it`() = runTest {
        givenServer(HomeAssistantVersion(2027, 1, 0))

        viewModel.handoverEvents.test {
            viewModel.checkSetup(isNewDevice = false, device = device)
            assertEquals(HandoverEvent.OPEN_FRONTEND, awaitItem())
            runCurrent()
            assertEquals(CommissioningFlowStep.OpeningFrontend, viewModel.step)

            val offer = handover.take(SERVER_ID)
            assertSame(device, offer?.device)
            offer?.answer(accepted = true)
            assertEquals(HandoverEvent.FINISH, awaitItem())
        }
    }

    @Test
    fun `Given the frontend refuses when a device is shared then it is confirmed here`() = runTest {
        givenServer(HomeAssistantVersion(2027, 1, 0))

        viewModel.handoverEvents.test {
            viewModel.checkSetup(isNewDevice = false, device = device)
            assertEquals(HandoverEvent.OPEN_FRONTEND, awaitItem())
            runCurrent()

            handover.take(SERVER_ID)?.answer(accepted = false)
            assertEquals(HandoverEvent.RETURN, awaitItem())
            assertEquals(CommissioningFlowStep.Confirmation, viewModel.step)
        }
    }

    @Test
    fun `Given an older server when a device is shared then it is confirmed here`() = runTest {
        givenServer(HomeAssistantVersion(2026, 12, 4))

        viewModel.handoverEvents.test {
            viewModel.checkSetup(isNewDevice = false, device = device)
            advanceUntilIdle()

            assertEquals(CommissioningFlowStep.Confirmation, viewModel.step)
            assertNull(handover.take(SERVER_ID))
            expectNoEvents()
        }
    }

    @Test
    fun `Given a server without Matter when a device is shared then it is not supported`() = runTest {
        givenServer(HomeAssistantVersion(2027, 1, 0), supportsMatter = false)

        viewModel.checkSetup(isNewDevice = false, device = device)
        advanceUntilIdle()

        assertEquals(CommissioningFlowStep.NotSupported, viewModel.step)
    }
}
