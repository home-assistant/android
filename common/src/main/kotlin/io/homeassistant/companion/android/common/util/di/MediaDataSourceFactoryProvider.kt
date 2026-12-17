package io.homeassistant.companion.android.common.util.di

import androidx.media3.datasource.DataSource
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * Default time a media request can wait for data, including the wait for the response to start.
 *
 * Increased from the default 8 seconds to accommodate streams that may remain idle
 * before sending data. Callers that know a request can stay idle for longer, such as Assist
 * streaming TTS which opens the stream before the conversation agent has answered, can pass a
 * larger timeout instead.
 */
private val DEFAULT_MEDIA_TIMEOUT = 30.seconds

/**
 * Provides a [DataSource.Factory] for media playback.
 *
 * The timeout is part of the factory because the HTTP stacks used for playback configure their
 * network timeouts on the factory itself. It is a suspend function because building the factory
 * can involve asynchronous initialization, such as loading Cronet from Google Play Services.
 */
fun interface MediaDataSourceFactoryProvider {
    /**
     * Creates a [DataSource.Factory] whose requests wait at most [timeout] for data, including
     * the wait for the response to start.
     */
    suspend fun create(timeout: Duration): DataSource.Factory
}

/** Creates a [DataSource.Factory] using the default media timeout when [timeout] is null. */
suspend fun MediaDataSourceFactoryProvider.create(timeout: Duration? = null): DataSource.Factory =
    create(timeout ?: DEFAULT_MEDIA_TIMEOUT)
