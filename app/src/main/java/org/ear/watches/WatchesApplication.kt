package org.ear.watches

import android.Manifest
import android.app.Application
import android.content.pm.PackageManager
import android.os.PowerManager
import androidx.core.app.NotificationManagerCompat
import java.util.TimeZone
import android.os.Build
import android.os.SystemClock
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.ear.watches.data.repository.SettingsRepository
import org.ear.watches.diagnostics.Diag
import org.ear.watches.diagnostics.DiagnosticInfo
import org.ear.watches.diagnostics.Diagnostics
import org.ear.watches.data.repository.StopwatchStateRepository
import org.ear.watches.remote.WatchRemote
import org.ear.watches.service.StopwatchService
import org.ear.watches.session.DeviceInfo
import org.ear.watches.session.SharedSessionController
import org.ear.watches.session.persistence.FileSessionStore
import org.ear.watches.session.transport.AutoSessionTransport
import org.ear.watches.session.transport.NearbySessionTransport
import org.ear.watches.session.transport.NsdSessionDiscovery
import org.ear.watches.session.transport.SessionPermissions
import org.ear.watches.session.transport.WifiLanMonitor
import org.ear.watches.session.transport.WifiLatencyLock
import org.ear.watches.session.transport.WifiSessionTransport
import org.ear.watches.ui.viewmodel.StopwatchViewModel
import org.ear.watches.util.AppCompatLocaleController
import org.ear.watches.util.FeedbackManager

/**
 * Application container. Owns the single, process-wide [StopwatchViewModel] so that the UI and
 * [StopwatchService] (notification actions) operate on the same timing state, even after the
 * activity has been destroyed while watches keep running.
 */
class WatchesApplication : Application(), ViewModelStoreOwner {

    override val viewModelStore: ViewModelStore = ViewModelStore()

    val stopwatchViewModel: StopwatchViewModel by lazy {
        ViewModelProvider(
            this,
            viewModelFactory {
                initializer {
                    StopwatchViewModel(
                        settingsRepository = SettingsRepository(this@WatchesApplication),
                        stateStore = StopwatchStateRepository(this@WatchesApplication),
                        localeController = AppCompatLocaleController()
                    )
                }
            }
        )[StopwatchViewModel::class.java]
    }

    /**
     * Sound and vibration feedback. One instance for the whole process: Android only grants a few
     * low-latency ("fast") audio tracks system-wide, and an instance per activity would hold a
     * second set while an activity is being recreated, pushing the sounds onto the slow path.
     */
    val feedbackManager: FeedbackManager by lazy { FeedbackManager(this) }

    /** Diagnostic log, crash files and reports (test phase). */
    val diagnostics: Diagnostics by lazy { Diagnostics(this) }

    /** Process-wide scope for shared sessions (they outlive activities, like the view model). */
    private val sessionScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val sharedSessionLazy = lazy {
        val viewModel = stopwatchViewModel
        SharedSessionController(
            transportFactory = {
                val wifi = WifiSessionTransport(
                    WifiLanMonitor(this), NsdSessionDiscovery(this), sessionScope, SystemClock::elapsedRealtimeNanos
                )
                AutoSessionTransport(wifi, nearbyTransport)
            },
            deviceInfo = { DeviceInfo(SettingsRepository(this).deviceId(), Build.MODEL) },
            clock = SystemClock::elapsedRealtimeNanos,
            scope = sessionScope,
            latencyLock = WifiLatencyLock(this),
            rosterProvider = { viewModel.uiState.value.stopwatches },
            store = FileSessionStore(this),
            bootCount = { StopwatchStateRepository.readBootCount(this) }
        ).also(viewModel::attachSession)
    }

    /** Nearby Connections, or null without Google Play Services (then shared watches need Wi-Fi). */
    private val nearbyTransport: NearbySessionTransport? by lazy {
        NearbySessionTransport(this, SystemClock::elapsedRealtimeNanos).takeIf { it.playServicesAvailable }
    }

    /** The paired watch as a remote control; does nothing until a watch has sent a first message. */
    val watchRemote: WatchRemote by lazy {
        val sharedWatches = object : WatchRemote.SharedWatches {
            override suspend fun awaitRestored() = sharedSessionRestored.await()

            override suspend fun saveNow() {
                if (stopwatchViewModel.isInSession) {
                    sharedSession.saveNow()
                }
            }
        }
        WatchRemote(this, stopwatchViewModel, sessionScope, sharedWatches)
    }

    private val sharedSessionRestored = CompletableDeferred<Unit>()

    /**
     * Android may refuse the running notification while the app is in the background, e.g. when the
     * remote started a stopwatch. Call when a screen shows: then it is allowed.
     */
    fun ensureRunningNotification() {
        if (stopwatchViewModel.uiState.value.wantsRunningNotification) {
            StopwatchService.start(this)
        }
    }

