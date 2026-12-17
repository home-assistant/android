package io.homeassistant.companion.android.home.views

import androidx.annotation.VisibleForTesting
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.Text
import io.github.timoptr.mdiicons.Mdi
import io.github.timoptr.mdiicons.generated.CheckboxBlankCircleOutline
import io.github.timoptr.mdiicons.generated.CheckboxMarkedCircle
import io.github.timoptr.mdiicons.generated.Clock
import io.github.timoptr.mdiicons.rememberImageVector
import io.homeassistant.companion.android.common.R as commonR
import io.homeassistant.companion.android.common.compose.theme.DarkHAColorScheme
import io.homeassistant.companion.android.common.data.websocket.impl.entities.GetTodosResponse.TodoItem
import io.homeassistant.companion.android.common.util.FormattedDueDate
import io.homeassistant.companion.android.theme.getFilledTonalButtonColors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

// A ticked item: the checkbox bounces from this size, the strike fades in this long, then the item stays a moment
// longer and slides out to the other page
private const val CHECK_START_SCALE = 0.6f
private const val STRIKE_MILLIS = 250

@VisibleForTesting
internal const val TICK_SHOWN_MILLIS = 600L

@VisibleForTesting
internal const val LEAVE_MILLIS = 300
private const val COMPLETED_ALPHA = 0.7f
private val DUE_DATE_ICON_SIZE = 12.dp
private val DUE_DATE_ICON_GAP = 4.dp

// The dots grow this much and back when an item went to the other page
private const val PULSE_SCALE = 1.4f
private const val PULSE_MILLIS = 150

/** A [TodoItem] paired with a display [key] that is unique within its list. */
internal data class DisplayedTodoItem(val key: String, val item: TodoItem)

/**
 * Pairs each item with a display key that is unique within the list, even when UID-less items share a summary. Every
 * key ends with its occurrence, so a summary that itself ends like one, `Milk#1`, cannot match the key of another.
 */
internal fun List<TodoItem>.withUniqueKeys(): List<DisplayedTodoItem> {
    val seen = mutableMapOf<String, Int>()
    return map { item ->
        val base = item.uid?.let { "uid:$it" } ?: "summary:${item.summary.orEmpty()}"
        val occurrence = seen.getOrDefault(base, 0)
        seen[base] = occurrence + 1
        DisplayedTodoItem(key = "$base#$occurrence", item = item)
    }
}

internal fun TodoItem.isCompleted(): Boolean = status == TodoItem.COMPLETED_STATUS

/**
 * Keeps an item that was just ticked or unticked on the page it was on for a moment, so the tick can be seen, then
 * lets it slide out to the other page. [moved] counts the items that went to the other page.
 */
@Stable
internal class ItemMoves(private val scope: CoroutineScope) {
    // The items on their way to the other page, with whether they are still on the completed page
    private val staying = mutableStateMapOf<String, Boolean>()
    private val leaving = mutableStateMapOf<String, Unit>()
    private val jobs = mutableMapOf<String, Job>()

    var moved by mutableIntStateOf(0)
        private set

    var tickSequence by mutableIntStateOf(0)
        private set

    fun isOnCompletedPage(entry: DisplayedTodoItem): Boolean = staying[entry.key] ?: entry.item.isCompleted()

    fun isLeaving(entry: DisplayedTodoItem): Boolean = entry.key in leaving

    fun ticked(entry: DisplayedTodoItem) {
        tickSequence++
        val key = entry.key
        jobs.remove(key)?.cancel()
        leaving.remove(key)
        // Ticked back before it left: it is already on the right page
        if (staying.remove(key) != null) return
        staying[key] = entry.item.isCompleted()
        jobs[key] = scope.launch {
            delay(TICK_SHOWN_MILLIS)
            leaving[key] = Unit
            delay(LEAVE_MILLIS.toLong())
            staying.remove(key)
            leaving.remove(key)
            jobs.remove(key)
            moved++
        }
    }

    /**
     * Cancels the move of each item whose status went back to the page it is held on, as when the server refused the
     * change, so it does not leave and come back.
     */
    fun settle(entries: List<DisplayedTodoItem>) {
        entries.forEach { entry ->
            if (staying[entry.key] == entry.item.isCompleted()) {
                jobs.remove(entry.key)?.cancel()
                leaving.remove(entry.key)
                staying.remove(entry.key)
            }
        }
    }
}

@Composable
internal fun rememberItemMoves(): ItemMoves {
    val scope = rememberCoroutineScope()
    return remember(scope) { ItemMoves(scope) }
}

