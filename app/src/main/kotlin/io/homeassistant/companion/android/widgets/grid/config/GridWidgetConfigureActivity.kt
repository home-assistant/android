package io.homeassistant.companion.android.widgets.grid.config

import androidx.compose.runtime.Composable
import dagger.hilt.android.AndroidEntryPoint
import io.homeassistant.companion.android.widgets.configure.BaseWidgetConfigureActivity
import io.homeassistant.companion.android.widgets.configure.assistedWidgetViewModel

@AndroidEntryPoint
internal class GridWidgetConfigureActivity : BaseWidgetConfigureActivity() {

    override val viewModel: GridConfigurationViewModel by assistedWidgetViewModel<
        GridConfigurationViewModel,
        GridConfigurationViewModel.Factory,
        > { it.create(widgetId) }

    @Composable
    override fun ScreenContent(canNavigateBack: Boolean, onNavigate: () -> Unit, onActionClick: () -> Unit) {
        GridWidgetConfigurationScreen(
            viewModel = viewModel,
            canNavigateBack = canNavigateBack,
            onNavigate = onNavigate,
            onActionClick = onActionClick,
        )
    }
}
