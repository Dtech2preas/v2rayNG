package com.v2ray.ang

import com.v2ray.ang.util.VpnRoute
import com.v2ray.ang.util.VpnRoutePlanner
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VpnRoutePlannerTest {
    @Test
    fun fullTunnelRoutesAllIpv4Traffic() {
        assertEquals(
            listOf(VpnRoute("0.0.0.0", 0)),
            VpnRoutePlanner.ipv4Routes(false, listOf("192.168.0.0/16"))
        )
    }

    @Test
    fun bypassModeOnlyRoutesPublicIpv4Ranges() {
        val routes = VpnRoutePlanner.ipv4Routes(true, listOf("8.8.8.0/24", "1.1.1.0/24"))
        assertEquals(
            listOf(VpnRoute("8.8.8.0", 24), VpnRoute("1.1.1.0", 24)),
            routes
        )
    }

    @Test
    fun ipv6FullTunnelHasDefaultRoute() {
        assertEquals(
            listOf(VpnRoute("::", 0)),
            VpnRoutePlanner.ipv6Routes(preferIpv6 = true, bypassLan = false)
        )
    }

    @Test
    fun ipv6IsDisabledUnlessEnabled() {
        assertTrue(VpnRoutePlanner.ipv6Routes(preferIpv6 = false, bypassLan = false).isEmpty())
    }

    @Test
    fun ipv6BypassOnlyRoutesGlobalAndPrivateRanges() {
        assertEquals(
            listOf(VpnRoute("2000::", 3), VpnRoute("fc00::", 18)),
            VpnRoutePlanner.ipv6Routes(preferIpv6 = true, bypassLan = true)
        )
    }
}
