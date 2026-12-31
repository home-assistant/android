package io.homeassistant.companion.android.common.data.authentication

/** The state of the session of a server on this device. */
enum class SessionState {
    /** The server cannot be used: it was never set up completely or comes from another device. */
    ANONYMOUS,

    /** The server has a session. */
    CONNECTED,

    /**
     * The server is registered on this device but lost its session, for instance after its token
     * was deleted or expired. Logging in again gives it a new one.
     */
    REVOKED,
}
