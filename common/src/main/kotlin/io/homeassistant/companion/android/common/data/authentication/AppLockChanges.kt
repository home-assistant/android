package io.homeassistant.companion.android.common.data.authentication

import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update

/** Detect changes before the asynchronous preference and server observers reach a returning window. */
@Singleton
class AppLockChanges @Inject constructor() {
    private data class Revision(val number: Long = 0, val writers: Int = 0)

    private val revision = MutableStateFlow(Revision())

    /** A snapshot is reusable only if no write was in progress when it was taken or since then. */
    val current: Long? get() = revision.value.takeIf { it.writers == 0 }?.number

    /** Wait for concurrent writes before reading the selected server and its preferences. */
    suspend fun awaitStable(): Long = revision.first { it.writers == 0 }.number

    internal suspend fun <T> changing(write: suspend () -> T): T {
        revision.update { it.copy(writers = it.writers + 1) }
        return try {
            write()
        } finally {
            revision.update { Revision(it.number + 1, it.writers - 1) }
        }
    }
}
