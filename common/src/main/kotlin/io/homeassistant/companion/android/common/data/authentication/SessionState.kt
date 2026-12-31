package io.homeassistant.companion.android.common.data.authentication

/** The state of the session of a server on this device. */
enum class SessionState {
    /** The server is not completely set up on this device: it has no URL or was never registered. */
    INCOMPLETE,

    /**
     * The session was created by another installation of the app, for instance when the data of the
     * app was restored on a new device.
     */
    FROM_ANOTHER_DEVICE,

    /** A session is stored for the server. The server can still reject it. */
    STORED,

    /**
     * The server is registered on this device but lost its session, for instance after its token
     * was deleted or expired. Logging in again gives it a new one.
     */
    LOST,
}
