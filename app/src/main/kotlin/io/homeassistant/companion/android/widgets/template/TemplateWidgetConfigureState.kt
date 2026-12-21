package io.homeassistant.companion.android.widgets.template

import androidx.annotation.StringRes
import androidx.compose.runtime.Stable
import io.homeassistant.companion.android.common.R as commonR
import io.homeassistant.companion.android.common.compose.composable.HADropdownItem
import io.homeassistant.companion.android.common.data.dashboards.Dashboard
import io.homeassistant.companion.android.common.data.servers.ServerManager
import io.homeassistant.companion.android.database.widget.WidgetBackgroundType
import io.homeassistant.companion.android.database.widget.WidgetTapAction
import io.homeassistant.companion.android.widgets.configure.WidgetConfigureState
import io.homeassistant.companion.android.widgets.configure.defaultWidgetBackgroundType
import io.homeassistant.companion.android.widgets.configure.dynamicColorAvailable

/** The dashboards of the selected server, offered for [WidgetTapAction.OPEN_DASHBOARD]. */
internal sealed interface DashboardsState {
    /** Not requested yet, or being loaded. */
    data object Loading : DashboardsState

    data class Loaded(val dashboards: List<Dashboard>) : DashboardsState

    /** The dashboards could not be retrieved from the server. */
    data object Error : DashboardsState
}

/** What the template preview area shows. */
internal sealed interface TemplatePreview {
    /** Nothing to render: the template is blank. */
    data object Empty : TemplatePreview

    /** The template was rendered successfully. */
    data class Rendered(val text: String) : TemplatePreview

    /** Rendering failed; [messageRes] explains why. */
    data class Error(@StringRes val messageRes: Int) : TemplatePreview
}

@Stable
internal data class TemplateWidgetConfigureState(
    override val selectedServerId: Int = ServerManager.SERVER_ID_ACTIVE,
    override val serversDropdownItems: List<HADropdownItem<Int>> = emptyList(),
    val template: String = "",
    val preview: TemplatePreview = TemplatePreview.Empty,
    /** Whether a render for the current [template] is still in flight. */
    val isRenderingPreview: Boolean = false,
    val textSize: String = DEFAULT_TEXT_SIZE,
    val selectedBackgroundType: WidgetBackgroundType = defaultWidgetBackgroundType(),
    val textColorHex: String? = null,
    val dynamicColorAvailable: Boolean = dynamicColorAvailable(),
    val selectedTapAction: WidgetTapAction = WidgetTapAction.REFRESH,
    val selectedDashboardUrlPath: String? = null,
    val dashboards: DashboardsState = DashboardsState.Loading,
    override val isUpdateWidget: Boolean = false,
) : WidgetConfigureState<TemplateWidgetConfigureState> {
    @StringRes
    val textSizeError = commonR.string.widget_text_size_error.takeIf { validTextSize == null }

    /**
     * Opening a dashboard needs a dashboard that the server still has. A dashboard restored from an existing
     * widget is only trusted once the dashboards have loaded and still include it.
     */
    private val isTapActionComplete =
        selectedTapAction != WidgetTapAction.OPEN_DASHBOARD ||
            (
                dashboards is DashboardsState.Loaded &&
                    dashboards.dashboards.any { it.urlPath == selectedDashboardUrlPath }
                )

    // Guards against saving a template that hasn't been (re-)validated yet: without
    // `!isRenderingPreview`, editing an already-valid template would keep the action enabled
    // using the *previous* render's result while the new one is still in flight.
    override val isActionEnabled =
        preview is TemplatePreview.Rendered && !isRenderingPreview && textSizeError == null && isTapActionComplete

    val textSizeOrDefault: Float
        get() = validTextSize ?: DEFAULT_TEXT_SIZE.toFloat()

    private val validTextSize: Float?
        get() = textSize.toFloatOrNull()?.takeIf { it.isFinite() && it > 0 }

    override fun withServersDropdownItems(items: List<HADropdownItem<Int>>) = copy(serversDropdownItems = items)

    override fun withSelectedServerId(serverId: Int) = copy(selectedServerId = serverId)

    override fun withBackgroundType(backgroundType: WidgetBackgroundType) =
        copy(selectedBackgroundType = backgroundType)

    /**
     * The template is re-rendered and the dashboards reloaded against the new server by the ViewModel's reload.
     * Dashboards differ between servers, so the previous pick no longer applies.
     */
    override fun changeServer(serverId: Int) = copy(selectedServerId = serverId, selectedDashboardUrlPath = null)
}

private const val DEFAULT_TEXT_SIZE = "12"
