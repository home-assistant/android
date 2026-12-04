package io.homeassistant.companion.android.common.data.servers

import io.homeassistant.companion.android.database.server.Server
import io.homeassistant.companion.android.database.server.ServerConnectionInfo
import io.homeassistant.companion.android.database.server.ServerSessionInfo
import io.homeassistant.companion.android.database.server.ServerUserInfo
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class ServerUpdaterTest {

    private val server = Server(
        id = 3,
        _name = "Home",
        nameOverride = "My home",
        _version = "2026.1.0",
        deviceRegistryId = "registry-id",
        listOrder = 2,
        deviceName = "Phone",
        connection = ServerConnectionInfo(
            externalUrl = "https://example.com",
            internalUrl = "http://homeassistant.local:8123",
            cloudUrl = "https://cloud.example.com",
            webhookId = "webhook",
            secret = "secret",
            cloudhookUrl = "https://hooks.example.com",
            useCloud = true,
            internalSsids = listOf("wifi"),
            internalEthernet = true,
            internalVpn = true,
            prioritizeInternal = true,
            allowInsecureConnection = true,
        ),
        session = ServerSessionInfo(accessToken = "access", refreshToken = "refresh"),
        user = ServerUserInfo(id = "user", name = "Anna"),
    )

    @Test
    fun `Given no change when applying then the server is unchanged`() {
        assertEquals(server, ServerUpdater(server).applyTo(server))
    }

    @Test
    fun `Given every field changed when applying then the server has all the new values`() {
        val connection = ServerConnectionInfo(
            externalUrl = "https://new.example.com",
            internalUrl = "http://new.local:8123",
            cloudUrl = "https://new-cloud.example.com",
            webhookId = "new-webhook",
            secret = "new-secret",
            cloudhookUrl = "https://new-hooks.example.com",
            useCloud = false,
            internalSsids = listOf("new-wifi"),
            internalEthernet = false,
            internalVpn = false,
            prioritizeInternal = false,
            allowInsecureConnection = false,
        )
        val session = ServerSessionInfo(
            accessToken = "new-access",
            refreshToken = "new-refresh",
            tokenExpiration = 42,
            tokenType = "Bearer",
            installId = "new-install-id",
        )
        val user = ServerUserInfo(
            id = "new-user",
            name = "Bob",
            isOwner = true,
            isAdmin = true,
            picturePath = "/bob.jpeg",
        )

        val updater = ServerUpdater(server).apply {
            name = "New home"
            nameOverride = null
            version = "2026.2.0"
            deviceRegistryId = "new-registry-id"
            deviceName = "Tablet"
            connection {
                externalUrl = connection.externalUrl
                internalUrl = connection.internalUrl
                cloudUrl = connection.cloudUrl
                webhookId = connection.webhookId
                secret = connection.secret
                cloudhookUrl = connection.cloudhookUrl
                useCloud = connection.useCloud
                internalSsids = connection.internalSsids
                internalEthernet = connection.internalEthernet
                internalVpn = connection.internalVpn
                prioritizeInternal = connection.prioritizeInternal
                allowInsecureConnection = connection.allowInsecureConnection
            }
            session {
                accessToken = session.accessToken
                refreshToken = session.refreshToken
                tokenExpiration = session.tokenExpiration
                tokenType = session.tokenType
                installId = session.installId
            }
            user {
                id = user.id
                name = user.name
                isOwner = user.isOwner
                isAdmin = user.isAdmin
                picturePath = user.picturePath
            }
        }

        assertEquals(
            Server(
                id = 3,
                _name = "New home",
                nameOverride = null,
                _version = "2026.2.0",
                deviceRegistryId = "new-registry-id",
                listOrder = 2,
                deviceName = "Tablet",
                connection = connection,
                session = session,
                user = user,
            ),
            updater.applyTo(server),
        )
    }
}
