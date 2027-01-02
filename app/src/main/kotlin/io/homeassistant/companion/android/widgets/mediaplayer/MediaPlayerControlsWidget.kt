package io.homeassistant.companion.android.widgets.mediaplayer

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.view.View
import android.widget.RemoteViews
import android.widget.Toast
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import coil3.imageLoader
import coil3.request.ImageRequest
import coil3.request.allowHardware
import coil3.toBitmap
import com.google.android.material.color.DynamicColors
import dagger.hilt.android.AndroidEntryPoint
import io.github.timoptr.mdiicons.Mdi
import io.github.timoptr.mdiicons.generated.Cast
import io.github.timoptr.mdiicons.toBitmap
import io.homeassistant.companion.android.R
import io.homeassistant.companion.android.common.R as commonR
import io.homeassistant.companion.android.common.data.integration.Entity
import io.homeassistant.companion.android.common.data.integration.EntityExt.MEDIA_PLAYER_STATE_BUFFERING
import io.homeassistant.companion.android.common.data.integration.EntityExt.MEDIA_PLAYER_STATE_PLAYING
import io.homeassistant.companion.android.common.data.integration.IntegrationDomains.MEDIA_PLAYER_DOMAIN
import io.homeassistant.companion.android.common.data.integration.entityPicturePath
import io.homeassistant.companion.android.common.data.integration.getMediaPlayerControls
import io.homeassistant.companion.android.common.data.servers.firstUrlOrNull
import io.homeassistant.companion.android.common.util.MDI_PREFIX
import io.homeassistant.companion.android.common.util.fromHaName
import io.homeassistant.companion.android.database.widget.MediaPlayerControlsWidgetDao
import io.homeassistant.companion.android.database.widget.MediaPlayerControlsWidgetEntity
import io.homeassistant.companion.android.database.widget.WidgetBackgroundType
import io.homeassistant.companion.android.widgets.BaseWidgetProvider
import java.util.LinkedList
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import timber.log.Timber

private const val MEDIA_ICON_SIZE_DP = 24

private sealed interface PlaybackAction {
    val serviceAction: String

    @get:DrawableRes val iconRes: Int

    @get:StringRes val contentDescriptionRes: Int

    data object Play : PlaybackAction {
        override val serviceAction = "media_play"
        override val iconRes = R.drawable.ic_play
        override val contentDescriptionRes = commonR.string.widget_media_play_button
    }

    data object Pause : PlaybackAction {
        override val serviceAction = "media_pause"
        override val iconRes = R.drawable.ic_pause
        override val contentDescriptionRes = commonR.string.widget_media_pause_button
    }

    data object Stop : PlaybackAction {
        override val serviceAction = "media_stop"
        override val iconRes = R.drawable.ic_stop
        override val contentDescriptionRes = commonR.string.widget_media_stop_button
    }
}

@AndroidEntryPoint
class MediaPlayerControlsWidget : BaseWidgetProvider<MediaPlayerControlsWidgetEntity, MediaPlayerControlsWidgetDao>() {

    companion object {
        internal const val UPDATE_MEDIA_IMAGE =
            "io.homeassistant.companion.android.widgets.media_player_controls.MediaPlayerControlsWidget.UPDATE_MEDIA_IMAGE"
        internal const val CALL_PREV_TRACK =
            "io.homeassistant.companion.android.widgets.media_player_controls.MediaPlayerControlsWidget.CALL_PREV_TRACK"
        internal const val CALL_REWIND =
            "io.homeassistant.companion.android.widgets.media_player_controls.MediaPlayerControlsWidget.CALL_REWIND"
        internal const val CALL_PLAYPAUSE =
            "io.homeassistant.companion.android.widgets.media_player_controls.MediaPlayerControlsWidget.CALL_PLAYPAUSE"
        internal const val CALL_FASTFORWARD =
            "io.homeassistant.companion.android.widgets.media_player_controls.MediaPlayerControlsWidget.CALL_FASTFORWARD"
        internal const val CALL_NEXT_TRACK =
            "io.homeassistant.companion.android.widgets.media_player_controls.MediaPlayerControlsWidget.CALL_NEXT_TRACK"
        internal const val CALL_VOLUME_DOWN =
            "io.homeassistant.companion.android.widgets.media_player_controls.MediaPlayerControlsWidget.CALL_VOLUME_DOWN"
        internal const val CALL_VOLUME_UP =
            "io.homeassistant.companion.android.widgets.media_player_controls.MediaPlayerControlsWidget.CALL_VOLUME_UP"
    }

