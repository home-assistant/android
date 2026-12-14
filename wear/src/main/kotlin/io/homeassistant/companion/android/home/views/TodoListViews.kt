package io.homeassistant.companion.android.home.views

import android.app.Activity
import android.app.RemoteInput
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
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
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.tooling.preview.Preview
import androidx.wear.compose.foundation.lazy.ScalingLazyListScope
import androidx.wear.compose.foundation.lazy.ScalingLazyListState
import androidx.wear.compose.foundation.lazy.items
import androidx.wear.compose.foundation.lazy.rememberScalingLazyListState
import androidx.wear.compose.foundation.pager.HorizontalPager
import androidx.wear.compose.foundation.pager.rememberPagerState
import androidx.wear.compose.material3.AlertDialog
import androidx.wear.compose.material3.AlertDialogDefaults
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.HorizontalPageIndicator
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.Text
import androidx.wear.input.RemoteInputIntentHelper
import androidx.wear.tooling.preview.devices.WearDevices
import io.github.timoptr.mdiicons.Mdi
import io.github.timoptr.mdiicons.generated.CheckboxBlankCircleOutline
import io.github.timoptr.mdiicons.generated.CheckboxMarkedCircle
import io.github.timoptr.mdiicons.generated.DeleteSweep
import io.github.timoptr.mdiicons.generated.Plus
import io.github.timoptr.mdiicons.rememberImageVector
import io.homeassistant.companion.android.common.R as commonR
import io.homeassistant.companion.android.common.data.websocket.impl.entities.GetTodosResponse.TodoItem
import io.homeassistant.companion.android.home.TodoListViewModel
import io.homeassistant.companion.android.theme.WearAppTheme
import io.homeassistant.companion.android.theme.getFilledTonalButtonColors
import io.homeassistant.companion.android.views.ThemeLazyColumn
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private const val REMOTE_INPUT_KEY = "todo_item"

/** The page of a list with its open items, the completed ones are on the page after it. */
const val OPEN_PAGE = 0
const val COMPLETED_PAGE = 1

// Items and actions share one width, a little narrower than the screen so they stay clear of its round edge
private const val ROW_WIDTH_FRACTION = 0.9f
private val rowModifier = Modifier.fillMaxWidth(ROW_WIDTH_FRACTION)

// A ticked item: the checkbox bounces from this size, the strike fades in this long, then the item stays a moment
// longer and slides out to the other page
private const val CHECK_START_SCALE = 0.6f
private const val STRIKE_MILLIS = 250
private const val TICK_SHOWN_MILLIS = 600L
private const val LEAVE_MILLIS = 300
private const val COMPLETED_ALPHA = 0.7f

// The dots grow this much and back when an item went to the other page
private const val PULSE_SCALE = 1.4f
private const val PULSE_MILLIS = 150

