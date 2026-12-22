package io.homeassistant.companion.android.util.compose.panel

import androidx.annotation.VisibleForTesting
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import io.github.timoptr.mdiicons.Mdi
import io.github.timoptr.mdiicons.MdiIcon
import io.github.timoptr.mdiicons.generated.Alert
import io.github.timoptr.mdiicons.generated.LightningBolt
import io.github.timoptr.mdiicons.generated.Magnify
import io.github.timoptr.mdiicons.generated.Plus
import io.github.timoptr.mdiicons.generated.ViewDashboard
import io.github.timoptr.mdiicons.rememberImageVector
import io.homeassistant.companion.android.common.R as commonR
import io.homeassistant.companion.android.common.compose.composable.ButtonSize
import io.homeassistant.companion.android.common.compose.composable.HAFilledButton
import io.homeassistant.companion.android.common.compose.composable.HAHorizontalDivider
import io.homeassistant.companion.android.common.compose.composable.HALoading
import io.homeassistant.companion.android.common.compose.composable.HAModalBottomSheet
import io.homeassistant.companion.android.common.compose.composable.HAPlainButton
import io.homeassistant.companion.android.common.compose.composable.HASearchField
import io.homeassistant.companion.android.common.compose.composable.SearchFieldState
import io.homeassistant.companion.android.common.compose.composable.consumeSheetScrollFling
import io.homeassistant.companion.android.common.compose.composable.rememberHAModalBottomSheetState
import io.homeassistant.companion.android.common.compose.theme.HADimens
import io.homeassistant.companion.android.common.compose.theme.HATextStyle
import io.homeassistant.companion.android.common.compose.theme.HAThemeForPreview
import io.homeassistant.companion.android.common.compose.theme.LocalHAColorScheme
import io.homeassistant.companion.android.util.compose.entity.COMPACT_WIDTH_BREAKPOINT
import io.homeassistant.companion.android.util.compose.entity.PlaceholderContainer
import io.homeassistant.companion.android.util.compose.entity.SelectedEntityChipContainer
import io.homeassistant.companion.android.util.compose.entity.enclosureBorder
import io.homeassistant.companion.android.util.compose.safeScreenHeight
import io.homeassistant.companion.android.util.compose.screenWidth
import kotlinx.coroutines.launch

/** Test tag for the loading indicator shown in place of the list while the panels are being retrieved. */
@VisibleForTesting
internal const val PANEL_PICKER_LOADING_TEST_TAG = "panel_picker_loading"

private val DROPDOWN_MAX_HEIGHT = 400.dp
private val CHIP_LOADING_STROKE_WIDTH = 2.dp

/**
 * A picker to select one Home Assistant frontend panel, such as a dashboard. It is the counterpart for panels of
 * [io.homeassistant.companion.android.util.compose.entity.EntityPicker].
 *
 * - Without a selection it shows an "Add panel" button, with one it shows a chip that can be cleared
 * - Expanded, it shows a searchable list in a bottom sheet on small screens and in an inline dropdown on tablets
 *
 * The caller decides which panels are offered and in which order. A selection that is not part of the loaded
 * panels is treated as no selection; while the panels are not loaded its URL path is shown instead of its title.
 *
 * @param displayState The panels to choose from, or their loading state
 * @param selectedUrlPath The URL path of the selected panel, or null if none is selected
 * @param onSelectionChanged Invoked with the URL path of the picked panel, or with null when the selection is cleared
 * @param modifier The modifier to apply to this composable
 * @param addButtonText The text of the button shown when no panel is selected
 * @param onRetry Invoked to load the panels again after a failure, or null to not offer it
 * @param state The UI state holder controlling expansion, see [rememberPanelPickerState]
 */
