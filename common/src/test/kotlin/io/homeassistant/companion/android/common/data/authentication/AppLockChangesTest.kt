package io.homeassistant.companion.android.common.data.authentication

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertNull

class AppLockChangesTest {

    @Test
    fun `Given two writers when one fails then readers wait for both revisions`() = runTest {
        val changes = AppLockChanges()
        val initial = checkNotNull(changes.current)
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val writer = launch {
            changes.changing {
                started.complete(Unit)
                release.await()
            }
        }
        started.await()
        val failure = IllegalStateException("Failed write")
        assertSame(failure, runCatching { changes.changing { throw failure } }.exceptionOrNull())
        assertNull(changes.current)
        val reader = async { changes.awaitStable() }
        testScheduler.runCurrent()
        assertFalse(reader.isCompleted)

        release.complete(Unit)
        writer.join()
        assertEquals(initial + 2, reader.await())
        assertEquals(initial + 2, changes.current)
    }
}
