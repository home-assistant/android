package io.homeassistant.companion.android.todo

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import dagger.hilt.android.AndroidEntryPoint
import io.homeassistant.companion.android.home.HomeActivity
import io.homeassistant.companion.android.theme.WearAppTheme

/** The to-do lists of the server to view and modify, with their own launcher icon and task like Assist. */
@AndroidEntryPoint
class TodoListActivity : ComponentActivity() {

    private val viewModel by viewModels<TodoListViewModel>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        setContent {
            WearAppTheme {
                TodoListNavigation(
                    viewModel = viewModel,
                    onOpenOnboarding = {
                        startActivity(HomeActivity.newInstance(this))
                        finish()
                    },
                )
            }
        }
    }
}
