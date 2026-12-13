package io.homeassistant.companion.android.common.data.servers

import io.homeassistant.companion.android.database.server.Server
import io.homeassistant.companion.android.database.server.ServerConnectionInfo
import io.homeassistant.companion.android.database.server.ServerSessionInfo
import io.homeassistant.companion.android.database.server.ServerUserInfo

/** Keeps a nested block of a server update from reaching the fields of an outer one by accident. */
@DslMarker
annotation class ServerUpdateDsl

/**
 * The fields of a [Server] that [ServerManager.updateServer] can change, starting from the values
 * of [server]. Anything not exposed here, like the ID, cannot be changed by an update.
 */
@ServerUpdateDsl
class ServerUpdater(server: Server) {
    var name: String = server._name
    var nameOverride: String? = server.nameOverride
    var version: String? = server._version
    var deviceRegistryId: String? = server.deviceRegistryId
    var deviceName: String? = server.deviceName

    val connection = ServerConnectionUpdater(server.connection)
    val session = ServerSessionUpdater(server.session)
    val user = ServerUserUpdater(server.user)

    /** Changes the connection fields. */
    fun connection(update: ServerConnectionUpdater.() -> Unit) = connection.update()

    /** Changes the session fields. */
    fun session(update: ServerSessionUpdater.() -> Unit) = session.update()

    /** Changes the user fields. */
    fun user(update: ServerUserUpdater.() -> Unit) = user.update()

    /** Returns [server] with the values of this updater. */
    internal fun applyTo(server: Server): Server = server.copy(
        _name = name,
        nameOverride = nameOverride,
        _version = version,
        deviceRegistryId = deviceRegistryId,
        deviceName = deviceName,
        connection = connection.applyTo(server.connection),
        session = session.applyTo(server.session),
        user = user.applyTo(server.user),
    )
}

/** The connection fields of a [Server] that an update can change. */
@ServerUpdateDsl
class ServerConnectionUpdater internal constructor(connection: ServerConnectionInfo) {
    var externalUrl: String = connection.externalUrl
    var internalUrl: String? = connection.internalUrl
    var cloudUrl: String? = connection.cloudUrl
    var webhookId: String? = connection.webhookId
    var secret: String? = connection.secret
    var cloudhookUrl: String? = connection.cloudhookUrl
    var useCloud: Boolean = connection.useCloud
    var internalSsids: List<String> = connection.internalSsids
    var internalEthernet: Boolean? = connection.internalEthernet
    var internalVpn: Boolean? = connection.internalVpn
    var prioritizeInternal: Boolean = connection.prioritizeInternal
    var allowInsecureConnection: Boolean? = connection.allowInsecureConnection

    internal fun applyTo(connection: ServerConnectionInfo): ServerConnectionInfo = connection.copy(
        externalUrl = externalUrl,
        internalUrl = internalUrl,
        cloudUrl = cloudUrl,
        webhookId = webhookId,
        secret = secret,
        cloudhookUrl = cloudhookUrl,
        useCloud = useCloud,
        internalSsids = internalSsids,
        internalEthernet = internalEthernet,
        internalVpn = internalVpn,
        prioritizeInternal = prioritizeInternal,
        allowInsecureConnection = allowInsecureConnection,
    )
}

/** The session fields of a [Server] that an update can change. */
@ServerUpdateDsl
class ServerSessionUpdater internal constructor(session: ServerSessionInfo) {
    var accessToken: String? = session.accessToken
    var refreshToken: String? = session.refreshToken
    var tokenExpiration: Long? = session.tokenExpiration
    var tokenType: String? = session.tokenType
    var installId: String? = session.installId

    internal fun applyTo(session: ServerSessionInfo): ServerSessionInfo = session.copy(
        accessToken = accessToken,
        refreshToken = refreshToken,
        tokenExpiration = tokenExpiration,
        tokenType = tokenType,
        installId = installId,
    )
}

/** The user fields of a [Server] that an update can change. */
@ServerUpdateDsl
class ServerUserUpdater internal constructor(user: ServerUserInfo) {
    var id: String? = user.id
    var name: String? = user.name
    var isOwner: Boolean? = user.isOwner
    var isAdmin: Boolean? = user.isAdmin
    var picturePath: String? = user.picturePath

    internal fun applyTo(user: ServerUserInfo): ServerUserInfo = user.copy(
        id = id,
        name = name,
        isOwner = isOwner,
        isAdmin = isAdmin,
        picturePath = picturePath,
    )
}
