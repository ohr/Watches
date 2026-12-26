package org.ear.watches.session

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.consumeEach
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import org.ear.watches.diagnostics.Diag
import org.ear.watches.data.model.StopwatchItem
import org.ear.watches.session.persistence.SessionSnapshot
import org.ear.watches.session.persistence.SessionStore
import org.ear.watches.session.protocol.SessionMessage
import org.ear.watches.session.sync.ClockModel
import org.ear.watches.session.timeline.SessionEvent
import org.ear.watches.session.timeline.SessionTimeline
import org.ear.watches.session.sync.SyncSample
import org.ear.watches.session.transport.HostEndpoint
import org.ear.watches.session.transport.HostedSession
import org.ear.watches.session.transport.PeerLink
import org.ear.watches.session.transport.SessionTransport
import org.ear.watches.session.transport.TransportKind
import java.io.IOException
import java.security.SecureRandom
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * Entry point for shared sessions: hosts a session, or joins one and keeps its clock in sync.
 *
 * A client keeps trying to (re)connect for as long as it is in the session: losing the
 * connection during a race is normal. Sync samples are kept across reconnects, because a sample
 * taken after the race improves the conversion of times recorded before it.
 *
 * Timing data lives in a [SessionTimeline]: every device records its own actions as events, the
 * host relays them to everyone, and each device rebuilds the watches from all events
 * ([watches]). A client converts its events to the host's clock with its sync samples and sends
 * them again whenever that conversion improves.
 *
 * The session is saved ([store]) shortly after every change and continues after the app was
 * closed or killed ([restore]). After a reboot a client continues (its earlier events keep their
 * last master time); a host cannot, because its clock is the session's reference.
 *
 * Nothing here runs until [host], [join] or [restore] is called.
 *
 * @param rosterProvider The watches the host starts the session with (its current watches).
 * @param store Where the session is saved between app starts (none: not saved).
 * @param bootCount Current boot count, to tell whether saved local times are still valid.
 */
