package io.homeassistant.companion.android.common.util.di

import androidx.media3.datasource.DataSource
import kotlin.time.Duration

/**
 * Provides a [DataSource.Factory] for media playback.
 *
 * The timeout is part of the factory because the HTTP stacks used for playback configure their
 * network timeouts on the factory itself. It is a suspend function because building the factory
 * can involve asynchronous initialization, such as loading Cronet from Google Play Services.
 */
fun interface MediaDataSourceFactoryProvider {
    /**
     * Creates a [DataSource.Factory] whose requests use [timeout] as connection and read timeout.
     */
    suspend fun create(timeout: Duration): DataSource.Factory
}
