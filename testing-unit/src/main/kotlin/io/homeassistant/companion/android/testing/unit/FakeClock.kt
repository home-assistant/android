package io.homeassistant.companion.android.testing.unit

import kotlin.time.Clock
import kotlin.time.Instant

class FakeClock : Clock {
    var currentInstant: Instant = Clock.System.now()

    override fun now(): Instant {
        return currentInstant
    }
}
