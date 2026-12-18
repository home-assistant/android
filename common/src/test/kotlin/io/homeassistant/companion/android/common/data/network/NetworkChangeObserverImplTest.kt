package io.homeassistant.companion.android.common.data.network

import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import app.cash.turbine.test
import app.cash.turbine.turbineScope
import io.mockk.CapturingSlot
import io.mockk.Runs
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

@OptIn(ExperimentalCoroutinesApi::class)
class NetworkChangeObserverImplTest {

    private val connectivityManager: ConnectivityManager = mockk()
    private val network: Network = mockk()
    private val networkCapabilities: NetworkCapabilities = mockk()

    private lateinit var observer: NetworkChangeObserverImpl
    private lateinit var callbackSlot: CapturingSlot<ConnectivityManager.NetworkCallback>

    @BeforeEach
    fun setup() {
        callbackSlot = slot()

        every {
            connectivityManager.registerNetworkCallback(
                any<NetworkRequest>(),
                capture(callbackSlot),
            )
        } just Runs

        every {
            connectivityManager.unregisterNetworkCallback(any<ConnectivityManager.NetworkCallback>())
        } just Runs
    }

    private fun createObserver(testScope: TestScope) {
        observer = NetworkChangeObserverImpl(
            connectivityManager,
            CoroutineScope(UnconfinedTestDispatcher(testScope.testScheduler)),
        )
    }

    @Test
    fun `Given observer when first subscriber collects then registers callback and emits initial value`() = runTest {
        createObserver(this)

        observer.observerNetworkChange.test {
            awaitItem()
            verify { connectivityManager.registerNetworkCallback(any<NetworkRequest>(), any<ConnectivityManager.NetworkCallback>()) }
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `Given observer when all subscribers cancel then unregisters callback`() = runTest {
        createObserver(this)

        observer.observerNetworkChange.test {
            awaitItem()
            cancelAndIgnoreRemainingEvents()
        }

        verify { connectivityManager.unregisterNetworkCallback(callbackSlot.captured) }
    }

    @Test
    fun `Given two subscribers then registers and unregister callbacks are invoked only once`() = runTest {
        createObserver(this)

        turbineScope {
            val subscriber1 = observer.observerNetworkChange.testIn(backgroundScope)
            subscriber1.awaitItem()

            val subscriber2 = observer.observerNetworkChange.testIn(backgroundScope)
            subscriber2.awaitItem()

            verify(exactly = 1) {
                connectivityManager.registerNetworkCallback(any<NetworkRequest>(), any<ConnectivityManager.NetworkCallback>())
            }

            subscriber1.cancelAndIgnoreRemainingEvents()

            verify(exactly = 0) {
                connectivityManager.unregisterNetworkCallback(any<ConnectivityManager.NetworkCallback>())
            }

            subscriber2.cancelAndIgnoreRemainingEvents()
            verify(exactly = 1) {
                connectivityManager.unregisterNetworkCallback(any<ConnectivityManager.NetworkCallback>())
            }
        }
    }

    @Test
    fun `Given active subscription when onAvailable called then emits`() = runTest {
        createObserver(this)

        observer.observerNetworkChange.test {
            awaitItem() // Initial emission
            callbackSlot.captured.onAvailable(network)
            awaitItem()
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `Given active subscription when onLost called then emits`() = runTest {
        createObserver(this)

        observer.observerNetworkChange.test {
            awaitItem() // Initial emission
            callbackSlot.captured.onLost(network)
            awaitItem()
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `Given active subscription when onCapabilitiesChanged called then emits`() = runTest {
        createObserver(this)

        observer.observerNetworkChange.test {
            awaitItem() // Initial emission
            callbackSlot.captured.onCapabilitiesChanged(network, networkCapabilities)
            awaitItem()
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `Given a validated active network when subscribing then emits it`() = runTest {
        createObserver(this)
        givenActiveNetwork(network, handle = WIFI_NETWORK, isValidated = true)

        observer.activeNetworkChange.test {
            assertEquals(ActiveNetwork(handle = WIFI_NETWORK, isValidated = true), awaitItem())
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `Given no active network when subscribing then emits a network without handle`() = runTest {
        createObserver(this)
        every { connectivityManager.activeNetwork } returns null

        observer.activeNetworkChange.test {
            assertEquals(ActiveNetwork(handle = null, isValidated = false), awaitItem())
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `Given active network when the device switches to another network then emits the new one`() = runTest {
        createObserver(this)
        givenActiveNetwork(network, handle = WIFI_NETWORK, isValidated = true)

        observer.activeNetworkChange.test {
            assertEquals(ActiveNetwork(handle = WIFI_NETWORK, isValidated = true), awaitItem())

            val mobileNetwork: Network = mockk()
            givenActiveNetwork(mobileNetwork, handle = MOBILE_NETWORK, isValidated = false)
            callbackSlot.captured.onLost(network)
            assertEquals(ActiveNetwork(handle = MOBILE_NETWORK, isValidated = false), awaitItem())

            givenActiveNetwork(mobileNetwork, handle = MOBILE_NETWORK, isValidated = true)
            callbackSlot.captured.onCapabilitiesChanged(mobileNetwork, networkCapabilities)
            assertEquals(ActiveNetwork(handle = MOBILE_NETWORK, isValidated = true), awaitItem())
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `Given active network when a callback fires without any change then does not emit again`() = runTest {
        createObserver(this)
        givenActiveNetwork(network, handle = WIFI_NETWORK, isValidated = true)

        observer.activeNetworkChange.test {
            awaitItem()
            callbackSlot.captured.onCapabilitiesChanged(network, networkCapabilities)
            expectNoEvents()
            cancelAndIgnoreRemainingEvents()
        }
    }

    private fun givenActiveNetwork(network: Network, handle: Long, isValidated: Boolean) {
        val capabilities: NetworkCapabilities = mockk {
            every { hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) } returns isValidated
        }
        every { network.networkHandle } returns handle
        every { connectivityManager.activeNetwork } returns network
        every { connectivityManager.getNetworkCapabilities(network) } returns capabilities
    }
}

private const val WIFI_NETWORK = 100L
private const val MOBILE_NETWORK = 101L
