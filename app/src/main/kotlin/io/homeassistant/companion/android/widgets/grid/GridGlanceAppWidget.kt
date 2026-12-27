package io.homeassistant.companion.android.widgets.grid

import android.content.Context
import androidx.annotation.VisibleForTesting
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.glance.ColorFilter
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.LocalSize
import androidx.glance.action.Action
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.appWidgetBackground
import androidx.glance.appwidget.components.CircleIconButton
import androidx.glance.appwidget.components.Scaffold
import androidx.glance.appwidget.components.TitleBar
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.lazy.GridCells
import androidx.glance.appwidget.lazy.LazyColumn
import androidx.glance.appwidget.lazy.LazyVerticalGrid
import androidx.glance.appwidget.lazy.itemsIndexed
import androidx.glance.appwidget.provideContent
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.width
import androidx.glance.preview.ExperimentalGlancePreviewApi
import androidx.glance.preview.Preview
import androidx.glance.text.Text
import dagger.hilt.EntryPoint
import dagger.hilt.EntryPoints
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import io.homeassistant.companion.android.R
import io.homeassistant.companion.android.common.R as commonR
import io.homeassistant.companion.android.common.compose.theme.HADimens
import io.homeassistant.companion.android.common.compose.theme.HARadius
import io.homeassistant.companion.android.util.compose.HomeAssistantGlanceTheme
import io.homeassistant.companion.android.util.compose.HomeAssistantGlanceTypography
import io.homeassistant.companion.android.util.compose.glanceStringResource
import io.homeassistant.companion.android.widgets.common.GlanceLoadingScreen
import io.homeassistant.companion.android.widgets.common.getColors
import io.homeassistant.companion.android.widgets.common.rememberMdiIconProvider
import io.homeassistant.companion.android.widgets.grid.GridWidgetState.Companion.getButtonColors
import io.homeassistant.companion.android.widgets.grid.config.GridWidgetConfigureActivity
import kotlin.math.ceil
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf

// Width below which tiles render compact (icon-only); also used as minimum height for the title bar.
private val SMALL_WIDTH_BREAKPOINT = 180.dp

// Target minimum cell widths used to calculate how many columns fit in the current widget size.
private val SMALL_CELL_WIDTH = 128.dp
private val NORMAL_CELL_WIDTH = 260.dp

private const val EMPTY_STATE_PLACEHOLDER = "—"

/**
 * Glance widget for displaying a grid of actions.
 *
 * This widget tries to follow guidelines from https://developer.android.com/design/ui/mobile/guides/widgets/widget_quality_guide
 *
 * This widget displays a list of entities and their states and updates automatically.
 * It provides functionality to add new items, refresh the states, and press or toggle the actions.
 * The widget's entities can be configured via the [GridWidgetConfigureActivity].
 *
 * ### Limitations:
 * - No error messages are displayed except for the out-of-sync indicator.
 * - No loading information is shown for toggle actions.
 * - No information when the widget is not up to date because out of composition.
 */
class GridGlanceAppWidget : GlanceAppWidget() {

    override val sizeMode: SizeMode = SizeMode.Exact

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    internal interface GridWidgetEntryPoint {
        fun gridWidgetStateUpdater(): GridWidgetStateUpdater
    }

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val manager = GlanceAppWidgetManager(context)
        val widgetId = manager.getAppWidgetId(id)

        provideContent {
            val entryPoints = remember { EntryPoints.get(context, GridWidgetEntryPoint::class.java) }
            val flow = remember { entryPoints.gridWidgetStateUpdater().stateFlow(widgetId) }

            val state by flow.collectAsState(LoadingGridState)

            HomeAssistantGlanceTheme(
                colors = state.getColors(),
            ) {
                GridWidgetContent(state)
            }
        }
    }
}

@Composable
@ReadOnlyComposable
private fun GlanceModifier.gridWidgetBackground(): GlanceModifier = this
    .appWidgetBackground()
    .fillMaxSize()
    .background(GlanceTheme.colors.widgetBackground)

@Composable
@VisibleForTesting
internal fun GridWidgetContent(state: GridWidgetState) {
    when (state) {
        is LoadingGridState -> GlanceLoadingScreen(modifier = GlanceModifier.gridWidgetBackground())
        is GridStateWithData -> GridContentWithData(state)
    }
}

@Composable
private fun GridContentWithData(state: GridStateWithData, modifier: GlanceModifier = GlanceModifier) {
    fun titleBar(): @Composable (() -> Unit) = {
        state.label?.let { label ->
            TitleBar(
                startIcon = ImageProvider(R.drawable.ic_home_variant_outline),
                title = label,
                actions = {
                    CircleIconButton(
                        imageProvider = ImageProvider(R.drawable.ic_refresh),
                        contentDescription = glanceStringResource(commonR.string.refresh),
                        onClick = actionRefreshGrid(),
                        backgroundColor = null,
                    )
                },
            )
        }
    }

    val showTitleBar = showTitleBar()
    val gridCells = gridCells()
    val scaffoldTopPadding = if (showTitleBar) HADimens.SPACE0 else HADimens.SPACE3

    Scaffold(
        modifier = modifier
            .gridWidgetBackground()
            .padding(top = scaffoldTopPadding),
        titleBar = if (showTitleBar && state.label != null) titleBar() else null,
    ) {
        GridContentWithData(
            state = state,
            gridCells = gridCells,
        )
    }
}

