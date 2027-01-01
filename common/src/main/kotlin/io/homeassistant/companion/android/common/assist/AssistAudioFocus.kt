package io.homeassistant.companion.android.common.assist

import android.content.Context
import android.media.AudioManager
import androidx.media.AudioAttributesCompat
import androidx.media.AudioFocusRequestCompat
import androidx.media.AudioManagerCompat
import io.homeassistant.companion.android.common.util.BluetoothVoiceRoute
import io.homeassistant.companion.android.common.util.SdkVersion
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import timber.log.Timber

interface AssistAudioFocus {

    /**
     * Request audio focus for the pipeline.
     */
    fun requestFocus()

    /**
     * Abandon audio focus previously requested via [requestFocus].
     */
    fun abandonFocus()

    /**
     * Prefer a connected Bluetooth hands-free communication device for microphone input.
     *
     * Returns false when the platform or a suitable device is unavailable. The default
     * implementation preserves existing behavior for strategies that do not support routing.
     */
    suspend fun preferBluetoothCommunicationDevice(): Boolean = false

    /** Release a Bluetooth communication route selected for the current Assist session. */
    fun clearBluetoothCommunicationDevice() {}
}

/**
 * Manages transient-exclusive audio focus for the Assist pipeline.
 *
 * Requests focus with [AudioAttributesCompat.USAGE_ASSISTANT] so that media players
 * duck or pause while the assistant is active. Call [requestFocus] when the pipeline
 * starts recording and [abandonFocus] when the pipeline completes.
 *
 * @param audioManager System audio manager. When `null`, both methods are no-ops,
 *   which allows callers to gracefully handle a missing audio service.
 */
class AssistAudioFocusImpl(
    private val audioManager: AudioManager?,
    private val context: Context? = null
) :
    AssistAudioFocus {

    private var focusRequest: AudioFocusRequestCompat? = null
    private val focusListener = AudioManager.OnAudioFocusChangeListener { /* Not used */ }

    /**
     * Requests transient-exclusive audio focus for the Assist pipeline.
     *
     * The first call lazily creates the [AudioFocusRequestCompat]; subsequent calls
     * reuse the same request. Does nothing when [audioManager] is `null`.
     */
    override fun requestFocus() {
        context?.let { BluetoothVoiceRoute.acquire(it) }
        if (audioManager == null) return
        if (focusRequest == null) {
            focusRequest = AudioFocusRequestCompat.Builder(AudioManagerCompat.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE).run {
                setAudioAttributes(
                    AudioAttributesCompat.Builder().run {
                        setUsage(AudioAttributesCompat.USAGE_ASSISTANT)
                        setContentType(AudioAttributesCompat.CONTENT_TYPE_SPEECH)
                        build()
                    },
                )
                setOnAudioFocusChangeListener(focusListener)
                build()
            }
        }

        focusRequest?.let {
            try {
                AudioManagerCompat.requestAudioFocus(audioManager, it)
            } catch (e: Exception) {
                Timber.w(e, "Failed to request audio focus")
            }
        }
    }

    /**
     * Abandons audio focus previously requested via [requestFocus].
     *
     * Does nothing when [audioManager] is `null` or [requestFocus] was never called.
     */
    override fun abandonFocus() {
        if (context != null) BluetoothVoiceRoute.captureStopped()
        if (audioManager != null && focusRequest != null) {
            AudioManagerCompat.abandonAudioFocusRequest(audioManager, focusRequest!!)
        }
    }

    private var selectedCommunicationDeviceId: Int? = null

    /**
     * Routes communication audio through a connected Bluetooth hands-free device.
     *
     * Android 12 (API 31) and newer automatically select the matching input when a
     * communication output device is selected. Older Android versions keep the existing
     * microphone routing. Only Bluetooth SCO devices are selected here because they
     * expose the hands-free microphone profile used by motorcycle intercoms.
     */
    override suspend fun preferBluetoothCommunicationDevice(): Boolean = try {
        val manager = audioManager
        if (SdkVersion.isAtLeast(android.os.Build.VERSION_CODES.S) && manager != null) {
            val bluetoothDevice = manager.availableCommunicationDevices.firstOrNull {
                it.type == android.media.AudioDeviceInfo.TYPE_BLUETOOTH_SCO
            }
            when {
                bluetoothDevice == null -> false
                manager.communicationDevice?.id == bluetoothDevice.id -> true
                manager.setCommunicationDevice(bluetoothDevice) -> {
                    selectedCommunicationDeviceId = bluetoothDevice.id
                    val active = withTimeoutOrNull(5.seconds) {
                        while (manager.communicationDevice?.id != bluetoothDevice.id) {
                            delay(50)
                        }
                        true
                    } ?: false
                    if (active) {
                        Timber.i("Bluetooth communication device is active for Assist microphone")
                    } else {
                        Timber.w("Timed out waiting for Bluetooth communication device to become active")
                    }
                    active
                }
                else -> {
                    Timber.w("Android rejected Bluetooth communication device for Assist microphone")
                    false
                }
            }
        } else {
            false
        }
    } catch (e: SecurityException) {
        Timber.w(e, "Missing permission to select Bluetooth communication device")
        false
    } catch (e: IllegalArgumentException) {
        Timber.w(e, "Unable to select Bluetooth communication device")
        false
    }

    /**
     * Clears only the communication route selected by this instance. If another component
     * has since changed the route, it is left untouched.
     */
    override fun clearBluetoothCommunicationDevice() {
        val manager = audioManager
        val selectedId = selectedCommunicationDeviceId
        selectedCommunicationDeviceId = null

        if (
            manager != null &&
            selectedId != null &&
            SdkVersion.isAtLeast(android.os.Build.VERSION_CODES.S)
        ) {
            try {
                if (manager.communicationDevice?.id == selectedId) {
                    manager.clearCommunicationDevice()
                    Timber.i("Cleared Bluetooth communication device selected for Assist")
                }
            } catch (e: SecurityException) {
                Timber.w(e, "Missing permission to clear Bluetooth communication device")
            }
        }
    }
}
