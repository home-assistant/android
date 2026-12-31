package io.homeassistant.companion.android.common.assist

import android.media.AudioManager
import androidx.media.AudioManagerCompat
import io.homeassistant.companion.android.common.util.SdkVersion
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import io.mockk.verify
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

class AssistAudioFocusImplTest {

    private lateinit var audioManager: AudioManager

    @BeforeEach
    fun setUp() {
        SdkVersion.sdkInt = 31
        audioManager = mockk(relaxed = true)

        mockkStatic(AudioManagerCompat::class)
        every { AudioManagerCompat.requestAudioFocus(any(), any()) } returns AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        every { AudioManagerCompat.abandonAudioFocusRequest(any(), any()) } returns AudioManager.AUDIOFOCUS_REQUEST_GRANTED
    }

    @AfterEach
    fun tearDown() {
        SdkVersion.resetSdkInt()
        unmockkStatic(AudioManagerCompat::class)
    }

    @Test
    fun `Given audio manager When requestFocus called Then requests audio focus`() {
        val helper = AssistAudioFocusImpl(audioManager)

        helper.requestFocus()

        verify { AudioManagerCompat.requestAudioFocus(audioManager, any()) }
    }

    @Test
    fun `Given audio manager When abandonFocus called after requestFocus Then abandons audio focus`() {
        val helper = AssistAudioFocusImpl(audioManager)

        helper.requestFocus()
        helper.abandonFocus()

        verify { AudioManagerCompat.abandonAudioFocusRequest(audioManager, any()) }
    }

    @Test
    fun `Given no audio manager When requestFocus called Then does not request focus`() {
        val helper = AssistAudioFocusImpl(audioManager = null)

        helper.requestFocus()

        verify(exactly = 0) { AudioManagerCompat.requestAudioFocus(any(), any()) }
    }

    @Test
    fun `Given no audio manager When abandonFocus called Then does nothing`() {
        val helper = AssistAudioFocusImpl(audioManager = null)

        helper.abandonFocus()

        verify(exactly = 0) { AudioManagerCompat.abandonAudioFocusRequest(any(), any()) }
    }

    @Test
    fun `Given Bluetooth SCO device When preferred Then selects communication device`() = runTest {
        val bluetoothDevice = mockk<android.media.AudioDeviceInfo>()
        every { bluetoothDevice.type } returns android.media.AudioDeviceInfo.TYPE_BLUETOOTH_SCO
        every { bluetoothDevice.id } returns 42
        every { audioManager.availableCommunicationDevices } returns listOf(bluetoothDevice)
        every { audioManager.communicationDevice } returnsMany listOf(null, bluetoothDevice)
        every { audioManager.setCommunicationDevice(bluetoothDevice) } returns true

        val helper = AssistAudioFocusImpl(audioManager)

        assertTrue(helper.preferBluetoothCommunicationDevice())

        verify { audioManager.setCommunicationDevice(bluetoothDevice) }
    }

    @Test
    fun `Given no Bluetooth SCO device When preferred Then leaves routing unchanged`() = runTest {
        val wiredDevice = mockk<android.media.AudioDeviceInfo>()
        every { wiredDevice.type } returns android.media.AudioDeviceInfo.TYPE_WIRED_HEADSET
        every { audioManager.availableCommunicationDevices } returns listOf(wiredDevice)

        val helper = AssistAudioFocusImpl(audioManager)

        assertFalse(helper.preferBluetoothCommunicationDevice())

        verify(exactly = 0) { audioManager.setCommunicationDevice(any()) }
    }

    @Test
    fun `Given selected Bluetooth device When route explicitly cleared Then clears only owned route`() = runTest {
        val bluetoothDevice = mockk<android.media.AudioDeviceInfo>()
        every { bluetoothDevice.type } returns android.media.AudioDeviceInfo.TYPE_BLUETOOTH_SCO
        every { bluetoothDevice.id } returns 42
        every { audioManager.availableCommunicationDevices } returns listOf(bluetoothDevice)
        every { audioManager.communicationDevice } returnsMany listOf(null, bluetoothDevice)
        every { audioManager.setCommunicationDevice(bluetoothDevice) } returns true

        val helper = AssistAudioFocusImpl(audioManager)

        assertTrue(helper.preferBluetoothCommunicationDevice())
        helper.abandonFocus()
        verify(exactly = 0) { audioManager.clearCommunicationDevice() }

        helper.clearBluetoothCommunicationDevice()

        verify { audioManager.clearCommunicationDevice() }
    }

    @Test
    fun `Given another route replaced selected Bluetooth device When route explicitly cleared Then preserves replacement`() = runTest {
        val bluetoothDevice = mockk<android.media.AudioDeviceInfo>()
        val otherDevice = mockk<android.media.AudioDeviceInfo>()
        every { bluetoothDevice.type } returns android.media.AudioDeviceInfo.TYPE_BLUETOOTH_SCO
        every { bluetoothDevice.id } returns 42
        every { otherDevice.id } returns 99
        every { audioManager.availableCommunicationDevices } returns listOf(bluetoothDevice)
        every { audioManager.communicationDevice } returnsMany listOf(null, bluetoothDevice, otherDevice)
        every { audioManager.setCommunicationDevice(bluetoothDevice) } returns true

        val helper = AssistAudioFocusImpl(audioManager)

        assertTrue(helper.preferBluetoothCommunicationDevice())
        helper.abandonFocus()
        helper.clearBluetoothCommunicationDevice()

        verify(exactly = 0) { audioManager.clearCommunicationDevice() }
    }

    @Test
    fun `Given pre Android 12 When Bluetooth route preferred Then keeps existing routing`() = runTest {
        SdkVersion.sdkInt = 30
        val helper = AssistAudioFocusImpl(audioManager)

        assertFalse(helper.preferBluetoothCommunicationDevice())

        verify(exactly = 0) { audioManager.setCommunicationDevice(any()) }
    }

    @Test
    fun `Given audio manager When abandonFocus called without requestFocus Then does nothing`() {
        val helper = AssistAudioFocusImpl(audioManager)

        helper.abandonFocus()

        verify(exactly = 0) { AudioManagerCompat.abandonAudioFocusRequest(any(), any()) }
    }
}
