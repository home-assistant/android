package io.homeassistant.companion.android.home.views

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.wear.compose.material3.FilledIconButton
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.Text
import io.github.timoptr.mdiicons.Mdi
import io.github.timoptr.mdiicons.generated.AlertCircleOutline
import io.github.timoptr.mdiicons.generated.Refresh
import io.github.timoptr.mdiicons.rememberImageVector
import io.homeassistant.companion.android.common.R as commonR

// Items and actions share one width, a little narrower than the screen so they stay clear of its round edge
private const val ROW_WIDTH_FRACTION = 0.9f
internal val todoRowModifier = Modifier.fillMaxWidth(ROW_WIDTH_FRACTION)

// The lists start right below the time, where the round screen leaves less width for the title
internal val TODO_LIST_VERTICAL_PADDING = 26.dp
private const val TITLE_WIDTH_FRACTION = 0.6f

private val LOAD_ERROR_SPACING = 4.dp

/** A text in place of the lists or the items while there are none to show. */
@Composable
internal fun TodoMessage(@StringRes text: Int) {
    Text(text = stringResource(text), textAlign = TextAlign.Center)
}

/** A title on a single line, more compact than a list header to leave the room to the items. */
@Composable
internal fun TodoTitle(text: String) {
    Text(
        text = text,
        modifier = Modifier.fillMaxWidth(TITLE_WIDTH_FRACTION).semantics { heading() },
        color = MaterialTheme.colorScheme.onBackground,
        style = MaterialTheme.typography.titleSmall,
        textAlign = TextAlign.Center,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

/** Tells with [message] what could not be loaded, with a button to try again. */
@Composable
internal fun TodoLoadError(@StringRes message: Int, onRetry: () -> Unit) {
    Column(
        modifier = todoRowModifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(LOAD_ERROR_SPACING),
    ) {
        Icon(
            imageVector = Mdi.AlertCircleOutline.rememberImageVector(),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.error,
        )
        Text(
            text = stringResource(message),
            color = MaterialTheme.colorScheme.error,
            textAlign = TextAlign.Center,
        )
        FilledIconButton(onClick = onRetry) {
            Icon(
                imageVector = Mdi.Refresh.rememberImageVector(),
                contentDescription = stringResource(commonR.string.refresh),
            )
        }
    }
}
