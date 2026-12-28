package io.homeassistant.companion.android.assist.ui

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import io.github.timoptr.mdiicons.Mdi
import io.github.timoptr.mdiicons.generated.CardAccountDetails
import io.github.timoptr.mdiicons.generated.CeilingLight
import java.time.Duration
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTimeout
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource

class MarkdownContentTest {

    private val linkStyles = TextLinkStyles(style = SpanStyle(fontWeight = FontWeight.W600))

    @ParameterizedTest
    @ValueSource(
        strings = [
            "",
            "Turned on the lights",
            "Turned on light.kitchen_ceiling_1 and light.kitchen_ceiling_2",
            "2 * 3 * 4 = 24",
            "2*3*4 = 24",
            "2**3**4",
            "3*4 = 12 and 5*6 = 30",
            "5 < 6 & 7 <b>x</b>",
            "First line\nSecond line",
            "First paragraph\n\nSecond paragraph",
        ],
    )
    fun `Given text without formatting when parsing then it is displayed unchanged`(text: String) {
        val result = parse(text)

        assertEquals(text, result.text)
        assertTrue(result.spanStyles.isEmpty())
        assertTrue(result.links().isEmpty())
    }

    @Test
    fun `Given emphasis when parsing then it is styled without its symbols`() {
        val result = parse("**Oslo** is the *capital* of `Norway`")

        assertEquals("Oslo is the capital of Norway", result.text)
        assertEquals("Oslo", result.textStyledWith { it.fontWeight == FontWeight.Bold })
        assertEquals("capital", result.textStyledWith { it.fontStyle == FontStyle.Italic })
        assertEquals("Norway", result.textStyledWith { it.fontFamily == FontFamily.Monospace })
    }

    @Test
    fun `Given numbers next to emphasis when parsing then emphasis is still styled`() {
        val result = parse("It is **21** degrees and *3* lights are on")

        assertEquals("It is 21 degrees and 3 lights are on", result.text)
        assertEquals("21", result.textStyledWith { it.fontWeight == FontWeight.Bold })
        assertEquals("3", result.textStyledWith { it.fontStyle == FontStyle.Italic })
    }

    @Test
    fun `Given heading when parsing then it is bold and followed by an empty line`() {
        val result = parse("## Lights\nTwo are on")

        assertEquals("Lights\n\nTwo are on", result.text)
        assertEquals("Lights", result.textStyledWith { it.fontWeight == FontWeight.Bold })
    }

    @Test
    fun `Given nested lists when parsing then numbers bullets and levels are kept`() {
        val result = parse("Buy:\n\n3. Milk\n4. Bread\n   - Rye\n\n   Sliced\n5. Eggs\n\nDone")

        assertEquals("Buy:\n\n3. Milk\n4. Bread\n    • Rye\n    Sliced\n5. Eggs\n\nDone", result.text)
    }

    @Test
    fun `Given long numbered list when parsing then its items are numbered in order`() {
        val result = parse((7..506).joinToString("\n") { "$it. Item" })

        assertEquals((7..506).joinToString("\n") { "$it. Item" }, result.text)
    }

    @Test
    fun `Given code block when parsing then its content is kept as written`() {
        val result = parse("Try:\n```yaml\na: **1**\n  b: 2\n```")

        assertEquals("Try:\n\na: **1**\n  b: 2", result.text)
        assertEquals("a: **1**\n  b: 2", result.textStyledWith { it.fontFamily == FontFamily.Monospace })
    }

    @Test
    fun `Given code block ending with spaces and empty lines when parsing then they are kept`() {
        val result = parse("```yaml\nmessage: |+\n  Hello  \n\n\n```")

        assertEquals("message: |+\n  Hello  \n\n", result.text)
    }

    @Test
    fun `Given table when parsing then its rows have a bold header`() {
        val result = parse("Weather\n\n| City | Temp |\n|---|---|\n| Oslo | 3 |\n| Bergen | 7 |")

        assertEquals("Weather\n\nCity | Temp\nOslo | 3\nBergen | 7", result.text)
        assertEquals("CityTemp", result.textStyledWith { it.fontWeight == FontWeight.Bold })
    }

