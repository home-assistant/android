package io.homeassistant.companion.android.common.data.websocket.impl.entities

import kotlinx.serialization.Serializable

/**
 * A frontend panel (dashboard, settings, custom panel, ...) from the `get_panels` websocket command.
 *
 * @property urlPath First path segment under which the frontend serves the panel
 * @property componentName Frontend component rendering the panel, `lovelace` for a dashboard
 * @property title Title of a dashboard, a frontend translation key (for example `energy`) for a built-in panel,
 * or `null` for a panel that is not meant to be listed
 */
@Serializable
data class PanelResponse(val urlPath: String, val componentName: String? = null, val title: String? = null)
