package com.v2ray.ang.dto

import com.v2ray.ang.handler.V2RayServiceManager

enum class ConnectionState {
    DISCONNECTED,
    CONNECTING,
    CONNECTED
}

data class EngineRuntimeSnapshot(
    val state: ConnectionState = ConnectionState.DISCONNECTED,
    val pid: Int = 0,
    val startTime: Long = 0L,
    val statusMessage: String? = null,
    val profile: ProfileItem? = null,
    val details: V2RayServiceManager.RunningConnectionDetails? = null,
    val updatedAtElapsed: Long = 0L
)
