package io.homeassistant.companion.android.common.data.servers

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.location.LocationManager
import androidx.core.content.ContextCompat
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import dagger.hilt.android.qualifiers.ApplicationContext
import io.homeassistant.companion.android.common.data.network.NetworkChangeObserver
import io.homeassistant.companion.android.common.data.network.NetworkHelper
import io.homeassistant.companion.android.common.data.network.WifiHelper
import io.homeassistant.companion.android.common.util.DisabledLocationHandler
import io.homeassistant.companion.android.database.server.ServerConnectionInfo
import io.homeassistant.companion.android.database.server.ServerDao
import java.net.URL
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.transformWhile
import okhttp3.HttpUrl
import timber.log.Timber

internal class ServerConnectionStateProviderImpl @AssistedInject constructor(
    @param:ApplicationContext private val context: Context,
    private val serverManager: ServerManager,
    private val serverDao: ServerDao,
    private val wifiHelper: WifiHelper,
    private val networkHelper: NetworkHelper,
    private val networkChangeObserver: NetworkChangeObserver,
    @Assisted private val serverId: Int,
) : ServerConnectionStateProvider {

    private suspend fun connection(): ServerConnectionInfo {
        return checkNotNull(serverManager.getServer(serverId)?.connection) {
            "No server found for id $serverId"
        }
    }

    override suspend fun isInternal(requiresUrl: Boolean): Boolean = isInternal(connection(), requiresUrl)

    private fun isInternal(connection: ServerConnectionInfo, requiresUrl: Boolean): Boolean = when {
        requiresUrl && connection.internalUrl.isNullOrBlank() -> false

        connection.internalEthernet == true &&
            networkHelper.isUsingEthernet().also { Timber.d("usesEthernet is: $it") } -> true

        connection.internalVpn == true &&
            networkHelper.isUsingVpn().also { Timber.d("usesVpn is: $it") } -> true

        connection.internalSsids.isNotEmpty() -> {
            // Reading the Wi-Fi name is reported to the user as a location access, so only do it when needed
            val usesWifi = wifiHelper.isUsingWifi()
            val usesInternalSsid = usesWifi && wifiHelper.isUsingSpecificWifi(connection.internalSsids)
            Timber.d("usesInternalSsid is: $usesInternalSsid, usesWifi is: $usesWifi")
            // Wi-Fi may still report the home SSID after mobile data takes over.
            usesInternalSsid && wifiHelper.isUsingWifi()
        }

        else -> false
    }

    override suspend fun getExternalUrl(): URL? {
        val connection = connection()

        val url = if (connection.useCloud && connection.cloudUrl != null) {
            Timber.d("Using cloud / remote UI URL")
            connection.cloudHttpUrl?.toUrl()
        } else {
            Timber.d("Using external URL")
            connection.externalHttpUrl?.toUrl()
        }

        return url
    }

    override suspend fun getApiUrls(): List<HttpUrl> {
        val connection = connection()
        val webhookId = connection.webhookId

        if (webhookId.isNullOrBlank()) {
            return emptyList()
        }

        val allowInsecure = connection.allowInsecureConnection ?: true
        val isOnHomeNetwork = isInternal(requiresUrl = false)

        return buildList {
            // Internal URL: use when on home network, or when prioritized and connection is secure/allowed
            val internalUrlIsSecure = connection.internalUrl?.startsWith("https://") == true
            val canUseInternalUrl = isOnHomeNetwork ||
                (connection.prioritizeInternal && (internalUrlIsSecure || allowInsecure))
            if (canUseInternalUrl) {
                connection.internalHttpUrl?.buildWebhookUrl(webhookId)?.let(::add)
            }

            // Cloudhook URL: always add if available
            connection.cloudhookHttpUrl?.let(::add)

            // External URL: use when on home network, or when connection is secure/allowed
            val externalUrlIsSecure = connection.externalUrl.startsWith("https://")
            val canUseExternalUrl = isOnHomeNetwork || externalUrlIsSecure || allowInsecure
            if (canUseExternalUrl) {
                connection.externalHttpUrl?.buildWebhookUrl(webhookId)?.let(::add)
            }
        }
    }

    override suspend fun getSecurityState(): SecurityState {
        val connection = connection()

        val hasLocationPermission = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_FINE_LOCATION,
        ) == PackageManager.PERMISSION_GRANTED
        val isLocationEnabled = DisabledLocationHandler.isLocationEnabled(context)

        return SecurityState(
            isOnHomeNetwork = isInternal(requiresUrl = false),
            hasHomeSetup = connection.hasHomeNetworkSetup,
            locationEnabled = hasLocationPermission && isLocationEnabled,
        )
    }

    override suspend fun canSafelySendCredentials(url: String): Boolean {
        val connection = connection()
        if (!connection.isKnownUrl(url)) return false
        if (url.startsWith("https://")) return true

        // URL is HTTP and belongs to this server - check if it's safe
        val allowInsecure = connection.allowInsecureConnection ?: true
        return allowInsecure || isInternal(requiresUrl = false)
    }

    // TODO this could be cache too, the idea would be to have better logging experience regarding
    //  which URL is currently being used
    //  https://github.com/home-assistant/android/issues/6147
    override fun urlFlow(isInternalOverride: ((ServerConnectionInfo) -> Boolean)?): Flow<UrlState> = flow {
        emit(getUrlState(connection(), isInternalOverride))

        emitAll(
            merge(
                observeLocationState(),
                networkChangeObserver.observerNetworkChange,
                observeConnectionInfoChanges(),
            ).transformWhile {
                val connection = serverManager.getServer(serverId)?.connection
                if (connection != null) {
                    emit(getUrlState(connection, isInternalOverride))
                } else {
                    Timber.i("Server $serverId has been removed, stop observing its URL")
                }
                connection != null
            },
        )
    }.distinctUntilChanged()

    private fun getUrlState(
        connection: ServerConnectionInfo,
        isInternalOverride: ((ServerConnectionInfo) -> Boolean)?,
    ): UrlState {
        val isInternal =
            isInternalOverride?.invoke(connection) ?: isInternal(connection, requiresUrl = true) ||
                connection.prioritizeInternal &&
                !DisabledLocationHandler.isLocationEnabled(context)
        val potentialUrl = connection.getUrl(isInternal)
        // Null means the user hasn't configured their insecure connection preference yet.
        // This only applies to users who installed before it became mandatory in onboarding.
        // Default to true to maintain backwards compatibility with their existing setup.
        val allowInsecure = connection.allowInsecureConnection ?: true

        return if (
            allowInsecure ||
            potentialUrl?.protocol == "https" ||
            isInternal(connection, requiresUrl = false)
        ) {
            UrlState.HasUrl(potentialUrl)
        } else {
            UrlState.InsecureState
        }
    }

    /** Emits null once the server is removed. */
    private fun observeConnectionInfoChanges(): Flow<ServerConnectionInfo?> {
        return serverDao.getFlow(serverId)
            .map { it?.connection }
            .distinctUntilChanged()
    }

    // If permission is denied to the app then the process restart so initial state is going to be updated
    private fun observeLocationState(): Flow<Unit> = callbackFlow {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                trySend(Unit)
            }
        }

        ContextCompat.registerReceiver(
            context,
            receiver,
            IntentFilter(LocationManager.PROVIDERS_CHANGED_ACTION),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )

        // Emit initial state
        trySend(Unit)

        awaitClose {
            context.unregisterReceiver(receiver)
        }
    }
}

private fun HttpUrl.buildWebhookUrl(webhookId: String): HttpUrl {
    return newBuilder()
        .addPathSegments("api/webhook/$webhookId")
        .build()
}

private fun ServerConnectionInfo.getUrl(isInternal: Boolean): URL? {
    val url = if (isInternal && internalUrl != null) {
        Timber.d("Using internal URL")
        internalHttpUrl?.toUrl()
    } else if (useCloud && cloudUrl != null) {
        Timber.d("Using cloud / remote UI URL")
        cloudHttpUrl?.toUrl()
    } else {
        Timber.d("Using external URL")
        externalHttpUrl?.toUrl()
    }

    return url
}
