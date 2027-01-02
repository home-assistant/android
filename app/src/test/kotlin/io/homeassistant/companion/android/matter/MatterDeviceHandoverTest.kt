package io.homeassistant.companion.android.matter

import kotlin.time.Duration.Companion.minutes
import kotlin.time.TestTimeSource
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

private const val SERVER_ID = 1

@OptIn(ExperimentalCoroutinesApi::class)
class MatterDeviceHandoverTest {

    private val handover = MatterDeviceHandover()
    private val device = MatterSharedDevice(
        code = "34970112332",
        name = null,
        windowExpiration = TestTimeSource().markNow() + 3.minutes,
    )

    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun `Given an offered device when the frontend answers then the offer returns the answer`(accepted: Boolean) = runTest {
        val result = async { handover.offer(SERVER_ID, device) }
        runCurrent()

        val offer = handover.take(SERVER_ID)
        assertSame(device, offer?.device)
        offer?.answer(accepted)

        assertEquals(accepted, result.await())
    }

    @Test
    fun `Given an offered device when taking it then only its server gets it and only once`() = runTest {
        val result = async { handover.offer(SERVER_ID, device) }
        runCurrent()

        assertNull(handover.take(SERVER_ID + 1))
        assertSame(device, handover.take(SERVER_ID)?.device)
        assertNull(handover.take(SERVER_ID))
        result.cancel()
    }

    @Test
    fun `Given an offered device when nobody answers in time then it is refused and withdrawn`() = runTest {
        val result = async { handover.offer(SERVER_ID, device) }
        advanceUntilIdle()

        assertFalse(result.await())
        assertNull(handover.take(SERVER_ID))
    }
}
