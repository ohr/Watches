package org.ear.watches.session.transport

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class SessionPermissionsTest {

    @Test
    fun localNetworkPermission_onlyFromAndroid17() {
        assertEquals(emptyList<String>(), SessionPermissions.wifi(sdkInt = 36))
        assertEquals(listOf(SessionPermissions.ACCESS_LOCAL_NETWORK), SessionPermissions.wifi(sdkInt = 37))
    }
}