    /** Runtime permissions shared watches ask for when hosting ([joining] = false) or joining. */
    fun sharedWatchesPermissions(joining: Boolean): List<String> =
        SessionPermissions.wifi() + if (nearbyTransport != null) SessionPermissions.nearby(discovering = joining) else emptyList()

    /**
     * Shared multi-device sessions. Uses no network until this device hosts or joins.
     */
    val sharedSession: SharedSessionController by sharedSessionLazy

    /** Saves a running shared session at once (the app is going to the background). */
    fun saveSharedSessionNow() {
        if (sharedSessionLazy.isInitialized()) {
            sessionScope.launch { sharedSession.saveNow() }
        }
    }

    /** Text for a diagnostic report: device, settings, watch counts, shared session state. */
    fun diagnosticInfo(): String = DiagnosticInfo.describe(
        DiagnosticInfo.Device(
            appVersion = appVersion(),
            manufacturer = Build.MANUFACTURER,
            model = Build.MODEL,
            androidRelease = Build.VERSION.RELEASE,
            sdkInt = Build.VERSION.SDK_INT,
            environment = environment()
        ),
        stopwatchViewModel.uiState.value,
        session = if (sharedSessionLazy.isInitialized()) sharedSession.diagnosticSummary() else null
    )

    /** Environment facts that often explain a problem, for the report. */
    private fun environment(): List<String> {
        val metrics = resources.displayMetrics
        val config = resources.configuration
        val power = getSystemService(PowerManager::class.java)
        val permissions = (sharedWatchesPermissions(joining = true) + notificationPermission()).distinct()
            .joinToString { permission ->
                val granted = checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
                "${permission.substringAfterLast('.')}=${if (granted) "yes" else "no"}"
            }
        return listOf(
            "Locale: ${config.locales.toLanguageTags()}, time zone: ${TimeZone.getDefault().id}",
            "Screen: ${config.screenWidthDp}×${config.screenHeightDp} dp, density ${metrics.densityDpi} dpi, " +
                "font scale ${config.fontScale}",
            "Play Services (Nearby): ${if (nearbyTransport != null) "yes" else "no"}",
            "Notifications allowed: ${NotificationManagerCompat.from(this).areNotificationsEnabled()}",
            "Power save: ${power.isPowerSaveMode}, battery optimization ignored: " +
                "${power.isIgnoringBatteryOptimizations(packageName)}",
            "Permissions: $permissions"
        )
    }

    private fun notificationPermission(): List<String> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) listOf(Manifest.permission.POST_NOTIFICATIONS) else emptyList()

    private fun appVersion(): String = try {
        val info = packageManager.getPackageInfo(packageName, 0)
        "${info.versionName} (${info.longVersionCode})"
    } catch (_: Exception) {
        "?"
    }

    override fun onCreate() {
        super.onCreate()
        // First, so crashes during start-up are recorded as well.
        diagnostics.install()
        val viewModel = stopwatchViewModel
        // The diagnostic log follows its setting; while on, setting changes are logged too
        // (only those in the summary: names and the station are left out).
        viewModel.viewModelScope.launch {
            var loggedSettings: String? = null
            viewModel.uiState
                .map { it.settings }
                .distinctUntilChanged()
                .collect { settings ->
                    val wasOn = diagnostics.log.enabled
                    diagnostics.log.enabled = settings.diagnosticLogEnabled
                    if (settings.diagnosticLogEnabled && !wasOn) {
                        loggedSettings = null
                        Diag.i(TAG) {
                            "Diagnostic log active: ${appVersion()}, ${Build.MANUFACTURER} ${Build.MODEL}, " +
                                "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})"
                        }
                    }
                    val summary = DiagnosticInfo.settingsLines(settings).joinToString("; ")
                    if (summary != loggedSettings) {
                        loggedSettings = summary
                        Diag.i(TAG) { "Settings: $summary" }
                    }
                }
        }
        // How did the app end last time? Once the settings are loaded, so it lands in the log.
        sessionScope.launch(Dispatchers.IO) {
            viewModel.isRestored.first { it }
            Diag.i(TAG) { "App started, ${viewModel.uiState.value.stopwatches.size} watches" }
            diagnostics.checkPreviousExits()
        }
        // Run the foreground service whenever at least one watch is running (unless disabled).
        // The service stops itself when this no longer holds.
        viewModel.viewModelScope.launch {
            viewModel.uiState
                .map { state -> state.wantsRunningNotification }
                .distinctUntilChanged()
                .filter { shouldRun -> shouldRun }
                .collect { StopwatchService.start(this@WatchesApplication) }
        }
        // Continue a shared session saved before the app was closed. Only after the saved watches
        // are back: restoring them must not overwrite the session's newer state.
        sessionScope.launch {
            viewModel.isRestored.first { it }
            try {
                sharedSession.restore()
            } finally {
                sharedSessionRestored.complete(Unit)
            }
        }
        watchRemote.startIfUsedBefore()
    }

    private companion object {
        const val TAG = "App"
    }
}
