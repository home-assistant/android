package io.homeassistant.companion.android.assist.ui

import androidx.annotation.WorkerThread
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import io.github.timoptr.mdiicons.Mdi
import io.github.timoptr.mdiicons.MdiIcon
import io.homeassistant.companion.android.common.util.MDI_PREFIX
import io.homeassistant.companion.android.common.util.fromHaName
import io.homeassistant.companion.android.common.util.mdiName
import org.commonmark.ext.autolink.AutolinkExtension
import org.commonmark.ext.autolink.AutolinkType
import org.commonmark.ext.gfm.tables.TableBlock
import org.commonmark.ext.gfm.tables.TableCell
import org.commonmark.ext.gfm.tables.TableRow
import org.commonmark.ext.gfm.tables.TablesExtension
import org.commonmark.node.AbstractVisitor
import org.commonmark.node.BlockQuote
import org.commonmark.node.BulletList
import org.commonmark.node.Code
import org.commonmark.node.CustomBlock
import org.commonmark.node.CustomNode
import org.commonmark.node.Document
import org.commonmark.node.Emphasis
import org.commonmark.node.FencedCodeBlock
import org.commonmark.node.HardLineBreak
import org.commonmark.node.Heading
import org.commonmark.node.HtmlBlock
import org.commonmark.node.HtmlInline
import org.commonmark.node.Image
import org.commonmark.node.IndentedCodeBlock
import org.commonmark.node.Link
import org.commonmark.node.ListItem
import org.commonmark.node.Node
import org.commonmark.node.OrderedList
import org.commonmark.node.Paragraph
import org.commonmark.node.SoftLineBreak
import org.commonmark.node.StrongEmphasis
import org.commonmark.node.Text
import org.commonmark.node.ThematicBreak
import org.commonmark.parser.Parser

private const val LIST_INDENT = "    "
private const val BULLET = "• "
private const val TABLE_CELL_SEPARATOR = " | "
private const val THEMATIC_BREAK = "———"

/**
 * Tables with more columns, or beyond this number of cells in a response, are displayed as one line
 * per row, which is much cheaper to display.
 */
private const val MAX_TABLE_COLUMNS = 10
private const val MAX_TABLE_CELLS = 300

private val WEB_LINK_REGEX = "https?://.+".toRegex()

private val LINE_BREAK_REGEX = """<br\s*/?>""".toRegex(RegexOption.IGNORE_CASE)

/** Opening or closing tag of the icon element that Home Assistant supports in Markdown. */
private val ICON_TAG_REGEX =
    """</?ha-icon(?:\s(?:"[^"]*"|'[^']*'|[^"'>]++)*+)?/?>""".toRegex(RegexOption.IGNORE_CASE)

/** Tags that are not displayed as they were written in HTML: line breaks and icon tags. */
private val DISPLAYED_TAG_REGEX =
    "${LINE_BREAK_REGEX.pattern}|${ICON_TAG_REGEX.pattern}".toRegex(RegexOption.IGNORE_CASE)

/**
 * Icon tag that is still being received at the end of a response, from its first character until
 * the `>` that closes it. Limited to one line, so text that only mentions the tag is left out no
 * further than the end of its line.
 */
private val PARTIAL_ICON_TAG_REGEX =
    """</?(?:h(?:a(?:-(?:i(?:c(?:o(?:n(?:[ \t][^<>\n]*)?)?)?)?)?)?)?)?$""".toRegex(RegexOption.IGNORE_CASE)

/**
 * Name of an HTML attribute, and its value in one of the other groups depending on the quotes. The
 * value is optional so that a long name is matched once, instead of from each of its characters.
 */
private val ATTRIBUTE_REGEX =
    """([^\s"'=<>/]++)(?:\s*+=\s*+(?:"([^"]*)"|'([^']*)'|([^\s"'=<>]++)))?""".toRegex()

private val MARKDOWN_PARSER: Parser = Parser.builder()
    .extensions(
        listOf(
            AutolinkExtension.builder().linkTypes(AutolinkType.URL, AutolinkType.WWW).build(),
            TablesExtension.create(),
        ),
    )
    .build()

