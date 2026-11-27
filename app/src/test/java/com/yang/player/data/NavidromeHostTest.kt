package com.yang.player.data

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NavidromeHostTest {
    @Test fun acceptsPrivateNetworksAndVpnAddresses() {
        for (host in listOf("192.168.1.10", "10.0.0.1", "172.16.0.1", "100.64.0.1", "100.127.255.254")) {
            assertTrue(isPrivateNavidromeHost(host))
        }
    }

    @Test fun rejectsPublicAndAmbiguousHttpHosts() {
        for (host in listOf("100.128.0.1", "172.32.0.1", "8.8.8.8", "10.0.0.256", "010.0.0.1", "example.com")) {
            assertFalse(isPrivateNavidromeHost(host))
        }
    }
}
