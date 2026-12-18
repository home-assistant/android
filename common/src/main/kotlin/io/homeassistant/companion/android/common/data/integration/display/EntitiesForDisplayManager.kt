package io.homeassistant.companion.android.common.data.integration.display

import androidx.annotation.VisibleForTesting
import io.github.timoptr.mdiicons.Mdi
import io.github.timoptr.mdiicons.MdiIcon
import io.homeassistant.companion.android.common.data.integration.Entity
import io.homeassistant.companion.android.common.data.integration.EntityChange
import io.homeassistant.companion.android.common.data.integration.EntityFilter
import io.homeassistant.companion.android.common.data.integration.friendlyName
import io.homeassistant.companion.android.common.data.servers.ServerManager
import io.homeassistant.companion.android.common.data.servers.integrationRepositoryOrNull
import io.homeassistant.companion.android.common.data.servers.webSocketRepositoryOrNull
import io.homeassistant.companion.android.common.data.websocket.WebSocketRepository
import io.homeassistant.companion.android.common.data.websocket.impl.entities.AreaRegistryResponse
import io.homeassistant.companion.android.common.data.websocket.impl.entities.DeviceRegistryResponse
import io.homeassistant.companion.android.common.data.websocket.impl.entities.EntityRegistryDisplayEntry
import io.homeassistant.companion.android.common.data.websocket.impl.entities.EntityRegistryResponse
import io.homeassistant.companion.android.common.data.websocket.impl.entities.FloorRegistryResponse
import io.homeassistant.companion.android.common.data.websocket.impl.entities.NextNamePart
import io.homeassistant.companion.android.common.util.MDI_PREFIX
import io.homeassistant.companion.android.common.util.fromHaName
import javax.inject.Inject
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch
import timber.log.Timber

/**
 * Manager that resolves the display information (name, area, floor, device, icon, hidden,
 * category, precision, labels) for the given entities, from the bandwidth-efficient
 * `config/entity_registry/list_for_display` command, falling back to the classic entity registry
 * when the server is too old for it (see [WebSocketRepository.getEntityRegistryDisplay]).
 *
 * The [snapshot] variants return a cold [Flow] that emits [EntityDisplayState.Loading] first and
 * completes with a terminal state, so consumers can render loading and error indicators;
 * [observe] keeps emitting a fresh [EntityDisplayState.Loaded] as entity states and
 * registries change. Registry failures never produce an error state: the affected metadata
 * degrades to null and the entities are still returned, one item per input entity, in the same
 * order. The whole resolution runs on [Dispatchers.Default], making collection main thread safe.
 *
 * The `observe`/`snapshot` variants resolve from the entity registry only; the `*InContext`
 * variants also resolve the area, floor and device registries into an [EntityDisplayWithContext].
 */
