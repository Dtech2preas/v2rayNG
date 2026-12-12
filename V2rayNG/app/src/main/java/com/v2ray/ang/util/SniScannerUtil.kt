package com.v2ray.ang.util

import com.v2ray.ang.dto.ProfileItem

object SniScannerUtil {
    fun parseHosts(input: String): List<String> =
        input.lines()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()

    fun profileForHostCandidate(profile: ProfileItem, host: String): ProfileItem =
        profile.copy(
            host = host,
            sni = host,
            remarks = "SNI Scanner: $host",
            wsHeaders = profile.wsHeaders.orEmpty().filterKeys { !it.equals("Host", true) }
        )

    fun parseDelayMillis(content: String?): Long? {
        val match = Regex("""(?i)(?:^|\D)(\d+)\s*ms\b""").find(content.orEmpty())
            ?: return null
        return match.groupValues[1].toLongOrNull()
    }
}
