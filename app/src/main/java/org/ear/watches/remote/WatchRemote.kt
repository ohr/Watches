package org.ear.watches.remote

import android.content.Context
import android.os.SystemClock
import androidx.core.content.edit
import com.google.android.gms.wearable.PutDataRequest
import com.google.android.gms.wearable.Wearable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.ear.watches.R
import org.ear.watches.data.repository.StopwatchStateRepository
import org.ear.watches.diagnostics.Diag
import org.ear.watches.session.timeline.SessionEvent
import org.ear.watches.ui.viewmodel.StopwatchViewModel
import org.ear.watches.util.withAppLanguage
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The paired Wear OS watch as a remote control, over the Wear Data Layer. Until a watch has sent
 * its first message nothing runs here and Google Play Services is not contacted, so phones without
 * a watch do not notice it.
 */
class WatchRemote(
    private val context: Context,
    private val viewModel: StopwatchViewModel,
    private val scope: CoroutineScope,
    private val sharedWatches: SharedWatches
) {
    interface SharedWatches {
        /** Returns when a shared session from before the app was closed runs again, if there was one. */
        suspend fun awaitRestored()

        /** Returns when the running session, if any, is stored. */
        suspend fun saveNow()
    }


    private val preferences = context.getSharedPreferences("watch_remote", Context.MODE_PRIVATE)
    private val started = AtomicBoolean(false)

    private val host = RemoteHost(
        target = object : RemoteHost.Target {
            override suspend fun apply(type: SessionEvent.Type, watchId: String, atNanos: Long) =
                withContext(Dispatchers.Main) { viewModel.applyRemoteAction(type, watchId, atNanos) }

            override suspend fun add(watch: NewWatch) =
                withContext(Dispatchers.Main) { viewModel.addRemoteWatch(watch) }

            override suspend fun remove(watch: RemovedWatch) =
                withContext(Dispatchers.Main) { viewModel.removeRemoteWatch(watch) }

            override suspend fun save() {
                withContext(Dispatchers.Main) { viewModel.saveNow() }
                sharedWatches.saveNow()
            }
        },
        handled = object : RemoteHost.HandledActions {
            override suspend fun lastSeq(deviceId: String): Long? =
                if (preferences.contains(seqKey(deviceId))) preferences.getLong(seqKey(deviceId), 0L) else null

            override suspend fun save(deviceId: String, seq: Long) = withContext(Dispatchers.IO) {
                preferences.edit(commit = true) { putLong(seqKey(deviceId), seq) }
            }
        },
        clock = SystemClock::elapsedRealtimeNanos,
        bootCount = ::bootCount
    )

    private fun seqKey(deviceId: String) = "last_seq_$deviceId"

    private fun bootCount(): Int? = StopwatchStateRepository.readBootCount(context)

    /** A watch was used with this phone before: keep it up to date from the start. */
    fun startIfUsedBefore() {
        if (preferences.getBoolean(KEY_USED, false)) {
            start()
        }
    }

    private fun start() {
        if (!started.compareAndSet(false, true)) {
            return
        }
        preferences.edit { putBoolean(KEY_USED, true) }
        scope.launch {
            awaitRestored()
            viewModel.uiState
                .map { it.toRemoteWatches(namePrefix()) }
                .distinctUntilChanged()
                .collect(::publish)
        }
    }

    /**
     * Handles one message of the watch; [reply] sends the answer. Returns when it is done, so the
     * calling service keeps the process alive until then.
     */
    suspend fun onMessage(bytes: ByteArray, receivedAtNanos: Long, reply: (ByteArray) -> Unit) {
        val answer = when (val message = RemoteMessage.decode(bytes)) {
            is RemoteMessage.SyncRequest -> host.answer(message, receivedAtNanos)
            is RemoteMessage.Actions -> {
                awaitRestored()
                host.handle(message)?.copy(state = currentState())
            }
            is RemoteMessage.StateRequest -> {
                awaitRestored()
                currentState()
            }
            else -> null
        }
        if (answer != null) {
            reply(RemoteMessage.encode(answer))
        }
        start()
    }

    /** An action on the watches must not be overwritten by the saved ones, or by a shared session's. */
    private suspend fun awaitRestored() {
        viewModel.isRestored.first { it }
        sharedWatches.awaitRestored()
    }

    /** On the main thread after everything queued there: shared watches update the UI state from it. */
    private suspend fun currentState(): RemoteMessage.State =
        withContext(Dispatchers.Main) { state(viewModel.uiState.value.toRemoteWatches(namePrefix())) }

    /** Read every time: the language may have been changed. */
    private fun namePrefix(): String = context.withAppLanguage().getString(R.string.default_athlete_prefix)

    private fun state(watches: RemoteWatches) =
        RemoteMessage.State(watches, bootCount(), SystemClock.elapsedRealtimeNanos())

    /** Replaces the data item with the state; the watch gets it at once or when back in range. */
    private fun publish(watches: RemoteWatches) {
        val request = PutDataRequest.create(RemoteMessage.STATE_PATH)
            .setData(RemoteMessage.encode(state(watches)))
            .setUrgent()
        Wearable.getDataClient(context).putDataItem(request)
            .addOnFailureListener { Diag.w(TAG, "State not sent to the watch", it) }
    }

    private companion object {
        const val TAG = "WatchRemote"
        const val KEY_USED = "used"
    }
}
