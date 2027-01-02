package io.homeassistant.companion.android.common.util

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothHeadset
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.annotation.MainThread
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import androidx.core.content.getSystemService
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import timber.log.Timber

/** How long to wait for the headset's own audio link after answering its voice request. */
private val LINK_TIMEOUT = 4.seconds

/** How long the audio system gets to route to the headset once its link is up. */
private val ROUTE_TIMEOUT = 2.seconds
private val POLL_INTERVAL = 50.milliseconds

/** The headset reports the route slightly before audio flows. */
private val SETTLE_DELAY = 200.milliseconds

/** Release this long after recording stops when no reply starts playing. */
private val RELEASE_FALLBACK = 15.seconds

/** Release this long after the reply has played, so its tail is not cut off. */
private val RELEASE_AFTER_REPLY = 800.milliseconds

/**
 * Routes an Assist session that a Bluetooth hands-free device started (headset, earbuds, a watch's
 * phone assistant) through that device: its microphone records, and the reply plays as call audio,
 * the only audio such devices play.
 *
 * The device asks for voice recognition (AT+BVRA) and Android starts the assistant with
 * `ACTION_VOICE_COMMAND`. The device then waits for the phone to answer with
 * [BluetoothHeadset.startVoiceRecognition], which also opens the call audio (SCO) link; without
 * that answer it times out ("unable to connect") and the phone's own microphone is used.
 *
 * Usage: [arm] when Assist is opened by `ACTION_VOICE_COMMAND`, [disarm] when it is opened or used
 * any other way. While armed, [acquire] at the start of each recording answers the device,
 * [awaitReady] before creating the recorder waits for the link, the reply player waits for
 * [awaitDecision] and reports [replyStarted] / [replyFinished], and [captureStopped] ends a session
 * without a reply. Unarmed, every call does nothing, so sessions started on the screen keep using
 * the phone even when a headset is connected.
 *
 * State changes happen on the main thread; [armed], [active] and [routed] may be read from any thread.
 */
object BluetoothVoiceRoute {
    private val handler by lazy { Handler(Looper.getMainLooper()) }
    private val releaseRunnable = Runnable { release() }

    private var audioManager: AudioManager? = null
    private var headsetSession: HeadsetVoiceSession? = null
    private var communicationDeviceSet = false
    private var captureDone = false
    private var replyInProgress = false
    private var decided = CompletableDeferred<Unit>().apply { complete(Unit) }

    /**
     * Whether the current Assist dialog was opened by a Bluetooth hands-free device. Stays set through
     * follow-up questions, so the dialog can close itself afterwards: nobody is holding the phone.
     */
    @Volatile
    var armed = false
        private set

    /** Whether a session is being routed to the Bluetooth device (its link may not be up yet). */
    @Volatile
    var active = false
        private set

    /** Whether the Bluetooth device's audio link is up and selected: record from it and reply to it. */
    @Volatile
    var routed = false
        private set

    /** Marks the Assist dialog as opened by a Bluetooth hands-free device (`ACTION_VOICE_COMMAND`). */
    @MainThread
    fun arm() {
        armed = true
    }

    /** Marks the Assist dialog as opened or used another way; ends a routed session. */
    @MainThread
    fun disarm() {
        armed = false
        release()
    }

    /**
     * Starts routing the coming recording through the Bluetooth device, when [armed] and one is
     * connected. Only answers the device's voice request: selecting the communication device right
     * away makes the audio system open its own SCO link ("virtual call"), which stops the voice
     * recognition session again, and both links fail. [awaitReady] selects it once the link is up.
     */
    @MainThread
    fun acquire(context: Context) {
        // A session still winding down (reply delay or fallback timer) must not swallow this one
        release()
        val am = context.getSystemService<AudioManager>()
        val sco = if (armed && am != null && SdkVersion.isAtLeast(Build.VERSION_CODES.S)) am.scoDevice() else null
        if (sco == null) return
        audioManager = am
        captureDone = false
        decided = CompletableDeferred()
        active = true
        // AudioDeviceInfo.address was added in API 28. The SCO device is only available
        // on API 31+, but keep the explicit platform guard for lint and API 24 compatibility.
        val address = if (SdkVersion.isAtLeast(Build.VERSION_CODES.P)) sco.address else return
        Timber.d("Routing Assist through Bluetooth hands-free audio")
        headsetSession = HeadsetVoiceSession(address).also { it.start(context.applicationContext) }
    }

