package org.ear.watches.session.transport

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class SessionPermissionsTest {

    @Test
    fun localNetworkPermission_onlyFromAndroid17() {
        assertEquals(emptyList<String>(), SessionPermissions.wifi(sdkInt = 36))
        assertEquals(listOf(SessionPermissions.ACCESS_LOCAL_NETWORK), SessionPermissions.wifi(sdkInt = 37))
    }

    @Test
    fun nearbyPermissions_dependOnTheAndroidVersion_andLocationOnlyForFindingAHost() {
        val bluetooth = listOf(
            "android.permission.BLUETOOTH_SCAN", "android.permission.BLUETOOTH_ADVERTISE", "android.permission.BLUETOOTH_CONNECT"
        )
        val location = listOf("android.permission.ACCESS_COARSE_LOCATION", "android.permission.ACCESS_FINE_LOCATION")
        // Android 11: Bluetooth scanning itself needs location.
        assertEquals(location, SessionPermissions.nearby(discovering = false, sdkInt = 30))
        assertEquals(bluetooth, SessionPermissions.nearby(discovering = false, sdkInt = 31))
        assertEquals(bluetooth + location, SessionPermissions.nearby(discovering = true, sdkInt = 31))
        assertEquals(bluetooth + "android.permission.NEARBY_WIFI_DEVICES", SessionPermissions.nearby(discovering = false, sdkInt = 36))
        assertEquals(
            bluetooth + "android.permission.NEARBY_WIFI_DEVICES" + location,
            SessionPermissions.nearby(discovering = true, sdkInt = 36)
        )
    }
}
