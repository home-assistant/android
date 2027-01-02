package io.homeassistant.companion.android.util.compose.panel

import io.homeassistant.companion.android.util.compose.entity.SearchField
import io.homeassistant.companion.android.util.compose.entity.calculateFuzzyMatchScoreOptimized

private const val TITLE_WEIGHT = 10
private const val URL_PATH_WEIGHT = 5

/** Shorter terms match nearly everything, so they are ignored. */
private const val MIN_TERM_LENGTH = 2

/**
 * Returns the panels whose title or URL path match every term of [query], best match first, using the same
 * fuzzy matching as the entity picker.
 *
 * Without an effective query all the panels are returned in their original order.
 */
internal fun List<PanelDisplay>.filterByQuery(query: String): List<PanelDisplay> {
    val terms = query.lowercase().split(" ").filter { it.length >= MIN_TERM_LENGTH }
    if (terms.isEmpty()) return this

    return map { panel -> panel to calculateFuzzyMatchScoreOptimized(panel.searchFields(), terms) }
        .filter { (_, score) -> score > 0.0 }
        .sortedByDescending { (_, score) -> score }
        .map { (panel, _) -> panel }
}

private fun PanelDisplay.searchFields() = listOf(
    SearchField(title.lowercase(), TITLE_WEIGHT),
    SearchField(urlPath.lowercase(), URL_PATH_WEIGHT),
)