    /**
     * Waits until the Bluetooth link carries audio and routes to it, or gives up and leaves the
     * session on the phone, then sets [routed]. Returns immediately when no session is being routed.
     */
    suspend fun awaitReady() {
        if (!active || !SdkVersion.isAtLeast(Build.VERSION_CODES.S)) return
        withContext(Dispatchers.Main) {
            val am = audioManager
            val session = headsetSession
            if (!active || am == null || session == null) return@withContext
            val linkUp = withTimeoutOrNull(LINK_TIMEOUT) { session.awaitLink() } == true
            // A newer session may have replaced this one while waiting
            if (headsetSession !== session) return@withContext
            if (!linkUp) {
                // The device did not take the voice session (for example a follow-up question after a
                // watch closed its assistant) or its link did not come up. Selecting the device now
                // would start a call link the device did not ask for: use the phone instead.
                Timber.d("No audio link from the headset, using the phone")
                release()
                return@withContext
            }
            selectCommunicationDevice(am)
            val ready = withTimeoutOrNull(ROUTE_TIMEOUT) { am.awaitScoRoute() } == true
            if (headsetSession !== session) return@withContext
            routed = ready
            decided.complete(Unit)
            if (!ready) {
                Timber.w("Bluetooth audio route did not come up, using the phone")
                release()
            }
        }
    }

    /**
     * Suspends until the current session knows whether it is [routed], so a reply player created
     * before that picks the right audio type. Returns at once when no session is being routed.
     */
    suspend fun awaitDecision() {
        if (!active) return
        withTimeoutOrNull(LINK_TIMEOUT + ROUTE_TIMEOUT + SETTLE_DELAY) { decided.await() }
    }

    /**
     * Recording stopped; releases after [RELEASE_FALLBACK] unless a reply starts. May be called from
     * any thread.
     */
    fun captureStopped() {
        if (!active) return
        handler.post {
            if (active) {
                captureDone = true
                if (!replyInProgress) releaseAfter(RELEASE_FALLBACK)
            }
        }
    }

    /** A reply started playing: the session stays until [replyFinished]. */
    @MainThread
    fun replyStarted() {
        if (active) {
            replyInProgress = true
            handler.removeCallbacks(releaseRunnable)
        }
    }

    /**
     * A reply finished playing, or its player was closed. Releases shortly after, but only once the
     * current session has stopped recording: the previous reply's player closing while a new
     * session records must not end the new one.
     */
    @MainThread
    fun replyFinished() {
        if (!active) return
        replyInProgress = false
        if (captureDone) releaseAfter(RELEASE_AFTER_REPLY)
    }

    /** Ends the routed session and restores normal audio routing. */
    @MainThread
    fun release() {
        // A release is only ever scheduled while active
        if (!active) return
        handler.removeCallbacks(releaseRunnable)
        Timber.d("Releasing Bluetooth voice route")
        headsetSession?.close()
        headsetSession = null
        if (communicationDeviceSet && SdkVersion.isAtLeast(Build.VERSION_CODES.S)) {
            audioManager?.clearCommunicationDevice()
        }
        communicationDeviceSet = false
        captureDone = false
        replyInProgress = false
        routed = false
        active = false
        decided.complete(Unit)
    }

