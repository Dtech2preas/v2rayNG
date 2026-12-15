package com.v2ray.ang.util

import java.net.IDN
import java.net.URI

object ServerAddress {
    /** Accepts a hostname or IP literal, but not a URL or host:port pair. */
    fun normalize(input: String): String? {
        val value = input.trim()
        if (value.isEmpty()) return null

        return runCatching {
            if (':' in value) {
                val literal = value.removeSurrounding("[", "]")
                val bracketed = "[$literal]"
                literal.takeIf { URI("vless://$bracketed").host == bracketed }
            } else {
                val ascii = IDN.toASCII(value, IDN.USE_STD3_ASCII_RULES)
                ascii.takeIf { URI("vless://$ascii").host == ascii }
            }
        }.getOrNull()
    }
}
