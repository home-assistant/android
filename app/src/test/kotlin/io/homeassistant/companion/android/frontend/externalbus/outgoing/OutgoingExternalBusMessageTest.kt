package io.homeassistant.companion.android.frontend.externalbus.outgoing

import io.homeassistant.companion.android.common.util.AppVersion
import io.homeassistant.companion.android.frontend.addto.ExternalEntityAddToAction
import io.homeassistant.companion.android.frontend.externalbus.frontendExternalBusJson
import io.homeassistant.companion.android.matter.MatterSharedDevice
import kotlin.time.TestTimeSource
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class OutgoingExternalBusMessageTest {

    @Test
    fun `Given a Matter add device message when serializing then it matches what the frontend expects`() {
        val json = frontendExternalBusJson.encodeToString<OutgoingExternalBusMessage>(
            MatterAddDeviceMessage(
                id = 1,
                device = MatterSharedDevice(
                    code = "34970112332",
                    name = "Lamp",
                    windowExpiration = TestTimeSource().markNow(),
                    roomName = "Kitchen",
                    vendorId = 4476,
                    productId = 32773,
                ),
                remainingSeconds = 170,
            ),
        )

        assertEquals(
            """{"type":"command","id":1,"command":"matter/add_device","payload":{"code":"34970112332","device_name":"Lamp","remaining_seconds":170,"room_name":"Kitchen","vendor_id":4476,"product_id":32773}}""",
            json,
        )
    }

    @Test
    fun `Given a result config message when serializing then it generates valid JSON`() {
        val json = frontendExternalBusJson.encodeToString<OutgoingExternalBusMessage>(
            ConfigResultMessage(
                id = 1,
                hasNfc = true,
                canCommissionMatter = true,
                canShareMatterDevice = true,
                canExportThread = true,
                hasBarCodeScanner = 0,
                canSetupImprov = true,
                appVersion = AppVersion.from("1.0.0 (1)"),
                hasCameraMicrophoneStream = true,
            ),
        )
        assertEquals(
            """{"type":"result","id":1,"success":true,"result":{"hasSettingsScreen":true,"canWriteTag":true,"hasExoPlayer":true,"canCommissionMatter":true,"canImportThreadCredentials":true,"canTransferThreadCredentialsToKeychain":true,"hasAssist":true,"hasBarCodeScanner":0,"canSetupImprov":true,"downloadFileSupported":true,"appVersion":"1.0.0 (1)","hasEntityAddTo":true,"hasAssistSettings":true,"hasSplashscreen":true,"hasMatterStatusReport":true,"canShareMatterDeviceToOtherApps":true,"webrtc":{"hasCameraMicrophoneStream":true}},"error":null}""",
            json,
        )
    }

    @Test
    fun `Given an error result message when serializing then it carries code and message`() {
        val json = frontendExternalBusJson.encodeToString<OutgoingExternalBusMessage>(
            ErrorResultMessage(id = 3, code = "canceled", message = "Cancelled by the user"),
        )
        assertEquals(
            """{"type":"result","id":3,"success":false,"result":null,"error":{"code":"canceled","message":"Cancelled by the user"}}""",
            json,
        )
    }

    @Test
    fun `Given device without BLE when serializing config then canSetupImprov is false`() {
        val json = frontendExternalBusJson.encodeToString<OutgoingExternalBusMessage>(
            ConfigResultMessage(
                id = 2,
                hasNfc = false,
                canCommissionMatter = false,
                canShareMatterDevice = false,
                canExportThread = false,
                hasBarCodeScanner = 0,
                canSetupImprov = false,
                appVersion = AppVersion.from("1.0.0 (1)"),
                hasCameraMicrophoneStream = false,
            ),
        )
        assertTrue(json.contains(""""canSetupImprov":false"""))
    }

    @Test
    fun `Given ConfigResult then default values are correct`() {
        val config = ConfigResultMessage.ConfigResult.create(
            hasNfc = false,
            canCommissionMatter = false,
            canShareMatterDevice = false,
            canExportThread = false,
            hasBarCodeScanner = 0,
            canSetupImprov = true,
            appVersion = AppVersion.from("1.0.0 (1)"),
            hasCameraMicrophoneStream = true,
        )

        assertTrue(config.hasSettingsScreen)
        assertTrue(config.hasExoPlayer)
        assertTrue(config.hasAssist)
        assertTrue(config.canSetupImprov)
        assertTrue(config.downloadFileSupported)
        assertTrue(config.hasEntityAddTo)
        assertTrue(config.hasAssistSettings)
        assertTrue(config.hasSplashscreen)
        assertTrue(config.hasMatterStatusReport)
        assertTrue(config.webrtc.hasCameraMicrophoneStream)
    }

    @Test
    fun `Given EntityAddToActions response when serializing then JSON uses snake_case fields`() {
        val actions = listOf(
            ExternalEntityAddToAction(
                appPayload = "dGVzdA==",
                enabled = true,
                name = "Entity Widget",
                details = null,
                mdiIcon = "mdi:shape",
            ),
        )
        val json = frontendExternalBusJson.encodeToString<OutgoingExternalBusMessage>(EntityAddToActionsResultMessage(id = 20, actions = actions))

        assertEquals(
            """{"type":"result","id":20,"success":true,"result":{"actions":[{"app_payload":"dGVzdA==","enabled":true,"name":"Entity Widget","details":null,"mdi_icon":"mdi:shape"}]},"error":null}""",
            json,
        )
    }
}