@Composable
fun PanelPicker(
    displayState: PanelDisplayState,
    selectedUrlPath: String?,
    onSelectionChanged: (String?) -> Unit,
    modifier: Modifier = Modifier,
    addButtonText: String = stringResource(commonR.string.panel_picker_add_panel),
    onRetry: (() -> Unit)? = null,
    state: PanelPickerState = rememberPanelPickerState(),
) {
    val selectedPanel = remember(displayState, selectedUrlPath) {
        (displayState as? PanelDisplayState.Loaded)?.panels?.find { it.urlPath == selectedUrlPath }
    }

    Column(modifier = modifier) {
        if (selectedUrlPath != null && (selectedPanel != null || displayState !is PanelDisplayState.Loaded)) {
            SelectedEntityChipContainer(
                onClearClick = {
                    onSelectionChanged(null)
                    state.search.clear()
                },
                onExpandClick = { if (state.isExpanded) state.collapse() else state.expand() },
            ) {
                if (selectedPanel != null) {
                    PanelContent(selectedPanel)
                } else {
                    UnresolvedPanelContent(
                        urlPath = selectedUrlPath,
                        isError = displayState is PanelDisplayState.Error,
                    )
                }
            }
        } else {
            AddPanelButton(text = addButtonText, onClick = state::expand)
        }

        ExpandedPanelPicker(
            displayState = displayState,
            state = state,
            onPanelSelected = { onSelectionChanged(it.urlPath) },
            onRetry = onRetry,
        )
    }
}

@Composable
private fun AddPanelButton(text: String, onClick: () -> Unit) {
    HAFilledButton(
        text = text,
        onClick = onClick,
        size = ButtonSize.SMALL,
        prefix = {
            Icon(
                imageVector = Mdi.Plus.rememberImageVector(),
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
            )
        },
    )
}

/** Content of the selection chip while the panel with [urlPath] is loading, or when it failed to load. */
@Composable
private fun RowScope.UnresolvedPanelContent(urlPath: String, isError: Boolean) {
    val colorScheme = LocalHAColorScheme.current
    if (isError) {
        Icon(
            imageVector = Mdi.Alert.rememberImageVector(),
            contentDescription = stringResource(commonR.string.panel_picker_loading_failed),
            tint = colorScheme.colorOnNeutralNormal,
            modifier = Modifier.size(HADimens.SPACE6),
        )
    } else {
        HALoading(modifier = Modifier.size(HADimens.SPACE6), strokeWidth = CHIP_LOADING_STROKE_WIDTH)
    }
    PanelTitle(urlPath)
}

@Composable
private fun RowScope.PanelContent(panel: PanelDisplay) {
    Icon(
        imageVector = panel.icon.rememberImageVector(),
        contentDescription = null,
        tint = LocalHAColorScheme.current.colorTextSecondary,
        modifier = Modifier.size(HADimens.SPACE6),
    )
    PanelTitle(panel.title)
}

@Composable
private fun RowScope.PanelTitle(title: String) {
    Text(
        text = title,
        style = HATextStyle.Body,
        color = LocalHAColorScheme.current.colorTextPrimary,
        maxLines = 1,
        textAlign = TextAlign.Start,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.weight(1f),
    )
}

/** Shows the list of panels when [state] is expanded: in a bottom sheet on phones, inline on tablets. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ExpandedPanelPicker(
    displayState: PanelDisplayState,
    state: PanelPickerState,
    onPanelSelected: (PanelDisplay) -> Unit,
    onRetry: (() -> Unit)?,
) {
    if (screenWidth() < COMPACT_WIDTH_BREAKPOINT) {
        // Fully expanded so the list keeps as much room as possible above the keyboard.
        val bottomSheetState = rememberHAModalBottomSheetState(skipPartiallyExpanded = true)
        val scope = rememberCoroutineScope()
        if (!state.isExpanded) return

        HAModalBottomSheet(bottomSheetState = bottomSheetState, onDismissRequest = state::collapse) {
            PanelPickerContent(
                displayState = displayState,
                searchState = state.search,
                onPanelSelected = { panel ->
                    scope.launch {
                        bottomSheetState.hide()
                        onPanelSelected(panel)
                        state.collapse()
                    }
                },
                onRetry = onRetry,
                modifier = Modifier
                    .heightIn(max = safeScreenHeight() - HADimens.SPACE16)
                    .fillMaxHeight()
                    .consumeSheetScrollFling(),
                placeholderModifier = Modifier.fillMaxHeight(),
            )
        }
    } else {
        AnimatedVisibility(visible = state.isExpanded) {
            PanelPickerContent(
                displayState = displayState,
                searchState = state.search,
                onPanelSelected = { panel ->
                    onPanelSelected(panel)
                    state.collapse()
                },
                onRetry = onRetry,
                modifier = Modifier
                    .padding(top = HADimens.SPACE2)
                    .enclosureBorder(LocalHAColorScheme.current)
                    .padding(top = HADimens.SPACE3)
                    .heightIn(max = DROPDOWN_MAX_HEIGHT),
            )
        }
    }
}

/**
 * The search field and the list of panels.
 *
 * @param placeholderModifier Applied to the content shown instead of the list, the bottom sheet uses it to center it
 */
