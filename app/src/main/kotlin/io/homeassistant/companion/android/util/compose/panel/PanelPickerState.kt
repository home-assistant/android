package io.homeassistant.companion.android.util.compose.panel

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import io.homeassistant.companion.android.common.compose.composable.SearchFieldState

/**
 * UI state holder of a [PanelPicker], owning the expansion of the sheet/dropdown and the search field.
 *
 * The selected panel stays out of this holder: it is owned by the caller and hoisted through the
 * `selectedUrlPath`/`onSelectionChanged` parameters.
 */
@Stable
class PanelPickerState internal constructor(isExpanded: Boolean) {
    internal val search: SearchFieldState = SearchFieldState()

    /** Whether the picker currently shows its search sheet (phones) or dropdown (tablets). */
    var isExpanded by mutableStateOf(isExpanded)
        private set

    /** Opens the search sheet/dropdown. */
    fun expand() {
        isExpanded = true
    }

    /** Closes the search sheet/dropdown and resets the search field. */
    fun collapse() {
        isExpanded = false
        search.clear()
    }
}

/**
 * Creates and remembers a [PanelPickerState].
 *
 * @param isExpanded Whether the picker starts expanded, mainly useful for previews
 */
@Composable
fun rememberPanelPickerState(isExpanded: Boolean = false): PanelPickerState =
    remember { PanelPickerState(isExpanded = isExpanded) }
