package io.homeassistant.companion.android.widgets.camera

import io.homeassistant.companion.android.common.data.integration.entityPicturePath
import io.homeassistant.companion.android.common.data.servers.ServerManager
import io.homeassistant.companion.android.common.data.servers.UrlState
import io.homeassistant.companion.android.database.widget.CameraWidgetDao
import io.homeassistant.companion.android.database.widget.CameraWidgetEntity
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import timber.log.Timber

internal class CameraWidgetStateUpdater @Inject constructor(
    private val cameraWidgetDao: CameraWidgetDao,
    private val serverManager: ServerManager,
) {
    fun stateFlow(widgetId: Int): Flow<CameraWidgetState> {
        return cameraWidgetDao.getFlow(widgetId).map { widget ->
            widget?.let {
                getState(widget)
            } ?: EmptyCameraState
        }
    }

    private suspend fun getState(widget: CameraWidgetEntity): CameraWidgetState {
        if (serverManager.getServer(widget.serverId) == null) {
            return widget.toState(imageUrl = null, hasError = true)
        }
        return try {
            val entity = serverManager.integrationRepository(widget.serverId).getEntity(widget.entityId)
            val picturePath = entity?.entityPicturePath()

            val urlState = serverManager.connectionStateProvider(widget.serverId).urlFlow().first()
            check(urlState is UrlState.HasUrl) { "No URL available to retrieve picture" }
            val baseUrl = checkNotNull(urlState.url) { "No URL configured" }.toString().removeSuffix("/")

            widget.toState(
                imageUrl = picturePath?.let { "$baseUrl$it" },
                hasError = false,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.e(e, "Failed to get the picture of widget ${widget.id}")
            widget.toState(imageUrl = null, hasError = true)
        }
    }

    private fun CameraWidgetEntity.toState(imageUrl: String?, hasError: Boolean) = CameraStateWithData(
        serverId = serverId,
        entityId = entityId,
        tapAction = tapAction,
        imageUrl = imageUrl,
        hasError = hasError,
    )
}
