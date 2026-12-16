package io.homeassistant.companion.android.todo

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.navigation.NavType
import androidx.navigation.navArgument
import androidx.wear.compose.navigation.SwipeDismissableNavHost
import androidx.wear.compose.navigation.composable
import androidx.wear.compose.navigation.rememberSwipeDismissableNavController
import dagger.hilt.android.AndroidEntryPoint
import io.homeassistant.companion.android.common.data.servers.ServerManager
import io.homeassistant.companion.android.home.HomeActivity
import io.homeassistant.companion.android.home.TodoListViewModel
import io.homeassistant.companion.android.home.views.TodoListView
import io.homeassistant.companion.android.home.views.TodoListsView
import io.homeassistant.companion.android.theme.WearAppTheme
import javax.inject.Inject
import kotlin.time.Clock
import kotlinx.coroutines.launch

private const val ROUTE_LISTS = "lists"
private const val ROUTE_LIST = "list"
private const val ARG_ENTITY_ID = "entityId"

/**
 * A separate app (own launcher icon and task, like Assist) to view and modify the to-do lists of the server: all the
 * lists first, then the items of the list that is picked.
 */
@AndroidEntryPoint
class TodoListActivity : ComponentActivity() {

    @Inject
    lateinit var serverManager: ServerManager

    @Inject
    lateinit var clock: Clock

    private val viewModel by viewModels<TodoListViewModel>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        lifecycleScope.launch {
            if (!serverManager.isRegistered()) {
                startActivity(HomeActivity.newInstance(this@TodoListActivity))
                finish()
            }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) { viewModel.observeLists() }
        }

        setContent {
            val lists by viewModel.lists.collectAsStateWithLifecycle()
            val listsStatus by viewModel.listsStatus.collectAsStateWithLifecycle()
            val state by viewModel.uiState.collectAsStateWithLifecycle()
            val navController = rememberSwipeDismissableNavController()

            WearAppTheme {
                SwipeDismissableNavHost(navController = navController, startDestination = ROUTE_LISTS) {
                    composable(ROUTE_LISTS) {
                        TodoListsView(
                            lists = lists,
                            status = listsStatus,
                            onSelectList = { listId -> navController.navigate("$ROUTE_LIST/$listId") },
                            onRetry = viewModel::retryLists,
                        )
                    }
                    composable(
                        route = "$ROUTE_LIST/{$ARG_ENTITY_ID}",
                        arguments = listOf(navArgument(ARG_ENTITY_ID) { type = NavType.StringType }),
                    ) { backStackEntry ->
                        val entityId = backStackEntry.arguments?.getString(ARG_ENTITY_ID) ?: return@composable
                        TodoListDestination(entityId, state, viewModel, clock)
                    }
                }
            }
        }
    }
}

/** The items of one list, loaded each time the screen resumes: they can change on the phone or elsewhere. */
@Composable
private fun TodoListDestination(
    entityId: String,
    state: TodoListViewModel.UiState,
    viewModel: TodoListViewModel,
    clock: Clock,
) {
    val isHapticEnabled by viewModel.isHapticEnabled.collectAsStateWithLifecycle()
    var now by remember { mutableStateOf(clock.now()) }
    LifecycleResumeEffect(entityId) {
        now = clock.now()
        viewModel.load(entityId)
        onPauseOrDispose {}
    }
    // The state is the one of the list opened last until the items of this one arrive, they are not for this list
    val shownState = if (state.entityId == entityId) {
        state
    } else {
        TodoListViewModel.UiState(entityId = entityId, isLoading = true)
    }
    TodoListView(
        state = shownState,
        onSetCompleted = { item, completed -> viewModel.setCompleted(entityId, item, completed) },
        onAddItem = { viewModel.addItem(entityId, it) },
        onRemoveItem = { viewModel.removeItem(entityId, it) },
        onClearCompleted = { viewModel.clearCompleted(entityId) },
        onRetry = {
            now = clock.now()
            viewModel.load(entityId)
        },
        now = now,
        hapticFeedback = isHapticEnabled,
    )
}
