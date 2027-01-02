package io.homeassistant.companion.android.nfc.navigation

import kotlinx.serialization.Serializable

/** Identifies a route as being usable as start destination of the NFC setup. */
internal sealed interface NfcSetupStartDestinationRoute

/** Entry point of the NFC setup, offering to read or write a tag. */
@Serializable
internal data object NfcWelcomeRoute : NfcSetupStartDestinationRoute

/** Waits for a tag to read. */
@Serializable
internal data object NfcReadRoute

/**
 * Waits for a tag to write [identifier] on.
 *
 * @property isIdentifierEditable whether the user can still change [identifier]
 */
@Serializable
internal data class NfcWriteRoute(val identifier: String, val isIdentifierEditable: Boolean)

/**
 * Write screen when the setup is opened only to write [identifier].
 *
 * The setup closes once the tag is written and returns the result to its caller.
 */
@Serializable
internal data class NfcWriteForCallerRoute(val identifier: String) : NfcSetupStartDestinationRoute

/** Details of the tag holding [identifier]. */
@Serializable
internal data class NfcEditRoute(val identifier: String)