class EntitiesForDisplayManager @VisibleForTesting constructor(
    private val serverManager: ServerManager,
    private val backgroundDispatcher: CoroutineDispatcher,
) {

    @Inject
    constructor(serverManager: ServerManager) : this(serverManager, Dispatchers.Default)

    /**
     * Observes the entities selected by [filter] with their display information, or every entity
     * of the server when it is empty.
     *
     * Each emission is a complete [EntityDisplayState.Loaded] snapshot of the entities that could
     * be retrieved. A new snapshot is emitted on every state change of the observed entities and
     * every time the entity registry is fetched again after an update, even when it resolves to the
     * same items, so consumers that refresh on the entities themselves see each change; apply
     * `distinctUntilChanged` when only the resolved values matter. An entity removed from the server
     * leaves the snapshot.
     *
     * The flow completes with [EntityDisplayState.Error] when none of the entities can be
     * retrieved, and completes after the initial snapshot when the state changes cannot be
     * followed (for example when the websocket connection is unavailable), so collectors can tell
     * their last snapshot is no longer kept current.
     */
    fun observe(
        serverId: Int,
        filter: EntityFilter = EntityFilter(),
    ): Flow<EntityDisplayState<EntityDisplayWithoutContext>> = flow {
        emit(EntityDisplayState.Loading)

        if (!hasRegisteredServer()) return@flow

        val webSocketRepository = serverManager.webSocketRepositoryOrNull(serverId)
        var registryEntries = webSocketRepository.fetchEntityRegistryEntries(filter)

        val entities = fetchEntities(serverId, filter).orEmpty()
        if (entities.isEmpty()) {
            emit(EntityDisplayState.Error)
            return@flow
        }

        val resolved = ResolvedEntities(entities) { registryEntries.itemFor(it) }
        emit(resolved.toLoaded())

        observeEntityEvents(serverId, webSocketRepository, filter).collect { event ->
            when (event) {
                is ObserveEvent.EntityEvent.StateChanged -> resolved.update(event.entity)
                is ObserveEvent.EntityEvent.Removed -> resolved.remove(event.entityId)
                is ObserveEvent.EntityEvent.EntityRegistryRefreshed -> {
                    registryEntries = event.entries
                    resolved.resolveAll()
                }
            }
            emit(resolved.toLoaded())
        }
    }.flowOn(backgroundDispatcher)

    /**
     * Resolves the entities selected by [filter] with their display information once, the one-shot
     * counterpart of [observe]. Use [observe] instead to follow the entities and their display
     * information over time.
     *
     * The flow emits [EntityDisplayState.Loading], then [EntityDisplayState.Error] when none of the
     * entities can be retrieved, otherwise a single [EntityDisplayState.Loaded] holding the entities
     * that could be retrieved, sorted by entity id.
     */
    fun snapshot(serverId: Int, filter: EntityFilter): Flow<EntityDisplayState<EntityDisplayWithoutContext>> = flow {
        emit(EntityDisplayState.Loading)

        if (!hasRegisteredServer()) return@flow

        val entities = fetchEntities(serverId, filter).orEmpty()
        if (entities.isEmpty()) {
            emit(EntityDisplayState.Error)
            return@flow
        }

        val registryEntries = serverManager.webSocketRepositoryOrNull(serverId)
            .fetchEntityRegistryEntries(filter)
        emit(EntityDisplayState.Loaded(entities.map { registryEntries.itemFor(it) }))
    }.flowOn(backgroundDispatcher)

    /**
     * Observes the display state of the entities selected by [filter], or of every entity of the
     * server when it is empty: a new [EntityDisplayState.Loaded] is emitted whenever one of their
     * state changes or an area, device, or entity registry update changes the resolved items, so
     * each emission is the current display truth (including the state-dependent
     * [EntityDisplayWithoutContext.icon] and [EntityDisplayWithoutContext.state]). Updates that
     * leave the items unchanged are skipped, and an entity removed from the server leaves the items.
     * Since emissions are complete snapshots, slow consumers can safely `conflate()` the flow and
     * only render the latest one.
     *
     * Only the selected states are requested from the server and followed, and entities that start
     * being selected by [filter] are added to the items.
     *
     * The flow completes with [EntityDisplayState.Error] when the entities cannot be
     * retrieved, and completes after the initial [EntityDisplayState.Loaded] when the state changes
     * cannot be followed (for example when the websocket connection is unavailable), so collectors
     * can tell their last snapshot is no longer kept current.
     */
    fun observeInContext(
        serverId: Int,
        filter: EntityFilter = EntityFilter(),
    ): Flow<EntityDisplayState<EntityDisplayWithContext>> = flow {
        val entities = loadEntities(serverId, filter) ?: return@flow

        val webSocketRepository = serverManager.webSocketRepositoryOrNull(serverId)
        var snapshot = fetchRegistrySnapshot(webSocketRepository, filter)
        val resolved = ResolvedEntities(entities) { resolveInContext(it, snapshot) }
        var lastLoaded = resolved.toLoaded()
        emit(lastLoaded)

        fun refresh(refreshed: RegistrySnapshot) {
            snapshot = refreshed
            resolved.resolveAll()
        }

        observeContextEvents(serverId, webSocketRepository, filter).collect { event ->
            when (event) {
                is ObserveEvent.EntityEvent.StateChanged -> resolved.update(event.entity)
                is ObserveEvent.EntityEvent.Removed -> resolved.remove(event.entityId)
                is ObserveEvent.AreaRegistryRefreshed ->
                    refresh(snapshot.copy(areas = event.areas, floors = event.floors))
                is ObserveEvent.DeviceRegistryRefreshed -> refresh(snapshot.copy(devices = event.devices))
                is ObserveEvent.EntityEvent.EntityRegistryRefreshed -> refresh(snapshot.copy(entries = event.entries))
            }
            val loaded = resolved.toLoaded()
            if (loaded != lastLoaded) {
                lastLoaded = loaded
                emit(loaded)
            }
        }
    }.flowOn(backgroundDispatcher)

    /**
     * Resolves the display state of the entities selected by [filter] once, or of every entity of
     * the server when it is empty, the one-shot counterpart of [observeInContext].
     *
     * When the entities cannot be retrieved the flow completes with [EntityDisplayState.Error].
     */
    fun snapshotInContext(
        serverId: Int,
        filter: EntityFilter = EntityFilter(),
    ): Flow<EntityDisplayState<EntityDisplayWithContext>> = flow {
        val entities = loadEntities(serverId, filter) ?: return@flow
        emit(resolveState(serverId = serverId, entities = entities, filter = filter))
    }.flowOn(backgroundDispatcher)

    /**
     * Merges what an [EntityDisplayWithoutContext] depends on into a single [ObserveEvent] flow: the state
     * changes of the entities selected by [entityFilter] and the entity registry refreshes. The flow
     * completes when the state changes cannot be subscribed to, since the registry updates alone
     * cannot keep the entities current; a registry subscription that cannot be established is
     * skipped.
     */
    private suspend fun observeEntityEvents(
        serverId: Int,
        webSocketRepository: WebSocketRepository?,
        entityFilter: EntityFilter,
    ): Flow<ObserveEvent.EntityEvent> {
        val entityChanges = entityChanges(serverId, entityFilter) ?: return emptyFlow()
        return mergeUntilFirstCompletes(
            entityChanges,
            listOfNotNull(webSocketRepository?.entityRegistryRefreshes(entityFilter)),
        )
    }

    /**
     * Fetches the entities selected by [entityFilter] in a single call, or every entity of the
     * server when it is empty, and null when they can't be retrieved.
     */
    private suspend fun fetchEntities(serverId: Int, entityFilter: EntityFilter): List<Entity>? =
        serverManager.integrationRepositoryOrNull(serverId)?.let { repository ->
            orNull("entities") { repository.getEntities(entityFilter) }
        }

    /**
     * Merges the state changes of the entities selected by [entityFilter], or of every entity of
     * the server when it is empty, and the registry refreshes of the server into a single
     * [ObserveEvent] flow. The flow completes when the state changes cannot be subscribed to, since
     * the registry updates alone cannot keep the entities current; a registry subscription that
     * cannot be established is skipped.
     */
    private suspend fun observeContextEvents(
        serverId: Int,
        webSocketRepository: WebSocketRepository?,
        entityFilter: EntityFilter,
    ): Flow<ObserveEvent> {
        val entityChanges = entityChanges(serverId, entityFilter) ?: return emptyFlow()
        return mergeUntilFirstCompletes(
            entityChanges,
            listOfNotNull(
                webSocketRepository?.areaRegistryRefreshes(),
                webSocketRepository?.deviceRegistryRefreshes(),
                webSocketRepository?.entityRegistryRefreshes(entityFilter),
            ),
        )
    }

    /**
     * Subscription to the state changes and removals of the entities selected by [entityFilter], or
     * of every entity of the server when it is empty, and null when the server cannot be asked for it.
     */
    private suspend fun entityChanges(serverId: Int, entityFilter: EntityFilter): Flow<ObserveEvent.EntityEvent>? {
        val integrationRepository = serverManager.integrationRepositoryOrNull(serverId) ?: return null
        return orNull("entity changes") { integrationRepository.getEntityChanges(entityFilter) }?.map { change ->
            when (change) {
                is EntityChange.StateChanged -> ObserveEvent.EntityEvent.StateChanged(change.entity)
                is EntityChange.Removed -> ObserveEvent.EntityEvent.Removed(change.entityId)
            }
        }
    }

    private fun WebSocketRepository.areaRegistryRefreshes(): Flow<ObserveEvent> =
        getAreaRegistryUpdates().refreshing { ObserveEvent.AreaRegistryRefreshed(fetchAreas(), fetchFloors()) }

    private fun WebSocketRepository.deviceRegistryRefreshes(): Flow<ObserveEvent> =
        getDeviceRegistryUpdates().refreshing { ObserveEvent.DeviceRegistryRefreshed(fetchDevices()) }

    private fun WebSocketRepository.entityRegistryRefreshes(filter: EntityFilter): Flow<ObserveEvent.EntityEvent> =
        getEntityRegistryUpdates().refreshing {
            ObserveEvent.EntityEvent.EntityRegistryRefreshed(fetchEntityRegistryEntries(filter))
        }

    /**
     * Emits the result of [fetch] after each update of this Flow. The updates received while a
     * fetch is in flight are answered by a single other one. The fetch suspends the collector of
     * the returned Flow, so [mergeUntilFirstCompletes] collects it apart from the entity events.
     *
     * For example, with five updates received while the first fetch takes 300ms:
     * ```
     * t=0    update 1 -> fetch A starts
     * t=50   update 2 -> kept as the pending update
     * t=100  update 3 -> replaces update 2
     * t=150  update 4 -> replaces update 3
     * t=200  update 5 -> replaces update 4
     * t=300  fetch A done -> emitted, fetch B starts for the pending update
     * t=600  fetch B done -> emitted, it holds what the five updates changed
     * ```
     */
    private fun <T> Flow<*>.refreshing(fetch: suspend () -> T): Flow<T> = conflate().map { fetch() }

    /**
     * Merges [first] and [others] until [first] completes, which a subscription does when it cannot
     * be established.
     */
    private fun <T> mergeUntilFirstCompletes(first: Flow<T>, others: List<Flow<T>>): Flow<T> = channelFlow {
        val othersJob = launch { others.merge().collect(::send) }
        first.collect(::send)
        othersJob.cancel()
    }

    /**
     * Emits [EntityDisplayState.Error] when no server is registered, returning whether one is, so
     * the callers stop before asking a server that isn't there.
     */
    private suspend fun <T : EntityDisplay> FlowCollector<EntityDisplayState<T>>.hasRegisteredServer(): Boolean {
        if (serverManager.isRegistered()) return true

        Timber.w("No server registered, there is no entity to display")
        emit(EntityDisplayState.Error)
        return false
    }

    private suspend fun resolveState(
        serverId: Int,
        entities: List<Entity>,
        filter: EntityFilter,
    ): EntityDisplayState.Loaded<EntityDisplayWithContext> {
        if (entities.isEmpty()) return EntityDisplayState.Loaded(emptyList())

        val snapshot = fetchRegistrySnapshot(
            serverManager.webSocketRepositoryOrNull(serverId),
            filter,
        )

        return EntityDisplayState.Loaded(entities.map { resolveInContext(it, snapshot) })
    }

    /**
     * Merges [entity] with the registry snapshot into a fully resolved [EntityDisplayWithContext].
     *
     * Each field is resolved from the registry entry of the entity (the display entry on
     * servers >= 2024.10, the classic entry otherwise, [RegistrySnapshot] carries only one
     * of the two) with the following precedence, stopping at the first available value:
     * - name: the registry display name (`en`), the `friendly_name` state attribute, the
     *   entity id
     * - icon: the custom icon of the registry entry (`ic`), the icon derived from the entity
     *   state attributes or its domain
     * - device and parent device names: the name given by the user to the device, the name
     *   provided by its integration, only while they are part of the naming context (see
     *   [namingContext])
     * - area: the area assigned to the entity itself, the area of the device the entity
     *   belongs to, the area of the parent device of a child device
     * - floor: the floor of the resolved area, so a device-inherited area also resolves its
     *   floor
     * - hidden: the `hb` flag (display), a non null `hidden_by` (classic)
     * - category: the `ec` index decoded through the response categories mapping (display),
     *   the raw category string (classic)
     * - display precision: the server-computed `dp` (display); the user-configured precision,
     *   the integration-suggested precision (classic)
     * - labels: only available from the display entry, empty otherwise
     */
    private fun resolveInContext(entity: Entity, snapshot: RegistrySnapshot): EntityDisplayWithContext {
        val displayEntry = snapshot.entries.displayEntry(entity.entityId)
        val classicEntry = snapshot.entries.classicEntry(entity.entityId)

        val device = (displayEntry?.deviceId ?: classicEntry?.deviceId)?.let { snapshot.devices[it] }
        val parentDevice = device?.parentDeviceId?.let { snapshot.devices[it] }
        val areaId = displayEntry?.areaId ?: classicEntry?.areaId ?: device?.areaId ?: parentDevice?.areaId
        val area = areaId?.let { snapshot.areas[it] }
        val floor = area?.floorId?.let { snapshot.floors[it] }
        val context = namingContext(
            entityNextNamePart = displayEntry?.nextNamePart ?: classicEntry?.nextNamePart,
            device = device,
            parentDevice = parentDevice,
        )
        return EntityDisplayWithContext(
            item = snapshot.entries.itemFor(entity),
            areaName = area?.name,
            floorName = floor?.name,
            deviceName = context.deviceName,
            parentDeviceName = context.parentDeviceName,
            omittedOwnerNames = context.omittedOwnerNames,
        )
    }

    /**
     * Splits the devices owning an entity between its naming context and the omitted owners: walking
     * up from the entity, owners are part of the context until the first node with an area of its
     * own, whose `next_name_part` is then `area`. Servers that don't send `next_name_part` (before
     * 2026.10) keep every owner in the context.
     */
    private fun namingContext(
        entityNextNamePart: NextNamePart?,
        device: DeviceRegistryResponse?,
        parentDevice: DeviceRegistryResponse?,
    ): NamingContext {
        // The entity points to its device, unless the entity has an area of its own
        val deviceInContext = entityNextNamePart.pointsTo(NextNamePart.Device)
        // The device points to its parent, unless the device has an area of its own. The walk stops at
        // the first owner out of the context, so the parent is out whenever the device is.
        val parentInContext = deviceInContext && device?.nextNamePart.pointsTo(NextNamePart.ParentDevice)
        val deviceName = device?.displayName
        val parentDeviceName = parentDevice?.displayName
        return NamingContext(
            deviceName = deviceName.takeIf { deviceInContext },
            parentDeviceName = parentDeviceName.takeIf { parentInContext },
            omittedOwnerNames = listOfNotNull(
                deviceName.takeUnless { deviceInContext },
                parentDeviceName.takeUnless { parentInContext },
            ),
        )
    }

    /**
     * Emits [EntityDisplayState.Loading] and fetches the entities selected by [entityFilter], or
     * every entity of the server when it is empty, emitting [EntityDisplayState.Error] and returning
     * null when they cannot be retrieved.
     */
    private suspend fun FlowCollector<EntityDisplayState<EntityDisplayWithContext>>.loadEntities(
        serverId: Int,
        entityFilter: EntityFilter,
    ): List<Entity>? {
        emit(EntityDisplayState.Loading)

        if (!hasRegisteredServer()) return null

        val entities = fetchEntities(serverId, entityFilter)
        if (entities == null) emit(EntityDisplayState.Error)
        return entities
    }

    /** Fetches the registries, the entity one limited to [filter]. */
    private suspend fun fetchRegistrySnapshot(
        webSocketRepository: WebSocketRepository?,
        filter: EntityFilter,
    ): RegistrySnapshot = coroutineScope {
        if (webSocketRepository == null) return@coroutineScope RegistrySnapshot()

        val devices = async { webSocketRepository.fetchDevices() }
        val areas = async { webSocketRepository.fetchAreas() }
        val floors = async { webSocketRepository.fetchFloors() }

        RegistrySnapshot(
            devices = devices.await(),
            areas = areas.await(),
            floors = floors.await(),
        ).withEntityEntries(webSocketRepository, filter)
    }

    private suspend fun WebSocketRepository.fetchDevices(): Map<String, DeviceRegistryResponse> =
        orNull("device registry") { getDeviceRegistry() }.orEmpty().associateBy { it.id }

    private suspend fun WebSocketRepository.fetchAreas(): Map<String, AreaRegistryResponse> =
        orNull("area registry") { getAreaRegistry() }.orEmpty().associateBy { it.areaId }

    private suspend fun WebSocketRepository.fetchFloors(): Map<String, FloorRegistryResponse> =
        orNull("floor registry") { getFloorRegistry() }.orEmpty().associateBy { it.floorId }

    /**
     * Returns a copy of the snapshot with freshly fetched entity registry entries, limited to
     * [filter].
     */
    private suspend fun RegistrySnapshot.withEntityEntries(
        webSocketRepository: WebSocketRepository,
        filter: EntityFilter,
    ) = copy(entries = webSocketRepository.fetchEntityRegistryEntries(filter))
}

