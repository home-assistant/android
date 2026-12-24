package io.homeassistant.companion.android.common.data.websocket.impl.entities

import kotlinx.serialization.Serializable

/**
 * Outcome of a Matter commissioning request.
 *
 * @property deviceId Device registry id of the commissioned device, or `null` if the server did not
 * return it. Older servers never do.
 */
@Serializable
data class MatterCommissionResponse(val success: Boolean, val errorCode: Int? = null, val deviceId: String? = null)
