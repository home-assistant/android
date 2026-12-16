package io.homeassistant.companion.android.widgets.camera

import android.content.Context
import android.content.Intent
import androidx.compose.runtime.Composable
import dagger.hilt.android.AndroidEntryPoint
import io.homeassistant.companion.android.widgets.configure.BaseWidgetConfigureActivity
import io.homeassistant.companion.android.widgets.configure.assistedWidgetViewModel
import io.homeassistant.companion.android.widgets.configure.widgetConfigureLauncherIntent

@AndroidEntryPoint
internal class CameraWidgetConfigureActivity : BaseWidgetConfigureActivity() {

    companion object {
        fun newInstance(context: Context, entityId: String? = null): Intent =
            widgetConfigureLauncherIntent(context, CameraWidgetConfigureActivity::class.java, entityId)
    }

    override val viewModel: CameraWidgetConfigureViewModel by assistedWidgetViewModel<
        CameraWidgetConfigureViewModel,
        CameraWidgetConfigureViewModel.Factory,
        > { it.create(widgetId, preselectedEntityId) }

    @Composable
    override fun ScreenContent(canNavigateBack: Boolean, onNavigate: () -> Unit, onActionClick: () -> Unit) {
        CameraWidgetConfigureScreen(
            viewModel = viewModel,
            canNavigateBack = canNavigateBack,
            onNavigate = onNavigate,
            onActionClick = onActionClick,
        )
    }
}
