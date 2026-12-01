package io.homeassistant.companion.android.modes

import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import androidx.fragment.app.viewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import dagger.hilt.android.AndroidEntryPoint
import io.homeassistant.companion.android.common.R as commonR
import io.homeassistant.companion.android.common.compose.theme.HATheme
import io.homeassistant.companion.android.settings.SettingsViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import timber.log.Timber

/** Displays the Android Modes setting within Companion app settings. */
@AndroidEntryPoint
class HomeAssistantModeFragment : Fragment() {

    private val settingsViewModel: SettingsViewModel by activityViewModels()
    private val viewModel: HomeAssistantModeViewModel by viewModels()
    private var changeJob: Job? = null
    private val snackbarHostState = SnackbarHostState()

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
        ComposeView(requireContext()).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                val uiState by viewModel.uiState.collectAsStateWithLifecycle()
                val unlocked by settingsViewModel.unlockedInForeground.collectAsStateWithLifecycle()
                HATheme {
                    HomeAssistantModeScreen(
                        uiState = uiState,
                        enabled = unlocked,
                        snackbarHostState = snackbarHostState,
                        onToggle = ::onToggle,
                    )
                }
            }
        }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        if (!viewModel.supported) {
            if (parentFragmentManager.backStackEntryCount > 0) {
                parentFragmentManager.popBackStack()
            } else {
                requireActivity().finish()
            }
            return
        }
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                settingsViewModel.unlockedInForeground.collectLatest { unlocked ->
                    if (unlocked) {
                        showAction(viewModel.onForegroundUnlocked())
                    } else {
                        changeJob?.cancel()
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        activity?.title = getString(commonR.string.home_assistant_mode_category)
    }

    override fun onPause() {
        changeJob?.cancel()
        super.onPause()
    }

    private fun onToggle(add: Boolean) {
        if (changeJob?.isActive == true) return
        changeJob = viewLifecycleOwner.lifecycleScope.launch {
            if (isForegroundUnlocked) showAction(viewModel.onToggle(add))
        }
    }

    private val isForegroundUnlocked: Boolean
        get() = isResumed && settingsViewModel.unlockedInForeground.value

    private fun showAction(action: HomeAssistantModeViewModel.Action?) {
        when (action) {
            HomeAssistantModeViewModel.Action.RequestAccess -> openAccessSettings()
            is HomeAssistantModeViewModel.Action.ShowMessage -> if (isResumed) {
                viewLifecycleOwner.lifecycleScope.launch {
                    snackbarHostState.showSnackbar(getString(action.message), duration = SnackbarDuration.Long)
                }
            }
            null -> Unit
        }
    }

    private fun openAccessSettings() {
        if (!isForegroundUnlocked) {
            viewModel.onAccessScreenUnavailable()
            return
        }
        try {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS))
        } catch (e: ActivityNotFoundException) {
            Timber.w(e, "No settings screen to grant Do Not Disturb access")
            viewModel.onAccessScreenUnavailable()
            showAction(
                HomeAssistantModeViewModel.Action.ShowMessage(commonR.string.home_assistant_mode_access_unavailable),
            )
        }
    }
}