    override fun getWidgetProvider(context: Context): ComponentName =
        ComponentName(context, MediaPlayerControlsWidget::class.java)

    override suspend fun getWidgetRemoteViews(
        context: Context,
        appWidgetId: Int,
        suggestedEntity: Entity?,
    ): RemoteViews {
        val updateMediaIntent = Intent(context, MediaPlayerControlsWidget::class.java).apply {
            action = UPDATE_MEDIA_IMAGE
            putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
        }

        val prevTrackIntent = Intent(context, MediaPlayerControlsWidget::class.java).apply {
            action = CALL_PREV_TRACK
            putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
        }

        val rewindIntent = Intent(context, MediaPlayerControlsWidget::class.java).apply {
            action = CALL_REWIND
            putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
        }

        val playPauseIntent = Intent(context, MediaPlayerControlsWidget::class.java).apply {
            action = CALL_PLAYPAUSE
            putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
        }

        val fastForwardIntent = Intent(context, MediaPlayerControlsWidget::class.java).apply {
            action = CALL_FASTFORWARD
            putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
        }

        val nextTrackIntent = Intent(context, MediaPlayerControlsWidget::class.java).apply {
            action = CALL_NEXT_TRACK
            putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
        }

        val volumeDownIntent = Intent(context, MediaPlayerControlsWidget::class.java).apply {
            action = CALL_VOLUME_DOWN
            putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
        }

        val volumeUpIntent = Intent(context, MediaPlayerControlsWidget::class.java).apply {
            action = CALL_VOLUME_UP
            putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
        }

        val widget = dao.get(appWidgetId)
        val useDynamicColors =
            widget?.backgroundType == WidgetBackgroundType.DYNAMICCOLOR && DynamicColors.isDynamicColorAvailable()
        return RemoteViews(
            context.packageName,
            if (useDynamicColors) {
                R.layout.widget_media_controls_wrapper_dynamiccolor
            } else {
                R.layout.widget_media_controls_wrapper_default
            },
        ).apply {
            if (widget != null) {
                val entityIds: LinkedList<String> = LinkedList()
                entityIds.addAll(widget.entityId.split(","))

                var label: String? = widget.label
                val showVolume: Boolean = widget.showVolume
                val showSkip: Boolean = widget.showSkip
                val showSeek: Boolean = widget.showSeek
                val showSource: Boolean = widget.showSource
                val entity = getEntity(context, widget.serverId, entityIds, suggestedEntity)

                val mediaPlayerControls = entity?.getMediaPlayerControls()
                val playbackAction = getPlaybackAction(entity)
                if (playbackAction != null) {
                    setImageViewResource(R.id.widgetPlayPauseButton, playbackAction.iconRes)
                    setContentDescription(
                        R.id.widgetPlayPauseButton,
                        context.getString(playbackAction.contentDescriptionRes),
                    )
                    setViewVisibility(R.id.widgetPlayPauseButton, View.VISIBLE)
                } else {
                    setViewVisibility(R.id.widgetPlayPauseButton, View.GONE)
                }

                val artist = (
                    entity?.attributes?.get(
                        "media_artist",
                    ) ?: entity?.attributes?.get("media_album_artist")
                    )?.toString()
                val title = entity?.attributes?.get("media_title")?.toString()
                val album = entity?.attributes?.get("media_album_name")?.toString()
                val icon = entity?.attributes?.get("icon")?.toString()

                if (widget.backgroundType == WidgetBackgroundType.TRANSPARENT) {
                    setInt(R.id.widgetLayout, "setBackgroundColor", Color.TRANSPARENT)
                }

                if ((artist != null || album != null) && title != null) {
                    setTextViewText(
                        R.id.widgetMediaInfoArtist,
                        when {
                            artist != null && album != null -> "$artist - $album"
                            album != null -> album
                            else -> artist
                        },
                    )
                    setTextViewText(
                        R.id.widgetMediaInfoTitle,
                        title,
                    )
                    setViewVisibility(
                        R.id.widgetMediaInfoTitle,
                        View.VISIBLE,
                    )
                    setViewVisibility(
                        R.id.widgetMediaInfoArtist,
                        View.VISIBLE,
                    )
                    setViewVisibility(
                        R.id.widgetLabel,
                        View.GONE,
                    )
                } else {
                    if (artist != null) {
                        label = artist
                    }
                    if (artist == null && title != null) {
                        label = title
                    }
                    if (artist == null && title == null && album != null) {
                        label = album
                    }
                    setTextViewText(
                        R.id.widgetLabel,
                        label ?: entity?.entityId,
                    )
                    setViewVisibility(
                        R.id.widgetMediaInfoTitle,
                        View.GONE,
                    )
                    setViewVisibility(
                        R.id.widgetMediaInfoArtist,
                        View.GONE,
                    )
                    setViewVisibility(
                        R.id.widgetLabel,
                        View.VISIBLE,
                    )
                }

                val mediaIcon = icon?.takeIf { it.startsWith(MDI_PREFIX) }?.let { Mdi.fromHaName(it) } ?: Mdi.Cast
                val iconBitmap = mediaIcon.toBitmap(context, MEDIA_ICON_SIZE_DP, Color.WHITE)

                setImageViewBitmap(
                    R.id.widgetSourceIcon,
                    iconBitmap,
                )

                val entityPictureUrl = entity?.entityPicturePath()
                val baseUrl = try {
                    serverManager.connectionStateProvider(
                        widget.serverId,
                    )
                } catch (e: CancellationException) {
                    throw e
                } catch (e: IllegalStateException) {
                    Timber.e(e, "The server does not exist anymore, could have been removed")
                    null
                }?.urlFlow()?.firstUrlOrNull()?.toString()?.removeSuffix("/") ?: ""
                val url = if (entityPictureUrl?.startsWith("http") ==
                    true
                ) {
                    entityPictureUrl
                } else {
                    "$baseUrl$entityPictureUrl"
                }
                if (entityPictureUrl == null) {
                    setViewVisibility(
                        R.id.widgetMediaPlaceholder,
                        View.VISIBLE,
                    )
                    setViewVisibility(
                        R.id.widgetMediaImage,
                        View.GONE,
                    )
                } else {
                    setViewVisibility(
                        R.id.widgetMediaImage,
                        View.VISIBLE,
                    )
                    setViewVisibility(
                        R.id.widgetMediaPlaceholder,
                        View.GONE,
                    )
                    Timber.d("Fetching media preview image")
                    try {
                        context.imageLoader.execute(
                            ImageRequest.Builder(context)
                                .data(url)
                                // RemoteViews requires software bitmaps for serialization
                                .allowHardware(false)
                                .size(1024)
                                .build(),
                        ).image?.toBitmap()?.let {
                            setImageViewBitmap(R.id.widgetMediaImage, it)
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Timber.e(e, "Unable to load image")
                    }
                }

                setOnClickPendingIntent(
                    R.id.widgetMediaImage,
                    PendingIntent.getBroadcast(
                        context,
                        appWidgetId,
                        updateMediaIntent,
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                    ),
                )
                setOnClickPendingIntent(
                    R.id.widgetMediaPlaceholder,
                    PendingIntent.getBroadcast(
                        context,
                        appWidgetId,
                        updateMediaIntent,
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                    ),
                )
                if (playbackAction != null) {
                    setOnClickPendingIntent(
                        R.id.widgetPlayPauseButton,
                        PendingIntent.getBroadcast(
                            context,
                            appWidgetId,
                            playPauseIntent,
                            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                        ),
                    )
                }

                if (
                    showVolume &&
                    mediaPlayerControls?.let { it.supportsVolumeSet || it.supportsVolumeStep } == true
                ) {
                    setOnClickPendingIntent(
                        R.id.widgetVolumeDownButton,
                        PendingIntent.getBroadcast(
                            context,
                            appWidgetId,
                            volumeDownIntent,
                            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                        ),
                    )
                    setOnClickPendingIntent(
                        R.id.widgetVolumeUpButton,
                        PendingIntent.getBroadcast(
                            context,
                            appWidgetId,
                            volumeUpIntent,
                            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                        ),
                    )
                    setViewVisibility(R.id.widgetVolumeDownButton, View.VISIBLE)
                    setViewVisibility(R.id.widgetVolumeUpButton, View.VISIBLE)
                } else {
                    setViewVisibility(R.id.widgetVolumeDownButton, View.GONE)
                    setViewVisibility(R.id.widgetVolumeUpButton, View.GONE)
                }

                val showPreviousTrack = showSkip && mediaPlayerControls?.supportsPreviousTrack == true
                val showNextTrack = showSkip && mediaPlayerControls?.supportsNextTrack == true
                setViewVisibility(
                    R.id.widgetPrevTrackButton,
                    if (showPreviousTrack) View.VISIBLE else View.GONE,
                )
                setViewVisibility(
                    R.id.widgetNextTrackButton,
                    if (showNextTrack) View.VISIBLE else View.GONE,
                )
                if (showPreviousTrack) {
                    setOnClickPendingIntent(
                        R.id.widgetPrevTrackButton,
                        PendingIntent.getBroadcast(
                            context,
                            appWidgetId,
                            prevTrackIntent,
                            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                        ),
                    )
                }
                if (showNextTrack) {
                    setOnClickPendingIntent(
                        R.id.widgetNextTrackButton,
                        PendingIntent.getBroadcast(
                            context,
                            appWidgetId,
                            nextTrackIntent,
                            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                        ),
                    )
                }

                if (showSeek && mediaPlayerControls?.supportsSeek == true) {
                    setOnClickPendingIntent(
                        R.id.widgetRewindButton,
                        PendingIntent.getBroadcast(
                            context,
                            appWidgetId,
                            rewindIntent,
                            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                        ),
                    )
                    setOnClickPendingIntent(
                        R.id.widgetFastForwardButton,
                        PendingIntent.getBroadcast(
                            context,
                            appWidgetId,
                            fastForwardIntent,
                            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                        ),
                    )
                    setViewVisibility(R.id.widgetRewindButton, View.VISIBLE)
                    setViewVisibility(R.id.widgetFastForwardButton, View.VISIBLE)
                } else {
                    setViewVisibility(R.id.widgetRewindButton, View.GONE)
                    setViewVisibility(R.id.widgetFastForwardButton, View.GONE)
                }

                if (showSource) {
                    setTextViewText(R.id.widgetSourceLabel, entity?.attributes?.get("friendly_name").toString())
                    setViewVisibility(R.id.widgetSourceLabel, View.VISIBLE)
                } else {
                    setViewVisibility(R.id.widgetSourceLabel, View.INVISIBLE)
                }
            } else {
                setTextViewText(R.id.widgetLabel, "")
            }
        }
    }

    override suspend fun getAllWidgetIdsWithEntities(context: Context): Map<Int, Pair<Int, List<String>>> =
        dao.getAll().associate { it.id to (it.serverId to it.entityId.split(",")) }

    private suspend fun getEntity(
        context: Context,
        serverId: Int,
        entityIds: List<String>,
        suggestedEntity: Entity?,
    ): Entity? {
        val entity: Entity?
        try {
            entity = if (suggestedEntity != null && entityIds.contains(suggestedEntity.entityId)) {
                suggestedEntity
            } else {
                val entities: LinkedList<Entity?> = LinkedList()
                entityIds.forEach {
                    val e = serverManager.integrationRepository(serverId).getEntity(it)
                    if (e?.state == MEDIA_PLAYER_STATE_PLAYING) return e
                    entities.add(e)
                }
                return entities[0]
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.d(e, "Failed to fetch entity or entity does not exist")
            if (lastIntent == UPDATE_MEDIA_IMAGE) {
                withContext(Dispatchers.Main) {
                    Toast.makeText(context, commonR.string.widget_entity_fetch_error, Toast.LENGTH_LONG).show()
                }
            }
            return null
        }

        return entity
    }

    override suspend fun onReceiveIntentNotHandled(context: Context, intent: Intent, appWidgetId: Int) {
        val action = intent.action.toString()

        Timber.d(
            "Broadcast received: " + System.lineSeparator() +
                "Broadcast action: " + action + System.lineSeparator() +
                "AppWidgetId: " + appWidgetId,
        )

        when (action) {
            UPDATE_MEDIA_IMAGE -> updateView(context, appWidgetId)
            CALL_PREV_TRACK -> callPreviousTrackAction(context, appWidgetId)
            CALL_REWIND -> callRewindAction(context, appWidgetId)
            CALL_PLAYPAUSE -> callPlayPauseAction(context, appWidgetId)
            CALL_FASTFORWARD -> callFastForwardAction(context, appWidgetId)
            CALL_NEXT_TRACK -> callNextTrackAction(context, appWidgetId)
            CALL_VOLUME_DOWN -> callVolumeDownAction(context, appWidgetId)
            CALL_VOLUME_UP -> callVolumeUpAction(context, appWidgetId)
            else -> {} // no-op
        }
    }

    override suspend fun onEntityStateChanged(context: Context, appWidgetId: Int, entity: Entity) {
        dao.get(appWidgetId)?.let {
            val views =
                getWidgetRemoteViews(
                    context,
                    appWidgetId,
                    getEntity(context, it.serverId, it.entityId.split(","), null),
                )
            AppWidgetManager.getInstance(context).updateAppWidget(appWidgetId, views)
        }
    }

    private suspend fun callPreviousTrackAction(context: Context, appWidgetId: Int) {
        Timber.d("Retrieving media player entity for app widget $appWidgetId")
        val entity = dao.get(appWidgetId) ?: run {
            Timber.d("Failed to retrieve media player entity")
            return
        }

        Timber.d(
            "Calling previous track action:" + System.lineSeparator() +
                "entity id: " + entity.entityId + System.lineSeparator(),
        )

        val action = "media_previous_track"
        val entityId: String = getEntity(
            context,
            entity.serverId,
            entity.entityId.split(","),
            null,
        )?.entityId.toString()

        val actionDataMap: HashMap<String, Any> = hashMapOf("entity_id" to entityId)

        try {
            serverManager.integrationRepository(
                entity.serverId,
            ).callAction(MEDIA_PLAYER_DOMAIN, action, actionDataMap)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.e(e, "Failed to call previous track action")
        }
    }

    private suspend fun callRewindAction(context: Context, appWidgetId: Int) {
        Timber.d("Retrieving media player entity for app widget $appWidgetId")
        val entity: MediaPlayerControlsWidgetEntity? = dao.get(appWidgetId)

        if (entity == null) {
            Timber.d("Failed to retrieve media player entity")
            return
        }

        Timber.d(
            "Calling rewind action:" + System.lineSeparator() +
                "entity id: " + entity.entityId + System.lineSeparator(),
        )

        val currentEntityInfo = try {
            serverManager.integrationRepository(entity.serverId).getEntity(entity.entityId)
        } catch (e: Exception) {
            null
        }
        if (currentEntityInfo == null) {
            Timber.d("Failed to fetch entity or entity does not exist")
            if (lastIntent != Intent.ACTION_SCREEN_ON) {
                withContext(Dispatchers.Main) {
                    Toast.makeText(context, commonR.string.widget_entity_fetch_error, Toast.LENGTH_LONG).show()
                }
            }
            return
        }

        val fetchedAttributes = currentEntityInfo.attributes
        val currentTime = fetchedAttributes["media_position"]?.toString()?.toDoubleOrNull()

        if (currentTime == null || !currentTime.isFinite()) {
            Timber.d("Failed to get entity current time, aborting call")
            return
        }

        val action = "media_seek"
        val entityId: String = getEntity(
            context,
            entity.serverId,
            entity.entityId.split(","),
            null,
        )?.entityId.toString()

        val actionDataMap: HashMap<String, Any> = hashMapOf(
            "entity_id" to entityId,
            "seek_position" to (currentTime - 10).coerceAtLeast(0.0),
        )

        try {
            serverManager.integrationRepository(
                entity.serverId,
            ).callAction(MEDIA_PLAYER_DOMAIN, action, actionDataMap)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.e(e, "Exception calling rewind action")
        }
    }

    private suspend fun callPlayPauseAction(context: Context, appWidgetId: Int) {
        Timber.d("Retrieving media player entity for app widget $appWidgetId")
        val entity: MediaPlayerControlsWidgetEntity? = dao.get(appWidgetId)

        if (entity == null) {
            Timber.d("Failed to retrieve media player entity")
            return
        }

        Timber.d(
            "Calling play/pause action:" + System.lineSeparator() +
                "entity id: " + entity.entityId + System.lineSeparator(),
        )

        val actionEntity = getEntity(
            context,
            entity.serverId,
            entity.entityId.split(","),
            null,
        )
        val playbackAction = actionEntity?.let { getPlaybackAction(it) }
        if (actionEntity == null) {
            Timber.d("Failed to resolve media player entity for play/pause action")
        } else if (playbackAction == null) {
            Timber.d("Media player entity does not support a playback action")
        } else {
            try {
                serverManager.integrationRepository(entity.serverId).callAction(
                    MEDIA_PLAYER_DOMAIN,
                    playbackAction.serviceAction,
                    mapOf("entity_id" to actionEntity.entityId),
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.e(e, "Exception calling play pause action")
            }
        }
    }

    /** Returns the supported playback action for the entity's current state, if any. */
    private fun getPlaybackAction(entity: Entity?): PlaybackAction? {
        val controls = entity?.getMediaPlayerControls()
        val isActive = entity?.state == MEDIA_PLAYER_STATE_PLAYING ||
            entity?.state == MEDIA_PLAYER_STATE_BUFFERING
        return when {
            !isActive && controls?.supportsPlay == true -> PlaybackAction.Play
            isActive && controls?.supportsPause == true -> PlaybackAction.Pause
            isActive && controls?.supportsStop == true -> PlaybackAction.Stop
            else -> null
        }
    }

    private suspend fun callFastForwardAction(context: Context, appWidgetId: Int) {
        Timber.d("Retrieving media player entity for app widget $appWidgetId")
        val entity: MediaPlayerControlsWidgetEntity? = dao.get(appWidgetId)

        if (entity == null) {
            Timber.d("Failed to retrieve media player entity")
            return
        }

        Timber.d(
            "Calling fast forward action:" + System.lineSeparator() +
                "entity id: " + entity.entityId + System.lineSeparator(),
        )

        val currentEntityInfo = try {
            serverManager.integrationRepository(entity.serverId).getEntity(entity.entityId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
        if (currentEntityInfo == null) {
            Timber.d("Failed to fetch entity or entity does not exist")
            if (lastIntent != Intent.ACTION_SCREEN_ON) {
                withContext(Dispatchers.Main) {
                    Toast.makeText(context, commonR.string.widget_entity_fetch_error, Toast.LENGTH_LONG).show()
                }
            }
            return
        }

        val fetchedAttributes = currentEntityInfo.attributes
        val currentTime = fetchedAttributes["media_position"]?.toString()?.toDoubleOrNull()

        if (currentTime == null || !currentTime.isFinite()) {
            Timber.d("Failed to get entity current time, aborting call")
            return
        }

        val action = "media_seek"
        val entityId: String = getEntity(
            context,
            entity.serverId,
            entity.entityId.split(","),
            null,
        )?.entityId.toString()

        val actionDataMap: HashMap<String, Any> = hashMapOf(
            "entity_id" to entityId,
            "seek_position" to currentTime + 10,
        )

        try {
            serverManager.integrationRepository(
                entity.serverId,
            ).callAction(MEDIA_PLAYER_DOMAIN, action, actionDataMap)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.e(e, "Exception calling fast forward action")
        }
    }

    private suspend fun callNextTrackAction(context: Context, appWidgetId: Int) {
        Timber.d("Retrieving media player entity for app widget $appWidgetId")
        val entity: MediaPlayerControlsWidgetEntity? = dao.get(appWidgetId)

        if (entity == null) {
            Timber.d("Failed to retrieve media player entity")
            return
        }

        Timber.d(
            "Calling next track action:" + System.lineSeparator() +
                "entity id: " + entity.entityId + System.lineSeparator(),
        )

        val action = "media_next_track"
        val entityId: String = getEntity(
            context,
            entity.serverId,
            entity.entityId.split(","),
            null,
        )?.entityId.toString()

        val actionDataMap: HashMap<String, Any> = hashMapOf("entity_id" to entityId)

        try {
            serverManager.integrationRepository(
                entity.serverId,
            ).callAction(MEDIA_PLAYER_DOMAIN, action, actionDataMap)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.e(e, "Exception calling next track action")
        }
    }

    private suspend fun callVolumeDownAction(context: Context, appWidgetId: Int) {
        Timber.d("Retrieving media player entity for app widget $appWidgetId")
        val entity: MediaPlayerControlsWidgetEntity? = dao.get(appWidgetId)

        if (entity == null) {
            Timber.d("Failed to retrieve media player entity")
            return
        }

        Timber.d(
            "Calling volume down action:" + System.lineSeparator() +
                "entity id: " + entity.entityId + System.lineSeparator(),
        )

        val action = "volume_down"
        val entityId: String = getEntity(
            context,
            entity.serverId,
            entity.entityId.split(","),
            null,
        )?.entityId.toString()

        val actionDataMap: HashMap<String, Any> = hashMapOf("entity_id" to entityId)

        try {
            serverManager.integrationRepository(
                entity.serverId,
            ).callAction(MEDIA_PLAYER_DOMAIN, action, actionDataMap)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.e(e, "Exception calling volume down action")
        }
    }

    private suspend fun callVolumeUpAction(context: Context, appWidgetId: Int) {
        Timber.d("Retrieving media player entity for app widget $appWidgetId")
        val entity: MediaPlayerControlsWidgetEntity? = dao.get(appWidgetId)

        if (entity == null) {
            Timber.d("Failed to retrieve media player entity")
            return
        }

        Timber.d(
            "Calling volume up action:" + System.lineSeparator() +
                "entity id: " + entity.entityId + System.lineSeparator(),
        )

        val action = "volume_up"
        val entityId: String = getEntity(
            context,
            entity.serverId,
            entity.entityId.split(","),
            null,
        )?.entityId.toString()

        val actionDataMap: HashMap<String, Any> = hashMapOf("entity_id" to entityId)

        try {
            serverManager.integrationRepository(
                entity.serverId,
            ).callAction(MEDIA_PLAYER_DOMAIN, action, actionDataMap)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.e(e, "Exception calling volume up action")
        }
    }

    override fun onDeleted(context: Context, appWidgetIds: IntArray) {
        widgetScope.launch {
            dao.deleteAll(appWidgetIds)
            appWidgetIds.forEach { removeSubscription(it) }
        }
    }
}
