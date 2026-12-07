package org.ear.watches.session.transport

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat

/**
 * Runtime permissions the shared-session transports need. Requested only when the user hosts or
 * joins a session, never when the setting is merely switched on.
 */
object SessionPermissions {

    /** Android 17 (API 37): needed for mDNS (NSD) and connections to devices on the LAN. */
    const val ACCESS_LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"
    private const val API_LOCAL_NETWORK = 37

    /** Permissions the Wi-Fi transport needs on this Android version. */
    fun wifi(sdkInt: Int = Build.VERSION.SDK_INT): List<String> =
        if (sdkInt >= API_LOCAL_NETWORK) listOf(ACCESS_LOCAL_NETWORK) else emptyList()

    /**
     * Permissions Nearby Connections needs on this Android version (runtime ones only).
     * [discovering] = looking for a host (joining): that also needs location, on every version;
     * offering a session (hosting) does not, except before Android 12 (Bluetooth scanning).
     * Names as strings: the newer ones do not exist on older versions, where they are not requested.
     */
    fun nearby(discovering: Boolean, sdkInt: Int = Build.VERSION.SDK_INT): List<String> = buildList {
        if (sdkInt >= Build.VERSION_CODES.S) {
            add("android.permission.BLUETOOTH_SCAN")
            add("android.permission.BLUETOOTH_ADVERTISE")
            add("android.permission.BLUETOOTH_CONNECT")
        }
        if (sdkInt >= Build.VERSION_CODES.TIRAMISU) {
            add("android.permission.NEARBY_WIFI_DEVICES")
        }
        if (discovering || sdkInt < Build.VERSION_CODES.S) {
            add(Manifest.permission.ACCESS_COARSE_LOCATION)
            add(Manifest.permission.ACCESS_FINE_LOCATION)
        }
    }

    /** The subset of [permissions] not granted yet. */
    fun missing(context: Context, permissions: List<String>): List<String> =
        permissions.filter { ContextCompat.checkSelfPermission(context, it) != PackageManager.PERMISSION_GRANTED }
}
