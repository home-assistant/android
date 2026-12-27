package io.homeassistant.companion.android.common.notifications

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.RingtoneManager
import android.os.Build
import android.text.Spanned
import android.util.TypedValue
import androidx.annotation.RequiresApi
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.IconCompat
import androidx.core.graphics.toColorInt
import androidx.core.text.HtmlCompat
import com.vdurmont.emoji.EmojiParser
import io.github.timoptr.mdiicons.Mdi
import io.github.timoptr.mdiicons.toBitmap
import io.homeassistant.companion.android.common.R
import io.homeassistant.companion.android.common.util.CHANNEL_GENERAL
import io.homeassistant.companion.android.common.util.MDI_PREFIX
import io.homeassistant.companion.android.common.util.SdkVersion
import io.homeassistant.companion.android.common.util.cancel
import io.homeassistant.companion.android.common.util.fromHaName
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import timber.log.Timber

object NotificationData {
    const val TAG = "MessagingService"
    const val TITLE = "title"
    const val MESSAGE = "message"
    const val WEBHOOK_ID = "webhook_id"
    const val GROUP_PREFIX = "group_"
    const val CHANNEL = "channel"
    const val IMPORTANCE = "importance"
    const val LED_COLOR = "ledColor"
    const val COLOR = "color"
    const val VIBRATION_PATTERN = "vibrationPattern"
    const val NOTIFICATION_ICON = "notification_icon"
    const val NOTIFICATION_ICON_COLOR = "notification_icon_color"
    const val ALERT_ONCE = "alert_once"
    const val INSISTENT = "insistent"
    const val COMMAND = "command"

    // Channel streams
    const val ALARM_STREAM = "alarm_stream"
    const val ALARM_STREAM_MAX = "alarm_stream_max"
    const val MUSIC_STREAM = "music_stream"
    const val NOTIFICATION_STREAM = "notification_stream"
    const val RING_STREAM = "ring_stream"
    const val SYSTEM_STREAM = "system_stream"
    const val CALL_STREAM = "call_stream"
    const val DTMF_STREAM = "dtmf_stream"

    const val MEDIA_STREAM = "media_stream"
    const val ASSISTANT_STREAM = "assistant_stream"
    val ALARM_STREAMS = listOf(ALARM_STREAM, ALARM_STREAM_MAX)

    // special action constants
    const val CLEAR_NOTIFICATION = "clear_notification"
}

fun createChannelID(channelName: String): String {
    return channelName
        .trim()
        .lowercase(Locale.ROOT)
        .replace(" ", "_")
}

fun handleChannel(
    context: Context,
    notificationManagerCompat: NotificationManagerCompat,
    data: Map<String, String>,
): String {
    // Define some values for a default channel
    var channelID = CHANNEL_GENERAL
    var channelName = context.getString(R.string.general)

    if (!data[NotificationData.CHANNEL].isNullOrEmpty()) {
        channelID = createChannelID(data[NotificationData.CHANNEL].toString())
        channelName = data[NotificationData.CHANNEL].toString().trim()
    }

    // Since android Oreo notification channel is needed.
    if (SdkVersion.isAtLeast(Build.VERSION_CODES.O)) {
        val channel = NotificationChannel(
            channelID,
            channelName,
            handleImportance(data),
        )

        if (channelName == NotificationData.ALARM_STREAM) {
            handleChannelSound(context, channel)
        }

        setChannelLedColor(context, data, channel)
        setChannelVibrationPattern(data, channel)
        notificationManagerCompat.createNotificationChannel(channel)
    }
    return channelID
}

fun handleImportance(data: Map<String, String>): Int {
    return when (data[NotificationData.IMPORTANCE]) {
        "high" -> NotificationManager.IMPORTANCE_HIGH
        "low" -> NotificationManager.IMPORTANCE_LOW
        "max" -> NotificationManager.IMPORTANCE_MAX
        "min" -> NotificationManager.IMPORTANCE_MIN
        else -> NotificationManager.IMPORTANCE_DEFAULT
    }
}

