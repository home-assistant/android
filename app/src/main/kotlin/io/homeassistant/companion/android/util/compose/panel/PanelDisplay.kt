package io.homeassistant.companion.android.util.compose.panel

import androidx.compose.runtime.Immutable
import io.github.timoptr.mdiicons.MdiIcon

/**
 * A Home Assistant frontend panel (a dashboard, the logbook, ...) ready to be displayed.
 *
 * @property urlPath First path segment under which the frontend serves the panel, unique on a server
 * @property title Name to show for the panel
 * @property icon Icon to show next to the title
 */
@Immutable
data class PanelDisplay(val urlPath: String, val title: String, val icon: MdiIcon)

/** Loading state of the panels offered by a [PanelPicker]. */
sealed interface PanelDisplayState {
    /** The panels are being retrieved. */
    data object Loading : PanelDisplayState

    /** The panels could not be retrieved (for example the server is unreachable). */
    data object Error : PanelDisplayState

    /** The [panels] are ready to be displayed, in the order they should be listed. */
    @Immutable
    data class Loaded(val panels: List<PanelDisplay>) : PanelDisplayState
}
