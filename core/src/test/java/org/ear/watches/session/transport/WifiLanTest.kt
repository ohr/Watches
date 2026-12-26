package org.ear.watches.session.transport

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.net.Inet4Address
import java.net.InetAddress

class WifiLanTest {

    private fun lan(address: String, prefix: Int) =
        WifiLan(network = null, address = InetAddress.getByName(address) as Inet4Address, prefixLength = prefix)

    @Test
    fun sameSubnet_slash24() {
        val lan = lan("192.168.1.20", 24)
        assertTrue(lan.isSameSubnet("192.168.1.1"))
        assertTrue(lan.isSameSubnet("192.168.1.254"))
        assertFalse(lan.isSameSubnet("192.168.2.1"))
    }

    @Test
    fun sameSubnet_nonByteAlignedPrefix() {
        val lan = lan("10.0.17.5", 20) // 10.0.16.0 – 10.0.31.255
        assertTrue(lan.isSameSubnet("10.0.16.1"))
        assertTrue(lan.isSameSubnet("10.0.31.200"))
        assertFalse(lan.isSameSubnet("10.0.32.1"))
        assertFalse(lan.isSameSubnet("10.0.15.255"))
    }

    @Test
    fun invalidHosts_areNotSameSubnet() {
        val lan = lan("192.168.1.20", 24)
        assertFalse(lan.isSameSubnet("192.168.1"))
        assertFalse(lan.isSameSubnet("192.168.1.300"))
        assertFalse(lan.isSameSubnet("host.local"))
        assertNull(WifiLan.parseIpv4("fe80::1"))
    }
}
