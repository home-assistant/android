package io.homeassistant.companion.android.websocket

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.PowerManager
import androidx.annotation.StringRes
import androidx.annotation.VisibleForTesting
import androidx.concurrent.futures.await
import androidx.core.app.NotificationCompat
import androidx.core.content.getSystemService
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import io.homeassistant.companion.android.BuildConfig
import io.homeassistant.companion.android.common.R
import io.homeassistant.companion.android.common.data.servers.ServerManager
import io.homeassistant.companion.android.common.data.servers.webSocketRepositoryOrNull
import io.homeassistant.companion.android.common.data.websocket.WebSocketState
import io.homeassistant.companion.android.common.util.AnySerializer
import io.homeassistant.companion.android.common.util.CHANNEL_WEBSOCKET
import io.homeassistant.companion.android.common.util.CHANNEL_WEBSOCKET_ISSUES
import io.homeassistant.companion.android.common.util.CheckLocalNetworkPermissionUseCase
import io.homeassistant.companion.android.common.util.SdkVersion
import io.homeassistant.companion.android.common.util.kotlinJsonMapper
import io.homeassistant.companion.android.database.settings.SettingsDao
import io.homeassistant.companion.android.database.settings.WebsocketSetting
import io.homeassistant.companion.android.launch.LaunchActivity
import io.homeassistant.companion.android.notifications.MessagingManager
import io.homeassistant.companion.android.settings.SettingsActivity
import io.homeassistant.companion.android.util.hasActiveConnection
import java.util.concurrent.TimeUnit
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import timber.log.Timber

/** Interval between two checks of the connections and of the servers to listen to. */
private val CHECK_INTERVAL = 30.seconds

/** Time given to the connections to be established, or restored, before showing their state. */
private val CONNECTION_SETTLE_DELAY = 5.seconds

/** A running collection of the notifications of a server, with the webhook ID it subscribed with. */
private data class NotificationJob(val job: Job, val webhookId: String?)

