package com.v2ray.ang.dto

import com.v2ray.ang.AppConfig.LOOPBACK
import com.v2ray.ang.AppConfig.PORT_SOCKS
import com.v2ray.ang.AppConfig.TAG_BLOCKED
import com.v2ray.ang.AppConfig.TAG_DIRECT
import com.v2ray.ang.AppConfig.TAG_PROXY
import com.v2ray.ang.util.Utils

data class ProfileItem(
    val configVersion: Int = 4,
    val configType: EConfigType,
    var subscriptionId: String = "",
    var addedTime: Long = System.currentTimeMillis(),

    var remarks: String = "",
    var server: String? = null,
    var serverPort: String? = null,

    var password: String? = null,
    var method: String? = null,
    var flow: String? = null,
    var username: String? = null,

    var network: String? = null,
    var headerType: String? = null,
    var host: String? = null,
    var path: String? = null,
    var proxyEndpoint: String? = null,
    var customPayload: String? = null,
    @Transient
    var wsHeaders: Map<String, String> = emptyMap(),
    var seed: String? = null,
    var quicSecurity: String? = null,
    var quicKey: String? = null,
    var mode: String? = null,
    var serviceName: String? = null,
    var authority: String? = null,
    var xhttpMode: String? = null,
    var xhttpExtra: String? = null,

    var security: String? = null,
    var sni: String? = null,
    var alpn: String? = null,
    var fingerPrint: String? = null,
    var insecure: Boolean? = null,
    var echConfigList: String? = null,
    var echForceQuery: String? = null,

    var publicKey: String? = null,
    var shortId: String? = null,
    var spiderX: String? = null,
    var mldsa65Verify: String? = null,

    var secretKey: String? = null,
    var preSharedKey: String? = null,
    var localAddress: String? = null,
    var reserved: String? = null,
    var mtu: Int? = null,

    var obfsPassword: String? = null,
    var portHopping: String? = null,
    var portHoppingInterval: String? = null,
    var pinSHA256: String? = null,
    var bandwidthDown: String? = null,
    var bandwidthUp: String? = null,

    var policyGroupType: String? = null,
    var policyGroupSubscriptionId: String? = null,
    var policyGroupFilter: String? = null,

    ) {
    companion object {
        fun create(configType: EConfigType): ProfileItem {
            return ProfileItem(configType = configType)
        }
    }

    fun getAllOutboundTags(): MutableList<String> {
        return mutableListOf(TAG_PROXY, TAG_DIRECT, TAG_BLOCKED)
    }

    fun getServerAddressAndPort(): String {
        if (server.isNullOrEmpty() && configType == EConfigType.CUSTOM) {
            return "$LOOPBACK:$PORT_SOCKS"
        }
        return Utils.getIpv6Address(server) + ":" + serverPort
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ProfileItem) return false

        return (this.configType == other.configType
                && this.server == other.server
                && this.serverPort == other.serverPort
                && this.password == other.password
                && this.method == other.method
                && this.flow == other.flow
                && this.username == other.username

                && this.network == other.network
                && this.headerType == other.headerType
                && this.host == other.host
                && this.path == other.path
                && this.proxyEndpoint == other.proxyEndpoint
                && this.customPayload == other.customPayload
                && this.seed == other.seed
                && this.quicSecurity == other.quicSecurity
                && this.quicKey == other.quicKey
                && this.mode == other.mode
                && this.serviceName == other.serviceName
                && this.authority == other.authority
                && this.xhttpMode == other.xhttpMode
                && this.xhttpExtra == other.xhttpExtra

                && this.security == other.security
                && this.sni == other.sni
                && this.alpn == other.alpn
                && this.fingerPrint == other.fingerPrint
                && this.insecure == other.insecure
                && this.echConfigList == other.echConfigList
                && this.echForceQuery == other.echForceQuery
                && this.publicKey == other.publicKey
                && this.shortId == other.shortId
                && this.spiderX == other.spiderX
                && this.mldsa65Verify == other.mldsa65Verify

                && this.secretKey == other.secretKey
                && this.preSharedKey == other.preSharedKey
                && this.localAddress == other.localAddress
                && this.reserved == other.reserved
                && this.mtu == other.mtu

                && this.obfsPassword == other.obfsPassword
                && this.portHopping == other.portHopping
                && this.portHoppingInterval == other.portHoppingInterval
                && this.pinSHA256 == other.pinSHA256
                && this.bandwidthDown == other.bandwidthDown
                && this.bandwidthUp == other.bandwidthUp
                && this.policyGroupType == other.policyGroupType
                && this.policyGroupSubscriptionId == other.policyGroupSubscriptionId
                && this.policyGroupFilter == other.policyGroupFilter
                )
    }

    override fun hashCode(): Int {
        return listOf(
            configType, server, serverPort, password, method, flow, username,
            network, headerType, host, path, proxyEndpoint, customPayload, seed, quicSecurity, quicKey, mode,
            serviceName, authority, xhttpMode, xhttpExtra,
            security, sni, alpn, fingerPrint, insecure, echConfigList, echForceQuery,
            publicKey, shortId, spiderX, mldsa65Verify,
            secretKey, preSharedKey, localAddress, reserved, mtu,
            obfsPassword, portHopping, portHoppingInterval, pinSHA256,
            bandwidthDown, bandwidthUp, policyGroupType, policyGroupSubscriptionId,
            policyGroupFilter
        ).hashCode()
    }
}