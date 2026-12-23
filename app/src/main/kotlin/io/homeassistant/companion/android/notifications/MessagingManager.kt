package io.homeassistant.companion.android.notifications

import android.Manifest
import android.app.ActivityManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.bluetooth.BluetoothManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.drawable.Icon
import android.media.AudioManager
import android.media.MediaMetadataRetriever
import android.media.RingtoneManager
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.util.TypedValue
import android.view.KeyEvent
import android.widget.RemoteViews
import android.widget.Toast
import androidx.annotation.ColorInt
import androidx.annotation.ColorRes
import androidx.annotation.RequiresApi
import androidx.car.app.notification.CarAppExtender
import androidx.car.app.notification.CarNotificationManager
import androidx.car.app.notification.CarPendingIntent
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.RemoteInput
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.content.getSystemService
import androidx.core.content.withStyledAttributes
import androidx.core.graphics.createBitmap
import androidx.core.graphics.drawable.IconCompat
import androidx.core.graphics.scale
import androidx.core.net.toUri
import androidx.core.text.isDigitsOnly
import coil3.imageLoader
import coil3.network.NetworkHeaders
import coil3.network.httpHeaders
import coil3.request.CachePolicy
import coil3.request.ErrorResult
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.size.Size
import coil3.toBitmap
import com.google.android.material.color.DynamicColors
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.timoptr.mdiicons.Mdi
import io.github.timoptr.mdiicons.toBitmap
import io.homeassistant.companion.android.BuildConfig
import io.homeassistant.companion.android.R
import io.homeassistant.companion.android.authenticator.Authenticator
import io.homeassistant.companion.android.common.R as commonR
import io.homeassistant.companion.android.common.data.prefs.PrefsRepository
import io.homeassistant.companion.android.common.data.servers.ServerManager
import io.homeassistant.companion.android.common.data.servers.UrlState
import io.homeassistant.companion.android.common.modes.HomeAssistantModeManager
import io.homeassistant.companion.android.common.notifications.DeviceCommandData
import io.homeassistant.companion.android.common.notifications.NotificationData
import io.homeassistant.companion.android.common.notifications.clearNotification
import io.homeassistant.companion.android.common.notifications.commandBeaconMonitor
import io.homeassistant.companion.android.common.notifications.commandBleTransmitter
import io.homeassistant.companion.android.common.notifications.createChannelID
import io.homeassistant.companion.android.common.notifications.getGroupNotificationBuilder
import io.homeassistant.companion.android.common.notifications.handleChannel
import io.homeassistant.companion.android.common.notifications.handleColor
import io.homeassistant.companion.android.common.notifications.handleDeleteIntent
import io.homeassistant.companion.android.common.notifications.handleSmallIcon
import io.homeassistant.companion.android.common.notifications.handleText
import io.homeassistant.companion.android.common.notifications.parseColor
import io.homeassistant.companion.android.common.notifications.parseVibrationPattern
import io.homeassistant.companion.android.common.notifications.prepareText
import io.homeassistant.companion.android.common.sensors.BluetoothSensorManager
import io.homeassistant.companion.android.common.sensors.SensorRepository
import io.homeassistant.companion.android.common.util.FailFast
import io.homeassistant.companion.android.common.util.SdkVersion
import io.homeassistant.companion.android.common.util.cancelGroupIfNeeded
import io.homeassistant.companion.android.common.util.createSystemAppSettingsIntent
import io.homeassistant.companion.android.common.util.di.SuspendProvider
import io.homeassistant.companion.android.common.util.fromHaName
import io.homeassistant.companion.android.common.util.getActiveNotificationGroup
import io.homeassistant.companion.android.common.util.getIntOrNull
import io.homeassistant.companion.android.common.util.getStringOrNull
import io.homeassistant.companion.android.common.util.isAutomotive
import io.homeassistant.companion.android.common.util.jsonArrayOrNull
import io.homeassistant.companion.android.common.util.jsonObjectOrNull
import io.homeassistant.companion.android.common.util.kotlinJsonMapper
import io.homeassistant.companion.android.common.util.parseExternalIntentUri
import io.homeassistant.companion.android.common.util.toJsonObject
import io.homeassistant.companion.android.common.util.tts.TextToSpeechClient
import io.homeassistant.companion.android.common.util.tts.TextToSpeechData
import io.homeassistant.companion.android.database.notification.NotificationDao
import io.homeassistant.companion.android.database.notification.NotificationItem
import io.homeassistant.companion.android.database.settings.SettingsDao
import io.homeassistant.companion.android.database.settings.WebsocketSetting
import io.homeassistant.companion.android.frontend.navigation.FrontendTarget
import io.homeassistant.companion.android.launch.intentLaunchWithNavigateTo
import io.homeassistant.companion.android.sensors.LocationSensorManager
import io.homeassistant.companion.android.sensors.LocationSensorManager.Companion.setHighAccuracyModeIntervalSetting
import io.homeassistant.companion.android.sensors.LocationSensorManager.Companion.setHighAccuracyModeSetting
import io.homeassistant.companion.android.sensors.LocationSensorReceiver
import io.homeassistant.companion.android.sensors.NotificationSensorManager
import io.homeassistant.companion.android.sensors.SensorReceiver
import io.homeassistant.companion.android.settings.SettingsActivity
import io.homeassistant.companion.android.settings.assist.AssistConfigManager
import io.homeassistant.companion.android.settings.assist.DefaultAssistantManager
import io.homeassistant.companion.android.util.FlashlightHelper
import io.homeassistant.companion.android.util.PermissionRequestMediator
import io.homeassistant.companion.android.util.UrlUtil
import io.homeassistant.companion.android.util.fileProviderAuthority
import io.homeassistant.companion.android.util.sensitive
import io.homeassistant.companion.android.vehicle.HaCarAppService
import io.homeassistant.companion.android.websocket.WebsocketManager
import java.io.File
import java.io.IOException
import java.net.URL
import java.net.URLDecoder
import javax.inject.Inject
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonElement
import okhttp3.OkHttpClient
import okhttp3.Request
import okio.sink
import timber.log.Timber

// The `command_dnd` values for the Home Assistant mode, see HomeAssistantModeManager
private const val DND_MODE_ON = "mode_on"
private const val DND_MODE_OFF = "mode_off"
private val DND_MODE_COMMANDS = listOf(DND_MODE_ON, DND_MODE_OFF)
private val modeCommandMutex = Mutex()

/**
 * Turns the Home Assistant mode on for [DND_MODE_ON] and off for [DND_MODE_OFF].
 * Logs when the mode did not change, for example because the user did not add it. Unlike the other `command_dnd`
 * values, this never asks for a missing Do Not Disturb access: the user opts in to the mode with its setting in the
 * app, which asks for the access, and a command sent to several devices must not bother the ones that did not.
 */
private suspend fun applyHomeAssistantModeCommand(
    command: String?,
    homeAssistantModeManager: HomeAssistantModeManager,
) {
    val result = homeAssistantModeManager.setActive(command == DND_MODE_ON)
    when (result) {
        HomeAssistantModeManager.ChangeResult.Applied -> Unit
        // Expected where the user did not add the mode, or turned it off in Android
        HomeAssistantModeManager.ChangeResult.NotAdded,
        HomeAssistantModeManager.ChangeResult.NoAccess,
        HomeAssistantModeManager.ChangeResult.DisabledInAndroid,
        -> Timber.d("The Home Assistant mode did not change for $command: $result")
        HomeAssistantModeManager.ChangeResult.NotApplied,
        HomeAssistantModeManager.ChangeResult.Failed,
        -> Timber.w("The Home Assistant mode did not change for $command: $result")
    }
}

