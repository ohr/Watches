package org.ear.watches.ui.viewmodel

import org.ear.watches.diagnostics.Diag
import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.ear.watches.R
import org.ear.watches.data.model.AppAutoSortOption
import org.ear.watches.data.model.AppFontSize
import org.ear.watches.data.model.AppLanguage
import org.ear.watches.data.model.AppPrecision
import org.ear.watches.data.model.AppSettings
import org.ear.watches.data.model.AppThemeMode
import org.ear.watches.data.model.PersistedStopwatchState
import org.ear.watches.data.model.SessionUiInfo
import org.ear.watches.data.model.StopwatchBackupPayload
import org.ear.watches.data.model.StopwatchItem
import org.ear.watches.data.model.StopwatchUiState
import org.ear.watches.data.repository.SettingsRepository
import org.ear.watches.data.repository.StopwatchStateStore
import org.ear.watches.data.util.SystemTimeProvider
import org.ear.watches.data.util.TimeProvider
import org.ear.watches.session.SessionTiming
import org.ear.watches.session.timeline.SessionEvent
import org.ear.watches.util.LocaleController
import org.ear.watches.util.StopwatchBackupHelper
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration

/** Tag of the user actions in the diagnostic log (watch ids only, never names). */
private const val TAG = "Watches"

/**
 * Primary ViewModel for the application, responsible for maintaining the state of all stopwatches,
 * driving the high-frequency UI tick, handling hardware button interactions (volume keys),
 * and communicating with the [SettingsRepository].
 */
