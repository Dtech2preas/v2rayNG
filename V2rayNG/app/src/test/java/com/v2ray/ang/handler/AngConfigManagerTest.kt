package com.v2ray.ang.handler

import org.junit.Assert.assertEquals
import org.junit.Test

class AngConfigManagerTest {
    @Test
    fun knownConfigUrisAreNotBase64Decoded() {
        val uris = listOf(
            "vless://user@example.com:443",
            "vmess://eyJhZGQiOiJleGFtcGxlLmNvbSJ9",
            "trojan://password@example.com:443",
            "ss://YWVzLTI1Ni1nY206cGFzc3dvcmQ@example.com:443",
            "hysteria2://password@example.com:443"
        )

        uris.forEach { uri ->
            assertEquals(uri, AngConfigManager.decodeBatchInput(uri))
        }
    }

    @Test
    fun trimsAndJoinsWrappedSingleLineUris() {
        listOf("vless", "vmess", "trojan", "ss").forEach { scheme ->
            val uri = "$scheme://user@example.com:443?type=ws"
            val wrappedUri = " \r\n$scheme://user@example.com:443?\ntype=ws \r\n"

            assertEquals(uri, AngConfigManager.decodeBatchInput(wrappedUri))
        }
    }

    @Test
    fun keepsNewlinesBetweenMultipleUris() {
        val uris = "vless://user@example.com:443\nss://password@example.com:443"

        assertEquals(uris, AngConfigManager.decodeBatchInput(uris))
    }
}
