package com.v2ray.ang.util

import com.v2ray.ang.dto.ProfileItem
import java.net.URI

data class ProxyEndpoint(val host: String, val port: Int)

object ProxyPayload {
    private const val DEFAULT_USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
    private val websocketUpgrade = Regex("(?im)^Upgrade\\s*:\\s*websocket\\s*$")

    fun isWebSocketPayload(profile: ProfileItem): Boolean {
        return normalizedLines(profile.customPayload.orEmpty()).lineSequence()
            .any { websocketUpgrade.matches(it) }
    }

    fun toWebSocketProfile(profile: ProfileItem): ProfileItem? {
        val payload = profile.customPayload?.takeIf { it.isNotBlank() } ?: return null
        val normalized = normalizedLines(payload)
        if (normalized.lineSequence().none { websocketUpgrade.matches(it) }) return null

        val targetHost = profile.host?.substringBefore(',')?.takeIf { it.isNotBlank() }
            ?: profile.sni?.takeIf { it.isNotBlank() }
            ?: profile.server.orEmpty()
        val targetPort = profile.serverPort.orEmpty()
        val request = expand(payload, targetHost, targetPort, "GET")
            .replace("\r\n", "\n")
            .replace('\r', '\n')
            .lines()
        val requestLine = request.firstOrNull().orEmpty().trim()
        val parts = requestLine.split(Regex("\\s+"), limit = 3)
        require(parts.size == 3 && parts[0].equals("GET", true) &&
            parts[1].isNotBlank() && parts[2].matches(Regex("HTTP/1\\.[01]", RegexOption.IGNORE_CASE))
        ) { "WebSocket payload must start with a GET request line" }

        val headers = linkedMapOf<String, String>()
        for (line in request.drop(1)) {
            if (line.isEmpty()) break
            val separator = line.indexOf(':')
            require(separator > 0) { "Invalid WebSocket payload header" }
            val name = line.substring(0, separator).trim()
            val value = line.substring(separator + 1).trim()
            require(name.isNotEmpty() && !name.any { it <= ' ' || it == ':' }) {
                "Invalid WebSocket payload header name"
            }
            headers[name] = value
        }

        val upgrade = headers.entries.firstOrNull { it.key.equals("Upgrade", true) }?.value
        require(upgrade.equals("websocket", true)) { "WebSocket payload is missing Upgrade: websocket" }
        val hostHeader = headers.entries.firstOrNull { it.key.equals("Host", true) }?.value
        require(!hostHeader.isNullOrBlank()) { "WebSocket payload is missing a Host header" }

        val wsHeaders = headers.filterKeys { name ->
            !name.equals("Upgrade", true) &&
                !name.equals("Connection", true) &&
                !name.equals("Sec-WebSocket-Key", true) &&
                !name.equals("Sec-WebSocket-Version", true) &&
                !name.equals("Sec-WebSocket-Extensions", true)
        }.toMutableMap()
        val canonicalHost = wsHeaders.keys.firstOrNull { it.equals("Host", true) }
        if (canonicalHost != null && canonicalHost != "Host") {
            wsHeaders["Host"] = wsHeaders.remove(canonicalHost).orEmpty()
        }

        val sni = profile.sni?.takeIf { it.isNotBlank() }
            ?: profile.server?.takeIf { Utils.isDomainName(it) }
        val preservedPath = profile.path?.takeIf { it.isNotBlank() && it != "/" }
        val endpoint = parseEndpoint(profile.proxyEndpoint)
        return profile.copy(
            wsHeaders = profile.wsHeaders.orEmpty(),
            server = endpoint?.host ?: profile.server,
            serverPort = endpoint?.port?.toString() ?: profile.serverPort,
            network = "ws",
            headerType = null,
            host = hostHeader,
            path = if (parts[1] == "/") preservedPath ?: parts[1] else parts[1],
            sni = sni,
            customPayload = null,
            proxyEndpoint = null
        ).also {
            it.wsHeaders = wsHeaders
        }
    }

    fun expand(payload: String, host: String, port: String, method: String = "CONNECT"): String {
        val hostPort = if (host.contains(':') && !host.startsWith("[")) "[$host]:$port" else "$host:$port"
        return payload
            .replace("[crlf]", "\r\n")
            .replace("[lf]", "\n")
            .replace("[cr]", "\r")
            .replace("[host_port]", hostPort)
            .replace("[host]", host)
            .replace("[port]", port)
            .replace("[ua]", DEFAULT_USER_AGENT)
            .replace("[method]", method)
            .replace("[protocol]", "HTTP/1.1")
    }

    fun parseEndpoint(value: String?): ProxyEndpoint? {
        val endpoint = value?.trim().orEmpty()
        if (endpoint.isEmpty()) return null

        val host: String
        val portText: String
        if (endpoint.startsWith("[")) {
            val close = endpoint.indexOf(']')
            require(close > 1 && endpoint.getOrNull(close + 1) == ':') {
                "Proxy endpoint must use host:port or [IPv6]:port"
            }
            host = endpoint.substring(1, close)
            portText = endpoint.substring(close + 2)
        } else {
            val colon = endpoint.lastIndexOf(':')
            require(colon > 0 && endpoint.indexOf(':') == colon) {
                "Proxy endpoint must use host:port or [IPv6]:port"
            }
            host = endpoint.substring(0, colon)
            portText = endpoint.substring(colon + 1)
        }
        require(host.isNotBlank() && host.none { it.isWhitespace() }) {
            "Proxy endpoint host is invalid"
        }
        val port = portText.toIntOrNull()
        require(port != null && port in 1..65535) { "Proxy endpoint port must be between 1 and 65535" }
        return ProxyEndpoint(host, port)
    }

    private fun normalizedLines(value: String): String {
        return value.replace("[crlf]", "\r\n")
            .replace("[lf]", "\n")
            .replace("[cr]", "\r")
            .replace("\r\n", "\n")
            .replace('\r', '\n')
    }
}
