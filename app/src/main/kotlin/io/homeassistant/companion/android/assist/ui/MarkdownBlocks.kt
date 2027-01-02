package io.homeassistant.companion.android.assist.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasurePolicy
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import io.github.timoptr.mdiicons.MdiIcon
import io.github.timoptr.mdiicons.rememberImageVector
import io.homeassistant.companion.android.common.compose.theme.HABorderWidth
import io.homeassistant.companion.android.common.compose.theme.HADimens
import io.homeassistant.companion.android.common.compose.theme.HATextStyle
import io.homeassistant.companion.android.common.compose.theme.HAThemeForPreview
import io.homeassistant.companion.android.common.compose.theme.LocalHAColorScheme
import io.homeassistant.companion.android.common.util.mdiName

private val INLINE_ICON_SIZE = 1.25.em

/** Columns wider than this wrap their text and break their words. */
private val TABLE_MAX_COLUMN_WIDTH = 240.dp

/** Displays the blocks of [content] below each other in [color]. */
@Composable
internal fun MarkdownBlocks(content: MarkdownContent, color: Color, modifier: Modifier = Modifier) {
    val inlineContent = remember(content.icons, color) {
        content.icons.associate { it.mdiName to inlineIcon(icon = it, color = color) }
    }
    val style = HATextStyle.Body.copy(textAlign = TextAlign.Start, color = color)
    Column(verticalArrangement = Arrangement.spacedBy(HADimens.SPACE4), modifier = modifier) {
        content.blocks.forEach { block ->
            when (block) {
                is MarkdownBlock.Paragraphs -> Text(text = block.text, inlineContent = inlineContent, style = style)
                is MarkdownBlock.Table -> MarkdownTable(table = block, inlineContent = inlineContent, style = style)
            }
        }
    }
}

/**
 * Displays [table] with a line between its rows, narrowing its widest columns to fit the space
 * available. It scrolls horizontally when even the longest word of each column does not fit.
 * Screen readers read its cells row by row.
 */
@Composable
private fun MarkdownTable(
    table: MarkdownBlock.Table,
    inlineContent: Map<String, InlineTextContent>,
    style: TextStyle,
    modifier: Modifier = Modifier,
) {
    val columnCount = table.alignments.size
    BoxWithConstraints(modifier = modifier) {
        val availableWidth = constraints.maxWidth
        val measurePolicy = remember(table, availableWidth) {
            tableMeasurePolicy(rowCount = table.rows.size, columnCount = columnCount, availableWidth = availableWidth)
        }
        Layout(
            content = {
                table.rows.forEach { row ->
                    table.alignments.forEachIndexed { column, alignment ->
                        Text(
                            text = row.getOrNull(column) ?: AnnotatedString(""),
                            inlineContent = inlineContent,
                            style = style.copy(textAlign = alignment),
                            modifier = Modifier.padding(horizontal = HADimens.SPACE2, vertical = HADimens.SPACE1),
                        )
                    }
                }
                val colors = LocalHAColorScheme.current
                table.rows.drop(1).forEachIndexed { index, _ ->
                    // The line below the header stands out more than the ones between rows
                    val color = if (index == 0) colors.colorBorderNeutralNormal else colors.colorBorderNeutralQuiet
                    Box(Modifier.background(color))
                }
            },
            measurePolicy = measurePolicy,
            modifier = Modifier.horizontalScroll(rememberScrollState()),
        )
    }
}

/**
 * Places the cells of a table, given row by row and followed by a line for each row but the first.
 * Columns are at most [TABLE_MAX_COLUMN_WIDTH] wide, which wraps longer text and breaks longer words,
 * and share [availableWidth] as described in [tableColumnWidths].
 */
