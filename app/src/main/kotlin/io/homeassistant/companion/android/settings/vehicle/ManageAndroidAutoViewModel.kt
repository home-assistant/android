package io.homeassistant.companion.android.settings.vehicle

import android.app.Application
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.annotation.VisibleForTesting
import androidx.compose.foundation.lazy.LazyListItemInfo
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.homeassistant.companion.android.common.data.integration.EntityFilter
import io.homeassistant.companion.android.common.data.integration.display.EntitiesForDisplayManager
import io.homeassistant.companion.android.common.data.integration.display.EntityDisplayState
import io.homeassistant.companion.android.common.data.integration.display.EntityDisplayWithContext
import io.homeassistant.companion.android.common.data.prefs.AutoFavorite
import io.homeassistant.companion.android.common.data.prefs.PrefsRepository
import io.homeassistant.companion.android.common.data.servers.ServerManager
import io.homeassistant.companion.android.database.server.Server
import io.homeassistant.companion.android.util.vehicle.VEHICLE_DOMAINS
import io.homeassistant.companion.android.util.vehicle.isVehicleDomain
import javax.inject.Inject
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@RequiresApi(Build.VERSION_CODES.O)
@HiltViewModel
class ManageAndroidAutoViewModel @VisibleForTesting constructor(
    private val serverManager: ServerManager,
    private val entitiesForDisplayManager: EntitiesForDisplayManager,
    private val prefsRepository: PrefsRepository,
    private val backgroundDispatcher: CoroutineDispatcher,
    application: Application,
) : AndroidViewModel(application) {

    @Inject
    constructor(
        serverManager: ServerManager,
        entitiesForDisplayManager: EntitiesForDisplayManager,
        prefsRepository: PrefsRepository,
        application: Application,
    ) : this(serverManager, entitiesForDisplayManager, prefsRepository, Dispatchers.Default, application)

    val favoritesList = mutableStateListOf<AutoFavorite>()

    var displayEntities by mutableStateOf<EntityDisplayState<EntityDisplayWithContext>>(EntityDisplayState.Loading)
        private set

    private val displayEntitiesByServer = mutableMapOf<Int, EntityDisplayState<EntityDisplayWithContext>>()

    var servers by mutableStateOf(emptyList<Server>())
        private set

    var defaultServerId by mutableIntStateOf(0)

    var isLoading by mutableStateOf(true)
        private set

    /** The favorites of the server given to [refreshFavorites], in their order, with the entity to display. */
    var favoriteItems by mutableStateOf(emptyList<FavoriteItem>())
        private set

    /** The loaded entities that can still be added to the favorites of the server given to [refreshFavorites]. */
    var availableEntities by mutableStateOf<EntityDisplayState<EntityDisplayWithContext>>(EntityDisplayState.Loading)
        private set

    /** The server given to the last [refreshFavorites] that finished, or null before the first one. */
    var refreshedServerId by mutableStateOf<Int?>(null)
        private set

    init {
        viewModelScope.launch {
            servers = serverManager.servers()
            defaultServerId = serverManager.getServer()?.id ?: 0
            favoritesList.addAll(prefsRepository.getAutoFavorites())
            servers.map { server ->
                val serverId = server.id
                async {
                    entitiesForDisplayManager
                        .snapshotInContext(serverId, EntityFilter(domains = VEHICLE_DOMAINS))
                        .map { state ->
                            state.keepingVehicleEntities()
                        }
                        .flowOn(backgroundDispatcher)
                        .collect { state -> displayEntitiesByServer[serverId] = state }
                }
            }.awaitAll()
            loadEntities(serverManager.getServer()?.id ?: 0)
            isLoading = false
        }
    }

    fun onMove(fromItem: LazyListItemInfo, toItem: LazyListItemInfo) {
        val from = favoritesList.indexOfFirst { it == fromItem.key }
        val to = favoritesList.indexOfFirst { it == toItem.key }
        // Nothing to move when one of the rows isn't a favorite anymore
        if (from == -1 || to == -1) return
        favoritesList.add(to, favoritesList.removeAt(from))
        // Moved right away, so the dragged row follows the finger without waiting for a refresh
        favoriteItems = favoriteItems.toMutableList().apply {
            val from = indexOfFirst { it.favorite == fromItem.key }
            val to = indexOfFirst { it.favorite == toItem.key }
            if (from != -1 && to != -1) add(to, removeAt(from))
        }
    }

    fun saveFavorites() {
        viewModelScope.launch {
            prefsRepository.setAutoFavorites(favoritesList.toList())
        }
    }

    fun loadEntities(serverId: Int) {
        displayEntities = displayEntitiesByServer[serverId] ?: EntityDisplayState.Loading
    }

    /** Updates [favoriteItems] and [availableEntities] for [serverId] from the favorites and the loaded entities. */
    suspend fun refreshFavorites(serverId: Int) {
        val favorites = favoritesList.toList()
        val state = displayEntities
        withContext(backgroundDispatcher) {
            val loadedState = state as? EntityDisplayState.Loaded
            val items = favorites
                .filter { it.serverId == serverId }
                .mapNotNull { favorite -> loadedState?.entity(favorite.entityId)?.let { FavoriteItem(favorite, it) } }
            val available = if (loadedState != null) {
                val favoritesSet = favorites.toSet()
                EntityDisplayState.Loaded(
                    loadedState.entities.filter { AutoFavorite(serverId, it.entityId) !in favoritesSet },
                )
            } else {
                state
            }
            items to available
        }.let { (items, available) ->
            // A move during the refresh isn't in the favorites it started from: use the order of now
            val order = favoritesList.withIndex().associate { (index, favorite) -> favorite to index }
            favoriteItems = items.filter { it.favorite in order }.sortedBy { order.getValue(it.favorite) }
            availableEntities = available
            refreshedServerId = serverId
        }
    }

    fun onEntitySelected(checked: Boolean, entityId: String, serverId: Int) {
        val favorite = AutoFavorite(serverId, entityId)
        if (checked) {
            favoritesList.add(favorite)
        } else {
            favoritesList.remove(favorite)
            // Removed right away, so its row can't be used until the refresh is done
            favoriteItems = favoriteItems.filterNot { it.favorite == favorite }
        }
        viewModelScope.launch { prefsRepository.setAutoFavorites(favoritesList.toList()) }
    }
}

/** A [favorite] with the [entity] to display for it. */
data class FavoriteItem(val favorite: AutoFavorite, val entity: EntityDisplayWithContext)

/**
 * Keeps the entities usable in a vehicle: some of the vehicle domains only are when the entity has
 * coordinates, which the server can't filter on.
 */
private fun EntityDisplayState<EntityDisplayWithContext>.keepingVehicleEntities() = when (this) {
    is EntityDisplayState.Loaded -> EntityDisplayState.Loaded(entities.filter(::isVehicleDomain))
    EntityDisplayState.Loading, EntityDisplayState.Error -> this
}
