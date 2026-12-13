package com.v2ray.ang.util

import com.v2ray.ang.dto.ConnectionState
import com.v2ray.ang.dto.EngineRuntimeSnapshot

object EngineStateSync {
    const val STARTUP_GRACE_MS = 15_000L
    const val PRE_PID_GRACE_MS = 5_000L
    const val HEARTBEAT_FRESH_MS = 10_000L

    data class ReconciliationResult(
        val state: ConnectionState,
        val timedOutStartup: Boolean = false
    )

    fun isHeartbeatFresh(snapshot: EngineRuntimeSnapshot, nowElapsedMs: Long): Boolean {
        if (snapshot.state != ConnectionState.CONNECTED || snapshot.pid <= 0 || snapshot.updatedAtElapsed <= 0L) {
            return false
        }
        return (nowElapsedMs - snapshot.updatedAtElapsed) in 0L..HEARTBEAT_FRESH_MS
    }

    fun isSnapshotAlive(
        snapshot: EngineRuntimeSnapshot,
        serviceRunningInOs: Boolean,
        nowElapsedMs: Long
    ): Boolean {
        if (snapshot.state == ConnectionState.DISCONNECTED) {
            return false
        }
        if (serviceRunningInOs) {
            return true
        }
        return snapshot.state == ConnectionState.CONNECTING &&
            snapshot.pid <= 0 &&
            snapshot.updatedAtElapsed > 0L &&
            (nowElapsedMs - snapshot.updatedAtElapsed) in 0L..PRE_PID_GRACE_MS
    }

    fun reconcileUiState(
        snapshot: EngineRuntimeSnapshot,
        isPendingConnect: Boolean,
        pendingConnectDeadlineMs: Long,
        isRestarting: Boolean,
        nowElapsedMs: Long
    ): ReconciliationResult {
        return when (snapshot.state) {
            ConnectionState.CONNECTED -> ReconciliationResult(ConnectionState.CONNECTED)
            ConnectionState.CONNECTING -> ReconciliationResult(ConnectionState.CONNECTING)
            ConnectionState.DISCONNECTED -> {
                if (isRestarting) {
                    if (pendingConnectDeadlineMs <= 0L || nowElapsedMs < pendingConnectDeadlineMs) {
                        ReconciliationResult(ConnectionState.CONNECTING)
                    } else {
                        ReconciliationResult(ConnectionState.DISCONNECTED, timedOutStartup = true)
                    }
                } else if (isPendingConnect) {
                    if (pendingConnectDeadlineMs <= 0L || nowElapsedMs < pendingConnectDeadlineMs) {
                        ReconciliationResult(ConnectionState.CONNECTING)
                    } else {
                        ReconciliationResult(ConnectionState.DISCONNECTED, timedOutStartup = true)
                    }
                } else {
                    ReconciliationResult(ConnectionState.DISCONNECTED)
                }
            }
        }
    }
}
