package io.homeassistant.companion.android.settings.notification

import android.app.AlertDialog
import android.os.Bundle
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import androidx.appcompat.widget.SearchView
import androidx.compose.ui.platform.ComposeView
import androidx.core.view.MenuHost
import androidx.fragment.app.Fragment
import androidx.fragment.app.commit
import androidx.fragment.app.viewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import dagger.hilt.android.AndroidEntryPoint
import io.homeassistant.companion.android.R
import io.homeassistant.companion.android.common.R as commonR
import io.homeassistant.companion.android.common.compose.theme.HATheme
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

@AndroidEntryPoint
class NotificationHistoryFragment : Fragment() {

    private val viewModel: NotificationHistoryViewModel by viewModels()

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        return ComposeView(requireContext()).apply {
            setContent {
                HATheme {
                    NotificationHistoryScreen(
                        viewModel = viewModel,
                        onNotificationClick = ::openNotification,
                    )
                }
            }
        }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val menuHost: MenuHost = requireActivity()
        menuHost.addMenuProvider(HistoryMenuProvider(), viewLifecycleOwner, Lifecycle.State.RESUMED)

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    viewModel.events.collect { event ->
                        when (event) {
                            NotificationHistoryEvent.NavigateBack -> parentFragmentManager.popBackStack()
                        }
                    }
                }
                launch {
                    // The menu only depends on whether there are notifications. Invalidating it for any
                    // other change would recreate the search field while the user is typing.
                    viewModel.uiState.map { it is NotificationHistoryUiState.Content }
                        .distinctUntilChanged()
                        .collect { menuHost.invalidateMenu() }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        activity?.title = getString(commonR.string.notifications)
        // The menu is recreated on resume with an empty search field
        viewModel.onSearchQueryChange("")
    }

    private fun openNotification(id: Int) {
        parentFragmentManager.commit {
            replace(
                R.id.content,
                NotificationDetailFragment::class.java,
                NotificationDetailFragment.newArgs(id),
            )
            addToBackStack("Notification Detail")
        }
    }

    private fun confirmDeleteAll() {
        AlertDialog.Builder(requireContext())
            .setTitle(commonR.string.confirm_delete_all_notification_title)
            .setMessage(commonR.string.confirm_delete_all_notification_message)
            .setPositiveButton(commonR.string.confirm_positive) { _, _ -> viewModel.onDeleteAllConfirmed() }
            .setNegativeButton(commonR.string.confirm_negative, null)
            .show()
    }

    private inner class HistoryMenuProvider : NotificationMenuProvider() {
        override fun onPrepareMenu(menu: Menu) {
            super.onPrepareMenu(menu)
            val uiState = viewModel.uiState.value
            val hasNotifications = uiState is NotificationHistoryUiState.Content
            menu.findItem(R.id.search_notifications)?.isVisible = hasNotifications
            menu.findItem(R.id.notification_filter)?.isVisible = hasNotifications
            menu.findItem(R.id.action_delete)?.isVisible = hasNotifications

            limitsByMenuId.forEach { (menuId, limit) ->
                menu.findItem(menuId)?.title = getString(commonR.string.last_num_notifications, limit.count)
                if (uiState is NotificationHistoryUiState.Content && uiState.limit == limit) {
                    menu.findItem(menuId)?.isChecked = true
                }
            }

            val searchView = menu.findItem(R.id.search_notifications)?.actionView as? SearchView
            searchView?.setOnQueryTextListener(SearchListener(searchView))
        }

        override fun onMenuItemSelected(menuItem: MenuItem): Boolean {
            val limit = limitsByMenuId[menuItem.itemId]
            return when {
                limit != null -> {
                    menuItem.isChecked = true
                    viewModel.onLimitSelected(limit)
                    true
                }
                menuItem.itemId == R.id.action_delete -> {
                    confirmDeleteAll()
                    true
                }
                else -> false
            }
        }
    }

    private inner class SearchListener(private val searchView: SearchView) : SearchView.OnQueryTextListener {
        override fun onQueryTextSubmit(query: String?): Boolean {
            searchView.clearFocus()
            return false
        }

        override fun onQueryTextChange(newText: String?): Boolean {
            viewModel.onSearchQueryChange(newText.orEmpty())
            return false
        }
    }
}

private val limitsByMenuId: Map<Int, NotificationHistoryLimit> = mapOf(
    R.id.last25 to NotificationHistoryLimit.Last25,
    R.id.last50 to NotificationHistoryLimit.Last50,
    R.id.last100 to NotificationHistoryLimit.Last100,
)
