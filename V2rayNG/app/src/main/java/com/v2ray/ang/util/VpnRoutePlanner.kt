package com.v2ray.ang.util

data class VpnRoute(val address: String, val prefix: Int)

object VpnRoutePlanner {
    fun ipv4Routes(bypassLan: Boolean, routedIpList: Collection<String>): List<VpnRoute> {
        if (!bypassLan) {
            return listOf(VpnRoute("0.0.0.0", 0))
        }

        return routedIpList.mapNotNull { cidr ->
            val parts = cidr.split('/')
            val prefix = parts.getOrNull(1)?.toIntOrNull()
            if (parts.size == 2 && prefix != null) VpnRoute(parts[0], prefix) else null
        }
    }

    fun ipv6Routes(preferIpv6: Boolean, bypassLan: Boolean): List<VpnRoute> {
        if (!preferIpv6) return emptyList()
        return if (bypassLan) {
            listOf(VpnRoute("2000::", 3), VpnRoute("fc00::", 18))
        } else {
            listOf(VpnRoute("::", 0))
        }
    }
}
