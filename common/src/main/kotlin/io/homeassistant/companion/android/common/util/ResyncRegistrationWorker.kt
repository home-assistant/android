package io.homeassistant.companion.android.common.util

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import dagger.hilt.EntryPoint
import dagger.hilt.EntryPoints
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import io.homeassistant.companion.android.common.data.authentication.SessionState
import io.homeassistant.companion.android.common.data.integration.DeviceRegistration
import io.homeassistant.companion.android.common.data.integration.PushWebsocketSupport
import io.homeassistant.companion.android.common.data.servers.ServerManager
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import timber.log.Timber

/**
 * A worker that will resync the device registration with all registered servers.
 * This is used to ensure that the device registration is up to date with the latest app version
 * and push token. It also retrieves the server config and current user to update the local cache.
 *
 * A server that lost its session is still resynced through its webhook, only its current user is
 * left as is.
 */
class ResyncRegistrationWorker(context: Context, params: WorkerParameters) :
    CoroutineWorker(context.applicationContext, params) {

    companion object {

        /**
         * A bug in the AndroidX Hilt compiler that caused a StackOverflow in our codebase
         * tracked in https://github.com/google/dagger/issues/4702 forces us to use an entry point.
         */
        @EntryPoint
        @InstallIn(SingletonComponent::class)
        internal interface ResyncRegistrationWorkerEntryPoint {
            fun serverManager(): ServerManager
            fun appVersion(): AppVersion
            fun pushToken(): MessagingTokenProvider

            @PushWebsocketSupport
            fun pushWebsocketSupport(): Boolean
        }

        fun WorkManager.enqueueResyncRegistration() {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED).build()

            val worker = OneTimeWorkRequestBuilder<ResyncRegistrationWorker>()
                .setConstraints(constraints)
                .build()

            enqueue(worker)
        }
    }

    override suspend fun doWork(): Result {
        return coroutineScope {
            val entryPoints = EntryPoints.get(applicationContext, ResyncRegistrationWorkerEntryPoint::class.java)
            val serverManager = entryPoints.serverManager()

            var result = Result.success()
            serverManager.servers().map {
                launch {
                    try {
                        val sessionState = serverManager.authenticationRepository(it.id).getSessionState()
                        if (sessionState != SessionState.STORED && sessionState != SessionState.LOST) return@launch
                        serverManager.integrationRepository(it.id).apply {
                            updateRegistration(
                                DeviceRegistration(
                                    appVersion = entryPoints.appVersion(),
                                    pushToken = entryPoints.pushToken()(),
                                    pushWebsocket = entryPoints.pushWebsocketSupport(),
                                ),
                            )
                            getConfig() // Update cached data
                        }
                        // The current user comes through the WebSocket, which needs the session
                        if (sessionState == SessionState.STORED) {
                            serverManager.webSocketRepository(it.id)
                                .getCurrentUser() // Update cached data
                        }
                    } catch (e: Exception) {
                        Timber.e(e, "Issue updating Registration")
                        result = Result.failure()
                    }
                }
            }.joinAll()

            result
        }
    }
}
