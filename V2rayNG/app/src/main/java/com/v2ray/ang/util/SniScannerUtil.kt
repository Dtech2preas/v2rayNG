package com.v2ray.ang.util

import com.v2ray.ang.dto.ProfileItem

object SniScannerUtil {
    data class ParsedAddresses(
        val valid: List<String>,
        val invalid: List<String>
    )

    data class ScanResultItem(
        val address: String,
        val endpoint: String,
        val latencyMs: Long,
        val working: Boolean,
        val detail: String = ""
    )

    data class SavedScannerState(
        val configText: String = "",
        val addressesText: String = "",
        val nextIndex: Int = 0,
        val totalCount: Int = 0,
        val results: List<ScanResultItem> = emptyList(),
        val logText: String = ""
    )

    fun parseServerAddresses(input: String): List<String>? {
        val addresses = linkedSetOf<String>()
        for (line in input.lineSequence()) {
            if (line.isBlank()) continue
            addresses.add(ServerAddress.normalize(line) ?: return null)
        }
        return addresses.toList()
    }

    fun parseServerAddressesDetailed(input: String): ParsedAddresses {
        val valid = linkedSetOf<String>()
        val invalid = mutableListOf<String>()
        for (line in input.lineSequence()) {
            val trimmed = line.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#")) continue
            val normalized = ServerAddress.normalize(trimmed)
            if (normalized != null) {
                valid.add(normalized)
            } else {
                invalid.add(trimmed)
            }
        }
        return ParsedAddresses(valid = valid.toList(), invalid = invalid)
    }

    fun profileForServerCandidate(profile: ProfileItem, address: String): ProfileItem =
        profile.copy(server = address)

    fun parseDelayMillis(content: String?): Long? {
        val match = Regex("""(?i)(?<![\d-])(-?\d+)\s*ms\b""").find(content.orEmpty())
            ?: return null
        return match.groupValues[1].toLongOrNull()?.takeIf { it >= 0 }
    }
}
