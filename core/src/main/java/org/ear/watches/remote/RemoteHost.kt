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
    interface Target {
        /** Does [type] for [watchId] as of [atNanos] on the phone's clock, never in the future. */
        suspend fun apply(type: SessionEvent.Type, watchId: String, atNanos: Long)

        suspend fun add(watch: NewWatch)

        suspend fun remove(watch: RemovedWatch)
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
        val steps = steps(message)
        val deviceId = steps.firstOrNull()?.deviceId ?: return null
        var lastSeq = handled.lastSeq(deviceId)
        for (step in steps) {
            if (step.deviceId != deviceId || (lastSeq != null && step.seq <= lastSeq)) {
                continue
            }
            // Not converted to the phone's clock yet: it and all later ones have to come again.
            if (step is Step.Timing && step.event.hostTimeNanos == null) {
                break
            }
            perform(step, isSameBoot = message.hostBoot == bootCount())
            handled.save(deviceId, step.seq)
            lastSeq = step.seq
        }
        lastSeq?.let { RemoteMessage.Ack(it) }
    }

    private sealed interface Step {
        val deviceId: String
        val seq: Long

        class Timing(val event: SessionEvent) : Step {
            override val deviceId get() = event.deviceId
            override val seq get() = event.seq
        }

        class Adding(val watch: NewWatch) : Step {
            override val deviceId get() = watch.deviceId
            override val seq get() = watch.seq
        }

        class Removing(val watch: RemovedWatch) : Step {
            override val deviceId get() = watch.deviceId
            override val seq get() = watch.seq
        }
    }

    /** Everything plausible in [message], in the order it was done. */
    private fun steps(message: RemoteMessage.Actions): List<Step> {
        val timing = message.events.filter(SessionLimits::isPlausible).map { Step.Timing(it) }
        val adding = message.newWatches.filter(SessionLimits::isPlausible).map { Step.Adding(it) }
        val removing = message.removedWatches.filter(SessionLimits::isPlausible).map { Step.Removing(it) }
        return (timing + adding + removing).sortedBy { it.seq }
    }

    private suspend fun perform(step: Step, isSameBoot: Boolean) {
        when (step) {
            is Step.Adding -> target.add(step.watch)
            is Step.Removing -> target.remove(step.watch)
            is Step.Timing -> {
                val hostTime = step.event.hostTimeNanos
                if (isSameBoot && hostTime != null) {
                    target.apply(step.event.type, step.event.watchId, minOf(hostTime, clock()))
                } else {
                    Diag.i(TAG) { "Remote ${step.event.type} from before a reboot dropped" }
                }
            }
        }
    }

    private companion object {
        const val TAG = "RemoteHost"
    }
}
