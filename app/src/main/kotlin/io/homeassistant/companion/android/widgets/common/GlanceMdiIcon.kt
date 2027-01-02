package io.homeassistant.companion.android.widgets.common

import android.graphics.Color
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.glance.ImageProvider
import androidx.glance.LocalContext
import io.github.timoptr.mdiicons.Mdi
import io.github.timoptr.mdiicons.toBitmap
import io.homeassistant.companion.android.common.R as commonR
import io.homeassistant.companion.android.common.util.fromHaName

private const val DEFAULT_GLANCE_ICON_SIZE_DP = 24

/**
 * Resolves an MDI icon [name] to a Glance [ImageProvider], falling back to a default icon when unknown.
 */
@Composable
internal fun rememberMdiIconProvider(name: String, sizeDp: Int = DEFAULT_GLANCE_ICON_SIZE_DP): ImageProvider {
    val context = LocalContext.current
    return remember(name, sizeDp) {
        val bitmap = Mdi.fromHaName(name)?.toBitmap(context, sizeDp, Color.WHITE)
        bitmap?.let(::ImageProvider) ?: ImageProvider(commonR.drawable.ic_priority)
    }
}
