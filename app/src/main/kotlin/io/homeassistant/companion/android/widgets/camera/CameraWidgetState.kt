package io.homeassistant.companion.android.widgets.camera

import io.homeassistant.companion.android.database.widget.WidgetTapAction

internal sealed interface CameraWidgetState

internal object LoadingCameraState : CameraWidgetState
internal object EmptyCameraState : CameraWidgetState

internal data class CameraStateWithData(
    val serverId: Int,
    val entityId: String,
    val tapAction: WidgetTapAction,
    val imageUrl: String?,
    val hasError: Boolean,
) : CameraWidgetState
