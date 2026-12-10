package com.v2ray.ang.util

import org.junit.Assert.assertEquals
import org.junit.Test

class TrafficRateTest {
    @Test
    fun convertsIntervalBytesToBytesPerSecond() {
        assertEquals(1_000L, TrafficRate.bytesPerSecond(500L, 500L))
    }

    @Test
    fun handlesZeroBytesAndVeryShortIntervals() {
        assertEquals(0L, TrafficRate.bytesPerSecond(0L, 1_000L))
        assertEquals(2_000L, TrafficRate.bytesPerSecond(2L, 0L))
    }
}
