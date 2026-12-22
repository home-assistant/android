package io.homeassistant.companion.android.util

import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Base64
import android.webkit.MimeTypeMap
import androidx.annotation.RequiresApi
import androidx.annotation.VisibleForTesting
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import dagger.hilt.android.qualifiers.ApplicationContext
import io.homeassistant.companion.android.common.R as commonR
import io.homeassistant.companion.android.common.util.CHANNEL_DOWNLOADS
import io.homeassistant.companion.android.common.util.SdkVersion
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.coroutineContext
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import timber.log.Timber

/** Saves inline data and streamed downloads to public storage and reports completion. */
@Singleton
class DownloadFileWriter @VisibleForTesting constructor(
    private val context: Context,
    private val ioDispatcher: CoroutineDispatcher,
) {

    @Inject
    constructor(@ApplicationContext context: Context) : this(context, Dispatchers.IO)

    /**
     * Decodes a data URI, writes the content to the Downloads directory, and shows a notification
     * indicating success or failure.
     *
     * @param url The data URI to save
     * @param mimetype The MIME type of the content (falls back to extracting from the URI if blank)
     * @param filename Optional filename; a timestamped name is generated if null or blank
     */
    suspend fun saveDataUri(url: String, mimetype: String, filename: String? = null) {
        val mime = mimetype.ifBlank {
            url.removePrefix("data:").split(";")[0].ifBlank {
                "text/plain"
            }
        }
        val result = writeDataUriToFile(url, mime, filename)

        showDownloadNotification(url.hashCode(), filename, mime, result)
    }

    internal fun showDownloadNotification(notificationId: Int, filename: String?, mime: String, result: Uri?): Boolean {
        val notifications = NotificationManagerCompat.from(context)
        if (!notifications.areNotificationsEnabled() || !prepareNotificationChannel(notifications)) return false

        val notification = NotificationCompat.Builder(context, CHANNEL_DOWNLOADS)
            .setContentTitle(filename ?: context.getString(commonR.string.downloads_unnamed_file))
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setAutoCancel(true)
        if (result != null) {
            notification.setContentText(context.getString(commonR.string.downloads_complete))

            val sendIntent = Intent(Intent.ACTION_VIEW).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION
                setDataAndType(result, mime)
            }
            notification.setContentIntent(
                PendingIntent.getActivity(
                    context,
                    0,
                    sendIntent,
                    PendingIntent.FLAG_CANCEL_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                ),
            )
        } else {
            notification.setContentText(context.getString(commonR.string.downloads_failed))
        }

        return try {
            notifications.notify(notificationId, notification.build())
            true
        } catch (e: SecurityException) {
            Timber.w("Unable to show download notification (${e.javaClass.simpleName})")
            false
        }
    }

    private suspend fun writeDataUriToFile(url: String, mimetype: String, filename: String?): Uri? =
        withContext(ioDispatcher) {
            try {
                val decodedBytes = if (url.split(",")[0].endsWith("base64")) {
                    val base64EncodedString = url.substring(url.indexOf(",") + 1)
                    Base64.decode(base64EncodedString, Base64.DEFAULT)
                } else {
                    Uri.decode(url.substring(url.indexOf(",") + 1)).toByteArray()
                }

                val fileName = if (!filename.isNullOrBlank()) {
                    filename
                } else {
                    // URLUtil doesn't handle data URIs correctly, so we have to use a generic filename
                    var generated = "Home Assistant ${SimpleDateFormat(
                        "yyyy-MM-dd HH:mm:ss",
                        Locale.getDefault(),
                    ).format(Date())}"
                    MimeTypeMap.getSingleton().getExtensionFromMimeType(mimetype)?.let { extension ->
                        generated += ".$extension"
                    }
                    generated
                }

                writeDownload(fileName, mimetype) { output -> output.write(decodedBytes) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.e(e, "Exception while writing file from data URI")
                return@withContext null
            }
        }

    /** Writes a file on the IO dispatcher and makes it visible only after the writer succeeds. */
    internal suspend fun writeDownload(filename: String, mimetype: String, write: (OutputStream) -> Unit): Uri =
        withContext(ioDispatcher) {
            val name = filename.substringAfterLast('/').substringAfterLast('\\')
            require(name.isNotBlank() && name != "." && name != "..") { "Invalid download filename" }
            if (SdkVersion.isAtLeast(Build.VERSION_CODES.Q)) {
                writeToMediaStore(name, mimetype, write)
            } else {
                writeToLegacyDownloads(name, mimetype, write)
            }
        }

    // Automotive starts at API 29, but the phone app also compiles this helper for earlier versions.
    @SuppressLint("ObsoleteSdkInt")
    @RequiresApi(Build.VERSION_CODES.Q)
    private suspend fun writeToMediaStore(name: String, mime: String, write: (OutputStream) -> Unit): Uri =
        with(context.contentResolver) {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, name)
                put(MediaStore.Downloads.MIME_TYPE, mime)
                put(MediaStore.Downloads.IS_PENDING, true)
            }
            val uri = insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: throw IOException("Unable to create download")
            var published = false
            try {
                val output = openOutputStream(uri) ?: throw IOException("Unable to open download")
                output.use(write)
                coroutineContext.ensureActive()
                val ready = ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, false) }
                if (update(uri, ready, null, null) != 1) throw IOException("Unable to publish download")
                published = true
                uri
            } finally {
                if (!published) delete(uri, null, null)
            }
        }

    private suspend fun writeToLegacyDownloads(name: String, mime: String, write: (OutputStream) -> Unit): Uri {
        val downloads = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        downloads.mkdirs()
        val partial = File.createTempFile(".download-", ".part", downloads)
        try {
            partial.outputStream().use(write)
            coroutineContext.ensureActive()
            val file = reserveDownloadFile(downloads, name)
            if (!partial.renameTo(file)) {
                file.delete()
                throw IOException("Unable to publish download")
            }
            var indexed = false
            try {
                val uri = scanAndGetDownload(file.absolutePath, mime) ?: throw IOException("Unable to index download")
                indexed = true
                return uri
            } finally {
                if (!indexed) file.delete()
            }
        } finally {
            partial.delete()
        }
    }

    private fun reserveDownloadFile(directory: File, name: String): File {
        val file = File(directory, name)
        if (file.createNewFile()) return file
        val base = name.substringBeforeLast('.').takeIf { it.isNotEmpty() } ?: name
        val extension = name.removePrefix(base)
        return File.createTempFile("${base.padEnd(MIN_TEMP_PREFIX_LENGTH, '_')}-", extension, directory)
    }

    private suspend fun scanAndGetDownload(path: String, mimetype: String) = suspendCoroutine<Uri?> { cont ->
        MediaScannerConnection.scanFile(
            context,
            arrayOf(path),
            arrayOf(mimetype),
        ) { _, uri ->
            cont.resume(uri)
        }
    }

    private fun prepareNotificationChannel(notificationManager: NotificationManagerCompat): Boolean {
        if (!SdkVersion.isAtLeast(Build.VERSION_CODES.O)) return true

        val channel = NotificationChannel(
            CHANNEL_DOWNLOADS,
            context.getString(commonR.string.downloads),
            NotificationManager.IMPORTANCE_DEFAULT,
        )
        notificationManager.createNotificationChannel(channel)
        return notificationManager.getNotificationChannel(CHANNEL_DOWNLOADS)?.importance !=
            NotificationManager.IMPORTANCE_NONE
    }

    private companion object {
        const val MIN_TEMP_PREFIX_LENGTH = 3
    }
}