@RequiresApi(Build.VERSION_CODES.O)
fun handleChannelSound(context: Context, channel: NotificationChannel) {
    val audioAttributes = AudioAttributes.Builder()
        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
        .setFlags(AudioAttributes.FLAG_AUDIBILITY_ENFORCED)
        .setLegacyStreamType(AudioManager.STREAM_ALARM)
        .setUsage(AudioAttributes.USAGE_ALARM)
        .build()
    channel.setSound(
        RingtoneManager.getActualDefaultRingtoneUri(
            context,
            RingtoneManager.TYPE_ALARM,
        )
            ?: RingtoneManager.getActualDefaultRingtoneUri(
                context,
                RingtoneManager.TYPE_RINGTONE,
            ),
        audioAttributes,
    )
}

fun setChannelLedColor(context: Context, data: Map<String, String>, channel: NotificationChannel) {
    if (SdkVersion.isAtLeast(Build.VERSION_CODES.O)) {
        val ledColor = data[NotificationData.LED_COLOR]
        if (!ledColor.isNullOrBlank()) {
            channel.enableLights(true)
            channel.lightColor = parseColor(context, ledColor, R.color.colorPrimary)
        }
    }
}

fun setChannelVibrationPattern(data: Map<String, String>, channel: NotificationChannel) {
    if (SdkVersion.isAtLeast(Build.VERSION_CODES.O)) {
        val vibrationPattern = data[NotificationData.VIBRATION_PATTERN]
        val arrVibrationPattern = parseVibrationPattern(vibrationPattern)
        if (arrVibrationPattern.isNotEmpty()) {
            channel.vibrationPattern = arrVibrationPattern
        }
    }
}

fun parseVibrationPattern(vibrationPattern: String?): LongArray {
    if (!vibrationPattern.isNullOrBlank()) {
        val pattern = vibrationPattern.split(",").toTypedArray()
        val list = mutableListOf<Long>()
        pattern.forEach {
            val ms = it.trim().toLongOrNull()
            if (ms != null) {
                list.add(ms)
            }
        }
        if (list.isNotEmpty()) {
            return list.toLongArray()
        }
    }
    return LongArray(0)
}

fun parseColor(context: Context, colorString: String?, default: Int): Int {
    if (!colorString.isNullOrBlank()) {
        try {
            return colorString.toColorInt()
        } catch (e: Exception) {
            Timber.tag(NotificationData.TAG).e(e, "Unable to parse color")
        }
    }
    return ContextCompat.getColor(context, default)
}

private const val SMALL_ICON_SIZE_DP = 24f

fun handleSmallIcon(context: Context, builder: NotificationCompat.Builder, data: Map<String, String>) {
    val notificationIcon = data[NotificationData.NOTIFICATION_ICON] ?: ""
    val icon = if (notificationIcon.startsWith(MDI_PREFIX)) Mdi.fromHaName(notificationIcon) else null
    if (icon != null) {
        val sizePx = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            SMALL_ICON_SIZE_DP,
            context.resources.displayMetrics,
        ).toInt()
        builder.setSmallIcon(IconCompat.createWithBitmap(icon.toBitmap(sizePx, Color.WHITE)))
        builder.extras.putBoolean(NotificationCompat.EXTRA_PREFER_SMALL_ICON, true)
    } else {
        builder.setSmallIcon(R.drawable.ic_stat_ic_notification)
    }
}

suspend fun getGroupNotificationBuilder(
    context: Context,
    channelId: String,
    group: String,
    data: Map<String, String>,
): NotificationCompat.Builder {
    val groupNotificationBuilder = NotificationCompat.Builder(context, channelId)
        .setStyle(
            NotificationCompat.BigTextStyle()
                .setSummaryText(
                    prepareText(group.substring(NotificationData.GROUP_PREFIX.length)),
                ),
        )
        .setGroup(group)
        .setGroupSummary(true)

    // A summary that alerts replaces the sound of its child, which would end the loop of an insistent one
    if (data[NotificationData.ALERT_ONCE].toBoolean() || data[NotificationData.INSISTENT].toBoolean()) {
        groupNotificationBuilder.setGroupAlertBehavior(NotificationCompat.GROUP_ALERT_CHILDREN)
    }
    handleColor(context, groupNotificationBuilder, data)
    handleSmallIcon(context, groupNotificationBuilder, data)
    return groupNotificationBuilder
}