@Composable
private fun GridContentWithData(state: GridStateWithData, gridCells: Int, modifier: GlanceModifier = GlanceModifier) {
    fun buttonProvider(): @Composable (GridButtonData) -> Unit = {
        GridButton(
            modifier = GlanceModifier.fillMaxSize(),
            label = it.label,
            icon = it.icon,
            state = it.state,
            isActive = it.isActive,
            isInteractive = it.isInteractive,
            buttonColors = state.getButtonColors(),
            onClick = if (it.isInteractive) actionPressEntity(it.id) else actionOpenEntity(it.id, state.serverId),
        )
    }

    if (gridCells == 1) {
        LazyButtonColumn(
            modifier = modifier.fillMaxSize(),
            items = state.items,
            itemContentProvider = buttonProvider(),
        )
    } else {
        LazyButtonGrid(
            modifier = modifier.fillMaxSize(),
            gridCells = gridCells,
            items = state.items,
            itemContentProvider = buttonProvider(),
        )
    }
}

/**
 * Size of the widget per the reference breakpoints. Each size has its own display
 * characteristics such as showing compact icon-only buttons vs icon and text.
 */
private enum class GridWidgetLayoutSize {
    Small,
    Normal,
}

@Composable
@ReadOnlyComposable
private fun gridWidgetLayoutSize(): GridWidgetLayoutSize =
    if (LocalSize.current.width >= SMALL_WIDTH_BREAKPOINT) GridWidgetLayoutSize.Normal else GridWidgetLayoutSize.Small

@Composable
@ReadOnlyComposable
private fun showTitleBar(): Boolean =
    gridWidgetLayoutSize() == GridWidgetLayoutSize.Normal && LocalSize.current.height >= SMALL_WIDTH_BREAKPOINT

@Composable
@ReadOnlyComposable
private fun gridCells(): Int {
    val width = LocalSize.current.width
    val cellWidth = if (width <= SMALL_WIDTH_BREAKPOINT) SMALL_CELL_WIDTH else NORMAL_CELL_WIDTH
    return ceil(width / cellWidth).toInt().coerceAtLeast(1)
}

/**
 * Glance item id for the tile at [index], derived from its entity id and position so the same
 * entity added twice still gets distinct ids.
 */
private fun gridButtonItemId(index: Int, item: GridButtonData): Long = "${item.id}_$index".hashCode().toLong()

@Composable
private fun LazyButtonColumn(
    items: ImmutableList<GridButtonData>,
    itemContentProvider: @Composable (item: GridButtonData) -> Unit,
    modifier: GlanceModifier = GlanceModifier,
) {
    LazyColumn(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        itemsIndexed(items, itemId = ::gridButtonItemId) { _, item ->
            Box(
                modifier = GlanceModifier
                    .fillMaxSize()
                    .padding(bottom = HADimens.SPACE2),
            ) {
                itemContentProvider(item)
            }
        }
    }
}

private data class EdgePadding(val start: Dp, val end: Dp)

private fun calculateEdgePadding(index: Int, totalCount: Int, totalPadding: Dp): EdgePadding = when (index) {
    0 -> EdgePadding(HADimens.SPACE0, totalPadding)
    totalCount - 1 -> EdgePadding(totalPadding, HADimens.SPACE0)
    else -> EdgePadding(totalPadding / 2, totalPadding / 2)
}

@Composable
private fun LazyButtonGrid(
    gridCells: Int,
    items: ImmutableList<GridButtonData>,
    itemContentProvider: @Composable (item: GridButtonData) -> Unit,
    modifier: GlanceModifier = GlanceModifier,
    cellSpacing: Dp = HADimens.SPACE3,
) {
    if (gridCells <= 0 || items.isEmpty()) return

    val numRows = ceil(items.size.toDouble() / gridCells).toInt()
    if (numRows <= 0) return

    // Cell spacing is achieved by allocating equal amount of padding to each cell. Cells on edge
    // apply it completely to inner sides, while cells not on edge apply it evenly on sides.
    val perCellHorizontalPadding = (cellSpacing * (gridCells - 1)) / gridCells
    val perCellVerticalPadding = (cellSpacing * (numRows - 1)) / numRows

    LazyVerticalGrid(
        modifier = modifier,
        gridCells = GridCells.Fixed(gridCells),
    ) {
        itemsIndexed(items, itemId = ::gridButtonItemId) { index, item ->
            val row = index / gridCells
            val column = index % gridCells

            val verticalPadding = calculateEdgePadding(row, numRows, perCellVerticalPadding)
            val horizontalPadding = calculateEdgePadding(column, gridCells, perCellHorizontalPadding)

            Box(
                modifier = GlanceModifier
                    .fillMaxSize()
                    .padding(
                        start = horizontalPadding.start,
                        end = horizontalPadding.end,
                        top = verticalPadding.start,
                        bottom = verticalPadding.end,
                    ),
            ) {
                itemContentProvider(item)
            }
        }
    }
}

