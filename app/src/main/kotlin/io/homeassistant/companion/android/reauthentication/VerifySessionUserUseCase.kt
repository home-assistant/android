package io.homeassistant.companion.android.reauthentication

import io.homeassistant.companion.android.common.data.authentication.SessionUserRepository
import javax.inject.Inject
import kotlin.coroutines.cancellation.CancellationException
import okhttp3.HttpUrl
import timber.log.Timber

/** Outcome of [VerifySessionUserUseCase]. */
sealed interface SessionUserVerification {
    /** The session belongs to the expected user. */
    data object Verified : SessionUserVerification

    /** The session belongs to someone else. */
    data object DifferentUser : SessionUserVerification

    /** The server did not tell who the session belongs to. */
    data object Unknown : SessionUserVerification
}

/** Checks who a session belongs to before it is stored on a server. */
class VerifySessionUserUseCase @Inject constructor(private val sessionUserRepository: SessionUserRepository) {
    /**
     * @param url The URL of the server that issued the session
     * @param accessToken The access token of the session to verify
     * @param expectedUserId The ID of the only user the session can belong to
     */
    suspend operator fun invoke(url: HttpUrl, accessToken: String, expectedUserId: String): SessionUserVerification {
        val userId = try {
            sessionUserRepository.getUserId(url, accessToken)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.e(e, "Unable to get the user of the session")
            null
        }
        return when (userId) {
            expectedUserId -> SessionUserVerification.Verified
            null -> SessionUserVerification.Unknown
            else -> SessionUserVerification.DifferentUser
        }
    }
}
