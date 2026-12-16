package com.v2ray.ang.util

data class VpnAppFilterPlan(
    val allowOnly: Boolean,
    val packages: List<String>
)

object VpnAppFilter {
    const val PACKAGE_WHATSAPP = "com.whatsapp"
    const val PACKAGE_WHATSAPP_BUSINESS = "com.whatsapp.w4b"

    fun whatsAppPackages(allowWhatsApp: Boolean, allowWhatsAppBusiness: Boolean): List<String> =
        buildList {
            if (allowWhatsApp) add(PACKAGE_WHATSAPP)
            if (allowWhatsAppBusiness) add(PACKAGE_WHATSAPP_BUSINESS)
        }

    fun resolvePlan(
        selfPackageName: String,
        whatsAppOnlyEnabled: Boolean,
        allowWhatsApp: Boolean,
        allowWhatsAppBusiness: Boolean,
        perAppProxyEnabled: Boolean,
        perAppProxyPackages: Set<String>?,
        bypassApps: Boolean
    ): VpnAppFilterPlan {
        if (whatsAppOnlyEnabled) {
            val selected = whatsAppPackages(allowWhatsApp, allowWhatsAppBusiness)
                .filter { it != selfPackageName }
            if (selected.isNotEmpty()) {
                return VpnAppFilterPlan(allowOnly = true, packages = selected)
            }
            return VpnAppFilterPlan(allowOnly = false, packages = listOf(selfPackageName))
        }

        if (!perAppProxyEnabled || perAppProxyPackages.isNullOrEmpty()) {
            return VpnAppFilterPlan(allowOnly = false, packages = listOf(selfPackageName))
        }

        val apps = perAppProxyPackages.toMutableSet()
        if (bypassApps) {
            apps.add(selfPackageName)
            return VpnAppFilterPlan(allowOnly = false, packages = apps.toList())
        }

        apps.remove(selfPackageName)
        return if (apps.isEmpty()) {
            VpnAppFilterPlan(allowOnly = false, packages = listOf(selfPackageName))
        } else {
            VpnAppFilterPlan(allowOnly = true, packages = apps.toList())
        }
    }
}
