package io.homeassistant.companion.android.todo

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavType
import androidx.navigation.navArgument
import androidx.wear.compose.navigation.SwipeDismissableNavHost
import androidx.wear.compose.navigation.composable
import androidx.wear.compose.navigation.rememberSwipeDismissableNavController
import io.homeassistant.companion.android.home.views.TodoListSettingsView
import io.homeassistant.companion.android.home.views.TodoListView
import io.homeassistant.companion.android.home.views.TodoListsView

private const val ROUTE_LISTS = "lists"
private const val ROUTE_LIST = "list"
private const val ROUTE_SETTINGS = "settings"
private const val ARG_ENTITY_ID = "entityId"

/** The to-do lists of the server first, then the items of the list that is picked or the settings. */
@Composable
internal fun TodoListNavigation(viewModel: TodoListViewModel, onOpenOnboarding: () -> Unit) {
    val navController = rememberSwipeDismissableNavController()
    val currentOnOpenOnboarding by rememberUpdatedState(onOpenOnboarding)

    LifecycleStartEffect(viewModel) {
        viewModel.onStart()
        onStopOrDispose { viewModel.onStop() }
    }

    SwipeDismissableNavHost(navController = navController, startDestination = ROUTE_LISTS) {
        composable(ROUTE_LISTS) {
            val state by viewModel.listsState.collectAsStateWithLifecycle()
            TodoListsView(
                state = state,
                onSelectList = { entityId -> navController.navigate("$ROUTE_LIST/$entityId") },
                onRetry = viewModel::retryLists,
                onOpenSettings = { navController.navigate(ROUTE_SETTINGS) },
            )
        }
        composable(ROUTE_SETTINGS) {
            val isKeepScreenOnEnabled by viewModel.isKeepScreenOnEnabled.collectAsStateWithLifecycle()
            TodoListSettingsView(
                isKeepScreenOnEnabled = isKeepScreenOnEnabled,
                onKeepScreenOnChange = viewModel::setKeepScreenOnEnabled,
            )
        }
        composable(
            route = "$ROUTE_LIST/{$ARG_ENTITY_ID}",
            arguments = listOf(navArgument(ARG_ENTITY_ID) { type = NavType.StringType }),
        ) { backStackEntry ->
            val entityId = backStackEntry.arguments?.getString(ARG_ENTITY_ID) ?: return@composable
            TodoListDestination(entityId, viewModel)
        }
    }

    // After the host, which sets the graph the events navigate in
    LaunchedEffect(viewModel, navController) {
        viewModel.events.collect { event ->
            when (event) {
                TodoListEvent.OpenOnboarding -> currentOnOpenOnboarding()
                TodoListEvent.ShowLists -> navController.popBackStack(ROUTE_LISTS, inclusive = false)
            }
        }
    }
}

@Composable
private fun TodoListDestination(entityId: String, viewModel: TodoListViewModel) {
    val state by viewModel.listState.collectAsStateWithLifecycle()
    val now by viewModel.now.collectAsStateWithLifecycle()
    val isHapticEnabled by viewModel.isHapticEnabled.collectAsStateWithLifecycle()
    val isKeepScreenOnEnabled by viewModel.isKeepScreenOnEnabled.collectAsStateWithLifecycle()

    LaunchedEffect(viewModel, entityId) { viewModel.openList(entityId) }

    TodoListView(
        // Until this list is open the state is the one of the list that was open before
        state = state.takeIf { it.entityId == entityId } ?: TodoListUiState(entityId = entityId),
        onSetCompleted = { item, completed -> viewModel.setCompleted(entityId, item, completed) },
        onAddItem = { viewModel.addItem(entityId, it) },
        onRemoveItem = { viewModel.removeItem(entityId, it) },
        onClearCompleted = { viewModel.clearCompleted(entityId) },
        onRetry = viewModel::retryItems,
        now = now,
        hapticFeedback = isHapticEnabled,
        keepScreenOn = isKeepScreenOnEnabled,
    )
}
