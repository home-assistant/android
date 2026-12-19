package io.homeassistant.companion.android.todo

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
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
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private const val ROUTE_LISTS = "lists"
private const val ROUTE_LIST = "list"
private const val ARG_ENTITY_ID = "entityId"
private val NOW_REFRESH_INTERVAL = 1.minutes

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
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                val serverId = if (serverManager.isRegistered()) serverManager.getServer()?.id else null
                if (serverId == null) {
                    startActivity(HomeActivity.newInstance(this@TodoListActivity))
                    finish()
                    return@repeatOnLifecycle
                }
                viewModel.observeLists(serverId)
            }
        }

        setContent {
            val lists by viewModel.lists.collectAsStateWithLifecycle()
            val listsStatus by viewModel.listsStatus.collectAsStateWithLifecycle()
            val state by viewModel.uiState.collectAsStateWithLifecycle()
            val activeServerId by viewModel.activeServerId.collectAsStateWithLifecycle()
            val navController = rememberSwipeDismissableNavController()
            var lastServerId by rememberSaveable { mutableStateOf<Int?>(null) }

            LaunchedEffect(activeServerId) {
                if (lastServerId != null && activeServerId != null && lastServerId != activeServerId) {
                    navController.popBackStack(ROUTE_LISTS, inclusive = false)
                }
                if (activeServerId != null) lastServerId = activeServerId
            }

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
                        val matchedServerId = activeServerId?.takeIf { lastServerId == it }
                        TodoListDestination(entityId, matchedServerId, state, viewModel, clock)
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
    activeServerId: Int?,
    state: TodoListViewModel.UiState,
    viewModel: TodoListViewModel,
    clock: Clock,
) {
    val isHapticEnabled by viewModel.isHapticEnabled.collectAsStateWithLifecycle()
    val lifecycleOwner = LocalLifecycleOwner.current
    var now by remember { mutableStateOf(clock.now()) }
    LaunchedEffect(lifecycleOwner, entityId, activeServerId) {
        if (activeServerId == null) return@LaunchedEffect
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            now = clock.now()
            viewModel.load(entityId)
            while (true) {
                delay(NOW_REFRESH_INTERVAL)
                now = clock.now()
            }
        }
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
