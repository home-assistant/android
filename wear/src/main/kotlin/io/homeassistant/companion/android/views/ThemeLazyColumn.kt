package io.homeassistant.companion.android.views

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.wear.compose.foundation.lazy.AutoCenteringParams
import androidx.wear.compose.foundation.lazy.ScalingLazyColumn
import androidx.wear.compose.foundation.lazy.ScalingLazyListScope
import androidx.wear.compose.foundation.lazy.ScalingLazyListState
import androidx.wear.compose.foundation.lazy.rememberScalingLazyListState
import androidx.wear.compose.material.PositionIndicator
import androidx.wear.compose.material.Scaffold
import io.homeassistant.companion.android.home.views.TimeText

private val HORIZONTAL_PADDING = 8.dp

/**
 * The list of a screen. The second item starts in the center of the screen, unless [verticalPadding] is given: the list
 * then starts at the top, that far from the edges.
 */
@Composable
fun ThemeLazyColumn(
    state: ScalingLazyListState = rememberScalingLazyListState(),
    verticalPadding: Dp? = null,
    content: ScalingLazyListScope.() -> Unit,
) {
    Scaffold(
        positionIndicator = {
            if (state.isScrollInProgress) {
                PositionIndicator(scalingLazyListState = state)
            }
        },
        timeText = {
            if (verticalPadding == null) {
                TimeText(scalingLazyListState = state)
            } else {
                // Scrolling away follows the item in the center, which a list that starts at the top does not have
                AnimatedVisibility(visible = !state.canScrollBackward, enter = fadeIn(), exit = fadeOut()) {
                    TimeText(scalingLazyListState = null)
                }
            }
        },
    ) {
        ScalingLazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                horizontal = HORIZONTAL_PADDING,
                vertical = verticalPadding ?: 0.dp,
            ),
            autoCentering = if (verticalPadding == null) AutoCenteringParams() else null,
            verticalArrangement = Arrangement.spacedBy(4.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            state = state,
            content = content,
        )
    }
}
