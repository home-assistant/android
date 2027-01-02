package io.homeassistant.companion.android.todo

/** What the to-do lists screens have to do once, see [TodoListViewModel.events]. */
internal sealed interface TodoListEvent {
    /** There is no server to show the lists of: leave for the onboarding. */
    data object OpenOnboarding : TodoListEvent

    /** The active server changed, an open list belongs to the previous one: go back to the lists. */
    data object ShowLists : TodoListEvent
}
