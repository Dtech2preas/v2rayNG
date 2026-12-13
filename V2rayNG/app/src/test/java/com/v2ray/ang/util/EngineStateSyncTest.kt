package com.v2ray.ang.util

import com.v2ray.ang.dto.ConnectionState
import com.v2ray.ang.dto.EConfigType
import com.v2ray.ang.dto.EngineRuntimeSnapshot
import com.v2ray.ang.dto.ProfileItem
import com.v2ray.ang.handler.V2RayServiceManager
import com.v2ray.ang.handler.decodeEngineRuntimeSnapshotJson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EngineStateSyncTest {
    @Test
    fun keepsConnectedSnapshotAliveWhileDaemonServiceRuns() {
        val snapshot = EngineRuntimeSnapshot(
            state = ConnectionState.CONNECTED,
            pid = 4242,
            startTime = 10_000L,
            updatedAtElapsed = 10_000L
        )

        assertTrue(
            EngineStateSync.isSnapshotAlive(
                snapshot = snapshot,
                serviceRunningInOs = true,
                nowElapsedMs = 20_000L
            )
        )
        assertEquals(
            ConnectionState.CONNECTED,
            EngineStateSync.reconcileUiState(
                snapshot = snapshot,
                isPendingConnect = false,
                pendingConnectDeadlineMs = 0L,
                isRestarting = false,
                nowElapsedMs = 20_000L
            ).state
        )
    }

    @Test
    fun detectsDeadDaemonServiceForConnectedSnapshot() {
        val snapshot = EngineRuntimeSnapshot(
            state = ConnectionState.CONNECTED,
            pid = 4242,
            startTime = 10_000L,
            updatedAtElapsed = 10_000L
        )

        assertFalse(
            EngineStateSync.isSnapshotAlive(
                snapshot = snapshot,
                serviceRunningInOs = false,
                nowElapsedMs = 11_000L
            )
        )
    }

    @Test
    fun allowsBriefPrePidStartupGraceDuringConnecting() {
        val snapshot = EngineRuntimeSnapshot(
            state = ConnectionState.CONNECTING,
            pid = 0,
            updatedAtElapsed = 1_000L
        )

        assertTrue(
            EngineStateSync.isSnapshotAlive(
                snapshot = snapshot,
                serviceRunningInOs = false,
                nowElapsedMs = 2_500L
            )
        )
        assertFalse(
            EngineStateSync.isSnapshotAlive(
                snapshot = snapshot,
                serviceRunningInOs = false,
                nowElapsedMs = 7_000L
            )
        )
    }

    @Test
    fun keepsConnectingDuringStartupGraceThenTimesOut() {
        val disconnected = EngineRuntimeSnapshot(state = ConnectionState.DISCONNECTED)

        val duringGrace = EngineStateSync.reconcileUiState(
            snapshot = disconnected,
            isPendingConnect = true,
            pendingConnectDeadlineMs = 16_000L,
            isRestarting = false,
            nowElapsedMs = 5_000L
        )
        assertEquals(ConnectionState.CONNECTING, duringGrace.state)
        assertFalse(duringGrace.timedOutStartup)

        val timedOut = EngineStateSync.reconcileUiState(
            snapshot = disconnected,
            isPendingConnect = true,
            pendingConnectDeadlineMs = 16_000L,
            isRestarting = false,
            nowElapsedMs = 17_000L
        )
        assertEquals(ConnectionState.DISCONNECTED, timedOut.state)
        assertTrue(timedOut.timedOutStartup)
    }

    @Test
    fun keepsConnectingWhileRestartingUntilDeadline() {
        val disconnected = EngineRuntimeSnapshot(state = ConnectionState.DISCONNECTED)

        val restarting = EngineStateSync.reconcileUiState(
            snapshot = disconnected,
            isPendingConnect = false,
            pendingConnectDeadlineMs = 20_000L,
            isRestarting = true,
            nowElapsedMs = 12_000L
        )
        assertEquals(ConnectionState.CONNECTING, restarting.state)
        assertFalse(restarting.timedOutStartup)
    }

    @Test
    fun roundTripsEngineRuntimeSnapshotJson() {
        val profile = ProfileItem.create(EConfigType.VLESS).apply {
            remarks = "ZA Fast"
            server = "edge.example.com"
            serverPort = "443"
        }
        val details = V2RayServiceManager.RunningConnectionDetails(
            profileName = "ZA Fast",
            endpoint = "edge.example.com:443",
            network = "ws",
            host = "cdn.example.com",
            sni = "cdn.example.com",
            path = "/ws"
        )
        val snapshot = EngineRuntimeSnapshot(
            state = ConnectionState.CONNECTED,
            pid = 9001,
            startTime = 123_456L,
            statusMessage = null,
            profile = profile,
            details = details,
            updatedAtElapsed = 123_500L
        )

        val decoded = decodeEngineRuntimeSnapshotJson(JsonUtil.toJson(snapshot))
        assertNotNull(decoded)
        assertEquals(ConnectionState.CONNECTED, decoded?.state)
        assertEquals(9001, decoded?.pid)
        assertEquals(123_456L, decoded?.startTime)
        assertEquals("ZA Fast", decoded?.profile?.remarks)
        assertEquals(emptyMap<String, String>(), decoded?.profile?.wsHeaders)
        assertEquals("edge.example.com:443", decoded?.details?.endpoint)
    }

    @Test
    fun checksHeartbeatFreshnessWindow() {
        val connected = EngineRuntimeSnapshot(
            state = ConnectionState.CONNECTED,
            pid = 4242,
            startTime = 1_000L,
            updatedAtElapsed = 5_000L
        )
        assertTrue(EngineStateSync.isHeartbeatFresh(connected, nowElapsedMs = 5_000L))
        assertTrue(
            EngineStateSync.isHeartbeatFresh(
                connected,
                nowElapsedMs = 5_000L + EngineStateSync.HEARTBEAT_FRESH_MS
            )
        )
        assertFalse(
            EngineStateSync.isHeartbeatFresh(
                connected,
                nowElapsedMs = 5_000L + EngineStateSync.HEARTBEAT_FRESH_MS + 1L
            )
        )
        assertFalse(
            EngineStateSync.isHeartbeatFresh(
                connected.copy(state = ConnectionState.CONNECTING),
                nowElapsedMs = 6_000L
            )
        )
        assertFalse(
            EngineStateSync.isHeartbeatFresh(
                connected.copy(state = ConnectionState.DISCONNECTED),
                nowElapsedMs = 6_000L
            )
        )
        assertFalse(
            EngineStateSync.isHeartbeatFresh(
                connected.copy(pid = 0),
                nowElapsedMs = 6_000L
            )
        )
    }
}
