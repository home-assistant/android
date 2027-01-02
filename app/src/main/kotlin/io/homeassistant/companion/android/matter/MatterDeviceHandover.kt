package io.homeassistant.companion.android.matter

import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull

/** Time the frontend gets to load and take over the device, short enough to still add it natively afterwards. */
private val HANDOVER_TIMEOUT = 30.seconds

/**
 * A Matter device another app shared with this app.
 *
 * @property code manual pairing code of the device
 * @property name name of the device, or `null` when there is no meaningful one
 * @property windowExpiration when the device stops accepting the [code]
 * @property roomName name of the room the device is in, or `null` when unknown
 * @property vendorId Matter vendor ID of the device, or `null` when unknown
 * @property productId product ID the vendor gave the device, or `null` when unknown
 */
data class MatterSharedDevice(
    val code: String,
    val name: String?,
    val windowExpiration: TimeMark,
    val roomName: String? = null,
    val vendorId: Int? = null,
    val productId: Int? = null,
)

/**
 * Hands a [MatterSharedDevice] from the screen receiving it to the frontend, which is loaded by another activity.
 */
@Singleton
class MatterDeviceHandover @Inject constructor() {

    /** A device waiting for the frontend of [serverId]. The frontend's reply must be reported with [answer]. */
    class Offer internal constructor(internal val serverId: Int, val device: MatterSharedDevice) {
        internal val accepted = CompletableDeferred<Boolean>()

        /** Reports whether the frontend took over the device. */
        fun answer(accepted: Boolean) {
            this.accepted.complete(accepted)
        }
    }

    private val pendingOffer = AtomicReference<Offer?>(null)

    /**
     * Offers [device] to the frontend of the server with [serverId] and waits for its answer.
     *
     * @return `true` if the frontend took over, `false` if it refused or did not answer in time
     */
    suspend fun offer(serverId: Int, device: MatterSharedDevice): Boolean {
        val offer = Offer(serverId = serverId, device = device)
        pendingOffer.set(offer)
        val accepted: Boolean?
        try {
            accepted = withTimeoutOrNull(HANDOVER_TIMEOUT) { offer.accepted.await() }
        } finally {
            pendingOffer.compareAndSet(offer, null)
        }
        return accepted == true
    }

    /** Takes the device waiting for the frontend of the server with [serverId], each device is returned once. */
    fun take(serverId: Int): Offer? {
        val offer = pendingOffer.get()?.takeIf { it.serverId == serverId } ?: return null
        return offer.takeIf { pendingOffer.compareAndSet(it, null) }
    }
}
