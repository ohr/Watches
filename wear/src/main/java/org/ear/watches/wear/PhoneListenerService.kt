package org.ear.watches.wear

import android.os.SystemClock
import com.google.android.gms.wearable.CapabilityInfo
import com.google.android.gms.wearable.DataEvent
import com.google.android.gms.wearable.DataEventBuffer
import com.google.android.gms.wearable.WearableListenerService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.ear.watches.remote.RemoteClient
import org.ear.watches.remote.RemoteMessage
import kotlin.time.Duration.Companion.seconds

/**
 * Wakes the app when the phone's stopwatches change (for the running time on the watch face) or
 * when the phone is back in range (to send waiting actions). Blocking keeps the process alive.
 */
class PhoneListenerService : WearableListenerService() {

    private val timing: RemoteClient get() = (application as WearApplication).timing

    override fun onDataChanged(events: DataEventBuffer) {
        val receivedAt = SystemClock.elapsedRealtimeNanos()
        val state = events
            .filter { it.type == DataEvent.TYPE_CHANGED && it.dataItem.uri.path == RemoteMessage.STATE_PATH }
            .mapNotNull { it.dataItem.data }
            .lastOrNull() ?: return
        finish {
            timing.onMessage(state, receivedAt)
            timing.sendWaiting()
        }
    }

    override fun onCapabilityChanged(capability: CapabilityInfo) {
        if (capability.nodes.isNotEmpty()) {
            finish { timing.sendWaiting() }
        }
    }

    private fun finish(work: suspend () -> Unit) {
        runBlocking {
            withTimeoutOrNull(TIMEOUT) { withContext(Dispatchers.Main) { work() } }
        }
    }

    private companion object {
        val TIMEOUT = 15.seconds
    }
}
