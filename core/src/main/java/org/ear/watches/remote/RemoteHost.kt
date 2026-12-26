package org.ear.watches.remote

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.ear.watches.diagnostics.Diag
import org.ear.watches.session.protocol.SessionLimits
import org.ear.watches.session.timeline.SessionEvent

/**
 * Phone side of the Wear OS remote: answers clock sync and applies the remote's actions, each
 * exactly once and in order, however often they are sent.
 *
 * @param bootCount The phone's boot count (see [RemoteMessage]).
 */
class RemoteHost(
    private val target: Target,
    private val handled: HandledActions,
    private val clock: () -> Long,
    private val bootCount: () -> Int?
) {
    /** Where the actions go. */
    fun interface Target {
        /** Does [type] for [watchId] as of [atNanos] on the phone's clock, never in the future. */
        suspend fun apply(type: SessionEvent.Type, watchId: String, atNanos: Long)
    }

    /** The last handled action per remote; must survive an app restart. */
    interface HandledActions {
        suspend fun lastSeq(deviceId: String): Long?
        suspend fun save(deviceId: String, seq: Long)
    }

    /** Actions one after the other, also when messages arrive in parallel. */
    private val actionMutex = Mutex()

    /** Not suspending: every delay would count as transfer time. */
    fun answer(request: RemoteMessage.SyncRequest, receivedAtNanos: Long) =
        RemoteMessage.SyncResponse(request.seq, request.t1, receivedAtNanos, clock(), bootCount())

    /** Applies the new ones of [message]; null if there is nothing to confirm. */
    suspend fun handle(message: RemoteMessage.Actions): RemoteMessage.Ack? = actionMutex.withLock {
        val events = message.events.filter(SessionLimits::isPlausible).sortedBy { it.seq }
        val deviceId = events.firstOrNull()?.deviceId ?: return null
        var lastSeq = handled.lastSeq(deviceId)
        for (event in events) {
            if (event.deviceId != deviceId || (lastSeq != null && event.seq <= lastSeq)) {
                continue
            }
            // Not converted to the phone's clock yet: it and all later ones have to come again.
            val hostTime = event.hostTimeNanos ?: break
            if (message.hostBoot == bootCount()) {
                target.apply(event.type, event.watchId, minOf(hostTime, clock()))
            } else {
                Diag.i(TAG) { "Remote ${event.type} from before a reboot dropped" }
            }
            handled.save(deviceId, event.seq)
            lastSeq = event.seq
        }
        lastSeq?.let { RemoteMessage.Ack(it) }
    }

    private companion object {
        const val TAG = "RemoteHost"
    }
}