/** Shrinks and fades [content] away while it is [leaving], so the items below it close the gap. */
@Composable
internal fun LeavingItem(leaving: Boolean, content: @Composable () -> Unit) {
    AnimatedVisibility(
        visible = !leaving,
        enter = EnterTransition.None,
        exit = fadeOut(tween(LEAVE_MILLIS)) + shrinkVertically(tween(LEAVE_MILLIS)),
    ) {
        content()
    }
}

/** A scale that grows and shrinks back once each time [key] changes, but not when it first shows. */
@Composable
internal fun rememberPulse(key: Int): Animatable<Float, *> {
    val scale = remember { Animatable(1f) }
    var lastKey by remember { mutableIntStateOf(key) }
    LaunchedEffect(key) {
        if (key != lastKey) {
            lastKey = key
            scale.animateTo(PULSE_SCALE, tween(PULSE_MILLIS))
            scale.animateTo(1f, tween(PULSE_MILLIS))
        }
    }
    return scale
}

/**
 * An item as a chip with a round checkbox in front of it, as on the to-do list tile: empty while it is open, ticked
 * and struck through once it is completed. When [dueDate] is provided, it is shown below the summary with overdue
 * styling when applicable. A tap completes or reopens it, a long press calls [onLongClick]. A change of [checked]
 * shows: the checkbox fills or empties with a little bounce, and the strike and the dimmed text fade in or out. A fade
 * rather than a line drawn across, which only looks right on a single line.
 */
@Composable
internal fun TodoItemRow(
    item: TodoItem,
    checked: Boolean,
    onSetCompleted: (TodoItem, Boolean) -> Unit,
    onLongClick: (TodoItem) -> Unit,
    modifier: Modifier = Modifier,
    dueDate: FormattedDueDate? = null,
) {
    val checkScale = remember { Animatable(1f) }
    var lastChecked by remember { mutableStateOf(checked) }
    LaunchedEffect(checked) {
        if (checked != lastChecked) {
            lastChecked = checked
            checkScale.snapTo(CHECK_START_SCALE)
            checkScale.animateTo(1f, spring(dampingRatio = Spring.DampingRatioMediumBouncy))
        }
    }
    val labelAlpha by animateFloatAsState(if (checked) COMPLETED_ALPHA else 1f, tween(STRIKE_MILLIS))

    Button(
        modifier = modifier.semantics {
            role = Role.Checkbox
            toggleableState = ToggleableState(checked)
        },
        onClick = { onSetCompleted(item, !checked) },
        onLongClick = { onLongClick(item) },
        onLongClickLabel = stringResource(commonR.string.todo_list_remove_item),
        colors = getFilledTonalButtonColors(),
        icon = {
            Crossfade(
                targetState = checked,
                animationSpec = tween(STRIKE_MILLIS),
                modifier = Modifier.graphicsLayer {
                    scaleX = checkScale.value
                    scaleY = checkScale.value
                },
            ) { ticked ->
                Icon(
                    imageVector = (if (ticked) Mdi.CheckboxMarkedCircle else Mdi.CheckboxBlankCircleOutline)
                        .rememberImageVector(),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                )
            }
        },
        label = {
            Crossfade(
                targetState = checked,
                animationSpec = tween(STRIKE_MILLIS),
                modifier = Modifier.graphicsLayer { alpha = labelAlpha },
            ) { struck ->
                Text(
                    text = item.summary.orEmpty(),
                    maxLines = 3,
                    textDecoration = if (struck) TextDecoration.LineThrough else null,
                )
            }
        },
        secondaryLabel = dueDate?.let { due ->
            { DueDateLabel(due = due, checked = checked, labelAlpha = labelAlpha) }
        },
    )
}

@Composable
private fun DueDateLabel(due: FormattedDueDate, checked: Boolean, labelAlpha: Float) {
    val dueColor by animateColorAsState(
        targetValue = if (due.isOverdue) {
            DarkHAColorScheme.colorOnWarningNormal
        } else {
            MaterialTheme.colorScheme.onSurfaceVariant
        },
        animationSpec = tween(STRIKE_MILLIS),
    )
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(DUE_DATE_ICON_GAP),
        modifier = Modifier.graphicsLayer { alpha = labelAlpha },
    ) {
        Icon(
            imageVector = Mdi.Clock.rememberImageVector(),
            contentDescription = null,
            tint = dueColor,
            modifier = Modifier.size(DUE_DATE_ICON_SIZE),
        )
        Crossfade(
            targetState = checked,
            animationSpec = tween(STRIKE_MILLIS),
        ) { struck ->
            Text(
                text = due.text,
                color = dueColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textDecoration = if (struck) TextDecoration.LineThrough else null,
            )
        }
    }
}
