package org.ear.watches.wear

import android.app.Application
import android.os.SystemClock
import android.provider.Settings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.ear.watches.remote.RemoteClient

/** Owns the connection to the phone, which outlives the screens. */
class WearApplication : Application() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    val timing: RemoteClient by lazy {
        RemoteClient(
            link = phoneLink,
            store = RemotePreferences(this),
            scope = scope,
            clock = SystemClock::elapsedRealtimeNanos,
            wallClock = System::currentTimeMillis,
            bootCount = Settings.Global.getInt(contentResolver, Settings.Global.BOOT_COUNT, 0)
        )
    }

    private val phoneLink by lazy { PhoneLink(this) }

    override fun onCreate() {
        super.onCreate()
        phoneLink.listen { bytes, receivedAtNanos -> timing.onMessage(bytes, receivedAtNanos) }
        val notification = RunningNotification(this)
        scope.launch { timing.state.collect(notification::show) }
    }
}
