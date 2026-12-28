package io.homeassistant.companion.android.tiles

import androidx.wear.protolayout.ResourceBuilders
import androidx.wear.protolayout.ResourceBuilders.Resources
import androidx.wear.tiles.EventBuilders
import androidx.wear.tiles.RequestBuilders
import androidx.wear.tiles.RequestBuilders.ResourcesRequest
import androidx.wear.tiles.TileBuilders.Tile
import androidx.wear.tiles.TileService
import com.google.common.util.concurrent.ListenableFuture
import dagger.hilt.android.AndroidEntryPoint
import io.homeassistant.companion.android.R
import javax.inject.Inject
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.guava.future
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import timber.log.Timber

/** A tile showing the open items of a Home Assistant to-do list, tap an item to complete it. */
@AndroidEntryPoint
class TodoListTile : TileService() {

    companion object {
        /** How often a tile refreshes until another interval is chosen in its settings. */
        internal val DEFAULT_REFRESH_INTERVAL = 10.minutes
    }

    private val serviceScope = CoroutineScope(SupervisorJob())

    // The last write of the tile configuration, the next write and the tile requests wait for it
    @Volatile
    private var configWrite: Job? = null

    @Inject
    internal lateinit var requestHandler: TodoListTileRequestHandler

    override fun onTileRequest(requestParams: RequestBuilders.TileRequest): ListenableFuture<Tile> =
        serviceScope.future {
            configWrite?.join()
            requestHandler.handleTileRequest(requestParams)
        }

    override fun onTileResourcesRequest(requestParams: ResourcesRequest): ListenableFuture<Resources> =
        serviceScope.future {
            Resources.Builder()
                .setVersion(requestParams.version)
                .addIdToImageMapping(
                    RESOURCE_REFRESH,
                    ResourceBuilders.ImageResource.Builder()
                        .setAndroidResourceByResId(
                            ResourceBuilders.AndroidImageResourceByResId.Builder()
                                .setResourceId(R.drawable.ic_refresh)
                                .build(),
                        ).build(),
                )
                .addIdToImageMapping(
                    RESOURCE_CHECKBOX,
                    ResourceBuilders.ImageResource.Builder()
                        .setAndroidResourceByResId(
                            ResourceBuilders.AndroidImageResourceByResId.Builder()
                                .setResourceId(R.drawable.ic_checkbox_blank_circle_outline)
                                .build(),
                        ).build(),
                )
                .addIdToImageMapping(
                    RESOURCE_CLOCK,
                    ResourceBuilders.ImageResource.Builder()
                        .setAndroidResourceByResId(
                            ResourceBuilders.AndroidImageResourceByResId.Builder()
                                .setResourceId(R.drawable.ic_clock)
                                .build(),
                        ).build(),
                )
                .build()
        }

    override fun onTileAddEvent(requestParams: EventBuilders.TileAddEvent) {
        writeConfig { requestHandler.onTileAdded(requestParams.tileId) }
    }

    override fun onTileRemoveEvent(requestParams: EventBuilders.TileRemoveEvent) {
        writeConfig { requestHandler.onTileRemoved(requestParams.tileId) }
    }

    // The signature, Void included, is the one of TileService
    @Suppress("ForbiddenVoid")
    override fun onRecentInteractionEventsAsync(
        events: List<EventBuilders.TileInteractionEvent>,
    ): ListenableFuture<Void?> = serviceScope.future {
        requestUpdateOnEnter(events) { tileId ->
            configWrite?.join()
            requestHandler.isRefreshedOnViewed(tileId)
        }
        null
    }

    /**
     * Runs [write] after the write before it. It is not cancelled with the service, as a removal asked right before the
     * service is destroyed still has to be written. For the same reason it starts undispatched: a coroutine that is
     * cancelled before it is dispatched would never run.
     */
    private fun writeConfig(write: suspend () -> Unit) {
        val previous = configWrite
        configWrite = serviceScope.launch(start = CoroutineStart.UNDISPATCHED) {
            withContext(NonCancellable) {
                previous?.join()
                try {
                    write()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Timber.e(e, "Unable to write the configuration of the to-do list tile")
                }
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        serviceScope.cancel()
    }
}
