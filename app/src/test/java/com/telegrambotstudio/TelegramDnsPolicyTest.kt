package com.telegrambotstudio

import java.net.InetAddress
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TelegramDnsPolicyTest {
    @Test
    fun rejectsPrivateAndLocalIpv4Ranges() {
        listOf(
            "10.10.34.35", "192.168.1.1", "172.20.0.1", "127.0.0.1",
            "169.254.1.2", "100.64.0.1", "100.127.255.254", "0.1.2.3",
            "198.18.0.1", "203.0.113.8", "192.88.99.1", "224.0.0.1"
        ).forEach { ip ->
            assertFalse("$ip must not be used as a public Telegram endpoint",
                TelegramDnsPolicy.isPublicInternetAddress(InetAddress.getByName(ip)))
        }
    }

    @Test
    fun acceptsKnownPublicAddressShapes() {
        listOf("8.8.8.8", "149.154.167.220", "2001:4860:4860::8888").forEach { ip ->
            assertTrue("$ip should pass public-address filtering",
                TelegramDnsPolicy.isPublicInternetAddress(InetAddress.getByName(ip)))
        }
    }

    @Test
    fun rejectsIpv6UniqueLocalAndLoopback() {
        listOf("fc00::1", "fd12:3456::1", "::1", "fe80::1", "2001:db8::1", "2001:2::1").forEach { ip ->
            assertFalse("$ip must not be used as a public Telegram endpoint",
                TelegramDnsPolicy.isPublicInternetAddress(InetAddress.getByName(ip)))
        }
    }
}