@Composable
private fun PanelPickerContent(
    displayState: PanelDisplayState,
    searchState: SearchFieldState,
    onPanelSelected: (PanelDisplay) -> Unit,
    onRetry: (() -> Unit)?,
    modifier: Modifier = Modifier,
    placeholderModifier: Modifier = Modifier,
) {
    val searchFocusRequester = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        searchFocusRequester.requestFocus()
    }

    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(HADimens.SPACE3)) {
        HASearchField(
            state = searchState,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = HADimens.SPACE3)
                .focusRequester(searchFocusRequester),
        )

        when (displayState) {
            PanelDisplayState.Loading -> PlaceholderContainer(
                modifier = placeholderModifier.testTag(PANEL_PICKER_LOADING_TEST_TAG),
            ) {
                HALoading()
            }

            PanelDisplayState.Error -> MessagePlaceholder(
                icon = Mdi.Alert,
                text = stringResource(commonR.string.panel_picker_loading_failed),
                modifier = placeholderModifier,
                onRetry = onRetry,
            )

            is PanelDisplayState.Loaded -> PanelList(
                panels = displayState.panels,
                searchQuery = searchState.query,
                onPanelSelected = onPanelSelected,
                placeholderModifier = placeholderModifier,
            )
        }
    }
}

@Composable
private fun PanelList(
    panels: List<PanelDisplay>,
    searchQuery: String,
    onPanelSelected: (PanelDisplay) -> Unit,
    modifier: Modifier = Modifier,
    placeholderModifier: Modifier = Modifier,
) {
    val filteredPanels = remember(panels, searchQuery) { panels.filterByQuery(searchQuery) }

    if (filteredPanels.isEmpty()) {
        MessagePlaceholder(
            icon = Mdi.Magnify,
            text = if (searchQuery.isBlank()) {
                stringResource(commonR.string.panel_picker_no_panel_found)
            } else {
                stringResource(commonR.string.panel_picker_no_panel_found_for, searchQuery)
            },
            modifier = placeholderModifier,
        )
        return
    }

    LazyColumn(modifier = modifier.fillMaxWidth()) {
        items(items = filteredPanels, key = { it.urlPath }) { panel ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(HADimens.SPACE16)
                    .clickable(role = Role.Button) { onPanelSelected(panel) }
                    .padding(horizontal = HADimens.SPACE3),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(HADimens.SPACE2),
            ) {
                PanelContent(panel)
            }
            HAHorizontalDivider(modifier = Modifier.padding(start = HADimens.SPACE12))
        }
    }
}

@Composable
private fun MessagePlaceholder(
    icon: MdiIcon,
    text: String,
    modifier: Modifier = Modifier,
    onRetry: (() -> Unit)? = null,
) {
    PlaceholderContainer(modifier = modifier) {
        Column(
            // Keeps retry reachable when little height is left, for example above the keyboard in landscape
            modifier = Modifier.verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = icon.rememberImageVector(),
                    contentDescription = null,
                    tint = LocalHAColorScheme.current.colorOnNeutralNormal,
                )
                Text(
                    text = text,
                    style = HATextStyle.Body.copy(textAlign = TextAlign.Start),
                    modifier = Modifier.padding(start = HADimens.SPACE2),
                )
            }
            if (onRetry != null) {
                HAPlainButton(text = stringResource(commonR.string.retry), onClick = onRetry)
            }
        }
    }
}

@Preview
@Composable
private fun PanelPickerPreview() {
    HAThemeForPreview {
        var selectedUrlPath by remember { mutableStateOf<String?>("home") }

        PanelPicker(
            displayState = PanelDisplayState.Loaded(
                listOf(
                    PanelDisplay(urlPath = "home", title = "Overview", icon = Mdi.ViewDashboard),
                    PanelDisplay(urlPath = "energy", title = "Energy", icon = Mdi.LightningBolt),
                ),
            ),
            selectedUrlPath = selectedUrlPath,
            onSelectionChanged = { selectedUrlPath = it },
            state = rememberPanelPickerState(isExpanded = true),
        )
    }
}
