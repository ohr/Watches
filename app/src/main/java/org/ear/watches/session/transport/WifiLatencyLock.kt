package org.ear.watches.session.transport

import android.content.Context
import android.net.wifi.WifiManager
import org.ear.watches.session.SharedSessionController

/**
 * Asks Android for low-latency Wi-Fi while a session is active. Without it, Wi-Fi power saving
 * adds 10–20 ms to round trips, which widens the clock-sync error bound (rtt/2).
 * Android grants low latency only while the app is in the foreground with the screen on;
 * otherwise the lock just keeps Wi-Fi awake.
 */
class WifiLatencyLock(context: Context) : SharedSessionController.LatencyLock {

    private val lock = context.applicationContext.getSystemService(WifiManager::class.java)
        .createWifiLock(WifiManager.WIFI_MODE_FULL_LOW_LATENCY, "CoachStopwatch:session")
        .apply { setReferenceCounted(false) }

    override fun acquire() = lock.acquire()

    override fun release() {
        if (lock.isHeld) {
            lock.release()
        }
    }
}
