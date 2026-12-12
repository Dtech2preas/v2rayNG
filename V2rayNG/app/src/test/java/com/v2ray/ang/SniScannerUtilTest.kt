package com.v2ray.ang

import com.v2ray.ang.dto.EConfigType
import com.v2ray.ang.dto.ProfileItem
import com.v2ray.ang.util.SniScannerUtil
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class SniScannerUtilTest {
    @Test
    fun parseHosts_removesBlankLinesAndDuplicates() {
        assertEquals(
            listOf("one.example", "two.example"),
            SniScannerUtil.parseHosts(" one.example \n\none.example\ntwo.example ")
        )
    }

    @Test
    fun parseDelayMillis_acceptsCoreMessages() {
        assertEquals(42L, SniScannerUtil.parseDelayMillis("42 ms"))
        assertEquals(42L, SniScannerUtil.parseDelayMillis("Success: Connection took 42ms"))
        assertEquals(0L, SniScannerUtil.parseDelayMillis("0 ms"))
    }

    @Test
    fun parseDelayMillis_rejectsInvalidMessages() {
        assertNull(SniScannerUtil.parseDelayMillis(null))
        assertNull(SniScannerUtil.parseDelayMillis("timeout"))
        assertNull(SniScannerUtil.parseDelayMillis("-1 ms"))
    }

    @Test
    fun profileForHostCandidateKeepsServerAndAppliesHostAndSni() {
        val profile = ProfileItem.create(EConfigType.VLESS).apply {
            server = "203.0.113.8"
            serverPort = "443"
            host = "old-host.example"
            sni = "old-sni.example"
            wsHeaders = mapOf("Host" to "old-header.example", "X-Test" to "preserved")
        }

        val candidate = SniScannerUtil.profileForHostCandidate(profile, "new.example")

        assertEquals("203.0.113.8", candidate.server)
        assertEquals("443", candidate.serverPort)
        assertEquals("new.example", candidate.host)
        assertEquals("new.example", candidate.sni)
        assertFalse(candidate.wsHeaders.keys.any { it.equals("Host", true) })
        assertEquals("preserved", candidate.wsHeaders["X-Test"])
    }
}