/**
 * Keeps the display items of the observed entities up to date without resolving them all on each change.
 *
 * Changes are received one entity at a time, even when a subscription starts with the state of all of
 * them, and resolving an item is costly. The resolved items are kept, so [update] only resolves the entity
 * that changed. The entities are kept too, for [resolveAll] to resolve them again when the registries used
 * by [resolve] change.
 */
private class ResolvedEntities<T : EntityDisplay>(entities: List<Entity>, private val resolve: (Entity) -> T) {
    private val entitiesById = entities.associateByTo(LinkedHashMap()) { it.entityId }
    private val itemsById = entitiesById.mapValuesTo(LinkedHashMap()) { resolve(it.value) }

    /** Adds [entity], or replaces its previous state. */
    fun update(entity: Entity) {
        entitiesById[entity.entityId] = entity
        itemsById[entity.entityId] = resolve(entity)
    }

    fun remove(entityId: String) {
        entitiesById.remove(entityId)
        itemsById.remove(entityId)
    }

    /** Resolves every entity again, for when what [resolve] depends on changed. */
    fun resolveAll() {
        entitiesById.mapValuesTo(itemsById) { resolve(it.value) }
    }

    /** The current items, as a copy the next changes don't affect. */
    fun toLoaded() = EntityDisplayState.Loaded(itemsById.toMap())
}