    @Test
    fun `Given table when parsing then it is a block of its own with a cell for each column`() {
        val result = parseMarkdown(
            "Before\n\n| Left | Middle | Right |\n|:---|:---:|---:|\n| **a** | b |\n| d | e | f | g |\n\nAfter",
            linkStyles,
        )

        assertEquals(3, result.blocks.size)
        assertEquals("Before", (result.blocks[0] as MarkdownBlock.Paragraphs).text.text)
        assertEquals("After", (result.blocks[2] as MarkdownBlock.Paragraphs).text.text)
        val table = result.blocks[1] as MarkdownBlock.Table
        assertEquals(
            listOf(listOf("Left", "Middle", "Right"), listOf("a", "b", ""), listOf("d", "e", "f")),
            table.rows.map { row -> row.map { it.text } },
        )
        assertEquals(listOf(TextAlign.Left, TextAlign.Center, TextAlign.Right), table.alignments)
        assertEquals(listOf("a"), table.rows[1][0].spanStyles.filter { it.item.fontWeight == FontWeight.Bold }.map { table.rows[1][0].text.substring(it.start, it.end) })
    }

    @ParameterizedTest
    @CsvSource(":---, Left", ":---:, Center", "---:, Right", "---, Start")
    fun `Given aligned column when parsing then the alignment is the same in every language`(
        delimiter: String,
        alignment: String,
    ) {
        val result = parseMarkdown("| A |\n|$delimiter|\n| 1 |", linkStyles)

        val expected = listOf(TextAlign.Left, TextAlign.Center, TextAlign.Right, TextAlign.Start)
            .single { it.toString() == alignment }
        assertEquals(listOf(expected), (result.blocks.single() as MarkdownBlock.Table).alignments)
    }

    @Test
    fun `Given table in list when parsing then it stays in the text of the list`() {
        val result = parseMarkdown("- a\n\n  | A |\n  |---|\n  | 1 |", linkStyles)

        assertEquals("• a\n    A\n    1", (result.blocks.single() as MarkdownBlock.Paragraphs).text.text)
    }

    @ParameterizedTest
    @CsvSource("10, 30, true", "1, 300, true", "11, 2, false", "10, 31, false")
    fun `Given large table when parsing then it is a table only up to the limits`(
        columns: Int,
        rows: Int,
        isTable: Boolean,
    ) {
        val result = parseMarkdown(table(columns, rows), linkStyles)

        assertEquals(isTable, result.blocks.single() is MarkdownBlock.Table)
        if (!isTable) assertEquals(rows, (result.blocks.single() as MarkdownBlock.Paragraphs).text.text.lines().size)
    }

    @Test
    fun `Given tables with too many cells together when parsing then the last one stays in the text`() {
        val result = parseMarkdown(table(10, 20) + "\n\nAnd\n\n" + table(10, 11), linkStyles)

        assertEquals(
            listOf(MarkdownBlock.Table::class, MarkdownBlock.Paragraphs::class),
            result.blocks.map { it::class },
        )
    }

    private fun table(columns: Int, rows: Int): String {
        val row = "|" + " a |".repeat(columns)
        return (listOf(row, "|" + "---|".repeat(columns)) + List(rows - 1) { row }).joinToString("\n")
    }

    @Test
    fun `Given empty response when parsing then it is one empty block of text`() {
        assertEquals(listOf(MarkdownBlock.Paragraphs(AnnotatedString(""))), parseMarkdown("", linkStyles).blocks)
    }