// Emoji parser can trigger a read from the disk so it needs to happen on IO
suspend fun prepareText(text: String): Spanned = withContext(Dispatchers.IO) {
    // Replace control char \r\n, \r, \n and also \r\n, \r, \n as text literals in strings to <br>
    val brText = text.replace("(\r\n|\r|\n)|(\\\\r\\\\n|\\\\r|\\\\n)".toRegex(), "<br>")
    val emojiParsedText = EmojiParser.parseToUnicode(brText)
    return@withContext HtmlCompat.fromHtml(emojiParsedText, HtmlCompat.FROM_HTML_MODE_LEGACY)
}

fun handleColor(context: Context, builder: NotificationCompat.Builder, data: Map<String, String>) {
    val colorString = data[NotificationData.NOTIFICATION_ICON_COLOR] ?: data[NotificationData.COLOR]
    val color = parseColor(context, colorString, R.color.colorPrimary)
    builder.color = color
    if (colorString != null) {
        builder.extras.putBoolean(NotificationCompat.EXTRA_PREFER_SMALL_ICON, true)
    }
}

suspend fun handleText(builder: NotificationCompat.Builder, data: Map<String, String>) {
    data[NotificationData.TITLE]?.let {
        builder.setContentTitle(prepareText(it))
    }
    data[NotificationData.MESSAGE]?.let {
        val text = prepareText(it)
        builder.setContentText(text)
        builder.setStyle(NotificationCompat.BigTextStyle().bigText(text))
    }
}

fun clearNotification(context: Context, tag: String) {
    Timber.tag(NotificationData.TAG).d("Clearing notification with tag: $tag")
    val notificationManagerCompat = NotificationManagerCompat.from(context)
    val messageId = tag.hashCode()
    notificationManagerCompat.cancel(tag, messageId, true)
}

fun handleDeleteIntent(
    context: Context,
    builder: NotificationCompat.Builder,
    data: Map<String, String>,
    messageId: Int,
    group: String?,
    groupId: Int,
    databaseId: Long?,
) {
    val deleteIntent = Intent(context, NotificationDeleteReceiver::class.java).apply {
        putExtra(NotificationDeleteReceiver.EXTRA_DATA, HashMap(data))
        putExtra(NotificationDeleteReceiver.EXTRA_NOTIFICATION_GROUP, group)
        putExtra(NotificationDeleteReceiver.EXTRA_NOTIFICATION_GROUP_ID, groupId)
        putExtra(NotificationDeleteReceiver.EXTRA_NOTIFICATION_DB, databaseId)
    }
    val deletePendingIntent = PendingIntent.getBroadcast(
        context,
        messageId,
        deleteIntent,
        PendingIntent.FLAG_CANCEL_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )
    builder.setDeleteIntent(deletePendingIntent)
}

/**
 * Mirrors the hidden `Notification.FLAG_AUTOGROUP_SUMMARY` system API. Android sets it on every summary it
 * creates when auto-grouping an app's notifications since auto-grouping was introduced in API 24, both for the
 * `ranker_group` group and the `Aggregate_*` groups of Android 16+.
 *
 * Defined in [Notification.java](https://cs.android.com/android/platform/superproject/main/+/03b7b057c4e76cafc1f96d349adcd60ac0320a5e:frameworks/base/core/java/android/app/Notification.java;l=708).
 */
const val FLAG_AUTOGROUP_SUMMARY = 0x00000400

/**
 * Whether this notification is a group summary that Android generated on behalf of the app.
 *
 * Such summaries carry no content of their own and are posted right after the real notification, so reporting
 * them would replace the real notification data with an empty one.
 */
fun Notification.isSystemGeneratedGroupSummary(): Boolean = (flags and FLAG_AUTOGROUP_SUMMARY) != 0
