package org.ear.watches.remote

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import org.ear.watches.data.model.AppPrecision
import org.ear.watches.diagnostics.Diag
import org.ear.watches.session.sync.ClockModel
import org.ear.watches.session.sync.SyncBurst
import org.ear.watches.session.sync.SyncExchange
import org.ear.watches.session.sync.SyncSample
import org.ear.watches.session.timeline.SessionEvent
import java.util.UUID
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.nanoseconds
import kotlin.time.Duration.Companion.seconds

/**
 * Watch side of the Wear OS remote. Actions get the time of the touch on the watch's own clock,
 * show at once and wait here, also across restarts, until the phone has confirmed them. They are
 * converted to the phone's clock just before they are sent.
 *
 * Not thread-safe: use it, and run [scope], on one thread.
 *
 * @param bootCount The watch's own boot count: its clock restarts with a reboot.
 */
class RemoteClient(
    private val link: Link,
    private val store: Store,
    private val scope: CoroutineScope,
    private val clock: () -> Long,
    private val wallClock: () -> Long,
    private val bootCount: Int?
) : WristTiming {

    /** The way to the phone. */
    fun interface Link {
        /** @return false if the phone cannot be reached. */
        suspend fun send(message: ByteArray): Boolean
    }

    interface Store {
        fun load(): Saved?
        fun save(saved: Saved)
    }

    /**
     * Everything that outlives the app.
     *
     * @property lastSeqBeforeReboot The local times of actions up to this one are from an earlier
     *   boot of the watch; only their phone time counts.
     */
    @Serializable
    data class Saved(
        val deviceId: String,
        val nextSeq: Long,
        val waiting: List<SessionEvent>,
        val samples: List<SyncSample>,
        val hostState: RemoteMessage.State?,
        val hostBoot: Int?,
        val bootCount: Int?,
        val lastSeqBeforeReboot: Long,
        val newWatches: List<NewWatch> = emptyList(),
        val removedWatches: List<RemovedWatch> = emptyList()
    ) {
        /** The numbers of everything the phone has not confirmed yet. */
        val waitingSeqs: List<Long>
            get() = (waiting.map { it.seq } + newWatches.map { it.seq } + removedWatches.map { it.seq }).sorted()

        /** What the phone has told, or an empty list if a watch was added before the first contact. */
        val content: RemoteWatches?
            get() = hostState?.content
                ?: RemoteWatches(emptyList(), null, AppPrecision.TENTHS).takeIf { newWatches.isNotEmpty() }

        private val hostWatches: List<RemoteWatch> get() = hostState?.content?.watches.orEmpty()

        /** The phone's watches and the new ones it does not know yet, without the removed ones. */
        val watches: List<RemoteWatch>
            get() {
                val unknown = newWatches.filter { new -> hostWatches.none { it.id == new.id } }
                return (hostWatches + unknown.map { RemoteWatch.of(it.toStopwatch()) })
                    .filter { watch -> removedWatches.none { it.id == watch.id } }
            }

        /** How many watches the phone will have, also those it does not tell about. */
        val totalWatches: Int
            get() = (hostState?.content?.totalWatches ?: 0) - hostWatches.size + watches.size
    }

    private var saved: Saved = restored()
    private var clockModel = ClockModel(saved.samples)
    private var isConnected = false

    private val _state = MutableStateFlow(projected())
    override val state: StateFlow<WristState> = _state.asStateFlow()

    private var nextSyncSeq = 0L
    private val openPings = mutableMapOf<Long, CompletableDeferred<Pong>>()
    private val syncMutex = Mutex()
    private val sendMutex = Mutex()
    private var retryJob: Job? = null
    private var openAck: CompletableDeferred<RemoteMessage.Ack>? = null

    /**
     * A state that came while actions were being confirmed. It may contain them already, so
     * showing it before the confirmation would count them twice.
     */
    private var heldState: RemoteMessage.State? = null

    private class Pong(val exchange: SyncExchange, val hostBoot: Int?)

    private fun restored(): Saved {
        val loaded = store.load() ?: return Saved(
            deviceId = UUID.randomUUID().toString(), nextSeq = 1L, waiting = emptyList(), samples = emptyList(),
            hostState = null, hostBoot = null, bootCount = bootCount, lastSeqBeforeReboot = 0L
        )
        if (loaded.bootCount == bootCount) {
            return loaded
        }
        return loaded.copy(
            waiting = loaded.waiting.filter { it.hostTimeNanos != null },
            samples = emptyList(),
            bootCount = bootCount,
            lastSeqBeforeReboot = loaded.nextSeq - 1
        )
    }

    override fun record(type: SessionEvent.Type, watchIds: List<String>, atNanos: Long) {
        if (watchIds.isEmpty()) {
            return
        }
        Diag.i(TAG) { "$type ${watchIds.joinToString()}" }
        val wallClockMillis = wallClock() - (clock() - atNanos).nanoseconds.inWholeMilliseconds
        val events = watchIds.mapIndexed { index, watchId ->
            SessionEvent(
                deviceId = saved.deviceId,
                seq = saved.nextSeq + index,
                type = type,
                watchId = watchId,
                localTimeNanos = atNanos,
                hostTimeNanos = clockModel.toHostTime(atNanos),
                final = false,
                wallClockMillis = wallClockMillis,
                station = ""
            )
        }
        update(saved.copy(nextSeq = saved.nextSeq + events.size, waiting = saved.waiting + events))
        scope.launch { sendWaiting() }
    }

    override fun addWatch(defaultNamePrefix: String): String? {
        if (!_state.value.canAddWatches) {
            return null
        }
        val content = saved.content
        val watch = NewWatch(
            deviceId = saved.deviceId,
            seq = saved.nextSeq,
            id = UUID.randomUUID().toString(),
            namePrefix = content?.namePrefix ?: defaultNamePrefix,
            position = saved.totalWatches
        )
        Diag.i(TAG) { "Add ${watch.id}" }
        update(saved.copy(nextSeq = saved.nextSeq + 1, newWatches = saved.newWatches + watch))
        scope.launch { sendWaiting() }
        return watch.id
    }

    override fun removeWatch(id: String) {
        val watch = _state.value.watch(id)?.timing ?: return
        if (!_state.value.canRemoveWatches || watch.phase != RemoteWatch.Phase.READY) {
            return
        }
        Diag.i(TAG) { "Remove $id" }
        val removed = RemovedWatch(saved.deviceId, saved.nextSeq, id, watch.hasRuns)
        update(saved.copy(nextSeq = saved.nextSeq + 1, removedWatches = saved.removedWatches + removed))
        scope.launch { sendWaiting() }
    }

    /**
     * Keeps the state and the clock fresh; runs until cancelled. For the time the app is visible.
     * The clocks are only compared again when needed: each time costs ten messages. While nothing
     * runs, that waits until the next action (see [sendWaiting]).
     */
    suspend fun keepFresh() {
        var retryAfter = FIRST_RETRY
        while (true) {
            send(RemoteMessage.StateRequest)
            if (isConnected) {
                if (clockModel.isEmpty || (_state.value.anyRunning && isSyncDue())) {
                    sync()
                }
                sendWaiting()
            }
            if (isConnected) {
                retryAfter = FIRST_RETRY
                delay(REFRESH_INTERVAL)
            } else {
                delay(retryAfter)
                retryAfter = minOf(retryAfter * 2, LAST_RETRY)
            }
        }
    }

    /**
     * Sends the waiting actions, if any and if the phone is in range; returns when confirmed. If
     * that fails it is tried again later, also while the app is not visible.
     */
    suspend fun sendWaiting() {
        trySendWaiting()
        // Starts over with short pauses: a new action must not wait for the long one of an old one.
        retryJob?.cancel()
        if (saved.waitingSeqs.isNotEmpty()) {
            retryJob = scope.launch { retrySending() }
        }
    }

    private suspend fun retrySending() {
        var retryAfter = FIRST_RETRY
        while (saved.waitingSeqs.isNotEmpty()) {
            delay(retryAfter)
            trySendWaiting()
            retryAfter = minOf(retryAfter * 2, LAST_BACKGROUND_RETRY)
        }
    }

    private suspend fun trySendWaiting() = sendMutex.withLock {
        while (saved.waitingSeqs.isNotEmpty()) {
            if (isSyncDue() && !sync()) {
                return@withLock
            }
            // After a reboot of the phone the clocks have to be compared again, then it works.
            if (!sendOnce() && !(isConnected && isSyncDue())) {
                return@withLock
            }
        }
    }

    /** @return true if the phone confirmed at least one action. */
    private suspend fun sendOnce(): Boolean {
        val seqs = saved.waitingSeqs.take(MAX_ACTIONS)
        val message = RemoteMessage.Actions(
            events = saved.waiting.filter { it.seq <= seqs.last() }.map(::converted),
            hostBoot = saved.hostBoot,
            newWatches = saved.newWatches.filter { it.seq <= seqs.last() },
            removedWatches = saved.removedWatches.filter { it.seq <= seqs.last() }
        )
        val answer = CompletableDeferred<RemoteMessage.Ack>()
        openAck = answer
        try {
            if (!send(message)) {
                return false
            }
            val ack = withTimeoutOrNull(ANSWER_TIMEOUT) { answer.await() }
            if (ack == null) {
                setConnected(false)
                return false
            }
            return ack.lastSeq >= seqs.first()
        } finally {
            openAck = null
            heldState?.let(::onState)
            heldState = null
        }
    }

    /** [event] with its phone time by the latest clock comparison. */
    private fun converted(event: SessionEvent): SessionEvent {
        if (isFromBeforeReboot(event)) {
            return event
        }
        return event.copy(
            hostTimeNanos = clockModel.toHostTime(event.localTimeNanos),
            final = clockModel.isBracketed(event.localTimeNanos)
        )
    }

    private fun isFromBeforeReboot(event: SessionEvent) = event.seq <= saved.lastSeqBeforeReboot

    // ---- Clock --------------------------------------------------------------------------------

    private fun isSyncDue(): Boolean {
        val last = clockModel.samples.lastOrNull() ?: return true
        return (clock() - last.localTimeNanos).nanoseconds > maxSyncAge()
    }

    /**
     * How long the last comparison is good enough. The drift between the clocks is known the better
     * the longer they have been compared; looking ahead by half that time adds no more error than
     * the comparisons themselves have.
     */
    private fun maxSyncAge(): Duration {
        val samples = clockModel.samples
        val end = samples.last().localTimeNanos
        val start = samples.first { end - it.localTimeNanos <= ClockModel.DRIFT_WINDOW_NANOS }.localTimeNanos
        return ((end - start).nanoseconds / 2).coerceIn(MIN_SYNC_AGE, MAX_SYNC_AGE)
    }

    /** Compares the clocks with a burst of pings. @return false if that did not work. */
    private suspend fun sync(): Boolean = syncMutex.withLock {
        val pongs = ArrayList<Pong>()
        repeat(PINGS) {
            val pong = ping()
            if (pong == null) {
                setConnected(false)
                return@withLock false
            }
            pongs += pong
        }
        val hostBoot = pongs.last().hostBoot
        val sample = SyncBurst.evaluate(pongs.filter { it.hostBoot == hostBoot }.map { it.exchange })
            ?: return@withLock false
        forgetOtherBoot(hostBoot)
        clockModel = ClockModel((saved.samples + sample).takeLast(MAX_SAMPLES))
        update(saved.copy(samples = clockModel.samples, hostBoot = hostBoot))
        true
    }

    private suspend fun ping(): Pong? {
        val seq = nextSyncSeq++
        val answer = CompletableDeferred<Pong>()
        openPings[seq] = answer
        try {
            if (!send(RemoteMessage.SyncRequest(seq, clock()))) {
                return null
            }
            return withTimeoutOrNull(ANSWER_TIMEOUT) { answer.await() }
        } finally {
            openPings -= seq
        }
    }

    /** The phone was restarted: everything on its old clock is void. */
    private fun forgetOtherBoot(hostBoot: Int?) {
        if (saved.hostBoot == hostBoot) {
            return
        }
        clockModel = ClockModel(emptyList())
        saved = saved.copy(
            samples = emptyList(),
            hostBoot = hostBoot,
            hostState = saved.hostState?.takeIf { it.hostBoot == hostBoot },
            waiting = saved.waiting.filterNot(::isFromBeforeReboot)
        )
    }

    // ---- Messages -----------------------------------------------------------------------------

    private suspend fun send(message: RemoteMessage): Boolean {
        val sent = link.send(RemoteMessage.encode(message))
        setConnected(sent)
        return sent
    }

    /** A message or the state from the phone, received at [receivedAtNanos] on this clock. */
    fun onMessage(bytes: ByteArray, receivedAtNanos: Long) {
        when (val message = RemoteMessage.decode(bytes)) {
            is RemoteMessage.SyncResponse -> openPings[message.seq]?.complete(
                Pong(SyncExchange(message.t1, message.t2, message.t3, receivedAtNanos), message.hostBoot)
            )
            is RemoteMessage.Ack -> onAck(message)
            is RemoteMessage.State -> if (openAck == null) onState(message) else hold(message)
            else -> Unit
        }
    }

    private fun onAck(ack: RemoteMessage.Ack) {
        saved = saved.copy(
            waiting = saved.waiting.filter { it.seq > ack.lastSeq },
            newWatches = saved.newWatches.filter { it.seq > ack.lastSeq },
            removedWatches = saved.removedWatches.filter { it.seq > ack.lastSeq }
        )
        val state = ack.state
        if (state == null) {
            update(saved)
        } else {
            onState(state)
        }
        openAck?.complete(ack)
    }

    private fun hold(state: RemoteMessage.State) {
        if (state.isNewerThan(heldState)) {
            heldState = state
        }
    }

    private fun onState(state: RemoteMessage.State) {
        forgetOtherBoot(state.hostBoot)
        if (state.isNewerThan(saved.hostState)) {
            saved = saved.copy(hostState = state)
        }
        update(saved)
    }

    private fun RemoteMessage.State.isNewerThan(other: RemoteMessage.State?): Boolean =
        other == null || other.hostBoot != hostBoot || createdAtNanos > other.createdAtNanos

    // ---- State --------------------------------------------------------------------------------

    private fun setConnected(connected: Boolean) {
        isConnected = connected
        _state.value = projected()
    }

    private fun update(changed: Saved) {
        saved = changed
        store.save(changed)
        _state.value = projected()
    }

    /** The phone's watches on this clock, with the waiting actions already done. */
    private fun projected(): WristState {
        val content = saved.content ?: return WristState(isConnected = isConnected)
        val offset = clockModel.offsetAt(clock())
        val waiting = saved.waiting.groupBy { it.watchId }
        return WristState(
            watches = saved.watches.map { projected(it, offset, waiting[it.id].orEmpty()) },
            nextWatchId = content.nextWatchId,
            precision = content.precision,
            isLoaded = true,
            isConnected = isConnected,
            canAddWatches = content.canAddWatches && saved.totalWatches < RemoteWatches.MAX_WATCHES,
            canRemoveWatches = content.canAddWatches,
            waitingActions = saved.waitingSeqs.size,
            lapHold = content.lapHoldSeconds.seconds
        )
    }

    private fun projected(watch: RemoteWatch, offset: Long?, waiting: List<SessionEvent>): WristWatch {
        if (offset == null && watch.isRunning) {
            return WristWatch(watch, isTimeKnown = false)
        }
        val timing = waiting.fold(watch.shiftedBy(offset ?: 0L)) { result, event ->
            localTime(event, offset)?.let { result.after(event.type, it) } ?: result
        }
        return WristWatch(timing, isTimeKnown = true)
    }

    private fun localTime(event: SessionEvent, offset: Long?): Long? {
        if (!isFromBeforeReboot(event)) {
            return event.localTimeNanos
        }
        val hostTime = event.hostTimeNanos ?: return null
        return offset?.let { hostTime - it }
    }

    companion object {
        private const val TAG = "RemoteClient"
        private const val PINGS = 10
        private const val MAX_SAMPLES = 40
        private const val MAX_ACTIONS = 100
        private val ANSWER_TIMEOUT = 4.seconds
        private val REFRESH_INTERVAL = 60.seconds
        private val FIRST_RETRY = 5.seconds
        private val LAST_RETRY = 40.seconds
        private val LAST_BACKGROUND_RETRY = 5.minutes

        /** Without a known drift this adds at most 3 ms to the error. */
        private val MIN_SYNC_AGE = 55.seconds
        private val MAX_SYNC_AGE = 5.minutes
    }
}