/** Part of a [MarkdownContent] that is displayed below the previous one. */
internal sealed interface MarkdownBlock {
    /** Text that a single text element can display. */
    data class Paragraphs(val text: AnnotatedString) : MarkdownBlock

    /**
     * Table with its header in the first of the [rows], which all have a cell for each of the
     * [alignments] of the columns.
     */
    data class Table(val rows: List<List<AnnotatedString>>, val alignments: List<TextAlign>) : MarkdownBlock
}

/**
 * Formatted response, made of [blocks].
 *
 * @property icons icons used in the blocks, of which the texts have inline content with
 * [MdiIcon.mdiName] as its id wherever one of them has to be displayed
 */
internal data class MarkdownContent(val blocks: List<MarkdownBlock>, val icons: Set<MdiIcon> = emptySet()) {
    constructor(text: AnnotatedString) : this(listOf(MarkdownBlock.Paragraphs(text)))
}

/**
 * Converts [markdown] into a [MarkdownContent].
 *
 * Only `http` and `https` links can be opened, because a response can contain text from untrusted
 * sources. Other links are displayed as plain text. Images are displayed as a link to the image.
 * Tables in lists or quotes, and very large tables, are displayed as one line per row. HTML is
 * displayed as it was written, except for line breaks and Material Design Icons such as
 * `<ha-icon icon="mdi:lightbulb"></ha-icon>`, which the Home Assistant frontend supports too.
 *
 * While the response [isStreaming], an icon element at its end that has not been received completely
 * is left out, instead of being displayed as text until it is.
 *
 * Must not be called on the main thread: the parser reads a file from the APK the first time that it
 * encounters an HTML entity.
 */
@WorkerThread
internal fun parseMarkdown(
    markdown: String,
    linkStyles: TextLinkStyles,
    isStreaming: Boolean = false,
): MarkdownContent {
    val visitor = MarkdownContentVisitor(linkStyles)
    val received = if (isStreaming) markdown.replace(PARTIAL_ICON_TAG_REGEX, "") else markdown
    MARKDOWN_PARSER.parse(received).accept(visitor)
    return visitor.toMarkdownContent()
}

// The visitor needs a function for each type of Markdown element
@Suppress("TooManyFunctions")
private class MarkdownContentVisitor(private val linkStyles: TextLinkStyles) : AbstractVisitor() {

    private val blocks = mutableListOf<MarkdownBlock>()
    private var builder = AnnotatedString.Builder()
    private val icons = mutableSetOf<MdiIcon>()
    private var tableCells = 0

    /** Number of the next item of each ordered list being visited, the innermost one last. */
    private val listNumbers = mutableListOf<Int>()

    fun toMarkdownContent(): MarkdownContent {
        if (builder.length > 0 || blocks.isEmpty()) blocks += MarkdownBlock.Paragraphs(builder.toAnnotatedString())
        return MarkdownContent(blocks = blocks.toList(), icons = icons.toSet())
    }

    override fun visit(text: Text) {
        builder.append(text.literal)
    }

    override fun visit(softLineBreak: SoftLineBreak) = appendLineBreak(softLineBreak)

    override fun visit(hardLineBreak: HardLineBreak) = appendLineBreak(hardLineBreak)

    override fun visit(emphasis: Emphasis) {
        visitEmphasis(emphasis, delimiter = emphasis.openingDelimiter, style = SpanStyle(fontStyle = FontStyle.Italic))
    }

    override fun visit(strongEmphasis: StrongEmphasis) {
        visitEmphasis(
            strongEmphasis,
            delimiter = strongEmphasis.openingDelimiter,
            style = SpanStyle(fontWeight = FontWeight.Bold),
        )
    }

    override fun visit(code: Code) = appendCode(code.literal)

    override fun visit(link: Link) = visitLink(link, destination = link.destination)

    override fun visit(image: Image) = visitLink(image, destination = image.destination)

    override fun visit(htmlInline: HtmlInline) = appendHtml(htmlInline, htmlInline.literal)

    override fun visit(paragraph: Paragraph) = visitBlock(paragraph)

