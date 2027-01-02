package io.homeassistant.companion.android.util.compose

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import io.github.timoptr.mdiicons.MdiIcon
import io.github.timoptr.mdiicons.rememberImageVector
import io.homeassistant.companion.android.common.compose.theme.HABorderWidth
import io.homeassistant.companion.android.common.compose.theme.HADimens
import io.homeassistant.companion.android.common.compose.theme.HARadius
import io.homeassistant.companion.android.common.compose.theme.HATextStyle
import io.homeassistant.companion.android.common.compose.theme.LocalHAColorScheme

private val ChipIconSize = 18.dp

/**
 * A Material 3-style Assist Chip with a transparent background
 */
@Composable
fun TransparentChip(text: String, modifier: Modifier = Modifier, icon: MdiIcon? = null, onClick: () -> Unit) {
    val colorScheme = LocalHAColorScheme.current
    Surface(
        onClick = onClick,
        modifier = modifier,
        shape = RoundedCornerShape(HARadius.M),
        color = Color.Transparent,
        border = BorderStroke(width = HABorderWidth.S, color = colorScheme.colorBorderNeutralQuiet),
    ) {
        Row(
            modifier = Modifier
                .heightIn(min = HADimens.SPACE8)
                .padding(start = if (icon != null) HADimens.SPACE2 else HADimens.SPACE4, end = HADimens.SPACE4),
            horizontalArrangement = Arrangement.spacedBy(HADimens.SPACE2),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (icon != null) {
                Icon(
                    imageVector = icon.rememberImageVector(),
                    contentDescription = null,
                    tint = colorScheme.colorOnPrimaryNormal,
                    modifier = Modifier.size(ChipIconSize),
                )
            }
            Text(text = text, style = HATextStyle.BodyMedium.copy(color = colorScheme.colorTextPrimary))
        }
    }
}
