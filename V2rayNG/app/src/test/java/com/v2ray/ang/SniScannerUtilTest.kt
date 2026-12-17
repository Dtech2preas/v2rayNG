package com.v2ray.ang

import com.v2ray.ang.dto.EConfigType
import com.v2ray.ang.dto.ProfileItem
import com.v2ray.ang.util.SniScannerUtil
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SniScannerUtilTest {
    @Test
    fun parseServerAddresses_removesBlankLinesAndDuplicates() {
        assertEquals(
            listOf("one.example", "203.0.113.8", "2001:db8::1"),
            SniScannerUtil.parseServerAddresses(" one.example \n\none.example\n203.0.113.8\n[2001:db8::1]\n2001:db8::1 ")
        )
    }

    @Test
    fun parseServerAddresses_rejectsAddressesWithPorts() {
        assertNull(SniScannerUtil.parseServerAddresses("one.example\ntwo.example:443"))
    }

    @Test
    fun parseServerAddressesDetailed_separatesValidCommentsAndInvalid() {
        val parsed = SniScannerUtil.parseServerAddressesDetailed(
            "# comment line\n one.example \n\n bad.example:443 \n203.0.113.8\none.example"
        )
        assertEquals(listOf("one.example", "203.0.113.8"), parsed.valid)
        assertEquals(listOf("bad.example:443"), parsed.invalid)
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
    fun profileForServerCandidateChangesOnlyTheServerAddress() {
        val profile = ProfileItem.create(EConfigType.VLESS).apply {
            remarks = "Base profile"
            server = "base.example"
            serverPort = "443"
            password = "71251618-e50d-4783-a6b2-bb16158d745c"
            network = "ws"
            host = "transport.example"
            sni = "tls.example"
            security = "tls"
            path = "/vless-ws"
            wsHeaders = mapOf("Host" to "header.example", "X-Test" to "preserved")
        }

        val first = SniScannerUtil.profileForServerCandidate(profile, "first.example")
        val second = SniScannerUtil.profileForServerCandidate(profile, "203.0.113.8")

        assertEquals("first.example", first.server)
        assertEquals("203.0.113.8", second.server)
        assertEquals("base.example", profile.server)
        for (candidate in listOf(first, second)) {
            assertEquals(profile, candidate.copy(server = profile.server))
            assertEquals(profile.remarks, candidate.remarks)
            assertEquals(profile.wsHeaders, candidate.wsHeaders)
        }
    }
}