    override fun visit(blockQuote: BlockQuote) {
        separateFromPrevious(blockQuote)
        builder.withStyle(SpanStyle(fontStyle = FontStyle.Italic)) { visitChildren(blockQuote) }
    }

    override fun visit(bulletList: BulletList) = visitBlock(bulletList)

    override fun visit(orderedList: OrderedList) {
        listNumbers.add(orderedList.markerStartNumber ?: 1)
        visitBlock(orderedList)
        listNumbers.removeAt(listNumbers.lastIndex)
    }

    override fun visit(customBlock: CustomBlock) {
        // A table is too wide to be indented
        val cells = (customBlock as? TableBlock)?.cellCount()
        if (cells != null && customBlock.parent is Document && tableCells + cells <= MAX_TABLE_CELLS) {
            tableCells += cells
            visitTable(customBlock)
        } else {
            visitBlock(customBlock)
        }
    }

    override fun visit(heading: Heading) {
        separateFromPrevious(heading)
        builder.withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { visitChildren(heading) }
    }

    override fun visit(fencedCodeBlock: FencedCodeBlock) {
        visitCodeBlock(fencedCodeBlock, code = fencedCodeBlock.literal)
    }

    override fun visit(indentedCodeBlock: IndentedCodeBlock) {
        visitCodeBlock(indentedCodeBlock, code = indentedCodeBlock.literal)
    }

    override fun visit(htmlBlock: HtmlBlock) {
        separateFromPrevious(htmlBlock)
        appendHtml(htmlBlock, htmlBlock.literal)
    }

    override fun visit(thematicBreak: ThematicBreak) {
        separateFromPrevious(thematicBreak)
        builder.append(THEMATIC_BREAK)
    }

    override fun visit(listItem: ListItem) {
        separateFromPrevious(listItem)
        builder.append(if (listItem.parent is OrderedList) "${listNumbers[listNumbers.lastIndex]++}. " else BULLET)
        visitChildren(listItem)
    }

    override fun visit(customNode: CustomNode) {
        when (customNode) {
            is TableRow -> visitTableRow(customNode)
            else -> visitChildren(customNode)
        }
    }

    private fun visitTable(table: TableBlock) {
        if (builder.length > 0) blocks += MarkdownBlock.Paragraphs(builder.toAnnotatedString())
        // The header and the body are separate nodes
        val rows = table.children().flatMap { it.children() }.filterIsInstance<TableRow>()
            .map { row -> row.children().filterIsInstance<TableCell>().toList() }
            .toList()
        blocks += MarkdownBlock.Table(
            rows = rows.map { row -> row.map { cell -> cell.toAnnotatedString() } },
            alignments = rows.first().map { cell -> cell.textAlign() },
        )
        builder = AnnotatedString.Builder()
    }

    private fun TableCell.toAnnotatedString(): AnnotatedString {
        builder = AnnotatedString.Builder()
        val weight = if (isHeader) FontWeight.Bold else null
        builder.withStyle(SpanStyle(fontWeight = weight)) { visitChildren(this@toAnnotatedString) }
        return builder.toAnnotatedString()
    }

    private fun visitTableRow(row: TableRow) {
        // The header and the body are separate nodes, so the first body row has no previous sibling.
        if (row.previous != null || row.parent.previous != null) appendLineBreak(row)
        // The parser adds empty cells to a row that is shorter than the header
        val cells = row.children().filterIsInstance<TableCell>().toList().dropLastWhile { it.firstChild == null }
        cells.forEachIndexed { index, cell ->
            if (index > 0) builder.append(TABLE_CELL_SEPARATOR)
            val weight = if (cell.isHeader) FontWeight.Bold else null
            builder.withStyle(SpanStyle(fontWeight = weight)) { visitChildren(cell) }
        }
    }

    private fun visitBlock(block: Node) {
        separateFromPrevious(block)
        visitChildren(block)
    }

    private fun visitCodeBlock(block: Node, code: String) {
        separateFromPrevious(block)
        // The first line is already indented, and the parser ends the last one with a line break
        appendCode(code.removeSuffix("\n").replace("\n", "\n${block.indent()}"))
    }