/**
 * Events driving new emissions of [EntitiesForDisplayManager.observe]. Registry events carry the
 * registry fetched again after it changed, so only that part of the [RegistrySnapshot] is replaced.
 */
private sealed interface ObserveEvent {
    sealed interface EntityEvent : ObserveEvent {
        /** An entity state changed. */
        data class StateChanged(val entity: Entity) : EntityEvent

        /** An entity was removed from the server. */
        data class Removed(val entityId: String) : EntityEvent

        /** The entity registry fetched again after one of its entries changed. */
        class EntityRegistryRefreshed(val entries: EntityRegistryEntries) : EntityEvent
    }

    /** The areas fetched again after one changed, along with the floors they resolve through. */
    class AreaRegistryRefreshed(
        val areas: Map<String, AreaRegistryResponse>,
        val floors: Map<String, FloorRegistryResponse>,
    ) : ObserveEvent

    /** The device registry fetched again after one of its entries changed. */
    class DeviceRegistryRefreshed(val devices: Map<String, DeviceRegistryResponse>) : ObserveEvent
}

/**
 * Name to display for this entity when its registry entry is not available, resolved with the same
 * rules as [EntityDisplay.name] without registry: its `friendly_name` state attribute, or its id.
 *
 * Prefer the name resolved by [EntitiesForDisplayManager], and use this one only as its fallback
 * when the display information could not be resolved.
 */
