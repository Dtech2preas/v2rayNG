package com.v2ray.ang.util

object TrafficRate {
    fun bytesPerSecond(bytes: Long, elapsedMillis: Long): Long {
        if (bytes <= 0L) return 0L
        return (bytes.toDouble() * 1_000 / elapsedMillis.coerceAtLeast(1L)).toLong()
    }
}
