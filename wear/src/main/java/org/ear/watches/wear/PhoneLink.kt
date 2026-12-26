package org.ear.watches.wear

import android.content.Context
import android.os.SystemClock
import com.google.android.gms.tasks.Task
import com.google.android.gms.wearable.CapabilityClient
import com.google.android.gms.wearable.Wearable
import kotlinx.coroutines.suspendCancellableCoroutine
import org.ear.watches.diagnostics.Diag
import org.ear.watches.remote.RemoteClient
import org.ear.watches.remote.RemoteMessage
import kotlin.coroutines.resume

/** Messages to the phone app over the Wear Data Layer. */
class PhoneLink(context: Context) : RemoteClient.Link {

    private val messages = Wearable.getMessageClient(context)
    private val capabilities = Wearable.getCapabilityClient(context)

    /** The phone found last; looked up again after a failure. */
    private var phoneId: String? = null

    /** Passes on messages from the phone while this process lives, on the main thread. */
    fun listen(onMessage: (bytes: ByteArray, receivedAtNanos: Long) -> Unit) {
        messages.addListener { event ->
            val receivedAt = SystemClock.elapsedRealtimeNanos()
            if (event.path == RemoteMessage.MESSAGE_PATH) {
                onMessage(event.data, receivedAt)
            }
        }
    }

    override suspend fun send(message: ByteArray): Boolean {
        val phone = phoneId ?: findPhone() ?: return false
        val sent = messages.sendMessage(phone, RemoteMessage.MESSAGE_PATH, message).resultOrNull() != null
        phoneId = phone.takeIf { sent }
        return sent
    }

    private suspend fun findPhone(): String? {
        val found = capabilities.getCapability(PHONE_CAPABILITY, CapabilityClient.FILTER_REACHABLE).resultOrNull()
        val nodes = found?.nodes.orEmpty()
        return (nodes.firstOrNull { it.isNearby } ?: nodes.firstOrNull())?.id
    }

    private suspend fun <T> Task<T>.resultOrNull(): T? = suspendCancellableCoroutine { continuation ->
        addOnCompleteListener { task ->
            task.exception?.let { Diag.d(TAG) { "Phone not reached: ${it.message}" } }
            continuation.resume(if (task.isSuccessful) task.result else null)
        }
    }

    companion object {
        private const val TAG = "PhoneLink"

        /** Declared by the phone app in `res/values/wear.xml`. */
        const val PHONE_CAPABILITY = "coach_stopwatch_phone"
    }
}