class StopwatchViewModel(
    private val settingsRepository: SettingsRepository? = null,
    private val timeProvider: TimeProvider = SystemTimeProvider(),
    private val dispatcher: CoroutineDispatcher = Dispatchers.Main,
    private val stateStore: StopwatchStateStore? = null,
    private val persistDebounce: Duration = PERSIST_DEBOUNCE,
    private val localeController: LocaleController? = null
) : ViewModel() {

    private val _uiState = MutableStateFlow(StopwatchUiState())
    val uiState: StateFlow<StopwatchUiState> = _uiState.asStateFlow()

    private val _tickerFlow = MutableStateFlow(timeProvider.currentTimeNanos())
    val tickerFlow: StateFlow<Long> = _tickerFlow.asStateFlow()

    private var tickerJob: Job? = null

    /**
     * Number of started (visible) screens. The high-frequency ticker only runs while at least one
     * is visible, so a background session (kept alive by the foreground service) does not burn CPU
     * for redraws.
     *
     * A counter rather than a flag: when one activity instance replaces another, the new one is
     * started *before* the old one is stopped (e.g. the system relaunching the app after an update).
     * A boolean would end up `false` while the new screen is showing and freeze the display.
     */
    private val startedUiCount = AtomicInteger(0)

    /** Until the UI reports its lifecycle (e.g. in tests), assume it is visible. */
    @Volatile
    private var uiLifecycleTracked = false

    private val isUiVisible: Boolean
        get() = !uiLifecycleTracked || startedUiCount.get() > 0

    /** Call from each screen's `onStart`. */
    fun onUiStarted() {
        uiLifecycleTracked = true
        startedUiCount.incrementAndGet()
        _tickerFlow.value = timeProvider.currentTimeNanos()
        checkTicker()
    }

    /** Call from each screen's `onStop`. */
    fun onUiStopped() {
        startedUiCount.updateAndGet { (it - 1).coerceAtLeast(0) }
        checkTicker()
    }

    private val _isRestored = MutableStateFlow(stateStore == null)

    /** `true` once persisted stopwatches have been restored (immediately if persistence is disabled). */
    val isRestored: StateFlow<Boolean> = _isRestored.asStateFlow()

    /** Shared session, once one has been set up (see [attachSession]). */
    private var session: SessionTiming? = null

    /** The session, while this device is hosting or has joined one. */
    private val activeSession: SessionTiming?
        get() = session?.takeIf { it.watches.value?.active == true }

    /** True while in a shared session (the watches then come from the session). */
    val isInSession: Boolean get() = activeSession != null

    /**
     * Connects a shared session. While it is active, its watches replace the local ones, timing
     * actions are recorded as session events, and only the host may change the athlete list.
     * When the session ends, the watches as last shown stay as normal local watches.
     */
    fun attachSession(timing: SessionTiming) {
        session = timing
        viewModelScope.launch(dispatcher) {
            timing.watches.collect { view ->
                if (view == null) return@collect
                // Also when the session just ended: its final state stays as local watches.
                updateWatchesState { view.watches }
                val info = if (view.active) SessionUiInfo(isHost = timing.isHost) else null
                if (_uiState.value.session != info) _uiState.update { it.copy(session = info) }
                checkTicker()
            }
        }
    }

    /** In a session: records [type] for [ids] and returns true; otherwise returns false. */
    private fun recordInSession(
        type: SessionEvent.Type,
        ids: List<String>,
        nowNanos: Long,
        nowMillis: Long = timeProvider.currentTimeMillis(),
        runName: String? = null
    ): Boolean {
        val active = activeSession ?: return false
        active.record(type, ids, nowNanos, nowMillis, runName)
        return true
    }

    /**
     * In a session: applies [transform] to the athlete list if this device is the host (clients
     * may not change it) and returns true; otherwise returns false.
     */
    private fun editInSession(transform: (List<StopwatchItem>) -> List<StopwatchItem>): Boolean {
        val active = activeSession ?: return false
        if (active.isHost) active.editRoster(transform)
        return true
    }

    init {
        syncFocusState()
        observeSettings()
        stateStore?.let { store ->
            viewModelScope.launch(dispatcher) {
                restorePersistedState(store)
                _isRestored.value = true
                checkTicker()
                observeAndPersist(store) // Never completes: keeps saving changes.
            }
        }
    }

    private suspend fun restorePersistedState(store: StopwatchStateStore) {
        val restored = store.load() ?: return
        if (restored.stopwatches.isEmpty()) return
        _uiState.update { state ->
            // Keep anything the user created while the restore was in flight.
            val restoredIds = restored.stopwatches.mapTo(HashSet()) { it.id }
            val combined = restored.stopwatches + state.stopwatches.filterNot { it.id in restoredIds }
            val focusedId = restored.focusedWatchId?.takeIf { id -> combined.any { it.id == id } }
                ?: state.activeFocusedWatchId
            state.copy(
                stopwatches = combined,
                activeFocusedWatchId = focusedId,
                minimizedWatchIds = state.minimizedWatchIds + restored.minimizedWatchIds
            ).applyFocusAndSort(newFocusedId = focusedId)
        }
    }

    private fun StopwatchUiState.toPersistedState() = PersistedStopwatchState(
        focusedWatchId = activeFocusedWatchId,
        stopwatches = stopwatches,
        minimizedWatchIds = minimizedWatchIds.toList()
    )

    @OptIn(FlowPreview::class)
    private suspend fun observeAndPersist(store: StopwatchStateStore) {
        _uiState
            .map { it.toPersistedState() }
            .distinctUntilChanged()
            .debounce(persistDebounce)
            .collect { store.save(it) }
    }

    /**
     * Saves the current timing state immediately, bypassing the debounce.
     * Call when the app goes to the background, where the process may be killed at any time.
     */
    fun persistNow() {
        val store = stateStore ?: return
        if (!_isRestored.value) return
        val snapshot = _uiState.value.toPersistedState()
        viewModelScope.launch(dispatcher) { store.save(snapshot) }
    }

    private fun observeSettings() {
        if (settingsRepository != null) {
            viewModelScope.launch(dispatcher) {
                settingsRepository.settingsFlow.collect { stored ->
                    val language = localeController?.resolve(stored.language) ?: stored.language
                    _uiState.update { state ->
                        state.copy(settings = stored.copy(language = language))
                            .applyFocusAndSort()
                    }
                    if (language != stored.language) settingsRepository.setAppLanguage(language)
                }
            }
        }
    }

    private fun checkTicker() {
        val anyRunning = _uiState.value.stopwatches.any { watch -> watch.isRunning }
        if (anyRunning && isUiVisible) {
            if (tickerJob?.isActive != true) {
                tickerJob = viewModelScope.launch(Dispatchers.Default) {
                    while (coroutineContext.isActive) {
                        if (!isUiVisible || !_uiState.value.stopwatches.any { it.isRunning }) break
                        _uiState.value.settings.runningDisplayPrecision.delayRefresh()
                        _tickerFlow.value = timeProvider.currentTimeNanos()
                    }
                }
            }
        } else {
            tickerJob?.cancel()
            tickerJob = null
        }
    }

    private fun StopwatchUiState.applyFocusAndSort(
        newFocusedId: String? = activeFocusedWatchId
    ): StopwatchUiState {
        // A minimized watch never has the focus.
        val determinedFocusedId = newFocusedId?.takeUnless { isMinimized(it) }
            ?: StopwatchItem.calculateNextFocusedWatchId(visibleStopwatches, activeFocusedWatchId?.takeUnless { isMinimized(it) })

        return copy(
            stopwatches = StopwatchItem.arrangeStopwatches(stopwatches, settings.autoSortOption, minimizedWatchIds),
            activeFocusedWatchId = determinedFocusedId
        )
    }

    /**
     * Minimizes the watch (title row only, at the end of the list) or shows it again. Local to
     * this device; in shared watches it keeps being synchronized.
     */
    fun toggleMinimized(id: String) {
        Diag.i(TAG) { "Toggle minimized $id" }
        _uiState.update { state ->
            val minimized = if (state.isMinimized(id)) state.minimizedWatchIds - id else state.minimizedWatchIds + id
            val focus = state.activeFocusedWatchId.takeUnless { it == id }
            state.copy(minimizedWatchIds = minimized, activeFocusedWatchId = focus).applyFocusAndSort(newFocusedId = focus)
        }
    }

    fun addStopwatch(defaultNamePrefix: String, name: String? = null, colorHex: Long? = null) {
        Diag.i(TAG) { "Add watch" }
        if (editInSession { roster ->
                val count = roster.size
                roster + StopwatchItem(
                    name = name?.takeIf { it.isNotBlank() } ?: "$defaultNamePrefix ${count + 1}",
                    pastelColorHex = colorHex ?: StopwatchItem.DEFAULT_PASTEL_COLORS[count % StopwatchItem.DEFAULT_PASTEL_COLORS.size]
                )
            }
        ) return
        _uiState.update { state ->
            val count = state.stopwatches.size
            val defaultName = name?.takeIf { it.isNotBlank() } ?: "$defaultNamePrefix ${count + 1}"
            val color = colorHex ?: StopwatchItem.DEFAULT_PASTEL_COLORS[count % StopwatchItem.DEFAULT_PASTEL_COLORS.size]

            val newItem = StopwatchItem(
                name = defaultName,
                pastelColorHex = color
            )
            val newList = state.stopwatches + newItem
            val newFocusedId = state.activeFocusedWatchId ?: newItem.id

            state.copy(stopwatches = newList, activeFocusedWatchId = newFocusedId)
                .applyFocusAndSort(newFocusedId = newFocusedId)
        }
    }

    fun batchAddStopwatches(count: Int, namePrefix: String) {
        Diag.i(TAG) { "Batch add $count watches" }
        if (count <= 0) return
        if (editInSession { roster ->
                roster + (1..count).map { index ->
                    val totalNumber = roster.size + index
                    StopwatchItem(
                        name = "$namePrefix $totalNumber",
                        pastelColorHex = StopwatchItem.DEFAULT_PASTEL_COLORS[(totalNumber - 1) % StopwatchItem.DEFAULT_PASTEL_COLORS.size]
                    )
                }
            }
        ) return
        _uiState.update { state ->
            val existingCount = state.stopwatches.size
            val newItems = (1..count).map { index ->
                val totalNumber = existingCount + index
                val name = "$namePrefix $totalNumber"
                val color = StopwatchItem.DEFAULT_PASTEL_COLORS[(totalNumber - 1) % StopwatchItem.DEFAULT_PASTEL_COLORS.size]
                StopwatchItem(
                    name = name,
                    pastelColorHex = color
                )
            }
            val newList = state.stopwatches + newItems
            val newFocusedId = state.activeFocusedWatchId ?: newItems.first().id

            state.copy(stopwatches = newList, activeFocusedWatchId = newFocusedId)
                .applyFocusAndSort(newFocusedId = newFocusedId)
        }
    }

    fun batchAddStopwatchesWithNames(names: List<String>) {
        Diag.i(TAG) { "Batch add ${names.size} named watches" }
        if (names.isEmpty()) return
        if (editInSession { roster ->
                roster + names.mapIndexed { index, name ->
                    StopwatchItem(
                        name = name,
                        pastelColorHex = StopwatchItem.DEFAULT_PASTEL_COLORS[(roster.size + index) % StopwatchItem.DEFAULT_PASTEL_COLORS.size]
                    )
                }
            }
        ) return
        _uiState.update { state ->
            val existingCount = state.stopwatches.size
            val newItems = names.mapIndexed { index, name ->
                val totalNumber = existingCount + index
                val color = StopwatchItem.DEFAULT_PASTEL_COLORS[totalNumber % StopwatchItem.DEFAULT_PASTEL_COLORS.size]
                StopwatchItem(
                    name = name,
                    pastelColorHex = color
                )
            }
            val newList = state.stopwatches + newItems
            val newFocusedId = state.activeFocusedWatchId ?: newItems.first().id

            state.copy(stopwatches = newList, activeFocusedWatchId = newFocusedId)
                .applyFocusAndSort(newFocusedId = newFocusedId)
        }
    }

    fun deleteStopwatch(id: String) {
        Diag.i(TAG) { "Delete watch $id" }
        if (editInSession { roster -> roster.filterNot { it.id == id } }) return
        _uiState.update { state ->
            val newList = state.stopwatches.filterNot { it.id == id }
            val focusCandidate = if (state.activeFocusedWatchId == id) null else state.activeFocusedWatchId
            val remaining = state.copy(stopwatches = newList, minimizedWatchIds = state.minimizedWatchIds - id)
            val nextFocusedId = focusCandidate ?: StopwatchItem.calculateNextFocusedWatchId(remaining.visibleStopwatches)

            remaining.copy(activeFocusedWatchId = nextFocusedId)
                .applyFocusAndSort(newFocusedId = nextFocusedId)
        }
        checkTicker()
    }

    fun deleteAllStopwatches() {
        Diag.i(TAG) { "Delete all watches" }
        if (editInSession { emptyList() }) return
        _uiState.update { state ->
            state.copy(
                stopwatches = emptyList(),
                activeFocusedWatchId = null,
                minimizedWatchIds = emptySet()
            )
        }
        checkTicker()
    }

    fun updateStopwatch(id: String, newName: String, newColorHex: Long) {
        Diag.i(TAG) { "Edit watch $id" }
        val trimmedName = newName.trim()
        if (activeSession?.isHost == false) return // Clients may not rename.
        if (!editInSession { roster -> roster.map { if (it.id == id) it.copy(name = trimmedName, pastelColorHex = newColorHex) else it } }) {
            updateWatch(id) {
                it.copy(name = trimmedName, pastelColorHex = newColorHex)
            }
        }
        if (trimmedName.isNotBlank()) {
            addProposedAthleteName(trimmedName)
        }
    }

    fun startStopwatch(id: String, runName: String? = null) {
        Diag.i(TAG) { "Start $id" }
        val nowNanos = timeProvider.currentTimeNanos()
        val nowMillis = timeProvider.currentTimeMillis()
        val trimmedRunName = runName?.trim()
        if (!recordInSession(SessionEvent.Type.START, listOf(id), nowNanos, nowMillis, trimmedRunName)) {
            updateWatch(id) { it.start(nowNanos, nowMillis, trimmedRunName) }
        }
        if (!trimmedRunName.isNullOrBlank()) {
            addProposedRunName(trimmedRunName)
        }
        checkTicker()
    }

    fun updateActiveRunName(id: String, newName: String) {
        if (isInSession) return // Not shared yet: run names can only be given when starting.
        val trimmed = newName.trim()
        updateWatch(id) { it.updateActiveRunName(trimmed) }
        if (trimmed.isNotBlank()) {
            addProposedRunName(trimmed)
        }
    }

    fun updateAllActiveRunNames(newName: String) {
        if (isInSession) return
        val trimmed = newName.trim()
        updateAllWatches { it.updateActiveRunName(trimmed) }
        if (trimmed.isNotBlank()) {
            addProposedRunName(trimmed)
        }
    }

    fun updateRunName(id: String, runIndex: Int, newName: String) {
        if (isInSession) return
        val trimmed = newName.trim()
        updateWatch(id) { it.updateRunName(runIndex, trimmed) }
        if (trimmed.isNotBlank()) {
            addProposedRunName(trimmed)
        }
    }

    fun pauseStopwatch(id: String) {
        Diag.i(TAG) { "Stop $id" }
        val nowNanos = timeProvider.currentTimeNanos()
        if (!recordInSession(SessionEvent.Type.STOP, listOf(id), nowNanos)) updateWatch(id) { it.pause(nowNanos) }
        checkTicker()
    }

    fun lapStopwatch(id: String) {
        Diag.i(TAG) { "Lap $id" }
        val nowNanos = timeProvider.currentTimeNanos()
        if (!recordInSession(SessionEvent.Type.LAP, listOf(id), nowNanos)) updateWatch(id) { it.lap(nowNanos) }
    }

    fun resetStopwatch(id: String) {
        Diag.i(TAG) { "Reset $id" }
        val nowNanos = timeProvider.currentTimeNanos()
        if (!recordInSession(SessionEvent.Type.RESET, listOf(id), nowNanos)) updateWatch(id) { it.reset(nowNanos) }
        checkTicker()
    }

    fun resetStopwatchFull(id: String) {
        Diag.i(TAG) { "Full reset $id" }
        if (!recordInSession(SessionEvent.Type.RESET_FULL, listOf(id), timeProvider.currentTimeNanos())) {
            updateWatch(id) { it.resetFull() }
        }
        checkTicker()
    }

    fun startAll(runName: String? = null) {
        Diag.i(TAG) { "Start all" }
        val nowNanos = timeProvider.currentTimeNanos()
        val nowMillis = timeProvider.currentTimeMillis()
        val trimmedRunName = runName?.trim()
        val notRunning = _uiState.value.stopwatches.filterNot { it.isRunning }.map { it.id }
        if (!recordInSession(SessionEvent.Type.START, notRunning, nowNanos, nowMillis, trimmedRunName)) {
            updateAllWatches { it.start(nowNanos, nowMillis, trimmedRunName) }
        }
        if (!trimmedRunName.isNullOrBlank()) {
            addProposedRunName(trimmedRunName)
        }
        checkTicker()
    }

    fun pauseAll() {
        Diag.i(TAG) { "Stop all" }
        val nowNanos = timeProvider.currentTimeNanos()
        val running = _uiState.value.stopwatches.filter { it.isRunning }.map { it.id }
        if (!recordInSession(SessionEvent.Type.STOP, running, nowNanos)) updateAllWatches { it.pause(nowNanos) }
        checkTicker()
    }

    fun resetAll() {
        Diag.i(TAG) { "Reset all" }
        val nowNanos = timeProvider.currentTimeNanos()
        val all = _uiState.value.stopwatches.map { it.id }
        if (!recordInSession(SessionEvent.Type.RESET, all, nowNanos)) updateAllWatches { it.reset(nowNanos) }
        checkTicker()
    }

    fun resetAllFull() {
        Diag.i(TAG) { "Full reset all" }
        val all = _uiState.value.stopwatches.map { it.id }
        if (!recordInSession(SessionEvent.Type.RESET_FULL, all, timeProvider.currentTimeNanos())) {
            updateAllWatches { it.resetFull() }
        }
        checkTicker()
    }

    fun setFocusedWatch(id: String) {
        Diag.d(TAG) { "Focus $id" }
        _uiState.update {
            it.copy(activeFocusedWatchId = id)
                .applyFocusAndSort(newFocusedId = id)
        }
    }

    fun handleVolumeUp() {
        Diag.i(TAG) { "Volume up" }
        val state = _uiState.value
        // Minimized watches are timed by someone else: only visible ones decide lap vs. start.
        if (state.visibleStopwatches.none { it.isRunning }) {
            startAll()
            return
        }

        // Lap the highlighted watch if it is running, otherwise the predicted next one.
        targetWatchId(state)?.let { lapStopwatch(it) }
    }

    /**
     * The running watch that single-button controls (volume keys, notification actions) act on,
     * or `null` if nothing is running. See [StopwatchItem.resolveTargetWatchId].
     */
    fun targetWatchId(state: StopwatchUiState = _uiState.value): String? =
        StopwatchItem.resolveTargetWatchId(state.visibleStopwatches, state.activeFocusedWatchId)

    /**
     * Short press of Volume-Down: stops the target watch (see [targetWatchId]).
     *
     * Resetting is deliberately not done here (see [handleVolumeDownLongPress]) so a single
     * accidental press can never wipe the timing data.
     *
     * @return `true` if a watch was stopped, `false` if nothing was running.
     */
    fun handleVolumeDown(): Boolean {
        Diag.i(TAG) { "Volume down" }
        val watchToStop = targetWatchId() ?: return false
        pauseStopwatch(watchToStop)
        return true
    }

    /**
     * Long press of Volume-Down while nothing is running: resets all watches (history is kept).
     *
     * @return `true` if the reset was performed, `false` if a watch is still running.
     */
    fun handleVolumeDownLongPress(): Boolean {
        Diag.i(TAG) { "Volume down (long press)" }
        if (_uiState.value.stopwatches.any { it.isRunning }) return false
        resetAll()
        return true
    }

    fun toggleSound() {
        val newValue = !_uiState.value.settings.soundEnabled
        setSoundEnabled(newValue)
    }

    fun toggleHaptics() {
        val newValue = !_uiState.value.settings.hapticsEnabled
        setHapticsEnabled(newValue)
    }

    fun setSoundEnabled(enabled: Boolean) {
        _uiState.update { it.copy(settings = it.settings.copy(soundEnabled = enabled)) }
        viewModelScope.launch(dispatcher) {
            settingsRepository?.setSoundEnabled(enabled)
        }
    }

    fun setHapticsEnabled(enabled: Boolean) {
        _uiState.update { it.copy(settings = it.settings.copy(hapticsEnabled = enabled)) }
        viewModelScope.launch(dispatcher) {
            settingsRepository?.setHapticsEnabled(enabled)
        }
    }

    fun toggleHardwareKeys() {
        val newValue = !_uiState.value.settings.hardwareVolumeKeysEnabled
        _uiState.update { it.copy(settings = it.settings.copy(hardwareVolumeKeysEnabled = newValue)) }
        viewModelScope.launch(dispatcher) {
            settingsRepository?.setHardwareKeysEnabled(newValue)
        }
    }

    fun setAutoSortOption(option: AppAutoSortOption) {
        _uiState.update {
            val newSettings = it.settings.copy(autoSortOption = option)
            it.copy(settings = newSettings)
                .applyFocusAndSort()
        }
        viewModelScope.launch(dispatcher) {
            settingsRepository?.setAutoSortOption(option)
        }
    }

    fun toggleAutoSort() {
        val nextOption = when (_uiState.value.settings.autoSortOption) {
            AppAutoSortOption.NONE -> AppAutoSortOption.BY_FASTEST_LAP
            AppAutoSortOption.BY_FASTEST_LAP -> AppAutoSortOption.BY_NAME
            AppAutoSortOption.BY_NAME -> AppAutoSortOption.NONE
        }
        setAutoSortOption(nextOption)
    }

    fun reorderStopwatches(fromIndex: Int, toIndex: Int) {
        Diag.i(TAG) { "Move watch $fromIndex → $toIndex" }
        if (_uiState.value.settings.autoSortOption != AppAutoSortOption.NONE) return
        val currentStopwatches = _uiState.value.stopwatches
        if (fromIndex !in currentStopwatches.indices || toIndex !in currentStopwatches.indices) return
        if (fromIndex == toIndex) return
        // Minimized watches stay at the end and cannot be moved.
        val visibleCount = _uiState.value.visibleStopwatches.size
        if (fromIndex >= visibleCount || toIndex >= visibleCount) return

        val reorderedIds = currentStopwatches.toMutableList().apply { add(toIndex, removeAt(fromIndex)) }
            .mapIndexed { index, watch -> watch.id to index }.toMap()
        if (editInSession { roster -> roster.sortedBy { reorderedIds[it.id] ?: Int.MAX_VALUE } }) return

        _uiState.update { state ->
            if (state.settings.autoSortOption != AppAutoSortOption.NONE) return@update state
            val stopwatches = state.stopwatches
            if (fromIndex !in stopwatches.indices || toIndex !in stopwatches.indices) return@update state

            val newList = stopwatches.toMutableList().apply {
                val item = removeAt(fromIndex)
                add(toIndex, item)
            }
            state.copy(stopwatches = newList)
        }
    }

    fun toggleKeepScreenOn() {
        val newValue = !_uiState.value.settings.keepScreenOnWhileRunning
        setKeepScreenOnWhileRunning(newValue)
    }

    fun setKeepScreenOnWhileRunning(enabled: Boolean) {
        _uiState.update {
            it.copy(settings = it.settings.copy(keepScreenOnWhileRunning = enabled))
        }
        viewModelScope.launch(dispatcher) {
            settingsRepository?.setKeepScreenOnWhileRunning(enabled)
        }
    }

    fun toggleRunningNotification() {
        val enabled = !_uiState.value.settings.showRunningNotification
        _uiState.update { it.copy(settings = it.settings.copy(showRunningNotification = enabled)) }
        viewModelScope.launch(dispatcher) {
            settingsRepository?.setShowRunningNotification(enabled)
        }
    }

    fun toggleDiagnosticLog() {
        val enabled = !_uiState.value.settings.diagnosticLogEnabled
        _uiState.update { it.copy(settings = it.settings.copy(diagnosticLogEnabled = enabled)) }
        viewModelScope.launch(dispatcher) {
            settingsRepository?.setDiagnosticLogEnabled(enabled)
        }
    }

    fun toggleProminentRunningNotification() {
        val enabled = !_uiState.value.settings.prominentRunningNotification
        _uiState.update { it.copy(settings = it.settings.copy(prominentRunningNotification = enabled)) }
        viewModelScope.launch(dispatcher) {
            settingsRepository?.setProminentRunningNotification(enabled)
        }
    }

    fun setStationName(name: String) {
        val trimmed = name.trim()
        _uiState.update { it.copy(settings = it.settings.copy(stationName = trimmed)) }
        viewModelScope.launch(dispatcher) {
            settingsRepository?.setStationName(trimmed)
        }
    }

    fun toggleSharedWatches() {
        val enabled = !_uiState.value.settings.sharedWatchesEnabled
        _uiState.update { it.copy(settings = it.settings.copy(sharedWatchesEnabled = enabled)) }
        viewModelScope.launch(dispatcher) {
            settingsRepository?.setSharedWatchesEnabled(enabled)
        }
    }

    fun toggleDynamicColor() {
        val newValue = !_uiState.value.settings.useDynamicColor
        setUseDynamicColor(newValue)
    }

    fun setUseDynamicColor(enabled: Boolean) {
        _uiState.update {
            it.copy(settings = it.settings.copy(useDynamicColor = enabled))
        }
        viewModelScope.launch(dispatcher) {
            settingsRepository?.setUseDynamicColor(enabled)
        }
    }

    fun resetSettingsToDefault() {
        val defaultSettings = AppSettings()
        _uiState.update {
            it.copy(settings = defaultSettings)
                .applyFocusAndSort()
        }
        viewModelScope.launch(dispatcher) {
            settingsRepository?.resetSettingsToDefault()
        }
    }

    fun setRunningDisplayPrecision(precision: AppPrecision) {
        _uiState.update { it.copy(settings = it.settings.copy(runningDisplayPrecision = precision)) }
        viewModelScope.launch(dispatcher) {
            settingsRepository?.setRunningDisplayPrecision(precision)
        }
    }

    fun setPrecision(precision: AppPrecision) {
        _uiState.update { it.copy(settings = it.settings.copy(timePrecision = precision)) }
        viewModelScope.launch(dispatcher) {
            settingsRepository?.setTimePrecision(precision)
        }
    }

    fun setLanguage(language: AppLanguage) {
        _uiState.update { it.copy(settings = it.settings.copy(language = language)) }
        localeController?.apply(language)
        viewModelScope.launch(dispatcher) {
            settingsRepository?.setAppLanguage(language)
        }
    }

    fun setThemeMode(themeMode: AppThemeMode) {
        _uiState.update { it.copy(settings = it.settings.copy(themeMode = themeMode)) }
        viewModelScope.launch(dispatcher) {
            settingsRepository?.setThemeMode(themeMode)
        }
    }

    fun setFontSizeScale(fontSizeScale: AppFontSize) {
        _uiState.update {
            it.copy(settings = it.settings.copy(fontSizeScale = fontSizeScale))
        }
        viewModelScope.launch(dispatcher) {
            settingsRepository?.setFontSizeScale(fontSizeScale)
        }
    }

    fun addProposedAthleteName(name: String) {
        val trimmed = name.trim()
        if (trimmed.isBlank()) return
        _uiState.update {
            if (it.settings.proposedAthleteNames.contains(trimmed)) {
                it
            } else {
                it.copy(
                    settings = it.settings.copy(
                        proposedAthleteNames = it.settings.proposedAthleteNames + trimmed
                    )
                )
            }
        }
        viewModelScope.launch(dispatcher) {
            settingsRepository?.addProposedAthleteName(trimmed)
        }
    }

    fun removeProposedAthleteName(name: String) {
        _uiState.update {
            it.copy(
                settings = it.settings.copy(
                    proposedAthleteNames = it.settings.proposedAthleteNames - name
                )
            )
        }
        viewModelScope.launch(dispatcher) {
            settingsRepository?.removeProposedAthleteName(name)
        }
    }

    fun addProposedRunName(name: String) {
        val trimmed = name.trim()
        if (trimmed.isBlank()) return
        _uiState.update {
            if (it.settings.proposedRunNames.contains(trimmed)) {
                it
            } else {
                it.copy(
                    settings = it.settings.copy(
                        proposedRunNames = it.settings.proposedRunNames + trimmed
                    )
                )
            }
        }
        viewModelScope.launch(dispatcher) {
            settingsRepository?.addProposedRunName(trimmed)
        }
    }

    fun removeProposedRunName(name: String) {
        _uiState.update {
            it.copy(
                settings = it.settings.copy(
                    proposedRunNames = it.settings.proposedRunNames - name
                )
            )
        }
        viewModelScope.launch(dispatcher) {
            settingsRepository?.removeProposedRunName(name)
        }
    }

    /**
     * Re-reads the applied language, e.g. after the user changed it in the Android 13+ system
     * settings (which recreates the activity but keeps this app-scoped ViewModel).
     */
    fun refreshLanguage() {
        val controller = localeController ?: return
        val current = controller.current()
        if (current == _uiState.value.settings.language) return
        _uiState.update { it.copy(settings = it.settings.copy(language = current)) }
        viewModelScope.launch(dispatcher) {
            settingsRepository?.setAppLanguage(current)
        }
    }

    fun dismissHelpDialog() {
        _uiState.update { it.copy(showHelpDialog = false) }
    }

    fun openAboutDialog() {
        _uiState.update { it.copy(showAboutDialog = true) }
    }

    fun dismissAboutDialog() {
        _uiState.update { it.copy(showAboutDialog = false) }
    }

    private fun syncFocusState() {
        _uiState.update { it.applyFocusAndSort() }
    }

    fun setPendingImport(payload: StopwatchBackupPayload) {
        _uiState.update { it.copy(pendingImportPayload = payload) }
    }

    fun dismissPendingImport() {
        _uiState.update { it.copy(pendingImportPayload = null) }
    }

    fun confirmImportReplace() {
        Diag.i(TAG) { "Import (replace)" }
        if (isInSession) return dismissPendingImport() // The session defines the watches.
        val payload = _uiState.value.pendingImportPayload ?: return
        val importedWatches = payload.stopwatches.map { watch ->
            watch.copy(
                id = UUID.randomUUID().toString(),
                isRunning = false
            )
        }
        val newFocusedId = StopwatchItem.calculateNextFocusedWatchId(importedWatches)
        _uiState.update { state ->
            state.copy(
                stopwatches = importedWatches,
                activeFocusedWatchId = newFocusedId,
                pendingImportPayload = null,
                minimizedWatchIds = emptySet()
            ).applyFocusAndSort(newFocusedId = newFocusedId)
        }
        checkTicker()
    }

    fun confirmImportAppend() {
        Diag.i(TAG) { "Import (append)" }
        if (isInSession) return dismissPendingImport()
        val payload = _uiState.value.pendingImportPayload ?: return
        if (payload.stopwatches.isEmpty()) {
            dismissPendingImport()
            return
        }
        val remapped = payload.stopwatches.map { watch ->
            watch.copy(
                id = UUID.randomUUID().toString(),
                isRunning = false
            )
        }
        _uiState.update { state ->
            val combined = state.stopwatches + remapped
            val newFocusedId = state.activeFocusedWatchId ?: StopwatchItem.calculateNextFocusedWatchId(combined)
            state.copy(
                stopwatches = combined,
                activeFocusedWatchId = newFocusedId,
                pendingImportPayload = null
            ).applyFocusAndSort(newFocusedId = newFocusedId)
        }
        checkTicker()
    }

    fun loadBackupFromUri(
        context: Context,
        uri: Uri,
        onSuccess: (count: Int) -> Unit = {},
        onError: (String) -> Unit = {}
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            // Decide between "replace silently" and "ask" only after persisted watches are back.
            // (Not the restore coroutine itself: it keeps running to persist later changes.)
            _isRestored.first { it }
            if (isInSession) {
                // The session defines the watches; importing would silently do nothing.
                withContext(dispatcher) { onError(context.getString(R.string.import_blocked_in_session)) }
                return@launch
            }
            val result = StopwatchBackupHelper.parseBackupFromUri(context, uri)
            result.onSuccess { payload ->
                withContext(dispatcher) {
                    if (payload.stopwatches.isEmpty()) {
                        onError(context.getString(R.string.import_empty_toast))
                    } else if (_uiState.value.stopwatches.isEmpty()) {
                        setPendingImport(payload)
                        confirmImportReplace()
                        onSuccess(payload.stopwatches.size)
                    } else {
                        setPendingImport(payload)
                    }
                }
            }.onFailure { error ->
                withContext(dispatcher) {
                    onError(error.localizedMessage ?: context.getString(R.string.import_error_invalid_file))
                }
            }
        }
    }

    private inline fun updateWatch(
        id: String,
        crossinline transform: (StopwatchItem) -> StopwatchItem
    ) {
        updateWatchesState { list ->
            list.map { item -> if (item.id == id) transform(item) else item }
        }
    }

    private inline fun updateAllWatches(
        crossinline transform: (StopwatchItem) -> StopwatchItem
    ) {
        updateWatchesState { list ->
            list.map { item -> transform(item) }
        }
    }

    private inline fun updateWatchesState(
        crossinline transformList: (List<StopwatchItem>) -> List<StopwatchItem>
    ) {
        _uiState.update { state ->
            val updated = state.copy(stopwatches = transformList(state.stopwatches))
            val visible = updated.visibleStopwatches
            val currentFocus = state.activeFocusedWatchId?.takeIf { id -> visible.any { it.id == id } }
            updated.copy(
                stopwatches = StopwatchItem.arrangeStopwatches(updated.stopwatches, state.settings.autoSortOption, state.minimizedWatchIds),
                activeFocusedWatchId = StopwatchItem.calculateNextFocusedWatchId(visible, currentFocus)
            )
        }
    }

    companion object {
        val PERSIST_DEBOUNCE = 300.milliseconds
    }
}