class SharedSessionController(
    transportFactory: () -> SessionTransport,
    private val deviceInfo: suspend () -> DeviceInfo,
    private val clock: () -> Long,
    private val scope: CoroutineScope,
    private val config: Config = Config(),
    private val rosterProvider: () -> List<StopwatchItem> = { emptyList() },
    /** Keeps the network in low-latency mode while in a session (Wi-Fi power saving adds ms). */
    private val latencyLock: LatencyLock = LatencyLock.None,
    private val store: SessionStore? = null,
    private val bootCount: () -> Int? = { null }
) : SessionTiming {
    /** Held while hosting or joined; released on [leave]. */
    interface LatencyLock {
        fun acquire()
        fun release()

        object None : LatencyLock {
            override fun acquire() = Unit
            override fun release() = Unit
        }
    }

    data class Config(
        val syncInterval: Duration = 20.seconds,
        val reconnectDelay: Duration = 3.seconds,
        /**
         * After a refusal, wait this long before trying again. A refusal cannot be verified (it
         * comes before the host proved the code), so it must not end the session for good.
         */
        val rejectedRetryDelay: Duration = 60.seconds,
        val discoveryTimeout: Duration = 10.seconds,
        /** How long the host waits for the clients' last events when ending the session. */
        val endFlushTimeout: Duration = 3.seconds,
        /** How long an ended session still answers returning clients with "ended". */
        val endedAnswerTime: Duration = 15.minutes,
        /** Changes are saved together, this long after the first one. */
        val saveDelay: Duration = 500.milliseconds,
        /** Connected via Nearby, a client looks this often whether the host is on Wi-Fi now. */
        val betterRouteInterval: Duration = 30.seconds
    )

    sealed interface State {
        data object Idle : State

        /** [endpoint] is null while the host waits for a network (session continued after a restart). */
        data class Hosting(
            val sessionId: String,
            val endpoint: HostEndpoint?,
            val clients: List<SessionHost.ConnectedClient>
        ) : State

        data class Client(
            val sessionId: String,
            val connection: Connection,
            val samples: List<SyncSample>,
            val syncing: Boolean,
            /** Successful connections so far (more than 1 = it reconnected). */
            val connections: Int = 0,
            /** Sync bursts that got too few answers to produce a sample. */
            val failedSyncs: Int = 0
        ) : State {
            val clockModel: ClockModel by lazy { ClockModel(samples) }
        }
    }

    sealed interface Connection {
        data object Searching : Connection
        data object Connecting : Connection
        /** [via]: the network in use (Wi-Fi or Nearby). */
        data class Connected(val host: DeviceInfo, val remoteDescription: String, val via: TransportKind) : Connection
        /** Out of range or host gone; retrying. [reason] is for diagnostics. */
        data class Disconnected(val reason: String) : Connection
        /** Host refused (wrong session or code, incompatible version); retrying only slowly. */
        data class Rejected(val reason: String) : Connection
    }

    private val _state = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = _state.asStateFlow()

    /** Last error from starting a host or a join, for the UI. Cleared by the next attempt. */
    private val _lastError = MutableStateFlow<String?>(null)
    val lastError: StateFlow<String?> = _lastError.asStateFlow()

    /** Event counts for diagnostics. */
    data class TimelineStats(val events: Int = 0, val ownEvents: Int = 0, val ownProvisional: Int = 0)

    private val _watches = MutableStateFlow<SessionWatches?>(null)
    override val watches: StateFlow<SessionWatches?> = _watches.asStateFlow()

    /**
     * Name of the host that ended the session this device had joined, for a one-time notice;
     * cleared by [consumeEndedNotice].
     */
    private val _endedByHost = MutableStateFlow<String?>(null)
    val endedByHost: StateFlow<String?> = _endedByHost.asStateFlow()

    fun consumeEndedNotice() {
        _endedByHost.value = null
    }

    /** Ended sessions still answering returning clients (see [Config.endedAnswerTime]). */
    private val endedSessions = mutableListOf<CoroutineScope>()

    private val _stats = MutableStateFlow(TimelineStats())
    val stats: StateFlow<TimelineStats> = _stats.asStateFlow()

    override val isHost: Boolean get() = hosting

    /** Guards [timeline] and the fields below; never held across suspension. */
    private val timelineLock = Any()
    private var timeline: SessionTimeline? = null
    private var hosting = false
    private var self: DeviceInfo? = null
    @Volatile private var activeHost: SessionHost? = null
    @Volatile private var activeClient: SyncClient? = null

    private val lifecycle = Mutex()
    private val transport by lazy(transportFactory)

    /** Client: where the host was reached last; saved, tried first when reconnecting. */
    @Volatile private var lastEndpoint: HostEndpoint? = null

    private val saveRequests = Channel<Unit>(Channel.CONFLATED)
    private val saveMutex = Mutex()

    /**
     * Everything of the current session (host or client loop, delayed syncs) runs in this child
     * of [scope]; stopping the session cancels it as a whole.
     */
    @Volatile private var sessionScope: CoroutineScope? = null

    @Volatile private var hosted: HostedSession? = null
    private val syncTrigger = Channel<Unit>(Channel.CONFLATED)

    init {
        // Diagnostic log: every change of role, connection or connected clients, and errors.
        scope.launch {
            _state.map { if (Diag.isEnabled) describe(it) else "" }
                .distinctUntilChanged()
                .collect { if (it.isNotEmpty()) Diag.i(TAG) { "State: $it" } }
        }
        scope.launch {
            _lastError.drop(1).collect { error -> if (error != null) Diag.i(TAG) { "Error: $error" } }
        }
        if (store != null) {
            // Saves at most every saveDelay: requests arriving meanwhile are conflated into one.
            scope.launch {
                saveRequests.consumeEach {
                    delay(config.saveDelay)
                    saveNow()
                }
            }
        }
    }

    /** A fresh child scope of [scope] for a new session. */
    private fun newSessionScope(): CoroutineScope =
        CoroutineScope(scope.coroutineContext + SupervisorJob(scope.coroutineContext[Job]))
            .also { sessionScope = it }

    /**
     * Starts hosting a new session; others join with its code. [stationName] (e.g. "Start")
     * is shown with every time taken here; blank = the device name.
     */
    suspend fun host(stationName: String? = null): Boolean = lifecycle.withLock {
        Diag.i(TAG) { "Host as \"${stationName.orEmpty()}\"" }
        stopLocked()
        _lastError.value = null
        val sessionId = newSessionId()
        val self = self(stationName)
        val hosted = try {
            transport.startHosting(sessionId)
        } catch (e: IOException) {
            _lastError.value = e.message ?: e.toString()
            return false
        } catch (e: SecurityException) {
            _lastError.value = e.message ?: e.toString()
            return false
        }
        val timeline = SessionTimeline(self.deviceId)
        timeline.editRoster { rosterProvider() }
        startHostLocked(sessionId, self, timeline, hosted)
        true
    }

    /**
     * Runs the host side of [sessionId]. Without [hostedNow] (continuing after a restart) hosting
     * is started in the background and retried until it works, e.g. once Wi-Fi is back; timing
     * on this device goes on meanwhile.
     */
    private fun startHostLocked(
        sessionId: String,
        self: DeviceInfo,
        timeline: SessionTimeline,
        hostedNow: HostedSession?
    ) {
        synchronized(timelineLock) {
            this.timeline = timeline
            this.self = self
            hosting = true
        }
        hosted = hostedNow
        _state.value = State.Hosting(sessionId, hostedNow?.endpoint, emptyList())
        latencyLock.acquire()
        refreshProjection()
        requestSave()
        // The host and its per-client coroutines live in this scope, so stopping cancels them all.
        newSessionScope().launch {
            val hosted = hostedNow ?: startHostingWithRetry(sessionId)
            val host = SessionHost(
                sessionId, self, clock, this,
                snapshot = {
                    synchronized(timelineLock) {
                        SessionMessage.rosterMessages(timeline.rosterVersion, timeline.roster) +
                            eventMessages(timeline.allEvents)
                    }
                },
                onClientEvents = { events ->
                    val changed = synchronized(timelineLock) { timeline.merge(events) }
                    if (changed.isNotEmpty()) {
                        refreshProjection()
                        requestSave()
                    }
                    changed
                }
            )
            activeHost = host
            launch {
                // E.g. Wi-Fi added after starting on Nearby only.
                hosted.endpoints.collect { endpoint -> updateHosting(sessionId) { copy(endpoint = endpoint) } }
            }
            launch {
                host.clients.collect { connected ->
                    updateHosting(sessionId) { copy(clients = connected) }
                }
            }
            host.serve(hosted)
        }
    }

    private suspend fun startHostingWithRetry(sessionId: String): HostedSession {
        while (true) {
            try {
                val started = transport.startHosting(sessionId)
                hosted = started
                _lastError.value = null
                updateHosting(sessionId) { copy(endpoint = started.endpoint) }
                return started
            } catch (e: IOException) {
                _lastError.value = e.message ?: e.toString()
            } catch (e: SecurityException) {
                _lastError.value = e.message ?: e.toString()
            }
            delay(config.reconnectDelay)
        }
    }

    /**
     * Joins [sessionId] (the code shown on the host). If [endpoint] is known (e.g. saved from an
     * earlier connection) it is tried first; otherwise, and whenever it fails, the host is looked
     * up again. [stationName] as for [host].
     */
    suspend fun join(
        sessionId: String,
        endpoint: HostEndpoint? = null,
        stationName: String? = null
    ) = lifecycle.withLock {
        Diag.i(TAG) { "Join $sessionId as \"${stationName.orEmpty()}\" via ${endpoint ?: "discovery"}" }
        stopLocked()
        _lastError.value = null
        val self = self(stationName)
        // The device's own watches are replaced by the session's (they arrive with the roster).
        startClientLocked(sessionId, self, SessionTimeline(self.deviceId), emptyList(), endpoint)
    }

    /** This device, named after its station if one is given. */
    private suspend fun self(stationName: String?): DeviceInfo {
        val device = deviceInfo()
        val station = stationName?.trim().orEmpty()
        return if (station.isEmpty()) device else device.copy(deviceName = station)
    }

    private fun startClientLocked(
        sessionId: String,
        self: DeviceInfo,
        timeline: SessionTimeline,
        samples: List<SyncSample>,
        endpoint: HostEndpoint?
    ) {
        synchronized(timelineLock) {
            this.timeline = timeline
            this.self = self
            hosting = false
        }
        lastEndpoint = endpoint
        _state.value = State.Client(sessionId, Connection.Searching, samples, syncing = false)
        latencyLock.acquire()
        refreshProjection()
        requestSave()
        newSessionScope().launch { clientLoop(self, sessionId, endpoint) }
    }

    /**
     * Continues the session saved before the app was closed or killed, if any. A host whose
     * device rebooted cannot continue (its clock was the reference): the saved session is
     * dropped, the watches stay as local watches, and the code is answered as ended for
     * [Config.endedAnswerTime], so its clients stop searching and leave too.
     * @return true if a session was continued.
     */
    suspend fun restore(): Boolean = lifecycle.withLock {
        if (_state.value != State.Idle) return false
        val snapshot = store?.load() ?: return false
        val now = bootCount()
        val sameBoot = snapshot.bootCount == null || now == null || snapshot.bootCount == now
        Diag.i(TAG) {
            "Restore ${if (snapshot.isHost) "host" else "client"} session ${snapshot.sessionId}, " +
                "same boot: $sameBoot, events: ${snapshot.timeline.events.size}"
        }
        if (snapshot.isHost) {
            if (!sameBoot) {
                store.clear()
                answerAsEnded(snapshot.sessionId, snapshot.self)
                return false
            }
            startHostLocked(
                snapshot.sessionId, snapshot.self,
                SessionTimeline.restore(snapshot.self.deviceId, snapshot.timeline, ownLocalTimesValid = true),
                hostedNow = null
            )
        } else {
            val timeline = SessionTimeline.restore(
                snapshot.self.deviceId, snapshot.timeline, ownLocalTimesValid = sameBoot
            )
            startClientLocked(
                snapshot.sessionId, snapshot.self, timeline,
                samples = if (sameBoot) snapshot.samples else emptyList(),
                endpoint = snapshot.endpoint
            )
        }
        true
    }

    /** Saves the session now (e.g. when the app goes to the background), or deletes it if none. */
    suspend fun saveNow() {
        val store = store ?: return
        saveMutex.withLock {
            val snapshot = buildSnapshot()
            if (snapshot == null) store.clear() else store.save(snapshot)
        }
    }

    private fun requestSave() {
        saveRequests.trySend(Unit)
    }

    private fun buildSnapshot(): SessionSnapshot? {
        val state = _state.value
        val sessionId = when (state) {
            is State.Hosting -> state.sessionId
            is State.Client -> state.sessionId
            State.Idle -> return null
        }
        return synchronized(timelineLock) {
            val timeline = timeline ?: return null
            val self = self ?: return null
            SessionSnapshot(
                bootCount = bootCount(),
                isHost = hosting,
                sessionId = sessionId,
                self = self,
                endpoint = if (hosting) null else lastEndpoint,
                timeline = timeline.snapshot(),
                samples = (state as? State.Client)?.samples.orEmpty()
            )
        }
    }

    /**
     * Leaves the session, or ends it on the host: the clients are told, their last events are
     * collected, and the ended code is still answered for [Config.endedAnswerTime] so clients
     * that were out of range learn about it when they come back. Sync samples and events are
     * discarded; the watches as last shown stay on the device as normal local watches.
     */
    suspend fun leave() = lifecycle.withLock {
        Diag.i(TAG) { if (hosting) "End hosted session" else "Leave session" }
        if (hosting) endHostedSessionLocked(keepAnswering = true) else stopLocked()
        saveNow() // nothing to save anymore: deletes the saved session
    }

    /**
     * Like [leave], but nothing keeps running afterward (no answering of an ended code):
     * used when shared watches are switched off.
     */
    suspend fun shutdown() = lifecycle.withLock {
        Diag.i(TAG) { "Shut down (shared watches switched off)" }
        if (hosting) endHostedSessionLocked(keepAnswering = false) else stopLocked()
        saveNow()
        synchronized(endedSessions) {
            endedSessions.forEach { it.cancel() }
            endedSessions.clear()
        }
    }

    private suspend fun endHostedSessionLocked(keepAnswering: Boolean) {
        val host = activeHost
        host?.end(config.endFlushTimeout)
        val hostedSession = hosted
        val endedScope = sessionScope
        if (keepAnswering && host != null && hostedSession != null && endedScope != null) {
            // Keep the server and its announcement running in "ended" mode for a while.
            sessionScope = null
            hosted = null
            synchronized(endedSessions) { endedSessions += endedScope }
            endedScope.launch {
                delay(config.endedAnswerTime)
                hostedSession.close()
                synchronized(endedSessions) { endedSessions -= endedScope }
                endedScope.cancel()
            }
        }
        stopLocked()
    }

    /**
     * Offers [sessionId] once more, only to tell returning clients that it has ended (for
     * [Config.endedAnswerTime]); hosting is retried meanwhile, e.g. until Wi-Fi is back.
     */
    private fun answerAsEnded(sessionId: String, self: DeviceInfo) {
        Diag.i(TAG) { "Host rebooted: answering $sessionId as ended" }
        val endedScope = CoroutineScope(scope.coroutineContext + SupervisorJob(scope.coroutineContext[Job]))
        synchronized(endedSessions) { endedSessions += endedScope }
        endedScope.launch {
            withTimeoutOrNull(config.endedAnswerTime) {
                val hostedSession = retryUntilHosted { transport.startHosting(sessionId) }
                hostedSession.use { hostedSession ->
                    val host = SessionHost(sessionId, self, clock, this)
                    host.end(Duration.ZERO) // no clients yet: only switches to "ended" mode
                    host.serve(hostedSession).join()
                }
            }
            synchronized(endedSessions) { endedSessions -= endedScope }
            endedScope.cancel()
        }
    }

    /** Calls [start] until it succeeds, waiting [Config.reconnectDelay] after each failure. */
    private suspend fun retryUntilHosted(start: suspend () -> HostedSession): HostedSession {
        while (true) {
            try {
                return start()
            } catch (_: IOException) {
            } catch (_: SecurityException) {
            }
            delay(config.reconnectDelay)
        }
    }

    /** The current state in a few lines, for a diagnostic report. */
    fun diagnosticSummary(): String = buildString {
        val state = _state.value
        append(describe(state))
        if (state is State.Client) {
            val last = state.samples.lastOrNull()
            append("\nsync samples: ${state.samples.size}, failed bursts: ${state.failedSyncs}")
            if (last != null) {
                append(", last rtt ${last.rttNanos / 1_000} µs, offset ${last.offsetNanos / 1_000} µs")
            }
        }
        val stats = _stats.value
        append("\nevents: ${stats.events}, own: ${stats.ownEvents}, own provisional: ${stats.ownProvisional}")
        _lastError.value?.let { append("\nlast error: $it") }
    }

    /** Runs a sync burst as soon as possible (no-op when not connected as a client). */
    fun syncNow() {
        syncTrigger.trySend(Unit)
    }

    /** Runs a sync burst [delay] from now, e.g. shortly after a lap was taken. */
    fun syncSoon(delay: Duration = 1.5.seconds) {
        if (_state.value !is State.Client) return
        // In the session's scope: canceled with the session, never fires in the next one.
        val session = sessionScope ?: return
        session.launch {
            delay(delay)
            syncTrigger.trySend(Unit)
        }
    }

    private fun stopLocked() {
        if (_state.value != State.Idle) {
            latencyLock.release()
        }
        sessionScope?.cancel()
        sessionScope = null
        hosted?.close()
        hosted = null
        syncTrigger.tryReceive() // Drop a pending sync request (conflated: at most one).
        synchronized(timelineLock) {
            timeline = null
            hosting = false
            self = null
        }
        activeHost = null
        activeClient = null
        _state.value = State.Idle
        // The final state together with "inactive" (see SessionWatches).
        _watches.value = _watches.value?.copy(active = false)
        _stats.value = TimelineStats()
    }

    /**
     * A client's way to the host across reconnects: where it was reached last, which transports
     * failed, and whether a better route was found.
     */
    private class ClientRoute(val self: DeviceInfo, val sessionId: String, var endpoint: HostEndpoint?) {
        /** Kinds whose connection failed last time: tried only after the others. */
        val failedKinds: MutableSet<TransportKind> = mutableSetOf()

        /** Cleared once a trial of a better route failed: then the device stays where it is. */
        @Volatile var mayMoveToBetterRoute = true

        /** Set when a better route to the host works (e.g. Wi-Fi while on Nearby). */
        @Volatile var betterRoute: HostEndpoint? = null

        fun takeBetterRoute(): HostEndpoint? = betterRoute.also { betterRoute = null }
    }

    /** Finds the host, stays connected, and reconnects whenever the connection is lost. */
    private suspend fun clientLoop(self: DeviceInfo, sessionId: String, initialEndpoint: HostEndpoint?) {
        val route = ClientRoute(self, sessionId, initialEndpoint)
        while (currentCoroutineContext().isActive) {
            val target = findHost(route)
            if (target == null) {
                delay(config.reconnectDelay)
                continue
            }
            if (!connectAndServe(target, route)) {
                return
            }
            val better = route.takeBetterRoute()
            if (better != null) {
                // Moving to the better route: reconnect at once.
                route.endpoint = better
            } else {
                delay(config.reconnectDelay)
            }
        }
    }

    /** The endpoint to connect to: the known one, else looked up. Null if none was found. */
    private suspend fun findHost(route: ClientRoute): HostEndpoint? {
        setConnection(Connection.Searching)
        route.endpoint?.let { return it }
        val found = try {
            transport.discover(route.sessionId, config.discoveryTimeout, lastResort = route.failedKinds)
        } catch (e: IOException) {
            // E.g. NSD refused to start discovery: retry like "not found".
            setConnection(disconnected(e))
            return null
        } catch (e: SecurityException) {
            // Local-network permission missing or revoked.
            setConnection(disconnected(e))
            return null
        }
        if (found == null) {
            setConnection(Connection.Disconnected("Session not found"))
        }
        return found
    }

    /**
     * Connects to [target] and serves the connection until it ends.
     * @return false if the session cannot be continued (ended by the host).
     */
    private suspend fun connectAndServe(target: HostEndpoint, route: ClientRoute): Boolean {
        setConnection(Connection.Connecting)
        try {
            val link = transport.connect(target)
            rememberEndpoint(target, route)
            coroutineScope { serveConnection(link, target, route) }
            if (route.betterRoute == null) {
                setConnection(Connection.Disconnected("Connection lost"))
            }
        } catch (e: SessionRejectedException) {
            // Maybe a fake host, or another session under the same tag: look it up again later.
            setConnection(Connection.Rejected(e.message ?: "Rejected"))
            route.endpoint = null
            delay(config.rejectedRetryDelay)
        } catch (e: SessionEndedException) {
            // Came back after the host had ended the session.
            endedByHost(e.hostName, client = null)
            return false
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            // Unreachable host: maybe a new address, so look it up again next time, trying the
            // other transport first (this one may find the host but not reach it). Also when
            // closing the link for a better route interrupted a sync.
            route.endpoint = null
            route.failedKinds += target.kind
            setConnection(disconnected(e))
        } catch (e: SecurityException) {
            setConnection(disconnected(e))
        }
        return true
    }

    /** Remembers where the host was reached (saved, tried first next time). */
    private fun rememberEndpoint(target: HostEndpoint, route: ClientRoute) {
        route.endpoint = target
        if (lastEndpoint != target) {
            lastEndpoint = target
            requestSave()
        }
    }

    /** One connection: handshake, catch up, then sync regularly until the link closes. */
    private suspend fun CoroutineScope.serveConnection(link: PeerLink, target: HostEndpoint, route: ClientRoute) {
        val client = SyncClient(link, route.self, route.sessionId, clock, this, ::onHostMessage)
        try {
            val welcome = client.handshake()
            onConnected(welcome, link, target, route, client)
            catchUp(client)
            val lookForBetter = launch { lookForBetterRoute(link, target, route) }
            syncWhileOpen(link, client)
            lookForBetter.cancel()
        } finally {
            activeClient = null
            client.close()
        }
    }

    private fun onConnected(
        welcome: SessionMessage.Welcome,
        link: PeerLink,
        target: HostEndpoint,
        route: ClientRoute,
        client: SyncClient
    ) {
        route.failedKinds -= target.kind
        val host = DeviceInfo(welcome.hostDeviceId, welcome.hostDeviceName)
        val connected = Connection.Connected(host, link.remoteDescription, target.kind)
        updateClient { copy(connection = connected, connections = connections + 1) }
        activeClient = client
    }

    /**
     * Sync first, so events recorded while disconnected get their master time, then hand the
     * host everything this device recorded (it ignores duplicates).
     */
    private suspend fun catchUp(client: SyncClient) {
        runBurst(client)
        sendToHost(synchronized(timelineLock) { timeline?.ownEvents.orEmpty() })
    }

    /** Syncs every [Config.syncInterval] or on request ([syncNow]) until [link] closes. */
    private suspend fun syncWhileOpen(link: PeerLink, client: SyncClient) {
        while (link.isOpen) {
            withTimeoutOrNull(config.syncInterval) {
                select {
                    syncTrigger.onReceive { }
                    client.closed.onJoin { }
                }
            }
            if (link.isOpen) {
                runBurst(client)
            }
        }
    }

    /**
     * Looks every [Config.betterRouteInterval] for a better route than [current]. Make before
     * break: [link] is closed (so the client reconnects there) only once a trial connection via
     * the better route worked; a failed trial ends the search for this session.
     */
    private suspend fun lookForBetterRoute(link: PeerLink, current: HostEndpoint, route: ClientRoute) {
        while (route.mayMoveToBetterRoute) {
            delay(config.betterRouteInterval)
            val candidate = findBetterRoute(route.sessionId, current) ?: continue
            if (routeWorks(candidate, route.self, route.sessionId)) {
                Diag.i(TAG) { "Moving to a better route: $candidate (was $current)" }
                route.betterRoute = candidate
                link.close()
                return
            }
            Diag.i(TAG) { "Trial via $candidate failed: staying on ${current.kind}" }
            route.mayMoveToBetterRoute = false
        }
    }

    private fun disconnected(error: Exception) = Connection.Disconnected(error.message ?: error.toString())

    /**
     * Whether the host can really be reached via [endpoint]: a trial connection with handshake
     * and one sync burst, closed again afterward.
     */
    private suspend fun routeWorks(endpoint: HostEndpoint, self: DeviceInfo, sessionId: String): Boolean {
        val trial = try {
            transport.connect(endpoint)
        } catch (_: IOException) {
            return false
        } catch (_: SecurityException) {
            return false
        }
        return try {
            coroutineScope {
                // Roster and events the host sends to a new client are ignored here.
                val client = SyncClient(trial, self, sessionId, clock, this) { }
                try {
                    client.handshake()
                    client.burst().answers > 0
                } finally {
                    client.close()
                }
            }
        } catch (_: IOException) {
            false
        } finally {
            trial.close()
        }
    }

    /** A better route to the host than [current], or null; lookup failures count as none. */
    private suspend fun findBetterRoute(sessionId: String, current: HostEndpoint): HostEndpoint? =
        try {
            transport.findBetter(sessionId, current)
        } catch (_: IOException) {
            null
        } catch (_: SecurityException) {
            null
        }

    private suspend fun runBurst(client: SyncClient) {
        updateClient { copy(syncing = true) }
        try {
            val (sample, answers) = client.burst()
            Diag.d(TAG) {
                if (sample == null) "Sync burst: $answers answers, no sample"
                else "Sync burst: $answers answers, rtt ${sample.rttNanos / 1_000} µs, offset ${sample.offsetNanos / 1_000} µs"
            }
            updateClient {
                if (sample != null) copy(samples = samples + sample) else copy(failedSyncs = failedSyncs + 1)
            }
            if (sample != null) {
                onSamplesChanged()
            }
            // Not a single answer: the connection is dead, although it looks open. Ending it here
            // leads to looking up the host again (it may have a new address).
            if (answers == 0) throw IOException("No answer from host")
        } finally {
            updateClient { copy(syncing = false) }
        }
    }

    // ---- Timing data ------------------------------------------------------------------------

    override fun record(
        type: SessionEvent.Type,
        watchIds: List<String>,
        localTimeNanos: Long,
        wallClockMillis: Long,
        runName: String?
    ) {
        if (watchIds.isEmpty()) return
        Diag.d(TAG) { "Record $type for ${watchIds.joinToString()}" }
        val model = (_state.value as? State.Client)?.clockModel
        val [recorded, isHostNow] = synchronized(timelineLock) {
            val timeline = timeline ?: return
            val station = self?.deviceName ?: ""
            // On the host its own clock is the master clock: final at once. A client converts
            // with its clock model as far as it can; the time becomes final after a later sync.
            val hostTime = if (hosting) localTimeNanos else model?.toHostTime(localTimeNanos)
            val events = watchIds.map { watchId ->
                timeline.recordOwn(
                    type = type,
                    watchId = watchId,
                    localTimeNanos = localTimeNanos,
                    hostTimeNanos = hostTime,
                    final = hosting,
                    wallClockMillis = wallClockMillis,
                    station = station,
                    runName = runName
                )
            }
            events to hosting
        }
        refreshProjection()
        requestSave()
        if (isHostNow) {
            eventMessages(recorded).forEach { activeHost?.broadcast(it) }
        } else {
            sendToHost(recorded)
            // A sample shortly after the event makes its master time final.
            syncSoon()
        }
    }

    override fun editRoster(transform: (List<StopwatchItem>) -> List<StopwatchItem>) {
        val messages = synchronized(timelineLock) {
            val timeline = timeline?.takeIf { hosting } ?: return
            timeline.editRoster(transform)
            SessionMessage.rosterMessages(timeline.rosterVersion, timeline.roster)
        }
        refreshProjection()
        requestSave()
        messages.forEach { activeHost?.broadcast(it) }
    }

    private fun onHostMessage(message: SessionMessage) {
        Diag.d(TAG) {
            when (message) {
                is SessionMessage.Roster -> "Roster v${message.version} part ${message.part + 1}/${message.parts}: ${message.watches.size} watches"
                is SessionMessage.Events -> "Events from host: ${message.events.size}"
                else -> "From host: ${message::class.simpleName}"
            }
        }
        if (message is SessionMessage.Ended) {
            endedByHost(message.hostName, activeClient)
            return
        }
        val changed = synchronized(timelineLock) {
            val timeline = timeline ?: return
            when (message) {
                is SessionMessage.Roster ->
                    timeline.applyRosterPart(message.version, message.part, message.parts, message.watches)
                is SessionMessage.Events -> timeline.merge(message.events).isNotEmpty()
                else -> false
            }
        }
        if (changed) {
            refreshProjection()
            requestSave()
        }
    }

    /**
     * Client: the host ended the session. Hands over this device's events (in order before Bye,
     * so the host has them all), then leaves; the notice is shown once by the UI.
     */
    private fun endedByHost(hostName: String, client: SyncClient?) {
        Diag.i(TAG) { "Session ended by the host" }
        val own = synchronized(timelineLock) { timeline?.ownEvents.orEmpty() }
        // Outside the session scope: leave() cancels that scope.
        scope.launch {
            if (client != null) {
                try {
                    eventMessages(own).forEach { client.send(it) }
                    client.send(SessionMessage.Bye)
                } catch (_: IOException) {
                    // The host stops waiting after a timeout anyway.
                }
            }
            _endedByHost.value = hostName
            leave()
        }
    }

    /** Client: a new sync sample improves the master time of this device's events. */
    private fun onSamplesChanged() {
        val model = (_state.value as? State.Client)?.clockModel ?: return
        val changed = synchronized(timelineLock) { timeline?.refreshOwnHostTimes(model).orEmpty() }
        refreshProjection()
        requestSave() // the new sample, too
        sendToHost(changed)
    }

    private fun sendToHost(events: List<SessionEvent>) {
        if (events.isEmpty()) return
        val client = activeClient ?: return // sent after the next (re)connect
        scope.launch {
            try {
                eventMessages(events).forEach { client.send(it) }
            } catch (_: IOException) {
                // Link broke: everything is sent again after reconnecting.
            }
        }
    }

    /** Rebuilds [watches] from the timeline. */
    private fun refreshProjection() {
        val clientState = _state.value as? State.Client
        val result = synchronized(timelineLock) {
            val timeline = timeline ?: return
            val projected = if (hosting) {
                timeline.project(hostToLocalOffset = 0L) { it.localTimeNanos }
            } else {
                val model = clientState?.clockModel
                val offset = model?.offsetAt(clock())
                timeline.project(offset) { event -> model?.toHostTime(event.localTimeNanos) }
            }
            projected to TimelineStats(timeline.allEvents.size, timeline.ownEvents.size, timeline.ownProvisionalCount)
        }
        _watches.value = SessionWatches(result.first, active = true)
        _stats.value = result.second
    }

    private fun setConnection(connection: Connection) = updateClient { copy(connection = connection) }

    /** Changes the state if this device is a client; otherwise leaves it as it is. */
    private inline fun updateClient(crossinline change: State.Client.() -> State.Client) {
        _state.update { current -> if (current is State.Client) current.change() else current }
    }

    /**
     * Changes the state if this device is hosting [sessionId]. An ended session keeps running for
     * a while (answering "ended") and must not touch the state of a newer one.
     */
    private inline fun updateHosting(sessionId: String, crossinline change: State.Hosting.() -> State.Hosting) {
        _state.update { current ->
            if (current is State.Hosting && current.sessionId == sessionId) current.change() else current
        }
    }

    private fun eventMessages(events: List<SessionEvent>): List<SessionMessage.Events> =
        SessionMessage.eventMessages(events)

    companion object {
        /** No 0/O, 1/I/L: the ID may be read out or typed. */
        private const val ID_ALPHABET = "ABCDEFGHJKMNPQRSTUVWXYZ23456789"
        private val random = SecureRandom()

        private const val TAG = "Session"

        /** One line for the diagnostic log (no sync samples: they change with every burst). */
        private fun describe(state: State): String = when (state) {
            State.Idle -> "idle"
            is State.Hosting -> "hosting ${state.sessionId} at ${state.endpoint ?: "(no network)"}, " +
                "clients: ${state.clients.joinToString { "${it.device.deviceName} (${it.remoteDescription})" }}"
            is State.Client -> "client of ${state.sessionId}: ${state.connection}, connections: ${state.connections}"
        }

        fun newSessionId(length: Int = 6): String =
            String(CharArray(length) { ID_ALPHABET[random.nextInt(ID_ALPHABET.length)] })
    }
}
