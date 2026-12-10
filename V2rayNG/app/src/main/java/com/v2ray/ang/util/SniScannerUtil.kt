package com.v2ray.ang.util

object SniScannerUtil {
    fun parseHosts(input: String): List<String> =
        input.lines()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()

    fun parseDelayMillis(content: String?): Long? {
        val firstToken = content?.trim()?.substringBefore(' ') ?: return null
        return firstToken.toLongOrNull()?.takeIf { it >= 0 }
    }
}