/** The to-do lists (entities of the `todo` domain) of the server, to pick one to open. */
@Composable
fun TodoListsView(
    lists: List<TodoListViewModel.TodoList>,
    status: TodoListViewModel.ListsStatus,
    onSelectList: (entityId: String) -> Unit,
    onRetry: () -> Unit,
    listState: ScalingLazyListState = rememberScalingLazyListState(),
) {
    WearAppTheme {
        ThemeLazyColumn(state = listState, curvedTitle = stringResource(commonR.string.todo_lists)) {
            if (lists.isEmpty()) {
                item {
                    when (status) {
                        TodoListViewModel.ListsStatus.Loading -> Text(
                            text = stringResource(commonR.string.loading),
                            textAlign = TextAlign.Center,
                        )
                        TodoListViewModel.ListsStatus.Error -> Button(
                            modifier = rowModifier,
                            label = { Text(stringResource(commonR.string.todo_lists_load_failed)) },
                            secondaryLabel = { Text(stringResource(commonR.string.refresh)) },
                            onClick = onRetry,
                            colors = getFilledTonalButtonColors(),
                        )
                        TodoListViewModel.ListsStatus.Loaded -> Text(
                            text = stringResource(commonR.string.todo_lists_empty),
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            } else {
                items(lists, key = { it.entityId }) { list ->
                    Button(
                        modifier = rowModifier,
                        label = { Text(list.name) },
                        onClick = { onSelectList(list.entityId) },
                        colors = getFilledTonalButtonColors(),
                    )
                }
            }
        }
    }
}

/**
 * The items of one to-do list on two pages, with dots to tell there is a second one. The first page has the open
 * items and a button after them to add an item with the keyboard or voice input of the watch. The second page, shown
 * once an item is completed, has the completed items and a button to clear them. A tap completes or reopens an item,
 * a long press asks to remove it, so a slip of the finger does not remove anything. A ticked item stays on its page
 * for a moment, ticked, before it slides out to the other page and the dots pulse; the watch ticks too with
 * [hapticFeedback]. The pages start at [initialPage].
 */
@Composable
fun TodoListView(
    state: TodoListViewModel.UiState,
    onSetCompleted: (TodoItem, Boolean) -> Unit,
    onAddItem: (String) -> Unit,
    onRemoveItem: (TodoItem) -> Unit,
    onClearCompleted: () -> Unit,
    onRetry: () -> Unit,
    initialPage: Int = OPEN_PAGE,
    hapticFeedback: Boolean = false,
    listState: ScalingLazyListState = rememberScalingLazyListState(),
) {
    val moves = rememberItemMoves()
    val dotsScale = rememberPulse(moves.moved)
    val (open, completed) = state.items.partition { !moves.isOnCompletedPage(it) }
    val pagerState = rememberPagerState(initialPage = initialPage) { if (completed.isEmpty()) 1 else 2 }
    var itemToRemove by remember { mutableStateOf<TodoItem?>(null) }
    val askToRemove: (TodoItem) -> Unit = { itemToRemove = it }
    val haptic = LocalHapticFeedback.current
    val setCompleted: (TodoItem, Boolean) -> Unit = { item, completed ->
        if (hapticFeedback) {
            haptic.performHapticFeedback(if (completed) HapticFeedbackType.ToggleOn else HapticFeedbackType.ToggleOff)
        }
        moves.ticked(item, completed)
        onSetCompleted(item, completed)
    }
    val row: @Composable (TodoItem) -> Unit = { item ->
        LeavingItem(leaving = moves.isLeaving(item)) {
            TodoItemRow(item, checked = item.isCompleted(), setCompleted, onLongClick = askToRemove)
        }
    }

    WearAppTheme {
        Box(modifier = Modifier.fillMaxSize()) {
            HorizontalPager(state = pagerState) { page ->
                if (page == OPEN_PAGE) {
                    ThemeLazyColumn(state = listState) {
                        statusItems(state, onRetry)
                        items(open, key = { "open.${it.itemKey()}" }) { item -> row(item) }
                        item { AddItemButton(onAddItem = onAddItem) }
                    }
                } else {
                    ThemeLazyColumn {
                        items(completed, key = { "done.${it.itemKey()}" }) { item -> row(item) }
                        item { ClearCompletedButton(onClearCompleted) }
                    }
                }
            }
            if (pagerState.pageCount > 1) {
                HorizontalPageIndicator(
                    pagerState = pagerState,
                    modifier = Modifier.align(Alignment.BottomCenter).graphicsLayer {
                        scaleX = dotsScale.value
                        scaleY = dotsScale.value
                    },
                )
            }
        }
        RemoveItemDialog(
            item = itemToRemove,
            onConfirm = {
                itemToRemove?.let(onRemoveItem)
                itemToRemove = null
            },
            onDismiss = { itemToRemove = null },
        )
    }
}

private fun TodoItem.itemKey(): String = uid ?: summary.orEmpty()

private fun TodoItem.isCompleted(): Boolean = status == TodoItem.COMPLETED_STATUS

/**
 * Keeps an item that was just ticked or unticked on the page it was on for a moment, so the tick can be seen, then
 * lets it slide out to the other page. [moved] counts the items that went to the other page.
 */
@Stable
private class ItemMoves(private val scope: CoroutineScope) {
    // The items on their way to the other page, with whether they are still on the completed page
    private val staying = mutableStateMapOf<String, Boolean>()
    private val leaving = mutableStateMapOf<String, Unit>()
    private val jobs = mutableMapOf<String, Job>()

    var moved by mutableIntStateOf(0)
        private set

    fun isOnCompletedPage(item: TodoItem): Boolean = staying[item.itemKey()] ?: item.isCompleted()

    fun isLeaving(item: TodoItem): Boolean = item.itemKey() in leaving

    fun ticked(item: TodoItem, completed: Boolean) {
        val key = item.itemKey()
        jobs.remove(key)?.cancel()
        leaving.remove(key)
        // Ticked back before it left: it is already on the right page
        if (staying.remove(key) != null) return
        staying[key] = item.isCompleted()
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
}

@Composable
private fun rememberItemMoves(): ItemMoves {
    val scope = rememberCoroutineScope()
    return remember(scope) { ItemMoves(scope) }
}

/** Shrinks and fades [content] away while it is [leaving], so the items below it close the gap. */
@Composable
private fun LeavingItem(leaving: Boolean, content: @Composable () -> Unit) {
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
private fun rememberPulse(key: Int): Animatable<Float, *> {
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

/** Asks whether to remove [item], it shows while there is one. */
@Composable
private fun RemoveItemDialog(item: TodoItem?, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    // The dialog keeps its text while it fades out after the item was cleared
    var shownItem by remember { mutableStateOf(item) }
    if (item != null) shownItem = item
    AlertDialog(
        visible = item != null,
        onDismissRequest = onDismiss,
        title = { Text(stringResource(commonR.string.todo_list_remove_item_confirm, shownItem?.summary.orEmpty())) },
        confirmButton = { AlertDialogDefaults.ConfirmButton(onClick = onConfirm) },
        dismissButton = { AlertDialogDefaults.DismissButton(onClick = onDismiss) },
    )
}

/** What the user should know about the list: a change the server refused, or a list that did not load. */
private fun ScalingLazyListScope.statusItems(state: TodoListViewModel.UiState, onRetry: () -> Unit) {
    if (state.hasActionError) {
        item {
            Text(text = stringResource(commonR.string.todo_list_action_failed), textAlign = TextAlign.Center)
        }
    }
    if (state.hasLoadError) {
        refreshStatusItems(commonR.string.todo_lists_load_failed, onRetry)
    }
}

/** A status of the list with a way to try again. */
private fun ScalingLazyListScope.refreshStatusItems(@StringRes status: Int, onRetry: () -> Unit) {
    item { Text(text = stringResource(status), textAlign = TextAlign.Center) }
    item {
        Button(
            modifier = rowModifier,
            label = { Text(stringResource(commonR.string.refresh)) },
            onClick = onRetry,
            colors = getFilledTonalButtonColors(),
        )
    }
}

/** The button asking for the text of a new item with the keyboard or the voice input. */
@Composable
private fun AddItemButton(onAddItem: (String) -> Unit) {
    val addLabel = stringResource(commonR.string.todo_list_new_item_hint)
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            RemoteInput.getResultsFromIntent(result.data)?.getCharSequence(REMOTE_INPUT_KEY)?.let {
                onAddItem(it.toString())
            }
        }
    }
    // Filled in the primary color, the main action of the list stands apart from the items
    Button(
        modifier = rowModifier,
        icon = { Icon(imageVector = Mdi.Plus.rememberImageVector(), contentDescription = null) },
        label = { Text(stringResource(commonR.string.todo_list_add_item)) },
        onClick = {
            val intent = RemoteInputIntentHelper.createActionRemoteInputIntent()
            RemoteInputIntentHelper.putRemoteInputsExtra(
                intent,
                listOf(RemoteInput.Builder(REMOTE_INPUT_KEY).setLabel(addLabel).build()),
            )
            launcher.launch(intent)
        },
    )
}

/** Filled in the primary color like the add button, the action of the completed page stands apart from the items. */
@Composable
private fun ClearCompletedButton(onClearCompleted: () -> Unit) {
    Button(
        modifier = rowModifier,
        icon = { Icon(imageVector = Mdi.DeleteSweep.rememberImageVector(), contentDescription = null) },
        label = { Text(stringResource(commonR.string.todo_list_clear_completed)) },
        onClick = onClearCompleted,
    )
}

/**
 * An item as a chip with a round checkbox in front of it, as on the to-do list tile: empty while it is open, ticked
 * and struck through once it is completed. A tap completes or reopens it, a long press calls [onLongClick]. A change
 * of [checked] shows: the checkbox fills or empties with a little bounce, and the strike and the dimmed text fade in
 * or out. A fade rather than a line drawn across, which only looks right on a single line.
 */
@Composable
private fun TodoItemRow(
    item: TodoItem,
    checked: Boolean,
    onSetCompleted: (TodoItem, Boolean) -> Unit,
    onLongClick: (TodoItem) -> Unit,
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
        modifier = rowModifier,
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
    )
}

@Preview(device = WearDevices.LARGE_ROUND)
@Composable
private fun PreviewTodoListView() {
    TodoListView(
        state = TodoListViewModel.UiState(
            entityId = "todo.groceries",
            items = listOf(
                TodoItem("1", "Milk", TodoItem.NEEDS_ACTION_STATUS),
                TodoItem("2", "Bread", TodoItem.NEEDS_ACTION_STATUS),
                TodoItem("3", "Eggs", TodoItem.COMPLETED_STATUS),
            ),
        ),
        onSetCompleted = { _, _ -> },
        onAddItem = {},
        onRemoveItem = {},
        onClearCompleted = {},
        onRetry = {},
    )
}

@Preview(device = WearDevices.LARGE_ROUND)
@Composable
private fun PreviewTodoListsViewEmpty() {
    TodoListsView(
        lists = emptyList(),
        status = TodoListViewModel.ListsStatus.Loaded,
        onSelectList = {},
        onRetry = {},
    )
}
