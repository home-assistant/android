package io.homeassistant.companion.android.matter

import io.homeassistant.companion.android.common.data.websocket.impl.entities.MatterCommissionResponse
import io.homeassistant.companion.android.frontend.navigation.FrontendTarget
import io.homeassistant.companion.android.matter.MatterCommissioningViewModel.CommissioningFlowStep
import io.homeassistant.companion.android.testing.unit.MainDispatcherJUnit5Extension
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith

private const val PAIRING_CODE = "34970112332"

@OptIn(ExperimentalCoroutinesApi::class)
@ExtendWith(MainDispatcherJUnit5Extension::class)
class MatterCommissioningViewModelTest {

    private val matterManager: MatterManager = mockk()

    private val viewModel = MatterCommissioningViewModel(
        matterManager = matterManager,
        threadManager = mockk(),
        serverManager = mockk(),
        serverChooserItemsUseCase = mockk(),
        application = mockk(),
    )

    @Test
    fun `Given nothing commissioned When continuing Then the default dashboard opens`() {
        assertEquals(FrontendTarget.Default, viewModel.continueTarget)
    }

    @Test
    fun `Given the server returns the device When commissioned Then continuing opens the device page`() = runTest {
        coEvery { matterManager.commissionDevice(PAIRING_CODE, any()) } returns
            MatterCommissionResponse(success = true, deviceId = "abc123")

        viewModel.commissionDeviceWithCode(PAIRING_CODE)
        advanceUntilIdle()

        assertEquals(CommissioningFlowStep.Success(deviceId = "abc123"), viewModel.step)
        assertEquals(FrontendTarget.Path("/config/devices/device/abc123"), viewModel.continueTarget)
    }

    @Test
    fun `Given the server does not return the device When commissioned Then continuing opens the default dashboard`() = runTest {
        coEvery { matterManager.commissionDevice(PAIRING_CODE, any()) } returns MatterCommissionResponse(success = true)

        viewModel.commissionDeviceWithCode(PAIRING_CODE)
        advanceUntilIdle()

        assertEquals(CommissioningFlowStep.Success(), viewModel.step)
        assertEquals(FrontendTarget.Default, viewModel.continueTarget)
    }

    @Test
    fun `Given commissioning fails When continuing Then the default dashboard opens`() = runTest {
        coEvery { matterManager.commissionDevice(PAIRING_CODE, any()) } returns
            MatterCommissionResponse(success = false, errorCode = 9)

        viewModel.commissionDeviceWithCode(PAIRING_CODE)
        advanceUntilIdle()

        assertEquals(9, assertInstanceOf(CommissioningFlowStep.Failure::class.java, viewModel.step).errorCode)
        assertEquals(FrontendTarget.Default, viewModel.continueTarget)
    }
}