fun Entity.displayNameWithoutRegistry(): String = EntityRegistryEntries().nameOf(this)

/**
 * Entity registry of a server, the source of everything an [EntityDisplayWithoutContext] resolves beyond the
 * entity state: servers >= 2024.10 provide the display entries, older ones the classic entries.
 */
private class EntityRegistryEntries(
    private val displayEntries: Map<String, EntityRegistryDisplayEntry>? = null,
    private val entityCategories: Map<Int, String> = emptyMap(),
    private val classicEntries: Map<String, EntityRegistryResponse>? = null,
) {
    /** Display entry of [entityId], for the callers needing what only it holds (area, device). */
    fun displayEntry(entityId: String): EntityRegistryDisplayEntry? = displayEntries?.get(entityId)

    /** Classic entry of [entityId], for the callers needing what only it holds (area, device). */
    fun classicEntry(entityId: String): EntityRegistryResponse? = classicEntries?.get(entityId)

    /**
     * Name to display for [entity]: the name of its registry entry, its `friendly_name` state
     * attribute, or its id. This is the single place where the app decides how an entity is named,
     * so a caller without registry entries resolves the same name as one with them.
     */
    fun nameOf(entity: Entity): String =
        displayEntries?.get(entity.entityId)?.name?.takeIf { it.isNotBlank() } ?: entity.friendlyName

    /**
     * Resolves [entity] into everything its state and the registry provide, with the following
     * precedence, stopping at the first available value:
     * - name: the registry display name (`en`), the `friendly_name` state attribute, the entity id
     * - icon: the custom icon of the registry entry (`ic`), the icon derived from the entity state
     *   attributes or its domain
     * - hidden: the `hb` flag (display), a non null `hidden_by` (classic)
     * - category: the `ec` index decoded through the response categories mapping (display), the raw
     *   category string (classic)
     * - display precision: the server-computed `dp` (display); the user-configured precision, the
     *   integration-suggested precision (classic)
     * - labels: only available from the display entry, empty otherwise
     */
    fun itemFor(entity: Entity): EntityDisplayWithoutContext {
        val displayEntry = displayEntry(entity.entityId)
        val classicEntry = classicEntry(entity.entityId)

        return EntityDisplayWithoutContext(
            entity = entity,
            name = nameOf(entity),
            customIcon = displayEntry?.icon.toIcon(),
            isHidden = displayEntry?.hidden ?: (classicEntry?.hiddenBy != null),
            entityCategory = displayEntry?.entityCategory
                ?.let { EntityCategory.fromString(entityCategories[it]) }
                ?: EntityCategory.fromString(classicEntry?.entityCategory),
            displayPrecision = displayEntry?.displayPrecision
                ?: classicEntry?.options?.sensor?.let { it.displayPrecision ?: it.suggestedDisplayPrecision },
            labels = displayEntry?.labels.orEmpty(),
        )
    }

    private fun String?.toIcon(): MdiIcon? = this
        ?.takeIf { it.startsWith(MDI_PREFIX) }
        ?.let { Mdi.fromHaName(it) }
}

