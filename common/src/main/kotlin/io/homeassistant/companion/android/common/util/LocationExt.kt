package io.homeassistant.companion.android.common.util

import android.location.Location
import kotlin.time.Instant

fun Location.instant(): Instant {
    return Instant.fromEpochMilliseconds(time)
}
