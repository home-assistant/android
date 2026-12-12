package io.homeassistant.companion.android.home.views

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.wear.compose.foundation.CurvedTextStyle
import androidx.wear.compose.foundation.lazy.ScalingLazyListState
import androidx.wear.compose.foundation.lazy.rememberScalingLazyListState
import androidx.wear.compose.material.Text
import androidx.wear.compose.material.TimeSource
import androidx.wear.compose.material.TimeText
import androidx.wear.compose.material.TimeTextDefaults
import androidx.wear.compose.material.curvedText
import androidx.wear.compose.material.scrollAway
import androidx.wear.tooling.preview.devices.WearDevices
import io.homeassistant.companion.android.theme.wearColorScheme

/**
 * The time along the top edge of the screen. A [title] is curved in front of it, so a screen does not need a
 * header row above its list and fits one more row.
 */
@Composable
fun TimeText(scalingLazyListState: ScalingLazyListState, title: String? = null) {
    val titleStyle = TimeTextDefaults.timeTextStyle(color = wearColorScheme.primary)
    TimeText(
        modifier = Modifier.scrollAway(scrollState = scalingLazyListState),
        timeSource = if (LocalInspectionMode.current) {
            object : TimeSource {
                override val currentTime: String
                    @Composable get() = "10:10"
            }
        } else {
            TimeTextDefaults.timeSource(TimeTextDefaults.timeFormat())
        },
        startCurvedContent = title?.let {
            { curvedText(text = it, style = CurvedTextStyle(titleStyle), overflow = TextOverflow.Ellipsis) }
        },
        startLinearContent = title?.let {
            { Text(text = it, style = titleStyle, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        },
    )
}

@Preview(device = WearDevices.LARGE_ROUND)
@Composable
private fun PreviewTimeText() {
    CompositionLocalProvider {
        TimeText(scalingLazyListState = rememberScalingLazyListState())
    }
}
