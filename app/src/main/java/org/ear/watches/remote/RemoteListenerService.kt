package org.ear.watches.remote

import android.os.SystemClock
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.Wearable
import com.google.android.gms.wearable.WearableListenerService
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.ear.watches.WatchesApplication
import org.ear.watches.diagnostics.Diag
import kotlin.time.Duration.Companion.seconds

/** Receives the messages of the Wear OS remote, also while the app is closed (see [WatchRemote]). */
class RemoteListenerService : WearableListenerService() {

    /** Called on a background thread, one message after the other. */
    override fun onMessageReceived(event: MessageEvent) {
        val receivedAt = SystemClock.elapsedRealtimeNanos()
        if (event.path != RemoteMessage.MESSAGE_PATH) {
            return
        }
        val remote = (application as WatchesApplication).watchRemote
        // Blocking keeps the service, and with it the process, alive until the action is applied.
        val finished = runBlocking {
            withTimeoutOrNull(TIMEOUT) {
                remote.onMessage(event.data, receivedAt) { answer -> reply(event.sourceNodeId, answer) }
            }
        }
        if (finished == null) {
            Diag.w(TAG, "Message from the watch timed out")
        }
    }

    private fun reply(nodeId: String, answer: ByteArray) {
        // A lost answer is no problem: the watch asks or sends again.
        Wearable.getMessageClient(this).sendMessage(nodeId, RemoteMessage.MESSAGE_PATH, answer)
    }

    private companion object {
        const val TAG = "RemoteListener"
        val TIMEOUT = 10.seconds
    }
}
