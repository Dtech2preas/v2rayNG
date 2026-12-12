package com.v2ray.ang

import com.v2ray.ang.dto.EConfigType
import com.v2ray.ang.dto.ProfileItem
import com.v2ray.ang.fmt.VlessFmt
import com.v2ray.ang.handler.V2rayConfigManager
import com.v2ray.ang.handler.decodeServerConfigJson
import com.v2ray.ang.dto.V2rayConfig.OutboundBean.StreamSettingsBean
import com.v2ray.ang.util.JsonUtil
import com.v2ray.ang.util.ProxyPayload
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProxyPayloadTest {
    @Test
    fun expandsRawPayloadPlaceholders() {
        val payload = "[method] [host_port] [protocol][crlf]Host: [host][crlf][crlf]"

        assertEquals(
            "CONNECT origin.example:8443 HTTP/1.1\r\nHost: origin.example\r\n\r\n",
            ProxyPayload.expand(payload, "origin.example", "8443")
        )
    }

    @Test
    fun acceptsTheExampleWebSocketPayload() {
        val profile = ProfileItem.create(EConfigType.VLESS).apply {
            server = "origin.example"
            serverPort = "443"
            sni = "origin.example"
            customPayload = "GET / HTTP/1.1[crlf]Host: [host][crlf]Connection: Upgrade[crlf]User-Agent: [ua][crlf]Upgrade: websocket[crlf][crlf]"
        }

        val converted = ProxyPayload.toWebSocketProfile(profile)!!

        assertEquals("/", converted.path)
        assertEquals("origin.example", converted.host)
    }

    @Test
    fun preservesProfilePathAndResolvesGenericWebSocketTemplate() {
        val profile = ProfileItem.create(EConfigType.VLESS).apply {
            server = "server.example"
            serverPort = "443"
            host = "original-ws.example"
            sni = "tls-sni.example"
            path = "/hxljciz2"
            customPayload = "GET / HTTP/1.1[crlf]Host: [host][crlf]Connection: Upgrade[crlf]User-Agent: [ua][crlf]Upgrade: websocket[crlf][crlf]"
        }

        val converted = ProxyPayload.toWebSocketProfile(profile)!!

        assertEquals("/hxljciz2", converted.path)
        assertEquals("original-ws.example", converted.host)
        assertEquals("original-ws.example", converted.wsHeaders["Host"])
        assertEquals("Mozilla/5.0", converted.wsHeaders["User-Agent"]?.substringBefore(' '))
        assertFalse(converted.wsHeaders.keys.any { it.equals("Connection", true) })
        assertFalse(converted.wsHeaders.keys.any { it.equals("Upgrade", true) })
    }

    @Test
    fun resolvesHostPlaceholderFromSniThenServerWhenProfileHostIsBlank() {
        fun convert(host: String?, sni: String?, server: String): ProfileItem {
            val profile = ProfileItem.create(EConfigType.VLESS).apply {
                this.host = host
                this.sni = sni
                this.server = server
                serverPort = "443"
                customPayload = "GET / HTTP/1.1[crlf]Host: [host][crlf]Upgrade: websocket[crlf][crlf]"
            }
            return ProxyPayload.toWebSocketProfile(profile)!!
        }

        assertEquals("sni.example", convert(null, "sni.example", "server.example").host)
        assertEquals("server.example", convert(null, null, "server.example").host)
    }

    @Test
    fun convertsWebSocketPayloadToProfileSettings() {
        val profile = ProfileItem.create(EConfigType.VLESS).apply {
            server = "origin.example"
            serverPort = "443"
            sni = "origin.example"
            proxyEndpoint = "203.0.113.8:8443"
            customPayload = "GET /tunnel HTTP/1.1[crlf]Host: [host][crlf]Upgrade: websocket[crlf]Connection: Upgrade[crlf]X-Token: abc[crlf][crlf]"
        }

        val converted = ProxyPayload.toWebSocketProfile(profile)!!

        assertEquals("203.0.113.8", converted.server)
        assertEquals("8443", converted.serverPort)
        assertEquals("ws", converted.network)
        assertEquals("/tunnel", converted.path)
        assertEquals("origin.example", converted.host)
        assertEquals("origin.example", converted.sni)
        assertEquals("abc", converted.wsHeaders["X-Token"])
        assertEquals("origin.example", converted.wsHeaders["Host"])
        assertNull(converted.customPayload)
        assertNull(converted.proxyEndpoint)
    }

    @Test
    fun mapsWebSocketHostToTopLevelFieldAndPreservesOriginalSni() {
        val profile = ProfileItem.create(EConfigType.VLESS).apply {
            server = "origin.example"
            serverPort = "443"
            sni = "origin-sni.example"
            security = "tls"
            proxyEndpoint = "203.0.113.8:8443"
            customPayload = "GET /tunnel HTTP/1.1[crlf]Host: websocket.example[crlf]Upgrade: websocket[crlf]Connection: Upgrade[crlf][crlf]"
        }
        val converted = ProxyPayload.toWebSocketProfile(profile)!!
        val streamSettings = StreamSettingsBean()
        val sni = V2rayConfigManager.populateTransportSettings(streamSettings, converted)
        V2rayConfigManager.populateTlsSettings(streamSettings, converted, sni)

        assertEquals("203.0.113.8", converted.server)
        assertEquals("8443", converted.serverPort)
        assertEquals("origin-sni.example", streamSettings.tlsSettings?.serverName)
        assertEquals("websocket.example", streamSettings.wsSettings?.host)
        assertFalse(streamSettings.wsSettings?.headers?.keys?.any { it.equals("Host", true) } == true)
    }

    @Test
    fun generatedOutboundUsesEditedWebSocketHostAndTlsSni() {
        val profile = ProfileItem.create(EConfigType.VLESS).apply {
            server = "server.example"
            serverPort = "443"
            network = "ws"
            security = "tls"
            host = "edited-websocket.example"
            sni = "edited-sni.example"
            path = "/edited-path"
        }

        val outbound = VlessFmt.toOutbound(profile)!!

        assertEquals("edited-websocket.example", outbound.streamSettings?.wsSettings?.host)
        assertEquals("edited-sni.example", outbound.streamSettings?.tlsSettings?.serverName)
        assertEquals("/edited-path", outbound.streamSettings?.wsSettings?.path)
    }

    @Test
    fun normalizesTransientHeadersBeforeCopyingDeserializedProfile() {
        val profile = ProfileItem.create(EConfigType.VLESS).apply {
            customPayload = "GET / HTTP/1.1[crlf]Host: [host][crlf]Connection: Upgrade[crlf]User-Agent: [ua][crlf]Upgrade: websocket[crlf][crlf]"
        }
        val restored = decodeServerConfigJson(JsonUtil.toJson(profile))!!

        assertEquals(emptyMap<String, String>(), restored.copy().wsHeaders)
    }

    @Test
    fun convertsWebSocketPayloadAfterJsonDeserialization() {
        val profile = ProfileItem.create(EConfigType.VLESS).apply {
            server = "origin.example"
            serverPort = "443"
            customPayload = "GET / HTTP/1.1[crlf]Host: [host][crlf]Connection: Upgrade[crlf]User-Agent: [ua][crlf]Upgrade: websocket[crlf][crlf]"
        }
        val restored = JsonUtil.fromJson(JsonUtil.toJson(profile), ProfileItem::class.java)!!

        val converted = ProxyPayload.toWebSocketProfile(restored)!!

        assertEquals("origin.example", converted.wsHeaders["Host"])
        assertTrue(converted.wsHeaders["User-Agent"]?.startsWith("Mozilla/5.0") == true)
    }

    @Test
    fun distinguishesRawPayloadFromWebSocketPayload() {
        val profile = ProfileItem.create(EConfigType.VLESS).apply {
            customPayload = "CONNECT [host_port] HTTP/1.1[crlf][crlf]"
        }

        assertFalse(ProxyPayload.isWebSocketPayload(profile))
        assertNull(ProxyPayload.toWebSocketProfile(profile))
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsInvalidProxyPort() {
        ProxyPayload.parseEndpoint("proxy.example:70000")
    }

    @Test
    fun savesCustomPayloadAndProxyEndpointInProfileJson() {
        val profile = ProfileItem.create(EConfigType.VLESS).apply {
            proxyEndpoint = "proxy.example:8443"
            customPayload = "GET /tunnel HTTP/1.1[crlf]Host: [host][crlf]Upgrade: websocket[crlf][crlf]"
        }

        val restored = JsonUtil.fromJson(JsonUtil.toJson(profile), ProfileItem::class.java)

        assertEquals(profile.proxyEndpoint, restored?.proxyEndpoint)
        assertEquals(profile.customPayload, restored?.customPayload)
    }
}
