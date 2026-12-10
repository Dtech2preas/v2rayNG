package com.v2ray.ang

import com.v2ray.ang.util.SniScannerUtil
import org.junit.Assert.assertEquals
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
        assertEquals(0L, SniScannerUtil.parseDelayMillis("0 ms"))
    }

    @Test
    fun parseDelayMillis_rejectsInvalidMessages() {
        assertNull(SniScannerUtil.parseDelayMillis(null))
        assertNull(SniScannerUtil.parseDelayMillis("timeout"))
        assertNull(SniScannerUtil.parseDelayMillis("-1 ms"))
    }
}