@Composable
private fun GridButton(
    label: String,
    icon: String,
    state: String?,
    isActive: Boolean,
    onClick: Action,
    modifier: GlanceModifier = GlanceModifier,
    isInteractive: Boolean = true,
    buttonColors: GridButtonColors = GridButtonColors.Default,
) {
    val isCompact = gridWidgetLayoutSize() == GridWidgetLayoutSize.Small
    val horizontalAlignment = if (isCompact) Alignment.CenterHorizontally else Alignment.Start
    val backgroundColor = when {
        !isInteractive -> buttonColors.nonInteractiveBackgroundColor
        isActive -> buttonColors.activeBackgroundColor
        else -> buttonColors.backgroundColor
    }
    val contentColor = when {
        !isInteractive -> buttonColors.nonInteractiveContentColor
        isActive -> buttonColors.activeContentColor
        else -> buttonColors.contentColor
    }

    Row(
        modifier = modifier
            .height(HADimens.SPACE16)
            .clickable(onClick)
            .cornerRadius(HARadius.XL)
            .padding(HADimens.SPACE3)
            .background(backgroundColor),
        verticalAlignment = Alignment.CenterVertically,
        horizontalAlignment = horizontalAlignment,
    ) {
        GridButtonIcon(icon, colorFilter = ColorFilter.tint(contentColor))

        if (!isCompact) {
            Spacer(GlanceModifier.width(HADimens.SPACE2))
            Column {
                Text(
                    text = label,
                    style = HomeAssistantGlanceTypography.bodyLarge.copy(color = contentColor),
                    maxLines = 1,
                )
                Text(
                    text = state ?: EMPTY_STATE_PLACEHOLDER,
                    style = HomeAssistantGlanceTypography.bodySmall.copy(color = contentColor),
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun GridButtonIcon(icon: String, colorFilter: ColorFilter, modifier: GlanceModifier = GlanceModifier) {
    val iconProvider = rememberMdiIconProvider(icon)
    Image(
        modifier = modifier,
        provider = iconProvider,
        contentDescription = null,
        colorFilter = colorFilter,
    )
}

@OptIn(ExperimentalGlancePreviewApi::class)
@Preview(widthDp = 96, heightDp = 200)
@Preview(widthDp = 128, heightDp = 200)
@Preview(widthDp = 259, heightDp = 200)
@Preview(widthDp = 259, heightDp = 120)
@Preview(widthDp = 438, heightDp = 200)
@Preview(widthDp = 644, heightDp = 200)
private annotation class GridWidgetBreakpointPreviews

@Composable
@GridWidgetBreakpointPreviews
@Suppress("UnusedPrivateFunction")
private fun DynamicGridWidgetPreview() {
    HomeAssistantGlanceTheme(GlanceTheme.colors) {
        GridContentWithData(
            modifier = GlanceModifier.cornerRadius(HADimens.SPACE8),
            state = GridStateWithData(
                serverId = 0,
                label = "Home",
                items = persistentListOf(
                    GridButtonData("light.living_room", "Living room", "mdi:lightbulb", "Off"),
                    GridButtonData("light.bedside", "Bedside table lamp", "mdi:lamp", "On", true),
                    GridButtonData("sensor.bedroom_temperature", "Bedroom temperature", "mdi:thermometer", "15 ºC"),
                    GridButtonData("button.main_entrance", "Main entrance", "mdi:gesture-tap-button", "5 min ago"),
                    GridButtonData("sensor.test_5", "Test 5", "mdi:aaa"),
                ),
            ),
        )
    }
}

@OptIn(ExperimentalGlancePreviewApi::class)
@Preview(widthDp = 259, heightDp = 200)
@Composable
@Suppress("UnusedPrivateFunction")
private fun LoadingGridWidgetPreview() {
    HomeAssistantGlanceTheme(GlanceTheme.colors) {
        GridWidgetContent(LoadingGridState)
    }
}

@OptIn(ExperimentalGlancePreviewApi::class)
@Preview(widthDp = 259, heightDp = 200)
@Composable
@Suppress("UnusedPrivateFunction")
private fun EmptyGridWidgetPreview() {
    HomeAssistantGlanceTheme(GlanceTheme.colors) {
        GridWidgetContent(
            GridStateWithData(
                serverId = 0,
                label = "Home",
                items = persistentListOf(),
            ),
        )
    }
}
