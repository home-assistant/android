package io.homeassistant.companion.android.widgets.todo

import android.content.Context
import android.os.Build
import android.os.Parcelable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.core.graphics.toColorInt
import androidx.glance.GlanceTheme
import androidx.glance.color.ColorProvider as DayNightColorProvider
import androidx.glance.color.ColorProviders
import androidx.glance.material.ColorProviders
import androidx.glance.unit.ColorProvider
import io.homeassistant.companion.android.common.compose.theme.DarkHAColorScheme
import io.homeassistant.companion.android.common.compose.theme.LightHAColorScheme
import io.homeassistant.companion.android.common.data.integration.display.EntityDisplay
import io.homeassistant.companion.android.common.data.websocket.impl.entities.GetTodosResponse.TodoItem.Companion.COMPLETED_STATUS
import io.homeassistant.companion.android.common.util.SdkVersion
import io.homeassistant.companion.android.database.widget.TodoWidgetEntity
import io.homeassistant.companion.android.database.widget.WidgetBackgroundType
import io.homeassistant.companion.android.util.compose.HomeAssistantGlanceTheme
import io.homeassistant.companion.android.util.compose.glanceHaLightColors
import io.homeassistant.companion.android.util.compose.glanceHaWarningColor
import io.homeassistant.companion.android.widgets.configure.WidgetTextColor
import kotlinx.parcelize.Parcelize

private const val TRANSPARENT_SECONDARY_ALPHA = 0.75f // Use 75% opacity for secondary text in the Transparent theme

@Parcelize
internal data class TodoItemState(val uid: String?, val name: String, val done: Boolean, val due: String? = null) :
    Parcelable {
    companion object {
        fun from(todoItem: TodoWidgetEntity.TodoItem): TodoItemState {
            return TodoItemState(
                uid = todoItem.uid,
                name = todoItem.summary ?: "",
                done = todoItem.status == COMPLETED_STATUS,
                due = todoItem.due,
            )
        }
    }
}

internal sealed interface TodoState {
    val backgroundType: WidgetBackgroundType
        get() = if (SdkVersion.isAtLeast(Build.VERSION_CODES.S)) {
            WidgetBackgroundType.DYNAMICCOLOR
        } else {
            WidgetBackgroundType.DAYNIGHT
        }
    val textColor: String?
        get() = null

    companion object {
        @Composable
        @ReadOnlyComposable
        fun TodoState.getColors(): ColorProviders {
            return when (backgroundType) {
                WidgetBackgroundType.DYNAMICCOLOR -> GlanceTheme.colors
                WidgetBackgroundType.DAYNIGHT -> HomeAssistantGlanceTheme.colors
                WidgetBackgroundType.TRANSPARENT -> ColorProviders(
                    glanceHaLightColors
                        .copy(
                            background = Color.Transparent,
                            onSurface = resolveTransparentTextColor(),
                        ),
                )
            }
        }

        @Composable
        @ReadOnlyComposable
        fun TodoState.getSecondaryTextColor(): ColorProvider {
            return when (backgroundType) {
                WidgetBackgroundType.DYNAMICCOLOR -> GlanceTheme.colors.onSurfaceVariant
                WidgetBackgroundType.DAYNIGHT -> DayNightColorProvider(
                    day = LightHAColorScheme.colorTextSecondary,
                    night = DarkHAColorScheme.colorTextSecondary,
                )
                WidgetBackgroundType.TRANSPARENT -> {
                    val secondaryColor = resolveTransparentTextColor().copy(alpha = TRANSPARENT_SECONDARY_ALPHA)
                    DayNightColorProvider(day = secondaryColor, night = secondaryColor)
                }
            }
        }

        fun TodoState.getWarningColor(context: Context): ColorProvider {
            return when (backgroundType) {
                WidgetBackgroundType.DYNAMICCOLOR,
                WidgetBackgroundType.DAYNIGHT,
                -> glanceHaWarningColor
                WidgetBackgroundType.TRANSPARENT -> {
                    val warningColor = when (WidgetTextColor.fromHex(context, textColor)) {
                        WidgetTextColor.WHITE -> DarkHAColorScheme.colorOnWarningNormal
                        WidgetTextColor.BLACK -> LightHAColorScheme.colorOnWarningNormal
                    }
                    DayNightColorProvider(day = warningColor, night = warningColor)
                }
            }
        }

        private fun TodoState.resolveTransparentTextColor(): Color =
            Color(textColor?.toColorInt() ?: glanceHaLightColors.onSurface.toArgb())
    }
}

internal object LoadingTodoState : TodoState
internal object EmptyTodoState : TodoState

internal data class TodoStateWithData(
    override val backgroundType: WidgetBackgroundType,
    override val textColor: String?,
    val serverId: Int,
    val listEntityId: String,
    val listName: String?,
    val todoItems: List<TodoItemState>,
    val outOfSync: Boolean,
    val showComplete: Boolean,
    val showDueDate: Boolean = true, // Added after the initial widget implementation as an opt-out setting
) : TodoState {

    fun hasDisplayableItems(): Boolean {
        return if (showComplete) {
            todoItems.isNotEmpty()
        } else {
            todoItems.any { !it.done }
        }
    }

    companion object {
        /**
         * Create a complete [TodoStateWithData] from the DB and from the server. Set the flag [outOfSync] to false, since the data
         * includes an updated state from the server.
         */
        fun from(
            todoEntity: TodoWidgetEntity,
            displayEntity: EntityDisplay,
            todos: List<TodoWidgetEntity.TodoItem>,
        ): TodoStateWithData {
            return TodoStateWithData(
                backgroundType = todoEntity.backgroundType,
                textColor = todoEntity.textColor,
                serverId = todoEntity.serverId,
                listEntityId = displayEntity.entityId,
                listName = displayEntity.name,
                todoItems = todos.map(TodoItemState::from),
                outOfSync = false,
                showComplete = todoEntity.showCompleted,
                showDueDate = todoEntity.showDueDate,
            )
        }

        /**
         * Create a [TodoStateWithData] with data only from the DB. Set the flag [outOfSync] to true, since the data
         * doesn't have an updated state from the server.
         */
        fun from(todoEntity: TodoWidgetEntity): TodoStateWithData {
            return TodoStateWithData(
                backgroundType = todoEntity.backgroundType,
                textColor = todoEntity.textColor,
                serverId = todoEntity.serverId,
                listEntityId = todoEntity.entityId,
                listName = todoEntity.latestUpdateData?.entityName,
                todoItems = todoEntity.latestUpdateData?.todos?.map(TodoItemState::from) ?: emptyList(),
                outOfSync = true,
                showComplete = todoEntity.showCompleted,
                showDueDate = todoEntity.showDueDate,
            )
        }
    }
}
