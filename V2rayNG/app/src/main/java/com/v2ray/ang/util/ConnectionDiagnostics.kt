package com.v2ray.ang.util

import com.v2ray.ang.R
import java.util.Locale

object ConnectionDiagnostics {
    fun hintResource(message: String?): Int? {
        val normalized = message?.lowercase(Locale.ROOT).orEmpty()
        return when {
            "403 forbidden" in normalized ->
                R.string.connection_hint_forbidden
            "i/o timeout" in normalized || "timed out" in normalized ->
                R.string.connection_hint_timeout
            "handshake failure" in normalized || "bad handshake" in normalized ->
                R.string.connection_hint_handshake
            else -> null
        }
    }
}