/**
 * Fetches the entity registry of the server, limited to [filter], falling back to the classic
 * registry when the display one is unavailable, and empty when there is no websocket to ask.
 */
private suspend fun WebSocketRepository?.fetchEntityRegistryEntries(filter: EntityFilter): EntityRegistryEntries {
    if (this == null) return EntityRegistryEntries()

    val displayResponse = orNull("entity display registry") { getEntityRegistryDisplay(filter) }
    // Fall back to the classic registry when the display command is unavailable or failed
    val classicEntries = if (displayResponse == null) orNull("entity registry") { getEntityRegistry() } else null

    return EntityRegistryEntries(
        displayEntries = displayResponse?.entities?.associateBy { it.entityId },
        entityCategories = displayResponse?.entityCategories.orEmpty(),
        classicEntries = classicEntries?.associateBy { it.entityId },
    )
}

/**
 * Absorbs failures of the repository call fetching [name], which the display pipeline degrades
 * from rather than fails on; cancellation still propagates.
 */
private suspend fun <T> orNull(name: String, call: suspend () -> T?): T? = try {
    call()
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    Timber.e(e, "Couldn't get $name")
    null
}

/** Name of the device to display: the one given by the user, the one provided by its integration. */
private val DeviceRegistryResponse.displayName: String?
    get() = nameByUser ?: name

/** Whether this next name part points to [owner], keeping it in the naming context. */
private fun NextNamePart?.pointsTo(owner: NextNamePart): Boolean = when (this) {
    // Servers before 2026.10 don't send it, every owner stays in the naming context
    null -> true
    // The entry has an area of its own, or a part the app doesn't know: the walk stops here
    NextNamePart.Area, is NextNamePart.Unknown -> false
    NextNamePart.Device, NextNamePart.ParentDevice -> this == owner
}

/** Device names of an entity split between its naming context and the omitted owners. */
private data class NamingContext(
    val deviceName: String?,
    val parentDeviceName: String?,
    val omittedOwnerNames: List<String>,
)

/**
 * Registry data fetched once per resolution, indexed by id for the merge.
 */
private data class RegistrySnapshot(
    val entries: EntityRegistryEntries = EntityRegistryEntries(),
    val devices: Map<String, DeviceRegistryResponse> = emptyMap(),
    val areas: Map<String, AreaRegistryResponse> = emptyMap(),
    val floors: Map<String, FloorRegistryResponse> = emptyMap(),
)
