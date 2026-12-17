package io.homeassistant.companion.android.common

import android.content.SharedPreferences
import app.cash.turbine.test
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LocalStorageImplTest {
    private val listenerSlot = slot<SharedPreferences.OnSharedPreferenceChangeListener>()
    private val sharedPreferences: SharedPreferences = mockk(relaxed = true) {
        every { registerOnSharedPreferenceChangeListener(capture(listenerSlot)) } returns Unit
    }
    private val localStorage = LocalStorageImpl { sharedPreferences }

    @Test
    fun `Given observing key when matching key changes then key is emitted`() = runTest {
        localStorage.observeChanges("my_key").test {
            listenerSlot.captured.onSharedPreferenceChanged(sharedPreferences, "my_key")
            assertEquals("my_key", awaitItem())
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `Given observing key when different key changes then nothing is emitted`() = runTest {
        localStorage.observeChanges("my_key").test {
            listenerSlot.captured.onSharedPreferenceChanged(sharedPreferences, "other_key")
            expectNoEvents()
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `Given observing key when cancelled then listener is unregistered`() = runTest {
        localStorage.observeChanges("my_key").test {
            cancelAndIgnoreRemainingEvents()
        }
        verify { sharedPreferences.unregisterOnSharedPreferenceChangeListener(any()) }
    }

    @Test
    fun `Given delayed listener registration when the preference changes then the initial read sees the new value`() = runTest {
        val ready = CompletableDeferred<Unit>()
        val storage = LocalStorageImpl {
            ready.await()
            sharedPreferences
        }
        var selected = 1
        storage.observeChanges("active_server") { selected }.test {
            expectNoEvents()
            selected = 2
            ready.complete(Unit)
            assertEquals(2, awaitItem())
            selected = 3
            listenerSlot.captured.onSharedPreferenceChanged(sharedPreferences, "active_server")
            assertEquals(3, awaitItem())
        }
        verify { sharedPreferences.unregisterOnSharedPreferenceChangeListener(listenerSlot.captured) }
    }

    @Test
    fun `Given observing keys with mapper when subscribing then mapper result is emitted immediately`() = runTest {
        localStorage.observeChanges("my_key") { "mapped_value" }.test {
            assertEquals("mapped_value", awaitItem())
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `Given observing multiple keys when any watched key changes then the changed key is emitted`() = runTest {
        localStorage.observeChanges("first_key", "second_key").test {
            listenerSlot.captured.onSharedPreferenceChanged(sharedPreferences, "first_key")
            assertEquals("first_key", awaitItem())
            listenerSlot.captured.onSharedPreferenceChanged(sharedPreferences, "second_key")
            assertEquals("second_key", awaitItem())
            cancelAndIgnoreRemainingEvents()
        }
    }
}