private fun tableMeasurePolicy(rowCount: Int, columnCount: Int, availableWidth: Int) = MeasurePolicy { measurables, _ ->
    val cells = measurables.take(rowCount * columnCount)
    val lines = measurables.drop(cells.size)
    val maxColumnWidth = TABLE_MAX_COLUMN_WIDTH.roundToPx()
    fun widestInColumn(column: Int, width: (Measurable) -> Int) =
        cells.filterIndexed { index, _ -> index % columnCount == column }.maxOf { minOf(width(it), maxColumnWidth) }
    val columnWidths = tableColumnWidths(
        minimum = List(columnCount) { column -> widestInColumn(column) { it.minIntrinsicWidth(Constraints.Infinity) } },
        natural = List(columnCount) { column -> widestInColumn(column) { it.maxIntrinsicWidth(Constraints.Infinity) } },
        available = availableWidth,
    )
    val placeables = cells.mapIndexed { index, cell ->
        cell.measure(Constraints.fixedWidth(columnWidths[index % columnCount]))
    }
    val rowHeights = placeables.chunked(columnCount) { row -> row.maxOf { it.height } }
    val width = columnWidths.sum()
    val lineWidth = HABorderWidth.S.roundToPx().coerceAtLeast(1)
    val linePlaceables = lines.map { it.measure(Constraints.fixed(width = width, height = lineWidth)) }
    layout(width = width, height = rowHeights.sum()) {
        var y = 0
        placeables.chunked(columnCount).forEachIndexed { row, rowPlaceables ->
            if (row > 0) linePlaceables[row - 1].placeRelative(x = 0, y = y)
            var x = 0
            rowPlaceables.forEachIndexed { column, placeable ->
                placeable.placeRelative(x = x, y = y)
                x += columnWidths[column]
            }
            y += rowHeights[row]
        }
    }
}

/**
 * Widths of the columns of a table: their [natural] widths when those fit in [available], otherwise
 * their [minimum] widths plus a share of the space left, in proportion to how much wider they would
 * like to be, as browsers do. The [minimum] widths are used as they are when even they do not fit.
 */
private fun tableColumnWidths(minimum: List<Int>, natural: List<Int>, available: Int): List<Int> {
    val naturalTotal = natural.sum()
    val minimumTotal = minimum.sum()
    return when {
        naturalTotal <= available -> natural
        minimumTotal >= available -> minimum
        else -> minimum.indices.map { column ->
            val extra =
                (natural[column] - minimum[column]).toLong() * (available - minimumTotal) /
                    (naturalTotal - minimumTotal)
            minimum[column] + extra.toInt()
        }
    }
}

/** An [icon] that is displayed in a line of text and scales with it. */
private fun inlineIcon(icon: MdiIcon, color: Color) = InlineTextContent(
    placeholder = Placeholder(
        width = INLINE_ICON_SIZE,
        height = INLINE_ICON_SIZE,
        placeholderVerticalAlign = PlaceholderVerticalAlign.TextCenter,
    ),
) {
    Icon(
        imageVector = icon.rememberImageVector(),
        // The text has an alternate text for the icon
        contentDescription = null,
        tint = color,
        modifier = Modifier.fillMaxSize(),
    )
}

@Preview
@Composable
private fun MarkdownBlocksPreview() {
    fun header(text: String) =
        buildAnnotatedString { withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(text) } }
    HAThemeForPreview {
        MarkdownBlocks(
            content = MarkdownContent(
                blocks = listOf(
                    MarkdownBlock.Paragraphs(AnnotatedString("The forecast for the next days:")),
                    MarkdownBlock.Table(
                        rows = listOf(
                            listOf(header("Day"), header("Weather"), header("Temp")),
                            listOf(
                                AnnotatedString("Monday"),
                                AnnotatedString("Rain in the morning, clearing up in the afternoon"),
                                AnnotatedString("3 °C"),
                            ),
                            listOf(AnnotatedString("Tuesday"), AnnotatedString("Sunny"), AnnotatedString("15 °C")),
                        ),
                        alignments = listOf(TextAlign.Start, TextAlign.Start, TextAlign.End),
                    ),
                    MarkdownBlock.Paragraphs(AnnotatedString("Bring a jacket.")),
                ),
            ),
            color = LocalHAColorScheme.current.colorTextPrimary,
        )
    }
}