class MessagingManager @Inject constructor(
    @ApplicationContext val context: Context,
    private val okHttpClientProvider: SuspendProvider<OkHttpClient>,
    private val serverManager: ServerManager,
    private val prefsRepository: PrefsRepository,
    private val notificationDao: NotificationDao,
    private val sensorRepository: SensorRepository,
    private val settingsDao: SettingsDao,
    private val textToSpeechClient: TextToSpeechClient,
    private val flashlightHelper: FlashlightHelper,
    private val permissionRequestMediator: PermissionRequestMediator,
    private val assistConfigManager: AssistConfigManager,
    private val defaultAssistantManager: DefaultAssistantManager,
    private val bluetoothSensorManager: BluetoothSensorManager,
    private val homeAssistantModeManager: HomeAssistantModeManager,
    private val clock: Clock,
) {
    companion object {
        private const val APP_PREFIX = "app://"
        private const val DEEP_LINK_PREFIX = "deep-link://"
        private const val INTENT_PREFIX = "intent:"
        private const val MARKET_PREFIX = "https://play.google.com/store/apps/details?id="
        private const val SETTINGS_PREFIX = "settings://"
        private const val NOTIFICATION_HISTORY = "notification_history"
        private const val NO_ACTION = "noAction"

        private const val SUBJECT = "subject"
        private const val TIMEOUT = "timeout"
        private const val IMAGE_URL = "image"
        private const val ICON_URL = "icon_url"
        private const val VIDEO_URL = "video"
        private const val VISIBILITY = "visibility"
        private const val PERSISTENT = "persistent"
        private const val CHRONOMETER = "chronometer"
        private const val WHEN = "when"
        private const val WHEN_RELATIVE = "when_relative"
        private const val PROGRESS = "progress"
        private const val PROGRESS_MAX = "progress_max"
        private const val PROGRESS_INDETERMINATE = "progress_indeterminate"
        private const val PROGRESS_SEGMENTS = "progress_segments"
        private const val PROGRESS_SEGMENTS_LENGTH = "length"
        private const val PROGRESS_SEGMENTS_COLOR = "color"
        private const val PROGRESS_POINTS = "progress_points"
        private const val PROGRESS_POINTS_POSITION = "position"
        private const val PROGRESS_POINTS_COLOR = "color"
        private const val PROGRESS_TRACKER_ICON = "progress_tracker_icon"
        private const val PROGRESS_TRACKER_COLOR = "progress_tracker_color"
        private const val PROGRESS_START_ICON = "progress_start_icon"
        private const val PROGRESS_START_COLOR = "progress_start_color"
        private const val PROGRESS_END_ICON = "progress_end_icon"
        private const val PROGRESS_END_COLOR = "progress_end_color"
        private const val LIVE_UPDATE = "live_update"
        private const val CRITICAL_TEXT = "critical_text"
        private const val CAR_UI = "car_ui"
        const val KEY_TEXT_REPLY = "key_text_reply"
        private const val INTENT_CLASS_NAME = "intent_class_name"
        private const val URI = "URI"
        private const val REPLY = "REPLY"
        private const val TEXT_INPUT = "textinput"
        private const val HIGH_ACCURACY_UPDATE_INTERVAL = "high_accuracy_update_interval"
        private const val PACKAGE_NAME = "package_name"
        private const val CONFIRMATION = "confirmation"

        // special intent constants
        private const val INTENT_PACKAGE_NAME = "intent_package_name"
        private const val INTENT_ACTION = "intent_action"
        private const val INTENT_EXTRAS = "intent_extras"
        private const val INTENT_URI = "intent_uri"
        private const val INTENT_TYPE = "intent_type"

        // special action constants
        private const val REQUEST_LOCATION_UPDATE = "request_location_update"
        private const val REMOVE_CHANNEL = "remove_channel"
        private const val COMMAND_DND = "command_dnd"
        private const val COMMAND_RINGER_MODE = "command_ringer_mode"
        private const val COMMAND_BROADCAST_INTENT = "command_broadcast_intent"
        private const val COMMAND_VOLUME_LEVEL = "command_volume_level"
        private const val COMMAND_BLUETOOTH = "command_bluetooth"
        private const val COMMAND_SCREEN_ON = "command_screen_on"
        private const val COMMAND_MEDIA = "command_media"
        private const val COMMAND_HIGH_ACCURACY_MODE = "command_high_accuracy_mode"
        private const val COMMAND_ACTIVITY = "command_activity"
        private const val COMMAND_WEBVIEW = "command_webview"
        private const val COMMAND_KEEP_SCREEN_ON = "keep_screen_on"
        private const val COMMAND_LAUNCH_APP = "command_launch_app"
        private const val COMMAND_APP_LOCK = "command_app_lock"
        private const val COMMAND_PERSISTENT_CONNECTION = "command_persistent_connection"
        private const val COMMAND_AUTO_SCREEN_BRIGHTNESS = "command_auto_screen_brightness"
        private const val COMMAND_SCREEN_BRIGHTNESS_LEVEL = "command_screen_brightness_level"
        private const val COMMAND_SCREEN_OFF_TIMEOUT = "command_screen_off_timeout"
        private const val COMMAND_FLASHLIGHT = "command_flashlight"

        private const val COMMAND_WAKE_WORD_DETECTION = "command_wake_word_detection"

        // DND commands
        private const val DND_PRIORITY_ONLY = "priority_only"
        private const val DND_ALARMS_ONLY = "alarms_only"
        private const val DND_ALL = "off"
        private const val DND_NONE = "total_silence"

        // Ringer mode commands
        private const val RM_NORMAL = "normal"
        private const val RM_SILENT = "silent"
        private const val RM_VIBRATE = "vibrate"

        // Media Commands
        private const val MEDIA_FAST_FORWARD = "fast_forward"
        private const val MEDIA_NEXT = "next"
        private const val MEDIA_PAUSE = "pause"
        private const val MEDIA_PLAY = "play"
        private const val MEDIA_PLAY_PAUSE = "play_pause"
        private const val MEDIA_PREVIOUS = "previous"
        private const val MEDIA_REWIND = "rewind"
        private const val MEDIA_STOP = "stop"
        private const val MEDIA_PACKAGE_NAME = "media_package_name"
        private const val MEDIA_COMMAND = "media_command"

        // App-lock command parameters:
        private const val APP_LOCK_ENABLED = "app_lock_enabled"
        private const val APP_LOCK_TIMEOUT = "app_lock_timeout"
        private const val HOME_BYPASS_ENABLED = "home_bypass_enabled"

        // High accuracy commands
        const val HIGH_ACCURACY_SET_UPDATE_INTERVAL = "high_accuracy_set_update_interval"
        const val FORCE_ON = "force_on"
        const val FORCE_OFF = "force_off"

        // Command groups
        private val DEVICE_COMMANDS = listOf(
            COMMAND_DND,
            COMMAND_RINGER_MODE,
            COMMAND_BROADCAST_INTENT,
            COMMAND_VOLUME_LEVEL,
            COMMAND_BLUETOOTH,
            DeviceCommandData.COMMAND_BLE_TRANSMITTER,
            DeviceCommandData.COMMAND_BEACON_MONITOR,
            COMMAND_HIGH_ACCURACY_MODE,
            COMMAND_ACTIVITY,
            COMMAND_WEBVIEW,
            COMMAND_SCREEN_ON,
            COMMAND_MEDIA,
            DeviceCommandData.COMMAND_UPDATE_SENSORS,
            COMMAND_LAUNCH_APP,
            COMMAND_APP_LOCK,
            COMMAND_PERSISTENT_CONNECTION,
            COMMAND_AUTO_SCREEN_BRIGHTNESS,
            COMMAND_SCREEN_BRIGHTNESS_LEVEL,
            COMMAND_SCREEN_OFF_TIMEOUT,
            COMMAND_FLASHLIGHT,
            COMMAND_WAKE_WORD_DETECTION,
        )
        private val DND_COMMANDS = listOf(DND_ALARMS_ONLY, DND_ALL, DND_NONE, DND_PRIORITY_ONLY) + DND_MODE_COMMANDS
        private val RM_COMMANDS = listOf(RM_NORMAL, RM_SILENT, RM_VIBRATE)
        private val CHANNEL_VOLUME_STREAM = listOf(
            NotificationData.ALARM_STREAM,
            NotificationData.MUSIC_STREAM,
            NotificationData.NOTIFICATION_STREAM,
            NotificationData.RING_STREAM,
            NotificationData.CALL_STREAM,
            NotificationData.SYSTEM_STREAM,
            NotificationData.DTMF_STREAM,
            NotificationData.ASSISTANT_STREAM,
        )
        private val FORCE_COMMANDS = listOf(FORCE_OFF, FORCE_ON)
        private val MEDIA_COMMANDS = listOf(
            MEDIA_FAST_FORWARD,
            MEDIA_NEXT,
            MEDIA_PAUSE,
            MEDIA_PLAY,
            MEDIA_PLAY_PAUSE,
            MEDIA_PREVIOUS,
            MEDIA_REWIND,
            MEDIA_STOP,
        )

        // Video Values
        private const val VIDEO_START_MICROSECONDS = 100000L
        private const val VIDEO_INCREMENT_MICROSECONDS = 750000L
        private const val VIDEO_GUESS_MILLISECONDS = 7000L

        // Values for a notification that has been replied to
        const val SOURCE_REPLY = "REPLY_"
        const val SOURCE_REPLY_HISTORY = "reply_history_"

        // Values for temporarily added keys
        private const val THIS_SERVER_ID = "server_id"

        private const val HEADER_AUTHORIZATION = "Authorization"
        private const val MIME_TYPE_GIF = "image/gif"
        private const val ANIMATED_IMAGE_FOLDER = "animated_notification_image"
        private val ANIMATED_IMAGE_MAX_AGE = 2.days
        private const val MAX_NOTIFICATION_IMAGE_SIZE_PX = 1024

        // Values for progress style notifications
        private const val PROGRESS_ICON_SIZE_DP = 20 // Taken from "Progress-centric notifications" in Android docs
        private const val PROGRESS_ICON_PADDING_DP = 3 // Ensures that a square fits inside the circular background
    }

    private val mainScope: CoroutineScope = CoroutineScope(Dispatchers.Main + Job())

    // Preserve arrival order across suspending history writes and trust checks.
    private fun launchMessage(isModeCommand: Boolean, handle: suspend CoroutineScope.() -> Unit) {
        mainScope.launch {
            if (isModeCommand) {
                modeCommandMutex.withLock { handle() }
            } else {
                handle()
            }
        }
    }

    private suspend fun confirmReceipt(serverId: Int, data: Map<String, String>) {
        try {
            serverManager.integrationRepository(serverId).fireEvent("mobile_app_notification_received", data)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.e(e, "Unable to send notification received event")
        }
    }

    /** Record an incoming notification and dispatch its command or display it to the user. */
    fun handleMessage(notificationData: Map<String, String>, source: String) {
        val isModeCommand = notificationData[NotificationData.MESSAGE] == COMMAND_DND &&
            notificationData[NotificationData.COMMAND] in DND_MODE_COMMANDS
        launchMessage(isModeCommand) {
            var now = System.currentTimeMillis()
            var jsonData = notificationData
            val notificationId: Long

            if (source.startsWith(SOURCE_REPLY)) {
                notificationId = source.substringAfter(SOURCE_REPLY).toLong()
                notificationDao.get(notificationId.toInt())?.let {
                    val dbData: Map<String, String> = kotlinJsonMapper.decodeFromString(it.data)

                    now = it.received // Allow for updating the existing notification without a tag
                    jsonData = jsonData + dbData // Add the notificationData, this contains the reply text
                } ?: return@launchMessage
            } else {
                val jsonObject = jsonData.toJsonObject()
                val receivedServerId = jsonData[NotificationData.WEBHOOK_ID]?.let {
                    serverManager.getServer(webhookId = it)?.id
                }
                val notificationRow =
                    NotificationItem(
                        0,
                        now,
                        jsonData[NotificationData.MESSAGE].toString(),
                        jsonObject.toString(),
                        source,
                        receivedServerId,
                    )
                notificationId = notificationDao.add(notificationRow)
            }

            val webhookServerId = jsonData[NotificationData.WEBHOOK_ID]?.let { webhookId ->
                val serverForWebhook = serverManager.getServer(webhookId = webhookId)
                if (serverForWebhook == null) {
                    Timber.w(
                        "Received notification with webhook ID ${
                            sensitive(
                                webhookId,
                            )
                        } but no matching server, ignoring",
                    )
                    return@launchMessage
                }

                serverForWebhook.id
            } ?: ServerManager.SERVER_ID_ACTIVE

            val confirm = !source.startsWith(SOURCE_REPLY) && notificationData[CONFIRMATION].toBoolean()
            // Other notifications still wait for confirmation before checking that the server is available.
            if (confirm && !isModeCommand) confirmReceipt(webhookServerId, notificationData)

            val sender = serverManager.getServer(webhookServerId)
            if (sender == null) {
                Timber.w("Received notification but no server available, ignoring")
                return@launchMessage
            }

            if (confirm && isModeCommand) {
                // Keep the receipt tied to this sender without holding up the next mode change.
                launch { confirmReceipt(sender.id, notificationData) }
            }

            val serverId = if (isModeCommand) sender.id else webhookServerId
            jsonData = jsonData + (THIS_SERVER_ID to serverId.toString())

            val allowCommands = serverManager.integrationRepository(serverId).isTrusted()
            when {
                jsonData[NotificationData.MESSAGE] == REQUEST_LOCATION_UPDATE && allowCommands -> {
                    Timber.d("Request location update")
                    requestAccurateLocationUpdate()
                }

                jsonData[NotificationData.MESSAGE] == NotificationData.CLEAR_NOTIFICATION &&
                    !jsonData["tag"].isNullOrBlank() -> {
                    clearNotification(context, jsonData["tag"]!!)
                }

                jsonData[NotificationData.MESSAGE] == REMOVE_CHANNEL &&
                    !jsonData[NotificationData.CHANNEL].isNullOrBlank() &&
                    allowCommands -> {
                    Timber.d("Removing Notification channel ${jsonData[NotificationData.CHANNEL]}")
                    removeNotificationChannel(jsonData[NotificationData.CHANNEL]!!)
                }

                jsonData[NotificationData.MESSAGE] == TextToSpeechData.TTS && allowCommands -> {
                    textToSpeechClient.speakText(jsonData)
                }

                jsonData[NotificationData.MESSAGE] == TextToSpeechData.COMMAND_STOP_TTS -> textToSpeechClient.stopTTS()
                jsonData[NotificationData.MESSAGE] in DEVICE_COMMANDS && allowCommands -> {
                    Timber.d("Processing device command")
                    when (jsonData[NotificationData.MESSAGE]) {
                        COMMAND_DND -> {
                            val command = jsonData[NotificationData.COMMAND]
                            when {
                                // Not a notification on the devices without the mode, when sent to several devices
                                command in DND_MODE_COMMANDS && !homeAssistantModeManager.isSupported() -> Timber.i(
                                    "Ignoring $command, this device does not support the Home Assistant mode",
                                )
                                command in DND_COMMANDS -> handleDeviceCommands(jsonData)
                                else -> {
                                    Timber.d("Invalid DND command received, posting notification to device")
                                    sendNotification(jsonData)
                                }
                            }
                        }

                        COMMAND_RINGER_MODE -> {
                            if (jsonData[NotificationData.COMMAND] in RM_COMMANDS) {
                                handleDeviceCommands(jsonData)
                            } else {
                                Timber.d(
                                    "Invalid ringer mode command received, posting notification to device",
                                )
                                sendNotification(jsonData)
                            }
                        }

                        COMMAND_BROADCAST_INTENT -> {
                            if (!jsonData[INTENT_ACTION].isNullOrEmpty() &&
                                !jsonData[INTENT_PACKAGE_NAME].isNullOrEmpty()
                            ) {
                                handleDeviceCommands(jsonData)
                            } else {
                                Timber.d(

                                    "Invalid broadcast command received, posting notification to device",
                                )
                                sendNotification(jsonData)
                            }
                        }

                        COMMAND_VOLUME_LEVEL -> {
                            if (!jsonData[NotificationData.MEDIA_STREAM].isNullOrEmpty() &&
                                jsonData[NotificationData.MEDIA_STREAM] in CHANNEL_VOLUME_STREAM &&
                                !jsonData[NotificationData.COMMAND].isNullOrEmpty() &&
                                jsonData[NotificationData.COMMAND]?.toIntOrNull() != null
                            ) {
                                handleDeviceCommands(jsonData)
                            } else {
                                Timber.d(

                                    "Invalid volume command received, posting notification to device",
                                )
                                sendNotification(jsonData)
                            }
                        }

                        COMMAND_BLUETOOTH -> {
                            if (
                                !jsonData[NotificationData.COMMAND].isNullOrEmpty() &&
                                jsonData[NotificationData.COMMAND] in DeviceCommandData.ENABLE_COMMANDS &&
                                !SdkVersion.isAtLeast(Build.VERSION_CODES.TIRAMISU)
                            ) {
                                handleDeviceCommands(jsonData)
                            } else {
                                Timber.d(

                                    "Invalid bluetooth command received, posting notification to device",
                                )
                                sendNotification(jsonData)
                            }
                        }

                        DeviceCommandData.COMMAND_BLE_TRANSMITTER -> {
                            if (!commandBleTransmitter(jsonData, sensorRepository, bluetoothSensorManager)) {
                                sendNotification(jsonData)
                            }
                        }

                        DeviceCommandData.COMMAND_BEACON_MONITOR -> {
                            if (!commandBeaconMonitor(jsonData, bluetoothSensorManager)) {
                                sendNotification(jsonData)
                            }
                        }

                        COMMAND_HIGH_ACCURACY_MODE -> {
                            if ((
                                    !jsonData[NotificationData.COMMAND].isNullOrEmpty() &&
                                        jsonData[NotificationData.COMMAND] in DeviceCommandData.ENABLE_COMMANDS
                                    ) ||
                                (
                                    !jsonData[NotificationData.COMMAND].isNullOrEmpty() &&
                                        jsonData[NotificationData.COMMAND] in FORCE_COMMANDS
                                    ) ||
                                (
                                    !jsonData[NotificationData.COMMAND].isNullOrEmpty() &&
                                        jsonData[NotificationData.COMMAND] == HIGH_ACCURACY_SET_UPDATE_INTERVAL &&
                                        jsonData[HIGH_ACCURACY_UPDATE_INTERVAL]?.toIntOrNull() != null &&
                                        jsonData[HIGH_ACCURACY_UPDATE_INTERVAL]?.toInt()!! >= 5
                                    )
                            ) {
                                handleDeviceCommands(jsonData)
                            } else {
                                Timber.d(

                                    "Invalid high accuracy mode command received, posting notification to device",
                                )
                                sendNotification(jsonData)
                            }
                        }

                        COMMAND_ACTIVITY -> {
                            if (!jsonData[INTENT_ACTION].isNullOrEmpty()) {
                                handleDeviceCommands(jsonData)
                            } else {
                                Timber.d(

                                    "Invalid activity command received, posting notification to device",
                                )
                                sendNotification(jsonData)
                            }
                        }

                        COMMAND_APP_LOCK -> {
                            val appLockEnablePresent = jsonData[APP_LOCK_ENABLED] != null
                            val appLockTimeoutPresent = jsonData[APP_LOCK_TIMEOUT] != null
                            val homeBypassEnablePresent = jsonData[HOME_BYPASS_ENABLED] != null

                            val appLockEnableValue = jsonData[APP_LOCK_ENABLED]?.lowercase()?.toBooleanStrictOrNull()
                            val appLockTimeoutValue = jsonData[APP_LOCK_TIMEOUT]?.toIntOrNull()
                            val homeBypassEnableValue = jsonData[HOME_BYPASS_ENABLED]?.lowercase()
                                ?.toBooleanStrictOrNull()

                            val invalid =
                                (!appLockEnablePresent && !appLockTimeoutPresent && !homeBypassEnablePresent) ||
                                    (appLockEnablePresent && appLockEnableValue == null) ||
                                    (
                                        appLockTimeoutPresent &&
                                            (
                                                appLockTimeoutValue == null ||
                                                    appLockTimeoutValue < 0
                                                )
                                        ) ||
                                    (homeBypassEnablePresent && homeBypassEnableValue == null)

                            if (!invalid) {
                                handleDeviceCommands(jsonData)
                            } else {
                                Timber.d(

                                    "Invalid app lock command received, posting notification to device",
                                )
                                sendNotification(jsonData)
                            }
                        }

                        COMMAND_WEBVIEW -> {
                            handleDeviceCommands(jsonData)
                        }

                        COMMAND_SCREEN_ON -> {
                            handleDeviceCommands(jsonData)
                        }

                        COMMAND_MEDIA -> {
                            if (!jsonData[MEDIA_COMMAND].isNullOrEmpty() &&
                                jsonData[MEDIA_COMMAND] in MEDIA_COMMANDS &&
                                !jsonData[MEDIA_PACKAGE_NAME].isNullOrEmpty()
                            ) {
                                handleDeviceCommands(jsonData)
                            } else {
                                Timber.d(

                                    "Invalid media command received, posting notification to device",
                                )
                                sendNotification(jsonData)
                            }
                        }

                        DeviceCommandData.COMMAND_UPDATE_SENSORS -> SensorReceiver.updateAllSensors(context)
                        COMMAND_LAUNCH_APP -> {
                            if (!jsonData[PACKAGE_NAME].isNullOrEmpty()) {
                                handleDeviceCommands(jsonData)
                            } else {
                                Timber.d(

                                    "Missing package name for app to launch, posting notification to device",
                                )
                                sendNotification(jsonData)
                            }
                        }

                        COMMAND_PERSISTENT_CONNECTION -> {
                            val validPersistentTypes = WebsocketSetting.entries.map { setting -> setting.name }

                            when {
                                jsonData[PERSISTENT].isNullOrEmpty() -> {
                                    Timber.d(

                                        "Missing persistent modifier, posting notification to device",
                                    )
                                    sendNotification(jsonData)
                                }

                                jsonData[PERSISTENT]!!.uppercase() !in validPersistentTypes -> {
                                    Timber.d(

                                        "Persistent modifier is not one of $validPersistentTypes",
                                    )
                                    sendNotification(jsonData)
                                }

                                else -> handleDeviceCommands(jsonData)
                            }
                        }

                        COMMAND_AUTO_SCREEN_BRIGHTNESS -> {
                            if (!jsonData[NotificationData.COMMAND].isNullOrEmpty() &&
                                jsonData[NotificationData.COMMAND] in DeviceCommandData.ENABLE_COMMANDS
                            ) {
                                handleDeviceCommands(jsonData)
                            } else {
                                sendNotification(jsonData)
                            }
                        }

                        COMMAND_SCREEN_BRIGHTNESS_LEVEL, COMMAND_SCREEN_OFF_TIMEOUT -> {
                            if (!jsonData[NotificationData.COMMAND].isNullOrEmpty() &&
                                jsonData[NotificationData.COMMAND]?.toIntOrNull() != null
                            ) {
                                handleDeviceCommands(jsonData)
                            } else {
                                sendNotification(jsonData)
                            }
                        }

                        COMMAND_FLASHLIGHT -> {
                            val command = jsonData[NotificationData.COMMAND]
                            if (command in DeviceCommandData.ENABLE_COMMANDS) {
                                handleDeviceCommands(jsonData)
                            } else {
                                Timber.d("Invalid flashlight command received, posting notification to device")
                                sendNotification(jsonData)
                            }
                        }

                        COMMAND_WAKE_WORD_DETECTION -> {
                            val command = jsonData[NotificationData.COMMAND]
                            if (command in DeviceCommandData.ENABLE_COMMANDS) {
                                handleDeviceCommands(jsonData)
                            } else {
                                Timber.d("Invalid wake word command received, posting notification to device")
                                sendNotification(jsonData)
                            }
                        }

                        else -> Timber.d("No command received")
                    }
                }

                else -> {
                    Timber.d("Creating notification with following data: ${sensitive { jsonData.toString() }}")
                    if (isModeCommand) {
                        // An untrusted command is displayed as a notification. Its media can take time to load.
                        launch { sendNotification(jsonData, notificationId, now) }
                    } else {
                        sendNotification(jsonData, notificationId, now)
                    }
                }
            }
        }
    }

    private fun requestAccurateLocationUpdate() {
        context.sendBroadcast(LocationSensorManager.createRequestAccurateLocationUpdateIntent(context))
    }

    private fun removeNotificationChannel(channelName: String) {
        val notificationManagerCompat = NotificationManagerCompat.from(context)

        val channelID: String = createChannelID(channelName)

        if (SdkVersion.isAtLeast(Build.VERSION_CODES.O) && channelID != NotificationChannel.DEFAULT_CHANNEL_ID) {
            notificationManagerCompat.deleteNotificationChannel(channelID)
        }
    }

    private suspend fun handleDeviceCommands(data: Map<String, String>) {
        val message = data[NotificationData.MESSAGE]
        val command = data[NotificationData.COMMAND]
        val serverId = data[THIS_SERVER_ID]!!
        when (message) {
            COMMAND_DND -> {
                val notificationManager =
                    context.getSystemService<NotificationManager>()
                if (command in DND_MODE_COMMANDS) {
                    applyHomeAssistantModeCommand(command, homeAssistantModeManager)
                } else if (notificationManager?.isNotificationPolicyAccessGranted == false) {
                    notifyMissingPermission(message, serverId)
                } else {
                    when (command) {
                        DND_ALARMS_ONLY -> notificationManager?.setInterruptionFilter(
                            NotificationManager.INTERRUPTION_FILTER_ALARMS,
                        )

                        DND_ALL -> notificationManager?.setInterruptionFilter(
                            NotificationManager.INTERRUPTION_FILTER_ALL,
                        )

                        DND_NONE -> notificationManager?.setInterruptionFilter(
                            NotificationManager.INTERRUPTION_FILTER_NONE,
                        )

                        DND_PRIORITY_ONLY -> notificationManager?.setInterruptionFilter(
                            NotificationManager.INTERRUPTION_FILTER_PRIORITY,
                        )

                        else -> Timber.d("Skipping invalid command")
                    }
                }
            }

            COMMAND_RINGER_MODE -> {
                val audioManager = context.getSystemService<AudioManager>()
                val notificationManager =
                    context.getSystemService<NotificationManager>()
                if (notificationManager?.isNotificationPolicyAccessGranted == false) {
                    notifyMissingPermission(message, serverId)
                } else {
                    processRingerMode(audioManager!!, command)
                }
            }

            COMMAND_BROADCAST_INTENT -> {
                try {
                    val packageName = data[INTENT_PACKAGE_NAME]
                    val intent = Intent(data[INTENT_ACTION])
                    val extras = data[INTENT_EXTRAS]
                    val className = data[INTENT_CLASS_NAME]
                    if (!extras.isNullOrEmpty()) {
                        addExtrasToIntent(intent, extras)
                    }
                    intent.`package` = packageName
                    if (!packageName.isNullOrEmpty() && !className.isNullOrEmpty()) {
                        intent.setClassName(packageName, className)
                    }
                    if (intent.reachesOwnNonExportedReceiver()) {
                        FailFast.fail { "Blocked broadcast intent to a non-exported component of the app" }
                    } else {
                        Timber.d("Sending broadcast intent")
                        context.sendBroadcast(intent)
                    }
                } catch (e: Exception) {
                    Timber.e(e, "Unable to send broadcast intent please check command format")
                    Handler(Looper.getMainLooper()).post {
                        Toast.makeText(
                            context,
                            commonR.string.broadcast_intent_error,
                            Toast.LENGTH_LONG,
                        ).show()
                    }
                }
            }

            COMMAND_VOLUME_LEVEL -> {
                val audioManager =
                    context.getSystemService<AudioManager>()
                val notificationManager = context.getSystemService<NotificationManager>()
                if (notificationManager?.isNotificationPolicyAccessGranted == false) {
                    notifyMissingPermission(message, serverId)
                } else {
                    processStreamVolume(
                        audioManager!!,
                        data[NotificationData.MEDIA_STREAM].toString(),
                        command!!.toInt(),
                        serverId,
                    )
                }
            }

            COMMAND_BLUETOOTH -> {
                val bluetoothAdapter = context.getSystemService<BluetoothManager>()?.adapter
                if (SdkVersion.isAtLeast(Build.VERSION_CODES.S)) {
                    when (PackageManager.PERMISSION_GRANTED) {
                        ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) -> {
                            Timber.d("We have proper bluetooth permissions proceeding with command")
                        }

                        else -> {
                            Timber.e("Missing Bluetooth permissions, notifying user to grant permissions")
                            notifyMissingPermission(message, serverId)
                        }
                    }
                }
                @Suppress("DEPRECATION")
                if (command == DeviceCommandData.TURN_OFF) {
                    bluetoothAdapter?.disable()
                } else if (command == DeviceCommandData.TURN_ON) {
                    bluetoothAdapter?.enable()
                }
            }

            COMMAND_HIGH_ACCURACY_MODE -> {
                when (command) {
                    DeviceCommandData.TURN_OFF -> sensorRepository.setHighAccuracyModeSetting(false)
                    DeviceCommandData.TURN_ON,
                    FORCE_ON,
                    -> sensorRepository.setHighAccuracyModeSetting(true)

                    HIGH_ACCURACY_SET_UPDATE_INTERVAL -> sensorRepository.setHighAccuracyModeIntervalSetting(
                        data[HIGH_ACCURACY_UPDATE_INTERVAL]!!.toInt(),
                    )
                }
                val intent = Intent(context, LocationSensorReceiver::class.java)
                intent.action = LocationSensorManager.ACTION_FORCE_HIGH_ACCURACY
                intent.putExtra("command", command)
                context.sendBroadcast(intent)
            }

            COMMAND_ACTIVITY -> {
                if (!Settings.canDrawOverlays(context)) {
                    notifyMissingPermission(message, serverId)
                } else if (ContextCompat.checkSelfPermission(context, Manifest.permission.CALL_PHONE) !=
                    PackageManager.PERMISSION_GRANTED &&
                    data["tag"] == Intent.ACTION_CALL
                ) {
                    Handler(Looper.getMainLooper()).post {
                        Toast.makeText(
                            context,
                            context.getString(commonR.string.missing_phone_permission),
                            Toast.LENGTH_LONG,
                        ).show()
                    }
                    navigateAppDetails()
                } else {
                    processActivityCommand(data)
                }
            }

            COMMAND_APP_LOCK -> {
                setAppLock(data)
            }

            COMMAND_WEBVIEW -> {
                if (!Settings.canDrawOverlays(context)) {
                    notifyMissingPermission(message, serverId)
                } else {
                    openWebview(command, data)
                }
            }

            COMMAND_SCREEN_ON -> {
                if (!command.isNullOrEmpty()) {
                    prefsRepository.setKeepScreenOnEnabled(
                        command == COMMAND_KEEP_SCREEN_ON,
                    )
                }

                val powerManager = context.getSystemService<PowerManager>()
                val wakeLock = powerManager?.newWakeLock(
                    PowerManager.FULL_WAKE_LOCK or
                        PowerManager.ACQUIRE_CAUSES_WAKEUP or
                        PowerManager.ON_AFTER_RELEASE,
                    "HomeAssistant::NotificationScreenOnWakeLock",
                )
                wakeLock?.acquire(1 * 30 * 1000L) // 30 seconds
                wakeLock?.release()
            }

            COMMAND_MEDIA -> {
                if (!NotificationManagerCompat.getEnabledListenerPackages(context)
                        .contains(context.packageName)
                ) {
                    notifyMissingPermission(message, serverId)
                } else {
                    processMediaCommand(data)
                }
            }

            COMMAND_LAUNCH_APP -> {
                if (!Settings.canDrawOverlays(context)) {
                    notifyMissingPermission(message, serverId)
                } else {
                    launchApp(data)
                }
            }

            COMMAND_PERSISTENT_CONNECTION -> {
                togglePersistentConnection(
                    data[PERSISTENT].toString(),
                    serverId.toIntOrNull() ?: ServerManager.SERVER_ID_ACTIVE,
                )
            }

            COMMAND_AUTO_SCREEN_BRIGHTNESS, COMMAND_SCREEN_BRIGHTNESS_LEVEL, COMMAND_SCREEN_OFF_TIMEOUT -> {
                if (Settings.System.canWrite(context)) {
                    if (!processScreenCommands(data)) {
                        sendNotification(data)
                    }
                } else {
                    notifyMissingPermission(message, serverId)
                }
            }

            COMMAND_FLASHLIGHT -> {
                if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                    PackageManager.PERMISSION_GRANTED
                ) {
                    when (command) {
                        DeviceCommandData.TURN_OFF -> flashlightHelper.turnOffFlashlight()
                        DeviceCommandData.TURN_ON -> flashlightHelper.turnOnFlashlight()
                    }
                } else {
                    notifyMissingPermission(message, serverId)
                }
            }

            COMMAND_WAKE_WORD_DETECTION -> {
                val enabled = when (command) {
                    DeviceCommandData.TURN_OFF -> false
                    DeviceCommandData.TURN_ON -> true
                    else -> return
                }

                if (enabled && !defaultAssistantManager.isDefaultAssistant()) {
                    Timber.w("Cannot enable wake word: app is not the default assistant")
                    notifyDefaultAssistant(command = message, serverId = serverId)
                    return
                }

                if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                    PackageManager.PERMISSION_GRANTED
                ) {
                    assistConfigManager.setWakeWordEnabled(enabled)
                } else {
                    notifyMissingPermission(message, serverId)
                }
            }

            else -> Timber.d("No command received")
        }
    }

    /**
     * Add Extra values to Intent.
     * Extra value might include type information based on type
     * given by the user. If a known type is given, the initial string value
     * will be converted to this type.
     */
    private fun addExtrasToIntent(intent: Intent, extras: String) {
        val items = extras.split(',')
        for (item in items) {
            val chunks = item.split(":")
            val name = chunks[0]
            var value = chunks[1]
            val hasTypeInfo = chunks.size > 2

            // Intent item has included type info, convert to this type
            if (hasTypeInfo) {
                value = chunks.subList(1, chunks.lastIndex).joinToString(":")

                when (chunks.last()) {
                    "int" -> intent.putExtra(name, value.toInt())
                    "int[]" -> intent.putExtra(
                        name,
                        value.split(";").map { it.toInt() }.toIntArray(),
                    )

                    "ArrayList<Integer>" -> intent.putIntegerArrayListExtra(
                        name,
                        value.split(";").map { it.toInt() }.toCollection(ArrayList()),
                    )

                    "double" -> intent.putExtra(name, value.toDouble())
                    "double[]" -> intent.putExtra(
                        name,
                        value.split(";").map { it.toDouble() }.toDoubleArray(),
                    )

                    "float" -> intent.putExtra(name, value.toFloat())
                    "float[]" -> intent.putExtra(
                        name,
                        value.split(";").map { it.toFloat() }.toFloatArray(),
                    )

                    "long" -> intent.putExtra(name, value.toLong())
                    "long[]" -> intent.putExtra(
                        name,
                        value.split(";").map { it.toLong() }.toLongArray(),
                    )

                    "short" -> intent.putExtra(name, value.toShort())
                    "short[]" -> intent.putExtra(
                        name,
                        value.split(";").map { it.toShort() }.toShortArray(),
                    )

                    "byte" -> intent.putExtra(name, value.toByte())
                    "byte[]" -> intent.putExtra(
                        name,
                        value.split(";").map { it.toByte() }.toByteArray(),
                    )

                    "boolean" -> intent.putExtra(name, value.toBoolean())
                    "boolean[]" -> intent.putExtra(
                        name,
                        value.split(";").map { it.toBoolean() }.toBooleanArray(),
                    )

                    "char" -> intent.putExtra(name, value[0])
                    "char[]" -> intent.putExtra(
                        name,
                        value.split(";").map { it[0] }.toCharArray(),
                    )

                    "String" -> intent.putExtra(name, value)
                    "String.urlencoded", "urlencoded" -> intent.putExtra(
                        name,
                        URLDecoder.decode(value, "UTF-8"),
                    )

                    "String[]" -> intent.putExtra(
                        name,
                        value.split(";").toTypedArray(),
                    )

                    "ArrayList<String>" -> intent.putStringArrayListExtra(
                        name,
                        value.split(";").toCollection(ArrayList()),
                    )

                    "String[].urlencoded" -> intent.putExtra(
                        name,
                        value.split(";").map { URLDecoder.decode(value, "UTF-8") }.toTypedArray(),
                    )

                    "ArrayList<String>.urlencoded" -> intent.putStringArrayListExtra(
                        name,
                        value.split(";").map { URLDecoder.decode(value, "UTF-8") }.toCollection(ArrayList()),
                    )

                    else -> {
                        intent.putExtra(name, value)
                    }
                }
            } else {
                // Try to guess the correct type
                if (value.isDigitsOnly()) {
                    intent.putExtra(name, value.toInt())
                } else if ((value.lowercase() == "true") || (value.lowercase() == "false")) {
                    intent.putExtra(name, value.toBoolean())
                } else {
                    intent.putExtra(name, value)
                }
            }
        }
    }

    /**
     * Create and show a simple notification containing the received FCM message.
     */
    private suspend fun sendNotification(data: Map<String, String>, id: Long? = null, received: Long? = null) {
        val notificationManagerCompat = NotificationManagerCompat.from(context)

        val tag = data["tag"].takeIf { !it.isNullOrBlank() }
        val messageId = tag?.hashCode() ?: received?.toInt() ?: System.currentTimeMillis().toInt()

        var group = data["group"]
        var groupId = 0
        var previousGroup = ""
        var previousGroupId = 0
        if (!group.isNullOrBlank()) {
            group = NotificationData.GROUP_PREFIX + group
            groupId = group.hashCode()
        } else {
            val activeGroup = notificationManagerCompat.getActiveNotificationGroup(tag, messageId)
            if (activeGroup != null) {
                previousGroup = activeGroup
                previousGroupId = previousGroup.hashCode()
            }
        }

        val channelId = handleChannel(context, notificationManagerCompat, data)

        val notificationBuilder = NotificationCompat.Builder(context, channelId)

        handleSmallIcon(context, notificationBuilder, data)

        handleSound(notificationBuilder, data)

        handlePersistent(notificationBuilder, tag, data)

        handleLargeIcon(notificationBuilder, data)

        handleGroup(notificationBuilder, group, data[NotificationData.ALERT_ONCE].toBoolean())

        handleTimeout(notificationBuilder, data)

        handleColor(context, notificationBuilder, data)

        handleSticky(notificationBuilder, data)

        handleText(notificationBuilder, data)

        handleSubject(notificationBuilder, data)

        handleServer(notificationBuilder, data)

        handleImage(notificationBuilder, data)

        handleVideo(notificationBuilder, data)

        handleVisibility(notificationBuilder, data)

        handleActions(notificationBuilder, tag, messageId, id, data)

        handleReplyHistory(notificationBuilder, data)

        handleDeleteIntent(context, notificationBuilder, data, messageId, group, groupId, id)

        handleContentIntent(notificationBuilder, data)

        handleChronometer(notificationBuilder, data)

        handleProgress(notificationBuilder, data)

        handleProgressStyle(notificationBuilder, data)

        handleLive(notificationBuilder, data)

        val useCarNotification = handleCarUiVisible(context, notificationBuilder, data)

        if (!SdkVersion.isAtLeast(Build.VERSION_CODES.O)) {
            handleLegacyPriority(notificationBuilder, data)
            handleLegacyLedColor(notificationBuilder, data)
            handleLegacyVibrationPattern(notificationBuilder, data)
        }

        Timber.d("Show notification with tag \"$tag\" and id \"$messageId\"")
        if (useCarNotification) {
            CarNotificationManager.from(context).apply {
                notify(tag, messageId, notificationBuilder)
            }
        } else {
            notificationManagerCompat.apply {
                notify(tag, messageId, notificationBuilder.build())
            }
        }

        notificationManagerCompat.apply {
            if (!group.isNullOrBlank()) {
                Timber.d("Show group notification with tag \"$group\" and id \"$groupId\"")
                notify(group, groupId, getGroupNotificationBuilder(context, channelId, group, data).build())
            } else if (previousGroup.isNotBlank()) {
                Timber.d(

                    "Remove group notification with tag \"$previousGroup\" and id \"$previousGroupId\"",
                )
                cancelGroupIfNeeded(previousGroup, previousGroupId)
            }
        }
    }

    private fun handleChronometer(builder: NotificationCompat.Builder, data: Map<String, String>) {
        try { // Without this, a non-numeric when value will crash the app
            var notificationWhen =
                data[WHEN]?.toLongOrNull()?.times(1000) ?: data[WHEN]?.toFloatOrNull()?.times(1000)?.toLong() ?: 0
            val isRelative = data[WHEN_RELATIVE]?.toBoolean() == true
            val usesChronometer = data[CHRONOMETER]?.toBoolean() == true

            if (notificationWhen != 0L) {
                if (isRelative) {
                    notificationWhen += System.currentTimeMillis()
                }

                builder.setWhen(notificationWhen)
                builder.setUsesChronometer(usesChronometer)

                val countdown = notificationWhen > System.currentTimeMillis()
                // Without this builder.setChronometerCountDown throws a null reference exception
                builder.addExtras(Bundle())
                builder.setChronometerCountDown(countdown)
            }
        } catch (e: Exception) {
            Timber.e(e, "Error while handling chronometer notification")
        }
    }

    private fun handleProgress(builder: NotificationCompat.Builder, data: Map<String, String>) {
        try { // Without this, a non-numeric when value will crash the app
            val progress = data[PROGRESS]?.toIntOrNull() ?: -1
            val progressMax = data[PROGRESS_MAX]?.toIntOrNull() ?: 1
            val progressIndeterminate = data[PROGRESS_INDETERMINATE]?.toBoolean() ?: false

            if (progress != -1) {
                builder.setProgress(progressMax, progress, progressIndeterminate)
            }
        } catch (e: Exception) {
            Timber.e(e, "Error while handling progress notification")
        }
    }

    private fun handleProgressStyle(builder: NotificationCompat.Builder, data: Map<String, String>) {
        if (SdkVersion.isAtLeast(Build.VERSION_CODES.BAKLAVA)) {
            val progressStyle = NotificationCompat.ProgressStyle().setStyledByProgress(true)
                .setProgress(data[PROGRESS]?.toIntOrNull() ?: 0)

            val dynamicColorContext = DynamicColors.wrapContextIfAvailable(context)
            var accentColor = commonR.color.colorAccent
            dynamicColorContext.withStyledAttributes(null, intArrayOf(android.R.attr.colorAccent)) {
                accentColor = getResourceId(0, accentColor)
            }

            var useProgressStyle = false
            if (applyProgressSegments(progressStyle, accentColor, data)) useProgressStyle = true
            if (applyProgressPoints(progressStyle, accentColor, data)) useProgressStyle = true
            if (applyProgressStartIcon(progressStyle, accentColor, data)) useProgressStyle = true
            if (applyProgressEndIcon(progressStyle, accentColor, data)) useProgressStyle = true
            if (applyProgressTrackerIcon(progressStyle, accentColor, data)) useProgressStyle = true
            if (useProgressStyle) {
                builder.setStyle(progressStyle)
            }
        }
    }

    private fun applyProgressSegments(
        style: NotificationCompat.ProgressStyle,
        @ColorRes accentColor: Int,
        data: Map<String, String>,
    ): Boolean {
        val segmentsData = data[PROGRESS_SEGMENTS]
        if (segmentsData.isNullOrBlank()) return false

        return try {
            val segments = kotlinJsonMapper.parseToJsonElement(segmentsData).jsonArrayOrNull()
            if (segments == null) {
                Timber.w("Notification progress segments is not a JSON array: ${sensitive(segmentsData)}")
                false
            } else {
                segments
                    .mapNotNull { parseProgressSegment(it, accentColor) }
                    .onEach(style::addProgressSegment)
                    .isNotEmpty()
            }
        } catch (e: SerializationException) {
            Timber.e(e, "Error while parsing notification progress segments")
            false
        }
    }

    private fun parseProgressSegment(
        element: JsonElement,
        @ColorRes accentColor: Int,
    ): NotificationCompat.ProgressStyle.Segment? {
        val segment = element.jsonObjectOrNull()
        val length = segment?.getIntOrNull(PROGRESS_SEGMENTS_LENGTH)
        return when {
            segment == null -> {
                Timber.w("Ignoring invalid notification progress segment: ${sensitive(element.toString())}")
                null
            }
            length == null || length <= 0 -> {
                Timber.w("Ignoring progress segment with invalid length: ${sensitive(segment.toString())}")
                null
            }
            else -> {
                val progressSegment = NotificationCompat.ProgressStyle.Segment(length)
                segment.getStringOrNull(PROGRESS_SEGMENTS_COLOR)?.let { color ->
                    progressSegment.setColor(parseColor(context, color, accentColor))
                }
                progressSegment
            }
        }
    }

    private fun applyProgressPoints(
        style: NotificationCompat.ProgressStyle,
        @ColorRes accentColor: Int,
        data: Map<String, String>,
    ): Boolean {
        val pointsData = data[PROGRESS_POINTS]
        if (pointsData.isNullOrBlank()) return false

        return try {
            val points = kotlinJsonMapper.parseToJsonElement(pointsData).jsonArrayOrNull()
            if (points == null) {
                Timber.w("Notification progress points is not a JSON array: ${sensitive(pointsData)}")
                false
            } else {
                points
                    .mapNotNull { parseProgressPoint(it, accentColor) }
                    .onEach(style::addProgressPoint)
                    .isNotEmpty()
            }
        } catch (e: SerializationException) {
            Timber.e(e, "Error while parsing notification progress points")
            false
        }
    }

    private fun parseProgressPoint(
        element: JsonElement,
        @ColorRes accentColor: Int,
    ): NotificationCompat.ProgressStyle.Point? {
        val point = element.jsonObjectOrNull()
        val position = point?.getIntOrNull(PROGRESS_POINTS_POSITION)
        return when {
            point == null -> {
                Timber.w("Ignoring invalid notification progress point: ${sensitive(element.toString())}")
                null
            }
            position == null || position <= 0 -> {
                Timber.w("Ignoring progress point with invalid position: ${sensitive(point.toString())}")
                null
            }
            else -> {
                val progressPoint = NotificationCompat.ProgressStyle.Point(position)
                point.getStringOrNull(PROGRESS_POINTS_COLOR)?.let { color ->
                    progressPoint.setColor(parseColor(context, color, accentColor))
                }
                progressPoint
            }
        }
    }

    private fun applyProgressTrackerIcon(
        style: NotificationCompat.ProgressStyle,
        @ColorRes accentColor: Int,
        data: Map<String, String>,
    ): Boolean {
        val progressTrackerIcon = data[PROGRESS_TRACKER_ICON].orEmpty()
        val progressTrackerColor =
            parseColor(context, data[PROGRESS_TRACKER_COLOR].orEmpty(), commonR.color.colorPrimary)
        val icon = createProgressIcon(context, progressTrackerIcon, progressTrackerColor, accentColor)
        if (icon != null) {
            style.setProgressTrackerIcon(icon)
            return true
        }
        return false
    }

    private fun applyProgressStartIcon(
        style: NotificationCompat.ProgressStyle,
        @ColorRes accentColor: Int,
        data: Map<String, String>,
    ): Boolean {
        val progressStartIcon = data[PROGRESS_START_ICON].orEmpty()
        val progressStartColor = parseColor(context, data[PROGRESS_START_COLOR].orEmpty(), accentColor)
        val icon = createProgressIcon(context, progressStartIcon, progressStartColor)
        if (icon != null) {
            style.setProgressStartIcon(icon)
            return true
        }
        return false
    }

    private fun applyProgressEndIcon(
        style: NotificationCompat.ProgressStyle,
        @ColorRes accentColor: Int,
        data: Map<String, String>,
    ): Boolean {
        val progressEndIcon = data[PROGRESS_END_ICON].orEmpty()
        val progressEndColor = parseColor(context, data[PROGRESS_END_COLOR].orEmpty(), accentColor)
        val icon = createProgressIcon(context, progressEndIcon, progressEndColor)
        if (icon != null) {
            style.setProgressEndIcon(icon)
            return true
        }
        return false
    }

    private fun createProgressIcon(
        context: Context,
        iconString: String,
        @ColorInt iconColor: Int,
        @ColorRes backgroundColor: Int? = null,
    ): IconCompat? {
        val icon = Mdi.fromHaName(iconString)
        if (icon == null) return null

        val bitmap = if (backgroundColor != null) {
            // Create a canvas with a circular background and the padded MDI icon
            val sizePx = TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP,
                PROGRESS_ICON_SIZE_DP.toFloat(),
                context.resources.displayMetrics,
            ).toInt()
            val paddingPx = TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP,
                PROGRESS_ICON_PADDING_DP.toFloat(),
                context.resources.displayMetrics,
            ).toInt()
            val iconBitmap = icon.toBitmap(sizePx - 2 * paddingPx, iconColor)

            createBitmap(sizePx, sizePx).apply {
                val canvas = Canvas(this)
                val backgroundPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = ContextCompat.getColor(context, backgroundColor)
                }
                val radius = sizePx / 2f
                canvas.drawCircle(radius, radius, radius, backgroundPaint)
                canvas.drawBitmap(iconBitmap, paddingPx.toFloat(), paddingPx.toFloat(), null)
            }
        } else {
            // Return just the bitmap if no background is required
            icon.toBitmap(context, PROGRESS_ICON_SIZE_DP, iconColor)
        }

        return IconCompat.createWithBitmap(bitmap)
    }

    private fun handleLive(builder: NotificationCompat.Builder, data: Map<String, String>) {
        if (SdkVersion.isAtLeast(Build.VERSION_CODES.BAKLAVA)) {
            val liveUpdate = data[LIVE_UPDATE]?.toBoolean() ?: false
            val criticalText = data[CRITICAL_TEXT]

            if (liveUpdate) {
                builder.setOngoing(true)
                builder.setRequestPromotedOngoing(true)

                if (criticalText != null) {
                    builder.setShortCriticalText(criticalText)
                }
            }
        }
    }

    private fun handleCarUiVisible(
        context: Context,
        builder: NotificationCompat.Builder,
        data: Map<String, String>,
    ): Boolean {
        if (data[CAR_UI]?.toBoolean() == true && SdkVersion.isAtLeast(Build.VERSION_CODES.O)) {
            val carExtender = CarAppExtender.Builder()
            if (context.isAutomotive() || BuildConfig.FLAVOR == "full") {
                val carIntent = Intent(Intent.ACTION_VIEW).apply {
                    component = ComponentName(context, HaCarAppService::class.java)
                }
                carExtender.setContentIntent(
                    CarPendingIntent.getCarApp(
                        context,
                        carIntent.hashCode(),
                        carIntent,
                        PendingIntent.FLAG_IMMUTABLE,
                    ),
                )
            }
            builder.extend(carExtender.build())
            return true
        }
        return false
    }

    private fun handleContentIntent(builder: NotificationCompat.Builder, data: Map<String, String>) {
        val actionUri = data["clickAction"] ?: "/"
        if (actionUri != NO_ACTION) {
            builder.setContentIntent(createOpenUriPendingIntent(actionUri, data))
        }
    }

    private fun handlePersistent(builder: NotificationCompat.Builder, tag: String?, data: Map<String, String>) {
        // Only set ongoing (persistent) property if tag was supplied.
        // Without a tag the user could not clear the notification
        if (!tag.isNullOrBlank()) {
            val persistent = data[PERSISTENT]?.toBoolean() ?: false
            builder.setOngoing(persistent)
        }
    }

    private fun handleSound(builder: NotificationCompat.Builder, data: Map<String, String>) {
        if (data[NotificationData.CHANNEL] == NotificationData.ALARM_STREAM) {
            builder.setCategory(Notification.CATEGORY_ALARM)
            builder.setSound(
                RingtoneManager.getActualDefaultRingtoneUri(
                    context,
                    RingtoneManager.TYPE_ALARM,
                )
                    ?: RingtoneManager.getActualDefaultRingtoneUri(
                        context,
                        RingtoneManager.TYPE_RINGTONE,
                    ),
                AudioManager.STREAM_ALARM,
            )
        } else {
            builder.setSound(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION))
        }
        if (data[NotificationData.ALERT_ONCE].toBoolean()) {
            builder.setOnlyAlertOnce(true)
        }
    }

    private fun handleLegacyLedColor(builder: NotificationCompat.Builder, data: Map<String, String>) {
        val ledColor = data[NotificationData.LED_COLOR]
        if (!ledColor.isNullOrBlank()) {
            builder.setLights(parseColor(context, ledColor, commonR.color.colorPrimary), 3000, 3000)
        }
    }

    private fun handleLegacyVibrationPattern(builder: NotificationCompat.Builder, data: Map<String, String>) {
        val vibrationPattern = data[NotificationData.VIBRATION_PATTERN]
        if (!vibrationPattern.isNullOrBlank()) {
            val arrVibrationPattern = parseVibrationPattern(vibrationPattern)
            if (arrVibrationPattern.isNotEmpty()) {
                builder.setVibrate(arrVibrationPattern)
            }
        }
    }

    private fun handleLegacyPriority(builder: NotificationCompat.Builder, data: Map<String, String>) {
        // Use importance property for legacy priority support

        when (data[NotificationData.IMPORTANCE]) {
            "high" -> {
                builder.priority = NotificationCompat.PRIORITY_HIGH
            }

            "low" -> {
                builder.priority = NotificationCompat.PRIORITY_LOW
            }

            "max" -> {
                builder.priority = NotificationCompat.PRIORITY_MAX
            }

            "min" -> {
                builder.priority = NotificationCompat.PRIORITY_MIN
            }

            else -> {
                builder.priority = NotificationCompat.PRIORITY_DEFAULT
            }
        }
    }

    private fun handleTimeout(builder: NotificationCompat.Builder, data: Map<String, String>) {
        val timeout = data[TIMEOUT]?.toLongOrNull()?.times(1000) ?: -1
        if (timeout >= 0) builder.setTimeoutAfter(timeout)
    }

    private fun handleGroup(builder: NotificationCompat.Builder, group: String?, alertOnce: Boolean?) {
        if (!group.isNullOrBlank()) {
            builder.setGroup(group)
            if (alertOnce == true) {
                builder.setGroupAlertBehavior(NotificationCompat.GROUP_ALERT_CHILDREN)
            }
        }
    }

    private fun handleSticky(builder: NotificationCompat.Builder, data: Map<String, String>) {
        val sticky = data["sticky"]?.toBoolean() ?: false
        builder.setAutoCancel(!sticky)
    }

    private suspend fun handleSubject(builder: NotificationCompat.Builder, data: Map<String, String>) {
        val subject = data[SUBJECT]
        if (!subject.isNullOrBlank()) {
            builder.setContentText(prepareText(subject))
        }
    }

    private suspend fun handleServer(builder: NotificationCompat.Builder, data: Map<String, String>) {
        data[NotificationData.WEBHOOK_ID]?.let { webhookId ->
            if (serverManager.servers().size > 1) {
                serverManager.getServer(webhookId = webhookId)?.let {
                    builder.setSubText(it.friendlyName)
                }
            }
        }
    }

    private suspend fun handleLargeIcon(builder: NotificationCompat.Builder, data: Map<String, String>) {
        val iconUrl = data[ICON_URL]
        if (!iconUrl.isNullOrBlank()) {
            val dataIcon = iconUrl.trim().replace(" ", "%20")
            val serverId = data[THIS_SERVER_ID]!!.toInt()
            val urlState = serverManager.connectionStateProvider(serverId).urlFlow().first()
            if (urlState is UrlState.HasUrl) {
                val url = UrlUtil.handle(urlState.url, dataIcon)
                val iconSize = context.resources.getDimensionPixelSize(
                    android.R.dimen.notification_large_icon_width,
                )
                val bitmap = loadImage(
                    serverId,
                    url,
                    !UrlUtil.isAbsoluteUrl(dataIcon),
                    Size(iconSize, iconSize),
                )?.image?.toBitmap()
                if (bitmap != null) {
                    builder.setLargeIcon(bitmap)
                }
            } else {
                Timber.w("Not fetching icon since URL is unavailable")
            }
        }
    }

    private suspend fun handleImage(builder: NotificationCompat.Builder, data: Map<String, String>) {
        val imageUrl = data[IMAGE_URL]
        if (!imageUrl.isNullOrBlank()) {
            val dataImage = imageUrl.trim().replace(" ", "%20")
            val serverId = data[THIS_SERVER_ID]!!.toInt()
            val urlState = serverManager.connectionStateProvider(serverId).urlFlow().first()
            val sdkSupportsAnimatedImages = SdkVersion.isAtLeast(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
            if (urlState is UrlState.HasUrl) {
                val url = UrlUtil.handle(urlState.url, dataImage)
                // The downloaded file is only needed for animated images
                val diskCachePolicy = if (sdkSupportsAnimatedImages) {
                    CachePolicy.WRITE_ONLY
                } else {
                    CachePolicy.DISABLED
                }
                val image = loadImage(
                    serverId,
                    url,
                    !UrlUtil.isAbsoluteUrl(dataImage),
                    bigPictureTargetSize(),
                    diskCachePolicy,
                )
                if (image != null) {
                    val bitmap = image.image.toBitmap()
                    builder
                        .setLargeIcon(bitmap)
                        .setStyle(
                            NotificationCompat.BigPictureStyle().also { style ->
                                if (sdkSupportsAnimatedImages) {
                                    saveTempAnimatedImage(image.diskCacheKey)?.let { filePath ->
                                        style.bigPicture(Icon.createWithContentUri(filePath))
                                    } ?: run { style.bigPicture(bitmap) }
                                } else {
                                    style.bigPicture(bitmap)
                                }
                            }
                                .bigLargeIcon(null as Bitmap?),
                        )
                }
            } else {
                Timber.w("Not fetching image since URL is unavailable")
            }
        }
    }

    /**
     * Target size for a notification big picture. Vector images (e.g. SVGs) are rasterized at this
     * resolution and large raster images are downscaled to it, keeping the result crisp while
     * bounding the memory used by the decoded bitmap.
     *
     * The display width gives a crisp result since the big picture spans the notification width; it
     * is capped by [MAX_NOTIFICATION_IMAGE_SIZE_PX] so large or high-density screens don't produce
     * excessively large bitmaps.
     */
    private fun bigPictureTargetSize(): Size {
        val dimension = context.resources.displayMetrics.widthPixels
            .coerceIn(1, MAX_NOTIFICATION_IMAGE_SIZE_PX)
        return Size(dimension, dimension)
    }

    /**
     * Downloads the image at [url], sending the server credentials when [requiresAuth] is set.
     * Returns `null` when the image cannot be loaded.
     *
     * [targetSize] bounds the decoded bitmap. It is required so that vector images (e.g. SVGs) are
     * rasterized at a resolution matching where the notification displays them instead of their
     * small intrinsic size, and so that large raster images are downscaled to a reasonable size.
     *
     * Use [CachePolicy.WRITE_ONLY] as [diskCachePolicy] to access the downloaded file afterwards.
     */
    private suspend fun loadImage(
        serverId: Int,
        url: URL?,
        requiresAuth: Boolean,
        targetSize: Size,
        diskCachePolicy: CachePolicy = CachePolicy.DISABLED,
    ): SuccessResult? {
        url ?: return null
        return try {
            val request = ImageRequest.Builder(context)
                .data(url.toString())
                .apply {
                    if (requiresAuth) {
                        val token = serverManager.authenticationRepository(serverId).buildBearerToken()
                        httpHeaders(NetworkHeaders.Builder().add(HEADER_AUTHORIZATION, token).build())
                    }
                }
                .size(targetSize)
                // The bitmap is sent to the system UI, keep it software-backed
                .allowHardware(false)
                // A URL can serve a new image for each notification (e.g. a camera snapshot), so never
                // read the caches
                .memoryCachePolicy(CachePolicy.DISABLED)
                .diskCachePolicy(diskCachePolicy)
                .build()
            when (val result = context.imageLoader.execute(request)) {
                is SuccessResult -> result

                is ErrorResult -> {
                    Timber.e(result.throwable, "Couldn't download image for notification")
                    null
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.e(e, "Couldn't download image for notification")
            null
        }
    }

    /**
     * Copies the downloaded image stored under [diskCacheKey] to a file shareable with the system UI
     * when it is a GIF. Returns `null` for any other image.
     */
    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    private suspend fun saveTempAnimatedImage(diskCacheKey: String?): Uri? = withContext(Dispatchers.IO) {
        val diskCache = context.imageLoader.diskCache
        val cacheFolder = context.externalCacheDir?.resolve(ANIMATED_IMAGE_FOLDER)
        if (diskCacheKey == null || diskCache == null || cacheFolder == null) {
            return@withContext null
        }

        try {
            diskCache.openSnapshot(diskCacheKey)?.use { snapshot ->
                val image = snapshot.data.toFile()
                if (!image.isGif()) {
                    return@use null
                }

                // Create folder, if it does not yet exist
                cacheFolder.mkdir()
                // Clean up stale images
                val staleBefore = clock.now() - ANIMATED_IMAGE_MAX_AGE
                cacheFolder.listFiles()
                    ?.filter { Instant.fromEpochMilliseconds(it.lastModified()) < staleBefore }
                    ?.forEach { expired -> expired.delete() }

                val file = File(cacheFolder, "${clock.now().toEpochMilliseconds()}_animated_notification.gif")
                image.copyTo(file)
                FileProvider.getUriForFile(context, context.fileProviderAuthority, file)
            }
        } catch (e: IOException) {
            Timber.e(e, "Couldn't save animated image for notification")
            null
        }
    }

    /** Detects a GIF from the content of the file, the URL it comes from does not have to end with `.gif`. */
    private fun File.isGif(): Boolean {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, options)
        return options.outMimeType == MIME_TYPE_GIF
    }

    private suspend fun handleVideo(builder: NotificationCompat.Builder, data: Map<String, String>) {
        val videoUrl = data[VIDEO_URL]
        if (!videoUrl.isNullOrBlank()) {
            val dataVideo = videoUrl.trim().replace(" ", "%20")
            val serverId = data[THIS_SERVER_ID]!!.toInt()
            val urlState = serverManager.connectionStateProvider(serverId).urlFlow().first()
            if (urlState is UrlState.HasUrl) {
                val url = UrlUtil.handle(urlState.url, dataVideo)
                getVideoFrames(serverId, url, !UrlUtil.isAbsoluteUrl(dataVideo))?.let { frames ->
                    Timber.d("Found ${frames.size} frames for video notification")
                    RemoteViews(context.packageName, R.layout.view_image_flipper).let { remoteViewFlipper ->
                        if (frames.isNotEmpty()) {
                            frames.forEach { frame ->
                                remoteViewFlipper.addView(
                                    R.id.frame_flipper,
                                    RemoteViews(context.packageName, R.layout.view_single_frame).apply {
                                        setImageViewBitmap(
                                            R.id.frame,
                                            frame,
                                        )
                                    },
                                )
                            }

                            data[NotificationData.TITLE]?.let { rawTitle ->
                                remoteViewFlipper.setTextViewText(R.id.title, rawTitle)
                            }

                            data[NotificationData.MESSAGE]?.let { rawMessage ->
                                remoteViewFlipper.setTextViewText(R.id.info, rawMessage)
                            }

                            builder.setCustomBigContentView(remoteViewFlipper)
                            builder.setStyle(NotificationCompat.DecoratedCustomViewStyle())
                        }
                    }
                }
            } else {
                Timber.w("Not fetching video since URL is unavailable")
            }
        }
    }

    private suspend fun getVideoFrames(serverId: Int, url: URL?, requiresAuth: Boolean = false): List<Bitmap>? =
        withContext(
            Dispatchers.IO,
        ) {
            url ?: return@withContext null
            val videoFile = File(
                context.applicationContext.cacheDir.absolutePath + "/notifications/video-${System.currentTimeMillis()}",
            )
            val processingFrames = mutableListOf<Deferred<Bitmap?>>()
            var processingFramesSize = 0
            var singleFrame = 0

            try {
                MediaMetadataRetriever().let { mediaRetriever ->
                    val request = Request.Builder().apply {
                        url(url)
                        if (requiresAuth) {
                            addHeader(
                                "Authorization",
                                serverManager.authenticationRepository(serverId).buildBearerToken(),
                            )
                        }
                    }.build()
                    if (!videoFile.exists()) {
                        videoFile.parentFile?.mkdirs()
                        videoFile.createNewFile()
                    }
                    okHttpClientProvider().newCall(request).execute().use {
                        it.body.source().use { source ->
                            videoFile.sink().use { sink ->
                                source.readAll(sink)
                            }
                        }
                    }

                    mediaRetriever.setDataSource(videoFile.absolutePath)
                    val durationInMicroSeconds =
                        (
                            (
                                mediaRetriever.extractMetadata(
                                    MediaMetadataRetriever.METADATA_KEY_DURATION,
                                )?.toLongOrNull()
                                    ?: VIDEO_GUESS_MILLISECONDS
                                )
                            ) *
                            1000

                    // Start at 100 milliseconds and get frames every 0.75 seconds until reaching the end
                    run frameLoop@{
                        for (timeInMicroSeconds in VIDEO_START_MICROSECONDS until durationInMicroSeconds step
                            VIDEO_INCREMENT_MICROSECONDS) {
                            // Max size in bytes for notification GIF
                            val maxSize = (5000000 - singleFrame)
                            if (processingFramesSize >= maxSize) {
                                return@frameLoop
                            }

                            mediaRetriever.getFrameAtTime(timeInMicroSeconds, MediaMetadataRetriever.OPTION_CLOSEST)
                                ?.let { smallFrame ->
                                    processingFrames.add(async { smallFrame.getCompressedFrame() })
                                    processingFramesSize += (smallFrame.getCompressedFrame())!!.allocationByteCount
                                    singleFrame = (smallFrame.getCompressedFrame())!!.allocationByteCount
                                }
                        }
                    }

                    mediaRetriever.release()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.e(e, "Couldn't download video for notification")
            }

            val frames = processingFrames.awaitAll().filterNotNull()
            videoFile.delete()
            return@withContext frames
        }

    private fun Bitmap.getCompressedFrame(): Bitmap? {
        var newWidth = 480
        val newHeight: Int
        // If already smaller than 480p do not scale else scale
        if (width < newWidth) {
            newWidth = width
            newHeight = height
        } else {
            val ratio: Float = (width.toFloat() / height.toFloat())
            newHeight = (newWidth / ratio).toInt()
        }
        return scale(newWidth, newHeight, false)
    }

    private fun handleVisibility(builder: NotificationCompat.Builder, data: Map<String, String>) {
        val visibility = data[VISIBILITY]
        if (!visibility.isNullOrBlank()) {
            builder.setVisibility(
                when (visibility) {
                    "public" -> NotificationCompat.VISIBILITY_PUBLIC
                    "secret" -> NotificationCompat.VISIBILITY_SECRET
                    else -> NotificationCompat.VISIBILITY_PRIVATE
                },
            )
        }
    }

    private fun handleActions(
        builder: NotificationCompat.Builder,
        tag: String?,
        messageId: Int,
        databaseId: Long?,
        data: Map<String, String>,
    ) {
        for (i in 1..3) {
            if (data.containsKey("action_${i}_key")) {
                val notificationAction = NotificationAction(
                    data["action_${i}_key"].toString(),
                    data["action_${i}_title"].toString(),
                    data["action_${i}_uri"],
                    data["action_${i}_behavior"],
                    data,
                )
                val eventIntent = Intent(context, NotificationActionReceiver::class.java).apply {
                    action = NotificationActionReceiver.FIRE_EVENT
                    if (data["sticky"]?.toBoolean() != true) {
                        putExtra(NotificationActionReceiver.EXTRA_NOTIFICATION_TAG, tag)
                        putExtra(NotificationActionReceiver.EXTRA_NOTIFICATION_ID, messageId)
                    }
                    putExtra(
                        NotificationActionReceiver.EXTRA_NOTIFICATION_ACTION,
                        notificationAction,
                    )
                    putExtra(
                        NotificationActionReceiver.EXTRA_NOTIFICATION_DB,
                        databaseId,
                    )
                }

                val authenticationRequired = data["action_${i}_authenticationRequired"]?.toBoolean() == true
                when {
                    notificationAction.key == URI -> {
                        if (!notificationAction.uri.isNullOrBlank()) {
                            val action = NotificationCompat.Action.Builder(
                                commonR.drawable.ic_globe,
                                notificationAction.title,
                                createOpenUriPendingIntent(notificationAction.uri, data),
                            )
                                .setAuthenticationRequired(authenticationRequired)
                                .build()
                            builder.addAction(action)
                        }
                    }

                    notificationAction.key == REPLY || notificationAction.behavior?.lowercase() == TEXT_INPUT -> {
                        val remoteInput: RemoteInput = RemoteInput.Builder(KEY_TEXT_REPLY).run {
                            setLabel(context.getString(commonR.string.action_reply))
                            build()
                        }
                        val replyPendingIntent = PendingIntent.getBroadcast(
                            context,
                            messageId,
                            eventIntent,
                            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
                        )
                        val action = NotificationCompat.Action.Builder(
                            R.drawable.ic_baseline_reply_24,
                            notificationAction.title,
                            replyPendingIntent,
                        )
                            .addRemoteInput(remoteInput)
                            .setShowsUserInterface(false)
                            .setAuthenticationRequired(authenticationRequired)
                            .build()
                        builder.addAction(action)
                    }

                    else -> {
                        val actionPendingIntent = PendingIntent.getBroadcast(
                            context,
                            (notificationAction.title.hashCode() + System.currentTimeMillis()).toInt(),
                            eventIntent,
                            PendingIntent.FLAG_IMMUTABLE,
                        )
                        // Intentionally use no icon if the action is first/second, so Android Auto heads-up
                        // notifications show the action title instead of replacing it with an icon. However, the
                        // third action MUST have an icon to avoid crashing the Android Auto app.
                        val actionIcon = if (i == 3) {
                            IconCompat.createWithResource(context, commonR.drawable.ic_stat_ic_notification)
                        } else {
                            null
                        }
                        val action = NotificationCompat.Action.Builder(
                            actionIcon,
                            notificationAction.title,
                            actionPendingIntent,
                        )
                            .setShowsUserInterface(false)
                            .setAuthenticationRequired(authenticationRequired)
                            .build()
                        builder.addAction(action)
                    }
                }
            }
        }
    }

    private fun createOpenUriPendingIntent(uri: String, data: Map<String, String>): PendingIntent {
        val serverId = data[THIS_SERVER_ID]!!.toInt()
        val needsPackage = uri.startsWith(APP_PREFIX) || uri.startsWith(INTENT_PREFIX)
        val otherApp = needsPackage || UrlUtil.isAbsoluteUrl(uri) || uri.startsWith(DEEP_LINK_PREFIX)
        val intent = when {
            uri.isBlank() -> {
                context.intentLaunchWithNavigateTo(FrontendTarget.Default, serverId)
            }

            uri.startsWith(APP_PREFIX) -> {
                context.packageManager.getLaunchIntentForPackage(uri.substringAfter(APP_PREFIX))
            }

            uri.startsWith(INTENT_PREFIX) -> {
                try {
                    context.parseExternalIntentUri(uri)
                } catch (e: Exception) {
                    Timber.e(e, "Unable to parse intent URI")
                    null
                }
            }

            uri.startsWith(SETTINGS_PREFIX) -> {
                if (uri.substringAfter(SETTINGS_PREFIX) == NOTIFICATION_HISTORY) {
                    SettingsActivity.newInstance(context, SettingsActivity.Deeplink.NotificationHistory)
                } else {
                    context.intentLaunchWithNavigateTo(FrontendTarget.Default, serverId)
                }
            }

            UrlUtil.isAbsoluteUrl(uri) || uri.startsWith(DEEP_LINK_PREFIX) -> {
                Intent(Intent.ACTION_VIEW).apply {
                    this.data = if (uri.startsWith(DEEP_LINK_PREFIX)) {
                        uri.removePrefix(DEEP_LINK_PREFIX)
                    } else {
                        uri
                    }.toUri()
                }
            }

            else -> {
                context.intentLaunchWithNavigateTo(FrontendTarget.fromRawPath(uri), serverId)
            }
        } ?: context.intentLaunchWithNavigateTo(FrontendTarget.Default, serverId)

        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (!otherApp) {
            intent.addFlags(Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
            intent.addFlags(Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS)
        }

        return PendingIntent.getActivity(
            context,
            (uri.hashCode() + System.currentTimeMillis()).toInt(),
            if (needsPackage) {
                val intentPackage = intent.`package`?.let {
                    context.packageManager.getLaunchIntentForPackage(
                        it,
                    )
                }
                if (intentPackage == null && (!intent.`package`.isNullOrEmpty() || uri.startsWith(APP_PREFIX))) {
                    val marketIntent = Intent(Intent.ACTION_VIEW)
                    marketIntent.data = (
                        MARKET_PREFIX + if (uri.startsWith(INTENT_PREFIX)) {
                            intent.`package`.toString()
                        } else {
                            uri.removePrefix(APP_PREFIX)
                        }
                        ).toUri()
                    marketIntent
                } else {
                    intent
                }
            } else {
                intent
            },
            PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun handleReplyHistory(builder: NotificationCompat.Builder, data: Map<String, String>) {
        val replies = data.entries
            .filter { it.key.startsWith(SOURCE_REPLY_HISTORY) }
            .sortedBy { it.key.substringAfter(SOURCE_REPLY_HISTORY).toInt() }
        if (replies.any()) {
            val history = replies.map { it.value }.reversed().toTypedArray() // Reverse to have latest replies first
            builder.setRemoteInputHistory(history)
            builder.setOnlyAlertOnce(true) // Overwrites user settings to match system defaults
        }
    }

    private fun requestDNDPermission() {
        val intent =
            Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)
        intent.flags = Intent.FLAG_ACTIVITY_NEW_TASK
        context.startActivity(intent)
    }

    private fun requestSystemAlertPermission() {
        val intent = Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            "package:${context.packageName}".toUri(),
        )
        intent.flags = Intent.FLAG_ACTIVITY_NEW_TASK
        context.startActivity(intent)
    }

    private fun requestNotificationPermission() {
        val intent = Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
        intent.flags = Intent.FLAG_ACTIVITY_NEW_TASK
        context.startActivity(intent)
    }

    private fun navigateAppDetails() {
        val intent = context.createSystemAppSettingsIntent()
        intent.flags = Intent.FLAG_ACTIVITY_NEW_TASK
        context.startActivity(intent)
    }

    private fun requestWriteSystemPermission() {
        val intent = Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS)
        intent.data = ("package:" + context.packageName).toUri()
        intent.flags = Intent.FLAG_ACTIVITY_NEW_TASK
        context.startActivity(intent)
    }

    private fun requestRuntimePermission(permission: String) {
        permissionRequestMediator.emitPermissionRequestEvent(permission)
    }

    private fun requestCameraPermission() = requestRuntimePermission(Manifest.permission.CAMERA)

    private fun requestMicPermission() = requestRuntimePermission(Manifest.permission.RECORD_AUDIO)

    private fun requestSetDefaultAssistant() {
        context.startActivity(
            defaultAssistantManager.getSetDefaultAssistantIntent().apply {
                flags =
                    Intent.FLAG_ACTIVITY_NEW_TASK
            },
        )
    }

    private fun getKeyEvent(key: String): Int {
        return when (key) {
            MEDIA_FAST_FORWARD -> KeyEvent.KEYCODE_MEDIA_FAST_FORWARD
            MEDIA_NEXT -> KeyEvent.KEYCODE_MEDIA_NEXT
            MEDIA_PAUSE -> KeyEvent.KEYCODE_MEDIA_PAUSE
            MEDIA_PLAY -> KeyEvent.KEYCODE_MEDIA_PLAY
            MEDIA_PLAY_PAUSE -> KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
            MEDIA_PREVIOUS -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
            MEDIA_REWIND -> KeyEvent.KEYCODE_MEDIA_REWIND
            MEDIA_STOP -> KeyEvent.KEYCODE_MEDIA_STOP
            else -> 0
        }
    }

    private fun processMediaCommand(data: Map<String, String>) {
        val title = data[MEDIA_COMMAND]
        val mediaSessionManager = context.getSystemService<MediaSessionManager>()!!
        val mediaList = mediaSessionManager.getActiveSessions(
            ComponentName(
                context,
                NotificationSensorManager::class.java,
            ),
        )
        var hasCorrectPackage = false
        if (mediaList.isNotEmpty()) {
            for (item in mediaList) {
                if (item.packageName == data[MEDIA_PACKAGE_NAME]) {
                    hasCorrectPackage = true
                    val mediaSessionController =
                        MediaController(context, item.sessionToken)
                    val success = mediaSessionController.dispatchMediaButtonEvent(
                        KeyEvent(
                            KeyEvent.ACTION_DOWN,
                            getKeyEvent(title!!),
                        ),
                    )
                    if (!success) {
                        mainScope.launch {
                            Timber.d(

                                "Posting notification as the command was not sent to the session",
                            )
                            sendNotification(data)
                        }
                    }
                }
            }
            if (!hasCorrectPackage) {
                mainScope.launch {
                    Timber.d(

                        "Posting notification as the package is not found in the list of media sessions",
                    )
                    sendNotification(data)
                }
            }
        } else {
            mainScope.launch {
                Timber.d("Posting notification as there are no active media sessions")
                sendNotification(data)
            }
        }
    }

    private fun processRingerMode(audioManager: AudioManager, title: String?) {
        when (title) {
            RM_NORMAL -> audioManager.ringerMode = AudioManager.RINGER_MODE_NORMAL
            RM_SILENT -> audioManager.ringerMode = AudioManager.RINGER_MODE_SILENT
            RM_VIBRATE -> audioManager.ringerMode = AudioManager.RINGER_MODE_VIBRATE
            else -> Timber.d("Skipping invalid command")
        }
    }

    private suspend fun processStreamVolume(audioManager: AudioManager, stream: String, volume: Int, serverId: String) {
        when (stream) {
            NotificationData.ALARM_STREAM -> adjustVolumeStream(AudioManager.STREAM_ALARM, volume, audioManager)
            NotificationData.MUSIC_STREAM -> adjustVolumeStream(AudioManager.STREAM_MUSIC, volume, audioManager)
            NotificationData.NOTIFICATION_STREAM -> adjustVolumeStream(
                AudioManager.STREAM_NOTIFICATION,
                volume,
                audioManager,
            )

            NotificationData.RING_STREAM -> adjustVolumeStream(AudioManager.STREAM_RING, volume, audioManager)
            NotificationData.CALL_STREAM -> adjustVolumeStream(AudioManager.STREAM_VOICE_CALL, volume, audioManager)
            NotificationData.SYSTEM_STREAM -> adjustVolumeStream(AudioManager.STREAM_SYSTEM, volume, audioManager)
            NotificationData.DTMF_STREAM -> adjustVolumeStream(AudioManager.STREAM_DTMF, volume, audioManager)
            NotificationData.ASSISTANT_STREAM -> if (SdkVersion.isAtLeast(Build.VERSION_CODES.CINNAMON_BUN)) {
                if (!defaultAssistantManager.isDefaultAssistant()) {
                    Timber.w("Cannot control assistant volume: app is not the default assistant")
                    notifyDefaultAssistant(command = "$COMMAND_VOLUME_LEVEL($stream)", serverId = serverId)
                    return
                }
                adjustVolumeStream(AudioManager.STREAM_ASSISTANT, volume, audioManager)
            } else {
                Timber.w("Cannot control assistant volume: Not supported by the current version of Android")
            }

            else -> Timber.d("Skipping command due to invalid channel stream ($stream)")
        }
    }

    private fun adjustVolumeStream(stream: Int, volume: Int, audioManager: AudioManager) {
        var volumeLevel = volume
        if (volumeLevel > audioManager.getStreamMaxVolume(stream)) {
            volumeLevel = audioManager.getStreamMaxVolume(stream)
        } else if (volumeLevel < 0) {
            volumeLevel = 0
        }
        audioManager.setStreamVolume(
            stream,
            volumeLevel,
            AudioManager.FLAG_SHOW_UI,
        )
    }

    private fun Intent.reachesOwnNonExportedActivity(): Boolean {
        val target = resolveActivityInfo(context.packageManager, 0) ?: return false
        return target.packageName == context.packageName && !target.exported
    }

    private fun Intent.reachesOwnNonExportedReceiver(): Boolean =
        context.packageManager.queryBroadcastReceivers(this, 0).any {
            it.activityInfo.packageName == context.packageName && !it.activityInfo.exported
        }

    private fun processActivityCommand(data: Map<String, String>) {
        try {
            val packageName = data[INTENT_PACKAGE_NAME]
            val action = data[INTENT_ACTION]
            val className = data[INTENT_CLASS_NAME]
            val intentUri = if (!data[INTENT_URI].isNullOrEmpty()) data[INTENT_URI]?.toUri() else null
            val intent = Intent(action)
            val type = data[INTENT_TYPE]
            intent.setDataAndType(intentUri, type)
            if (!className.isNullOrEmpty() && !packageName.isNullOrEmpty()) {
                intent.setClassName(packageName, className)
            }
            val extras = data[INTENT_EXTRAS]
            if (!extras.isNullOrEmpty()) {
                addExtrasToIntent(intent, extras)
            }
            intent.flags = Intent.FLAG_ACTIVITY_NEW_TASK
            if (!packageName.isNullOrEmpty()) {
                intent.setPackage(packageName)
            }
            if (intent.reachesOwnNonExportedActivity()) {
                FailFast.fail { "Blocked activity intent to a non-exported component of the app" }
                return
            }
            if (!packageName.isNullOrEmpty()) {
                context.startActivity(intent)
            } else if (intent.resolveActivity(context.packageManager) != null) {
                context.startActivity(intent)
            } else {
                mainScope.launch {
                    Timber.d(

                        "Posting notification as we do not have enough data to start the activity",
                    )
                    sendNotification(data)
                }
            }
        } catch (e: Exception) {
            Timber.e(e, "Unable to send activity intent please check command format")
            Handler(Looper.getMainLooper()).post {
                Toast.makeText(
                    context,
                    commonR.string.activity_intent_error,
                    Toast.LENGTH_LONG,
                ).show()
            }
        }
    }

    private fun openWebview(title: String?, data: Map<String, String>) {
        try {
            val serverId = data[THIS_SERVER_ID]!!.toInt()
            val intent = if (title.isNullOrEmpty()) {
                context.intentLaunchWithNavigateTo(FrontendTarget.Default, serverId)
            } else {
                context.intentLaunchWithNavigateTo(FrontendTarget.fromRawPath(title), serverId)
            }
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            intent.addFlags(Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
            intent.addFlags(Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS)
            context.startActivity(intent)
        } catch (e: Exception) {
            Timber.e(e, "Unable to open webview")
        }
    }

    private fun launchApp(data: Map<String, String>) {
        try {
            val launchIntent = context.packageManager.getLaunchIntentForPackage(data[PACKAGE_NAME]!!)
            if (launchIntent != null) {
                context.startActivity(launchIntent)
            } else {
                Timber.w("No intent to launch app found, opening app store")
                val marketIntent = Intent(Intent.ACTION_VIEW)
                marketIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                marketIntent.data = (MARKET_PREFIX + data[PACKAGE_NAME]).toUri()
                context.startActivity(marketIntent)
            }
        } catch (e: Exception) {
            Timber.e(e, "Unable to launch app")
            mainScope.launch { sendNotification(data) }
        }
    }

    private suspend fun setAppLock(data: Map<String, String>) {
        val appLockEnableValue = data[APP_LOCK_ENABLED]?.lowercase()?.toBooleanStrictOrNull()
        val appLockTimeoutValue = data[APP_LOCK_TIMEOUT]?.toIntOrNull()
        val homeBypassEnableValue = data[HOME_BYPASS_ENABLED]?.lowercase()?.toBooleanStrictOrNull()

        val canAuth = Authenticator.canAuthenticate(context)
        val serverId = data[THIS_SERVER_ID]!!.toInt()
        if (canAuth) {
            if (appLockEnableValue != null) {
                serverManager.authenticationRepository(serverId).setLockEnabled(appLockEnableValue)
            }
            if (appLockTimeoutValue != null) {
                serverManager.integrationRepository(serverId).sessionTimeOut(appLockTimeoutValue)
            }
            if (homeBypassEnableValue != null) {
                serverManager.authenticationRepository(serverId).setLockHomeBypassEnabled(homeBypassEnableValue)
            }
        } else {
            Timber.w("Not changing App-Lock settings. BiometricManager cannot Authenticate!")
            sendNotification(data)
        }
    }

    private suspend fun togglePersistentConnection(mode: String, serverId: Int) {
        when (mode.uppercase()) {
            WebsocketSetting.NEVER.name -> {
                settingsDao.get(serverId)?.let {
                    settingsDao.update(it.copy(websocketSetting = WebsocketSetting.NEVER))
                }
            }

            WebsocketSetting.ALWAYS.name -> {
                settingsDao.get(serverId)?.let {
                    settingsDao.update(it.copy(websocketSetting = WebsocketSetting.ALWAYS))
                }
            }

            WebsocketSetting.HOME_WIFI.name -> {
                settingsDao.get(serverId)?.let {
                    settingsDao.update(it.copy(websocketSetting = WebsocketSetting.HOME_WIFI))
                }
            }

            WebsocketSetting.SCREEN_ON.name -> {
                settingsDao.get(serverId)?.let {
                    settingsDao.update(it.copy(websocketSetting = WebsocketSetting.SCREEN_ON))
                }
            }
        }

        WebsocketManager.start(context)
    }

    private fun processScreenCommands(data: Map<String, String>): Boolean {
        val command = data[NotificationData.COMMAND]
        val contentResolver = context.contentResolver
        val success = Settings.System.putInt(
            contentResolver,
            when (data[NotificationData.MESSAGE].toString()) {
                COMMAND_SCREEN_BRIGHTNESS_LEVEL -> Settings.System.SCREEN_BRIGHTNESS
                COMMAND_AUTO_SCREEN_BRIGHTNESS -> Settings.System.SCREEN_BRIGHTNESS_MODE
                else -> Settings.System.SCREEN_OFF_TIMEOUT
            },
            when (data[NotificationData.MESSAGE].toString()) {
                COMMAND_SCREEN_BRIGHTNESS_LEVEL -> command!!.toInt().coerceIn(0, 255)
                COMMAND_AUTO_SCREEN_BRIGHTNESS -> {
                    if (command == DeviceCommandData.TURN_ON) {
                        Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC
                    } else {
                        Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL
                    }
                }

                else -> command!!.toInt()
            },
        )
        return success
    }

    private suspend fun notifyMissingPermission(type: String, serverId: String) {
        val appManager =
            context.getSystemService<ActivityManager>()
        val currentProcess = appManager?.runningAppProcesses
        if (currentProcess != null) {
            for (item in currentProcess) {
                if (context.applicationInfo.processName == item.processName) {
                    if (item.importance != ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND) {
                        val data = mutableMapOf(
                            NotificationData.MESSAGE to context.getString(commonR.string.missing_command_permission),
                            THIS_SERVER_ID to serverId,
                        )
                        sendNotification(data)
                    } else {
                        when (type) {
                            COMMAND_WEBVIEW, COMMAND_ACTIVITY, COMMAND_LAUNCH_APP -> requestSystemAlertPermission()

                            COMMAND_RINGER_MODE, COMMAND_DND, COMMAND_VOLUME_LEVEL -> requestDNDPermission()

                            COMMAND_MEDIA -> requestNotificationPermission()

                            COMMAND_BLUETOOTH -> {
                                Handler(Looper.getMainLooper()).post {
                                    Toast.makeText(
                                        context,
                                        context.getString(commonR.string.missing_bluetooth_permission),
                                        Toast.LENGTH_LONG,
                                    ).show()
                                }
                                navigateAppDetails()
                            }

                            COMMAND_SCREEN_BRIGHTNESS_LEVEL,
                            COMMAND_AUTO_SCREEN_BRIGHTNESS,
                            COMMAND_SCREEN_OFF_TIMEOUT,
                            -> requestWriteSystemPermission()

                            COMMAND_FLASHLIGHT -> requestCameraPermission()
                            COMMAND_WAKE_WORD_DETECTION -> requestMicPermission()
                        }
                    }
                }
            }
        }
    }

    private suspend fun notifyDefaultAssistant(command: String, serverId: String) {
        val appManager = context.getSystemService<ActivityManager>()
        val currentProcess = appManager?.runningAppProcesses
        if (currentProcess != null) {
            for (item in currentProcess) {
                if (context.applicationInfo.processName == item.processName) {
                    if (item.importance != ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND) {
                        val data = mutableMapOf(
                            NotificationData.MESSAGE to context.getString(
                                commonR.string.default_assistant_required,
                                command,
                            ),
                            THIS_SERVER_ID to serverId,
                        )
                        sendNotification(data)
                    } else {
                        requestSetDefaultAssistant()
                    }
                }
            }
        }
    }
}
