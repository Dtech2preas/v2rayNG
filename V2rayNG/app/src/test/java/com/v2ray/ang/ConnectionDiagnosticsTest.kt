package com.v2ray.ang

import com.v2ray.ang.util.ConnectionDiagnostics
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ConnectionDiagnosticsTest {
    @Test
    fun mapsCommonXrayFailuresToReadableHints() {
        assertEquals(
            R.string.connection_hint_forbidden,
            ConnectionDiagnostics.hintResource("WebSocket request failed: 403 Forbidden")
        )
        assertEquals(
            R.string.connection_hint_timeout,
            ConnectionDiagnostics.hintResource("dial tcp: i/o timeout")
        )
        assertEquals(
            R.string.connection_hint_handshake,
            ConnectionDiagnostics.hintResource("websocket: bad handshake")
        )
        assertEquals(
            R.string.connection_hint_handshake,
            ConnectionDiagnostics.hintResource("TLS handshake failure")
        )
    }

    @Test
    fun ignoresUnrecognizedMessages() {
        assertNull(ConnectionDiagnostics.hintResource("connection established"))
    }
}
