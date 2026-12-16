package com.v2ray.ang

import com.v2ray.ang.util.VpnAppFilter
import com.v2ray.ang.util.VpnAppFilterPlan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VpnAppFilterTest {

    private val selfPkg = "com.v2ray.ang"

    @Test
    fun whatsAppOnlyAllowsBothAppsByDefault() {
        val plan = VpnAppFilter.resolvePlan(
            selfPackageName = selfPkg,
            whatsAppOnlyEnabled = true,
            allowWhatsApp = true,
            allowWhatsAppBusiness = true,
            perAppProxyEnabled = false,
            perAppProxyPackages = null,
            bypassApps = false
        )

        assertEquals(
            VpnAppFilterPlan(
                allowOnly = true,
                packages = listOf(VpnAppFilter.PACKAGE_WHATSAPP, VpnAppFilter.PACKAGE_WHATSAPP_BUSINESS)
            ),
            plan
        )
    }

    @Test
    fun whatsAppOnlyAllowsRegularOnly() {
        val plan = VpnAppFilter.resolvePlan(
            selfPackageName = selfPkg,
            whatsAppOnlyEnabled = true,
            allowWhatsApp = true,
            allowWhatsAppBusiness = false,
            perAppProxyEnabled = false,
            perAppProxyPackages = null,
            bypassApps = false
        )

        assertEquals(
            VpnAppFilterPlan(
                allowOnly = true,
                packages = listOf(VpnAppFilter.PACKAGE_WHATSAPP)
            ),
            plan
        )
    }

    @Test
    fun whatsAppOnlyAllowsBusinessOnly() {
        val plan = VpnAppFilter.resolvePlan(
            selfPackageName = selfPkg,
            whatsAppOnlyEnabled = true,
            allowWhatsApp = false,
            allowWhatsAppBusiness = true,
            perAppProxyEnabled = false,
            perAppProxyPackages = null,
            bypassApps = false
        )

        assertEquals(
            VpnAppFilterPlan(
                allowOnly = true,
                packages = listOf(VpnAppFilter.PACKAGE_WHATSAPP_BUSINESS)
            ),
            plan
        )
    }

    @Test
    fun whatsAppOnlyOverridesLegacyPerAppBypassSettings() {
        val plan = VpnAppFilter.resolvePlan(
            selfPackageName = selfPkg,
            whatsAppOnlyEnabled = true,
            allowWhatsApp = true,
            allowWhatsAppBusiness = true,
            perAppProxyEnabled = true,
            perAppProxyPackages = setOf("com.example.other"),
            bypassApps = true
        )

        assertTrue(plan.allowOnly)
        assertEquals(
            listOf(VpnAppFilter.PACKAGE_WHATSAPP, VpnAppFilter.PACKAGE_WHATSAPP_BUSINESS),
            plan.packages
        )
    }

    @Test
    fun whatsAppOnlyWithNeitherSelectedFallsBackToDisallowingSelf() {
        val plan = VpnAppFilter.resolvePlan(
            selfPackageName = selfPkg,
            whatsAppOnlyEnabled = true,
            allowWhatsApp = false,
            allowWhatsAppBusiness = false,
            perAppProxyEnabled = false,
            perAppProxyPackages = null,
            bypassApps = false
        )

        assertFalse(plan.allowOnly)
        assertEquals(listOf(selfPkg), plan.packages)
    }

    @Test
    fun disabledModeDisallowsOnlySelfWhenPerAppProxyIsOff() {
        val plan = VpnAppFilter.resolvePlan(
            selfPackageName = selfPkg,
            whatsAppOnlyEnabled = false,
            allowWhatsApp = true,
            allowWhatsAppBusiness = true,
            perAppProxyEnabled = false,
            perAppProxyPackages = null,
            bypassApps = false
        )

        assertFalse(plan.allowOnly)
        assertEquals(listOf(selfPkg), plan.packages)
    }
}