    @ParameterizedTest
    @CsvSource(
        "See [the docs](https://www.home-assistant.io/docs), See the docs, https://www.home-assistant.io/docs",
        "See [the docs](http://example.com), See the docs, http://example.com",
        "See www.home-assistant.io, See www.home-assistant.io, http://www.home-assistant.io",
        "[](https://example.com), https://example.com, https://example.com",
        "[<ha-icon></ha-icon>](https://example.com), https://example.com, https://example.com",
        "See https://www.home-assistant.io, See https://www.home-assistant.io, https://www.home-assistant.io",
        "![A fox](https://example.com/fox.jpg), A fox, https://example.com/fox.jpg",
        "![](https://example.com/fox.jpg), https://example.com/fox.jpg, https://example.com/fox.jpg",
        "[![A fox](https://example.com/fox.jpg)](https://example.com), A fox, https://example.com",
    )
    fun `Given web link or image when parsing then it can be opened`(markdown: String, text: String, url: String) {
        val result = parse(markdown)

        assertEquals(text, result.text)
        val link = result.links().single()
        assertEquals(url, link.url)
        assertEquals(linkStyles, link.styles)
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "/lovelace/lights",
            "intent://scan/#Intent;scheme=zxing;end",
            "javascript:alert(1)",
            "file:///sdcard/secret",
            "homeassistant://navigate/lights",
            "tel:123",
            "HTTP://example.com",
        ],
    )
    fun `Given link that is not a web link when parsing then it cannot be opened`(destination: String) {
        val result = parse("Open [this]($destination) and ![that]($destination)")

        assertEquals("Open this and that", result.text)
        assertTrue(result.links().isEmpty())
    }

    @ParameterizedTest
    @CsvSource(
        "> Be **kind**\\n\\nOK, Be kind\\n\\nOK",
        "Above\\n\\n---\\nBelow, Above\\n\\n———\\n\\nBelow",
        "One\\\\nTwo  \\nThree<br>Four<BR/>Five, One\\nTwo\\nThree\\nFour\\nFive",
        "Before\\n\\n<br>\\n\\nAfter, Before\\n\\n\\n\\n\\nAfter",
        "<div>\\na<br />b\\n</div>, <div>\\na\\nb\\n</div>",
        "Tom &amp; Jerry at 21&#176;C &lt;3 R&D; x, Tom & Jerry at 21°C <3 R&D; x",
        "1. Run\\n   ```\\n   a\\n     b\\n   ```\\n   Done\\n2. Stop, 1. Run\\n    a\\n      b\\n    Done\\n2. Stop",
        "- a\\n  - b\\n    c<br>d, • a\\n    • b\\n        c\\n        d",
        "- a\\n\\n  | A |\\n  |---|\\n  | 1 |, • a\\n    A\\n    1",
        "| A | B |\\n|---|---|\\n| 1 | 2 |\\nAfter, A | B\\n1 | 2\\nAfter",
    )
    fun `Given other elements when parsing then their text is readable`(markdown: String, text: String) {
        assertEquals(text.replace("\\n", "\n"), parse(markdown.replace("\\n", "\n")).text)
    }

    @Test
    fun `Given deeply nested elements when parsing then it does not fail`() {
        listOf("> ", "- ", "[", "*a ", "<ha-icon ", "a<br>").forEach { parse(it.repeat(10_000)) }
    }

    @Test
    fun `Given long attributes in icon element when parsing then it takes no more than a moment`() {
        val long = "a".repeat(100_000)

        assertTimeout(Duration.ofSeconds(5)) {
            listOf(long, "x=$long", "x=\"$long\"", "x ".repeat(50_000)).forEach { attributes ->
                assertEquals("A  web  b", parse("A <ha-icon $attributes icon=\"mdi:web\"> b").text)
            }
        }
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "<ha-icon icon=\"mdi:lightbulb\"></ha-icon>",
            "<ha-icon icon = \"mdi:lightbulb\" />",
            "<ha-icon class=\"big\" icon='mdi:lightbulb'></ha-icon>",
            "<HA-ICON\ticon=mdi:lightbulb></HA-ICON>",
        ],
    )
    fun `Given response being streamed when parsing its parts then the icon is never displayed as text`(
        element: String,
    ) {
        val response = "Kitchen $element is **on**"

        val texts = (1..response.length).map { parse(response.take(it), isStreaming = true).text }

        val afterIcon = "Kitchen  lightbulb "
        assertEquals("Kitchen  lightbulb  is on", texts.last())
        assertTrue(texts.filter { it.length > afterIcon.length }.all { it.startsWith(afterIcon) })
        assertTrue(texts.none { '<' in it || "icon" in it }, texts.toString())
    }

    @Test
    fun `Given response being streamed when parsing any part of it then it does not fail`() {
        val response = "## List\n1. **A** [b](https://example.com)\n   - `c`\n\n| d |\n|---|\n| *e* |\n```\nf\n```"

        val texts = (0..response.length).map { parse(response.take(it), isStreaming = true).text }

        assertEquals("List\n\n1. A b\n    • c\n\nd\ne\n\nf", texts.last())
        assertEquals("**Os", parse("**Os", isStreaming = true).text)
        assertEquals("On", parse("On <HA-ICON icon = \"mdi:li", isStreaming = true).text)
        assertEquals("The  lightbulb ", parse("The <ha-icon icon=\"mdi:lightbulb\"></", isStreaming = true).text)
    }

    @ParameterizedTest
    @ValueSource(strings = ["5 < 6", "I <3 you", "<hr>", "The tag is called `<ha-icon`", "Write <ha-icon and its name\nNext", "```\n<ha-icon\n```"])
    fun `Given text that looks like a partial icon when parsing a part of the response then it is kept`(
        markdown: String,
    ) {
        assertEquals(markdown.filterNot { it == '`' }.trim(), parse(markdown, isStreaming = true).text)
    }

    @ParameterizedTest
    @CsvSource(
        delimiter = '|',
        value = ["'    <ha-icon'|<ha-icon", "'Literal \\<ha-icon'|Literal <ha-icon", "'Use `<ha-icon icon=`'|Use <ha-icon icon="],
    )
    fun `Given complete response ending like a partial icon when parsing then it is kept`(
        markdown: String,
        text: String,
    ) {
        assertEquals(text, parse(markdown).text)
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "☀️ 💡 🌡️ ✅ ⚠️ → 21 °C",
            "👨‍👩‍👧 🏳️‍🌈 🇳🇴 👍🏽 1️⃣ 🫠",
        ],
    )
    fun `Given Unicode icons when parsing then they are unchanged with and without emphasis`(icons: String) {
        assertEquals(icons, parse(icons).text)

        val result = parse("$icons**On:**$icons*off*$icons")

        assertEquals("${icons}On:${icons}off$icons", result.text)
        assertEquals("On:", result.textStyledWith { it.fontWeight == FontWeight.Bold })
        assertEquals("off", result.textStyledWith { it.fontStyle == FontStyle.Italic })
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "<ha-icon icon=\"mdi:ceiling-light\"></ha-icon>",
            "<ha-icon icon='mdi:ceiling-light'></ha-icon>",
            "<ha-icon icon=mdi:ceiling-light></ha-icon>",
            "<ha-icon class=\"big\" icon=\"mdi:ceiling-light\" />",
            "<HA-ICON ICON=\"mdi:ceiling-light\"/>",
            "<ha-icon title=\" icon=mdi:home > \" icon=\"mdi:ceiling-light\"></ha-icon>",
        ],
    )
    fun `Given icon element when parsing then the icon replaces it`(element: String) {
        listOf(
            element to " ceiling light ",
            "A $element b" to "A  ceiling light  b",
            "- $element **On**" to "•  ceiling light  On",
            "# $element Lights" to " ceiling light  Lights",
            "| $element | On |\n|---|---|" to " ceiling light  | On",
            "<div>\n$element</div>" to "<div>\n ceiling light </div>",
        ).forEach { (markdown, text) ->
            val result = parseMarkdown(markdown, linkStyles)

            assertEquals(text, result.text.text)
            assertEquals(setOf(Mdi.CeilingLight), result.icons)
            assertEquals(listOf("mdi:ceiling-light" to " ceiling light "), result.text.inlineContent())
        }
    }

    @Test
    fun `Given icon element in link when parsing then the icon is part of the link`() {
        val result = parse("[<ha-icon icon=\"mdi:web\"></ha-icon> Docs](https://example.com)")

        assertEquals(" web  Docs", result.text)
        assertEquals("https://example.com", result.links().single().url)
        assertEquals(listOf("mdi:web" to " web "), result.inlineContent())
    }

    @Test
    fun `Given icons next to each other when parsing then their alternate texts are separate words`() {
        val icon = "<ha-icon icon=\"mdi:web\"></ha-icon>"

        assertEquals(" web  web Docs", parse("$icon${icon}Docs").text)
    }

    @Test
    fun `Given renamed icon when parsing then the text refers to the icon that replaced it`() {
        val result = parseMarkdown("<ha-icon icon=\"mdi:account-card-details\"></ha-icon>", linkStyles)

        assertEquals(setOf(Mdi.CardAccountDetails), result.icons)
        assertEquals(listOf("mdi:card-account-details" to " card account details "), result.text.inlineContent())
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "<ha-icon icon=\"mdi:does-not-exist\"></ha-icon>",
            "<ha-icon icon=\"mdi:home_assistant\"></ha-icon>",
            "<ha-icon icon=\"mdi:lightbulb on\"></ha-icon>",
            "<ha-icon icon=\"other:lightbulb\"></ha-icon>",
            "<ha-icon icon=\"lightbulb\"></ha-icon>",
            "<ha-icon></ha-icon>",
        ],
    )
    fun `Given icon element without a known icon when parsing then nothing replaces it`(element: String) {
        val result = parseMarkdown("A${element}b", linkStyles)

        assertEquals("Ab", result.text.text)
        assertTrue(result.icons.isEmpty())
    }

    @ParameterizedTest
    @CsvSource(
        "Use mdi:lightbulb, Use mdi:lightbulb",
        "`<ha-icon icon=\"mdi:lightbulb\">`, <ha-icon icon=\"mdi:lightbulb\">",
        "<ha-icon-button icon=\"mdi:web\">x, <ha-icon-button icon=\"mdi:web\">x",
    )
    fun `Given icon name or element that is not an icon when parsing then it is unchanged`(
        markdown: String,
        text: String,
    ) {
        val result = parseMarkdown(markdown, linkStyles)

        assertEquals(text, result.text.text)
        assertTrue(result.icons.isEmpty())
    }

    private fun parse(markdown: String, isStreaming: Boolean = false) = parseMarkdown(markdown, linkStyles, isStreaming = isStreaming).text

    /** All the text, with an empty line between blocks and the cells of a row on one line. */
    private val MarkdownContent.text: AnnotatedString
        get() = buildAnnotatedString {
            blocks.forEachIndexed { index, block ->
                if (index > 0) append("\n\n")
                when (block) {
                    is MarkdownBlock.Paragraphs -> append(block.text)
                    is MarkdownBlock.Table -> block.rows.forEachIndexed { rowIndex, row ->
                        if (rowIndex > 0) append('\n')
                        row.dropLastWhile { it.isEmpty() }.forEachIndexed { cellIndex, cell ->
                            if (cellIndex > 0) append(" | ")
                            append(cell)
                        }
                    }
                }
            }
        }

    private fun AnnotatedString.links() = getLinkAnnotations(0, length).map { it.item as LinkAnnotation.Url }

    /** The id and the alternate text of each inline content. */
    private fun AnnotatedString.inlineContent() = getStringAnnotations(0, length)
        .map { it.item to text.substring(it.start, it.end) }

    private fun AnnotatedString.textStyledWith(predicate: (SpanStyle) -> Boolean) = spanStyles
        .filter { predicate(it.item) }
        .joinToString(separator = "") { text.substring(it.start, it.end) }
}