    private fun visitEmphasis(node: Node, delimiter: String, style: SpanStyle) {
        if (node.isMultiplication()) {
            builder.append(delimiter)
            visitChildren(node)
            builder.append(delimiter)
        } else {
            builder.withStyle(style) { visitChildren(node) }
        }
    }

    private fun visitLink(node: Node, destination: String) {
        val isInsideLink = node.ancestors().any { it is Link }
        if (isInsideLink || !WEB_LINK_REGEX.matches(destination)) {
            visitChildren(node)
            return
        }
        builder.withLink(LinkAnnotation.Url(destination, linkStyles)) {
            val start = length
            visitChildren(node)
            if (length == start) append(destination)
        }
    }

    private fun appendCode(code: String) {
        builder.withStyle(SpanStyle(fontFamily = FontFamily.Monospace)) { append(code) }
    }

    /** Continues the text that has [node] on a new line. */
    private fun appendLineBreak(node: Node) {
        builder.append('\n')
        builder.append(node.indent())
    }

    /**
     * Appends [html], which [node] has, as it was written, except that its line breaks continue the text
     * on a new line and its icon elements are replaced by the icons.
     */
    private fun appendHtml(node: Node, html: String) {
        var end = 0
        DISPLAYED_TAG_REGEX.findAll(html).forEach { tag ->
            builder.append(html.substring(end, tag.range.first))
            if (LINE_BREAK_REGEX.matches(tag.value)) appendLineBreak(node) else appendIcon(tag.value)
            end = tag.range.last + 1
        }
        builder.append(html.substring(end))
    }

    /** Appends the icon of [tag], or nothing when it does not have a known one, as the frontend does. */
    private fun appendIcon(tag: String) {
        val attribute = ATTRIBUTE_REGEX.findAll(tag).firstOrNull { it.groupValues[1].equals("icon", ignoreCase = true) }
        val haName = attribute?.groupValues?.drop(2)?.joinToString(separator = "") ?: return
        val icon = haName.takeIf { it.startsWith(MDI_PREFIX) }?.let(Mdi::fromHaName) ?: return
        icons += icon
        // Screen readers announce the alternate text. The spaces separate it from the text around it.
        builder.appendInlineContent(id = icon.mdiName, alternateText = " ${icon.name.replace('-', ' ')} ")
    }

    /** Starts [block] on a new line, after an empty line unless it is part of a list, which indents it. */
    private fun separateFromPrevious(block: Node) {
        if (block.previous == null || builder.length == 0) return
        val isPartOfList = block is ListItem || block.parent is ListItem
        builder.append(if (isPartOfList) "\n" else "\n\n")
        builder.append(block.indent())
    }
}

/**
 * Whether the asterisks parsed as emphasis are more likely to be multiplication signs, as in `2*3*4`,
 * where hiding them would change the meaning of the response.
 */
private fun Node.isMultiplication(): Boolean {
    val textBefore = (previous as? Text)?.literal.orEmpty()
    val textInside = (firstChild as? Text)?.literal.orEmpty()
    return textBefore.lastOrNull()?.isDigit() == true && textInside.firstOrNull()?.isDigit() == true
}

/** Number of cells in the table, or `null` when it has too many columns to be displayed as a table. */
private fun TableBlock.cellCount(): Int? {
    val rows = children().flatMap { it.children() }.filterIsInstance<TableRow>().toList()
    val columns = rows.first().children().count()
    return if (columns <= MAX_TABLE_COLUMNS) columns * rows.size else null
}

/** Alignment of the cell: left and right as written, like browsers, also in right-to-left languages. */
private fun TableCell.textAlign(): TextAlign = when (alignment) {
    TableCell.Alignment.LEFT -> TextAlign.Left
    TableCell.Alignment.CENTER -> TextAlign.Center
    TableCell.Alignment.RIGHT -> TextAlign.Right
    null -> TextAlign.Start
}

/** Indentation of a block, for each list item that it is nested in. */
private fun Node.indent(): String = LIST_INDENT.repeat(ancestors().count { it is ListItem })

private fun Node.ancestors(): Sequence<Node> = generateSequence(parent) { it.parent }

private fun Node.children(): Sequence<Node> = generateSequence(firstChild) { it.next }