    private fun releaseAfter(delay: Duration) {
        handler.removeCallbacks(releaseRunnable)
        handler.postDelayed(releaseRunnable, delay.inWholeMilliseconds)
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private fun selectCommunicationDevice(am: AudioManager) {
        val sco = am.scoDevice() ?: return
        communicationDeviceSet = try {
            am.setCommunicationDevice(sco)
        } catch (e: IllegalArgumentException) {
            Timber.w(e, "Failed to select Bluetooth communication device")
            false
        }
    }
}

@RequiresApi(Build.VERSION_CODES.S)
private fun AudioManager.scoDevice(): AudioDeviceInfo? =
    availableCommunicationDevices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO }

@RequiresApi(Build.VERSION_CODES.S)
private suspend fun AudioManager.awaitScoRoute(): Boolean {
    while (communicationDevice?.type != AudioDeviceInfo.TYPE_BLUETOOTH_SCO) delay(POLL_INTERVAL)
    delay(SETTLE_DELAY)
    Timber.d("Bluetooth audio ready")
    return true
}

/**
 * One answer to a hands-free device's voice request: connects to the headset profile, starts voice
 * recognition on the device with [address] (which opens its audio link) and stops it again on
 * [close]. Main thread only.
 */
@SuppressLint("MissingPermission") // checked in start, and handled as SecurityException
private class HeadsetVoiceSession(private val address: String) {
    private var adapter: BluetoothAdapter? = null
    private var proxy: BluetoothProfile? = null
    private var headset: BluetoothHeadset? = null
    private var device: BluetoothDevice? = null
    private var pending = false
    private var started = false
    private var closed = false

    fun start(context: Context) {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            Timber.i("No BLUETOOTH_CONNECT permission, cannot answer the headset's voice request")
            return
        }
        val bluetoothAdapter = context.getSystemService<BluetoothManager>()?.adapter ?: return
        adapter = bluetoothAdapter
        pending = true
        val requested = bluetoothAdapter.getProfileProxy(context, listener, BluetoothProfile.HEADSET)
        if (!requested) {
            pending = false
            Timber.w("Failed to get the Bluetooth headset profile")
        }
    }

    /** Returns whether the device's audio link came up; false when it did not take the session. */
    suspend fun awaitLink(): Boolean {
        while (pending || started) {
            if (started && isAudioConnected()) return true
            delay(POLL_INTERVAL)
        }
        return false
    }

    fun close() {
        closed = true
        pending = false
        val hs = headset
        val dev = device
        if (started && hs != null && dev != null) {
            try {
                hs.stopVoiceRecognition(dev)
            } catch (e: SecurityException) {
                Timber.w(e, "Failed to stop voice recognition on the headset")
            }
        }
        started = false
        headset = null
        proxy?.let { adapter?.closeProfileProxy(BluetoothProfile.HEADSET, it) }
        proxy = null
    }

    private val listener = object : BluetoothProfile.ServiceListener {
        override fun onServiceConnected(profile: Int, connected: BluetoothProfile) {
            proxy = connected
            if (closed) {
                // The session ended before the profile connected
                close()
                return
            }
            headset = connected as BluetoothHeadset
            startOn(connected)
        }

        override fun onServiceDisconnected(profile: Int) {
            headset = null
            pending = false
            started = false
        }
    }

    private fun startOn(hs: BluetoothHeadset) {
        pending = false
        try {
            // The device that asked is the one the audio system offers for calls
            val dev = hs.connectedDevices.firstOrNull { it.address == address } ?: return
            device = dev
            started = hs.startVoiceRecognition(dev)
            Timber.d("Voice recognition started on the headset: $started")
        } catch (e: SecurityException) {
            Timber.w(e, "Failed to start voice recognition on the headset")
        }
    }

    private fun isAudioConnected(): Boolean = try {
        val hs = headset
        val dev = device
        hs != null && dev != null && hs.isAudioConnected(dev)
    } catch (e: SecurityException) {
        Timber.w(e, "Failed to read the headset audio state")
        false
    }
}
