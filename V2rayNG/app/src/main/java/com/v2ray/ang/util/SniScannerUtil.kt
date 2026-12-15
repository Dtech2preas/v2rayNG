package com.v2ray.ang.util

import com.v2ray.ang.dto.ProfileItem

object SniScannerUtil {
    fun parseServerAddresses(input: String): List<String>? {
        val addresses = linkedSetOf<String>()
        for (line in input.lineSequence()) {
            if (line.isBlank()) continue
            addresses.add(ServerAddress.normalize(line) ?: return null)
        }
        return addresses.toList()
    }

    fun profileForServerCandidate(profile: ProfileItem, address: String): ProfileItem =
        profile.copy(server = address)

    fun parseDelayMillis(content: String?): Long? {
        val match = Regex("""(?i)(?<![\d-])(-?\d+)\s*ms\b""").find(content.orEmpty())
            ?: return null
        return match.groupValues[1].toLongOrNull()?.takeIf { it >= 0 }
    }
}