class WebsocketManager(appContext: Context, workerParams: WorkerParameters) :
    CoroutineWorker(appContext, workerParams) {

    companion object {
        private const val UNIQUE_WORK_NAME = "WebSocketManager"
        private const val OLD_UNIQUE_WORK_NAME = "WebSockManager"
        private const val SOURCE = "Websocket"
        private const val NOTIFICATION_ID = 65423
        private const val NOTIFICATION_RESTRICTED_ID = 65424
        private val DEFAULT_WEBSOCKET_SETTING = if (BuildConfig.FLAVOR ==
            "full"
        ) {
            WebsocketSetting.NEVER
        } else {
            WebsocketSetting.ALWAYS
        }
        private val ACTION_EXTRA_KEYS = listOf("uri", "behavior", "authenticationRequired")

        /**
         * Returns whether the worker is running, in which case it holds the foreground service
         * that WorkManager shares between all the workers.
         */
        suspend fun isRunning(context: Context): Boolean {
            return WorkManager.getInstance(context)
                .getWorkInfosForUniqueWork(UNIQUE_WORK_NAME)
                .await()
                .any { it.state == WorkInfo.State.RUNNING }
        }

        suspend fun start(context: Context) {
            WorkManager.getInstance(context).startWebsocketManager()
        }

        /**
         * Starts the worker right away, unless it is already running in which case it is kept as is.
         */
        suspend fun WorkManager.startWebsocketManager() {
            val websocketNotifications =
                PeriodicWorkRequestBuilder<WebsocketManager>(15, TimeUnit.MINUTES)
                    .build()

            // Renaming the unique work name created two periodic workers and caused duplicate WebSocket notifications.
            // See: https://github.com/home-assistant/android/issues/6066#issuecomment-3608649429
            // Please don't remove before December 2026 to allow enough time for users to upgrade.
            cancelUniqueWork(OLD_UNIQUE_WORK_NAME)

            val workInfo = getWorkInfosForUniqueWork(UNIQUE_WORK_NAME).await().firstOrNull()

            if (workInfo == null || workInfo.state.isFinished || workInfo.state == WorkInfo.State.ENQUEUED) {
                enqueueUniquePeriodicWork(
                    UNIQUE_WORK_NAME,
                    ExistingPeriodicWorkPolicy.CANCEL_AND_REENQUEUE,
                    websocketNotifications,
                )
            } else {
                enqueueUniquePeriodicWork(
                    UNIQUE_WORK_NAME,
                    ExistingPeriodicWorkPolicy.KEEP,
                    websocketNotifications,
                )
            }
        }
    }

    private val notificationManager = applicationContext.getSystemService<NotificationManager>()!!

    @VisibleForTesting
    val entryPoint = EntryPointAccessors
        .fromApplication(applicationContext, WebsocketManagerEntryPoint::class.java)

    private val serverManager: ServerManager = entryPoint.serverManager()
    private val messagingManager: MessagingManager = entryPoint.messagingManager()
    private val settingsDao: SettingsDao = entryPoint.settingsDao()
    private val checkLocalNetworkPermission: CheckLocalNetworkPermissionUseCase =
        entryPoint.checkLocalNetworkPermission()

    @VisibleForTesting
    internal var dispatcher: CoroutineDispatcher = Dispatchers.IO

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface WebsocketManagerEntryPoint {
        fun serverManager(): ServerManager
        fun messagingManager(): MessagingManager
        fun settingsDao(): SettingsDao
        fun checkLocalNetworkPermission(): CheckLocalNetworkPermissionUseCase
    }

    override suspend fun doWork(): Result = withContext(dispatcher) {
        if (!checkLocalNetworkPermission()) {
            Timber.d("Skipping websocket work: ACCESS_LOCAL_NETWORK permission missing")
            return@withContext Result.success()
        }
        if (!shouldWeRun()) {
            return@withContext Result.success()
        }

        if (!createNotification()) {
            return@withContext Result.success()
        }

        // Start listening for notifications
        Timber.d("Starting to listen to Websocket")
        val jobs = mutableMapOf<Int, NotificationJob>()
        manageServerJobs(jobs, this)

        var notificationTitle = R.string.attempting_connection
        // play ping pong to ensure we have a connection and server changes are handled.
        do {
            delay(CONNECTION_SETTLE_DELAY)
            val newTitle = if (isConnectedToAny(jobs.keys)) {
                R.string.websocket_listening
            } else {
                R.string.websocket_not_connected
            }
            if (newTitle != notificationTitle && updateNotification(newTitle)) {
                notificationTitle = newTitle
            }
            delay(CHECK_INTERVAL - CONNECTION_SETTLE_DELAY)
        } while (isActive && shouldWeRun() && manageServerJobs(jobs, this))

        jobs.forEach { it.value.job.cancel() }
        jobs.clear()

        Timber.d("Done listening to Websocket")

        return@withContext Result.success()
    }

    private suspend fun shouldWeRun(): Boolean = serverManager.servers().any { shouldRunForServer(it.id) }

    private suspend fun shouldRunForServer(serverId: Int): Boolean {
        // This function is frequently called, so should return false early if possible and avoid doing checks for
        // specific settings that might trigger privacy indicators if the setting isn't used.

        val setting = settingsDao.get(serverId)?.websocketSetting ?: DEFAULT_WEBSOCKET_SETTING
        if (setting == WebsocketSetting.NEVER) return false

        if (!applicationContext.hasActiveConnection() || !serverManager.isRegistered()) {
            return false
        }

        if (setting == WebsocketSetting.SCREEN_ON) {
            val displayOff = applicationContext.getSystemService<PowerManager>()?.isInteractive == false
            if (displayOff) return false
        }

        if (setting == WebsocketSetting.HOME_WIFI) {
            val isHome = serverManager.connectionStateProvider(serverId).isInternal(requiresUrl = false)
            if (!isHome) return false
        }

        return true
    }

    private suspend fun manageServerJobs(
        jobs: MutableMap<Int, NotificationJob>,
        coroutineScope: CoroutineScope,
    ): Boolean {
        val servers = serverManager.servers()

        // Clean up, including stopped jobs and jobs subscribed with a webhook ID replaced by a new
        // registration of the device, so they are started again below...
        jobs.filter { (serverId, notificationJob) ->
            val server = servers.firstOrNull { it.id == serverId }
            server == null ||
                !notificationJob.job.isActive ||
                server.connection.webhookId != notificationJob.webhookId ||
                !shouldRunForServer(serverId)
        }
            .forEach { (serverId, notificationJob) ->
                notificationJob.job.cancel()
                jobs.remove(serverId)
            }
        // Keep up existing connections...
        jobs.forEach { (serverId, _) ->
            coroutineScope.launch { serverManager.webSocketRepository(serverId).sendPing() }
        }
        // Start new connections...
        servers.filter { it.id !in jobs.keys && shouldRunForServer(it.id) }
            .forEach {
                jobs[it.id] = NotificationJob(
                    job = coroutineScope.launch { collectNotifications(it.id) },
                    webhookId = it.connection.webhookId,
                )
            }

        return true // for while
    }

    /**
     * Relies on the state of the connections instead of the URL of the servers, since getting the URL might
     * trigger privacy indicators. A server might have been removed since its job started, so it can be missing.
     */
    private suspend fun isConnectedToAny(serverIds: Set<Int>): Boolean = serverIds.any {
        serverManager.webSocketRepositoryOrNull(it)?.getConnectionState() == WebSocketState.Active
    }

    private suspend fun collectNotifications(serverId: Int) {
        serverManager.webSocketRepository(serverId).getNotifications()?.collect {
            if (it.containsKey("hass_confirm_id")) {
                try {
                    serverManager.webSocketRepository(serverId).ackNotification(it["hass_confirm_id"].toString())
                } catch (e: Exception) {
                    Timber.e(e, "Unable to confirm received notification")
                }
            }
            val flattened = mutableMapOf<String, String>()
            flattened.flattenNotification(it)
            serverManager.getServer(serverId)?.let { server ->
                flattened["webhook_id"] = server.connection.webhookId.toString()
            }
            messagingManager.handleMessage(flattened, SOURCE)
        }
    }

    private fun MutableMap<String, String>.flattenNotification(notification: Map<String, Any>) {
        if (notification.containsKey("data")) {
            for ((key, value) in notification["data"] as Map<*, *>) {
                if (key == "actions" && value is List<*>) {
                    value.forEachIndexed { i, action ->
                        if (action is Map<*, *>) {
                            this["action_${i + 1}_key"] = action["action"].toString()
                            this["action_${i + 1}_title"] = action["title"].toString()
                            for (key in ACTION_EXTRA_KEYS) {
                                action[key]?.let { value -> this["action_${i + 1}_$key"] = value.toString() }
                            }
                        }
                    }
                } else if (value is Map<*, *>) {
                    this[key.toString()] = kotlinJsonMapper.encodeToString(AnySerializer, value)
                } else if (value is Iterable<*>) {
                    this[key.toString()] = kotlinJsonMapper.encodeToString(AnySerializer, value.toList())
                } else {
                    this[key.toString()] = value.toString()
                }
            }
        }
        // Message and title are in the root unlike all the others.
        listOf("message", "title").forEach { key ->
            if (notification.containsKey(key)) {
                this[key] = notification[key].toString()
            }
        }
    }

    /**
     * Create a notification to start the service as a foreground service.
     *
     * @return `true` if the foreground service was started
     */
    private suspend fun createNotification(): Boolean {
        if (SdkVersion.isAtLeast(Build.VERSION_CODES.O)) {
            val notificationChannel = NotificationChannel(
                CHANNEL_WEBSOCKET,
                applicationContext.getString(R.string.websocket_setting_name),
                NotificationManager.IMPORTANCE_LOW,
            )
            notificationManager.createNotificationChannel(notificationChannel)
        }

        return try {
            setForeground(createForegroundInfo(R.string.attempting_connection))
            true
        } catch (e: IllegalStateException) {
            if (e is CancellationException) return false

            Timber.e(e, "Unable to setForeground due to restrictions")
            if (SdkVersion.isAtLeast(Build.VERSION_CODES.O)) {
                if (notificationManager.getNotificationChannel(CHANNEL_WEBSOCKET_ISSUES) == null) {
                    val restrictedNotificationChannel = NotificationChannel(
                        CHANNEL_WEBSOCKET_ISSUES,
                        applicationContext.getString(R.string.websocket_notification_issues),
                        NotificationManager.IMPORTANCE_DEFAULT,
                    )
                    notificationManager.createNotificationChannel(restrictedNotificationChannel)
                }
            }
            val restrictedNotification = NotificationCompat.Builder(applicationContext, CHANNEL_WEBSOCKET_ISSUES)
                .setSmallIcon(R.drawable.ic_stat_ic_notification)
                .setContentTitle(applicationContext.getString(R.string.websocket_restricted_title))
                .setContentText(applicationContext.getString(R.string.websocket_restricted_fix))
                .setContentIntent(settingPendingIntent())
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                .setAutoCancel(true)
                .build()
            notificationManager.notify(NOTIFICATION_RESTRICTED_ID, restrictedNotification)
            false
        }
    }

    /**
     * Updates the notification through WorkManager instead of [NotificationManager]. WorkManager keeps its own copy of
     * the notification, and shows it again when another worker sharing the foreground service finishes.
     *
     * @return `true` if the notification was updated
     */
    private suspend fun updateNotification(@StringRes title: Int): Boolean = try {
        setForeground(createForegroundInfo(title))
        true
    } catch (e: CancellationException) {
        throw e
    } catch (e: IllegalStateException) {
        Timber.w(e, "Unable to update the notification")
        false
    }

    private fun createForegroundInfo(@StringRes title: Int): ForegroundInfo {
        val intent = LaunchActivity.newInstance(applicationContext)
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        intent.addFlags(Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
        intent.addFlags(Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS)
        val pendingIntent = PendingIntent.getActivity(
            applicationContext,
            0,
            intent,
            PendingIntent.FLAG_IMMUTABLE,
        )

        val notification = NotificationCompat.Builder(applicationContext, CHANNEL_WEBSOCKET)
            .setSmallIcon(R.drawable.ic_stat_ic_notification)
            .setContentTitle(applicationContext.getString(title))
            .setContentIntent(pendingIntent)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setOngoing(true)
            .setGroup(CHANNEL_WEBSOCKET)
            .addAction(
                io.homeassistant.companion.android.R.drawable.ic_websocket,
                applicationContext.getString(R.string.settings),
                settingPendingIntent(),
            )
            .build()
        val type = if (SdkVersion.isAtLeast(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING
        } else {
            0
        }
        return ForegroundInfo(NOTIFICATION_ID, notification, type)
    }

    private fun settingPendingIntent(): PendingIntent {
        val settingIntent = SettingsActivity.newInstance(applicationContext, SettingsActivity.Deeplink.Websocket)
        settingIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        settingIntent.addFlags(Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
        settingIntent.addFlags(Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS)
        return PendingIntent.getActivity(
            applicationContext,
            0,
            settingIntent,
            PendingIntent.FLAG_IMMUTABLE,
        )
    }
}
