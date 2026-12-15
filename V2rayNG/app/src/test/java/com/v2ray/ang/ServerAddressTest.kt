package com.v2ray.ang

import com.v2ray.ang.util.ServerAddress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ServerAddressTest {
    @Test
    fun normalizesHostnamesAndIpLiterals() {
        assertEquals("server.example", ServerAddress.normalize(" server.example "))
        assertEquals("xn--bcher-kva.example", ServerAddress.normalize("bücher.example"))
        assertEquals("203.0.113.8", ServerAddress.normalize("203.0.113.8"))
        assertEquals("2001:db8::1", ServerAddress.normalize("[2001:db8::1]"))
        assertEquals("2001:db8::1", ServerAddress.normalize("2001:db8::1"))
    }

    @Test
    fun rejectsPortsUrlsAndInvalidAddresses() {
        for (input in listOf("", "server.example:443", "[2001:db8::1]:443",
            "https://server.example", "server.example/path", "bad..example", "256.0.0.1")) {
            assertNull(input, ServerAddress.normalize(input))
        }
    }
}
