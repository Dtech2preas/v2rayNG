package com.v2ray.ang.service

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.ProxyInfo
import android.net.VpnService
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.StrictMode
import android.os.SystemClock
import android.util.Log
import androidx.annotation.RequiresApi
import com.v2ray.ang.AppConfig
import com.v2ray.ang.AppConfig.LOOPBACK
import com.v2ray.ang.BuildConfig
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.handler.NotificationManager
import com.v2ray.ang.handler.SettingsManager
import com.v2ray.ang.handler.V2RayServiceManager
import com.v2ray.ang.util.MessageUtil
import com.v2ray.ang.util.MyContextWrapper
import com.v2ray.ang.util.Utils
import com.v2ray.ang.util.VpnAppFilter
import com.v2ray.ang.util.VpnRoutePlanner
import java.lang.ref.SoftReference

class V2RayVpnService : VpnService(), ServiceControl {
    private var mInterface: ParcelFileDescriptor? = null
    private var isRunning = false
    private var stopRequested = false
    private var networkCallbackRegistered = false
    private var tun2SocksService: Tun2SocksControl? = null
    private val reconnectHandler = Handler(Looper.getMainLooper())
    private var lastAvailableNetwork: Network? = null
    private var currentUnderlyingNetwork: Network? = null
    private val reconnectAfterNetworkChange = Runnable {
        if (isRunning && currentUnderlyingNetwork != null && V2RayServiceManager.isRunning()) {
            MessageUtil.sendMsg2UI(
                this,
                AppConfig.MSG_STATE_RESTART,
                getString(com.v2ray.ang.R.string.connection_reconnecting)
            )
            MessageUtil.sendMsg2Service(this, AppConfig.MSG_STATE_RESTART, "")
        }
    }

    /**destroy
     * Unfortunately registerDefaultNetworkCallback is going to return our VPN interface: https://android.googlesource.com/platform/frameworks/base/+/dda156ab0c5d66ad82bdcf76cda07cbc0a9c8a2e
     *
     * This makes doing a requestNetwork with REQUEST necessary so that we don't get ALL possible networks that
     * satisfies default network capabilities but only THE default network. Unfortunately we need to have
     * android.permission.CHANGE_NETWORK_STATE to be able to call requestNetwork.
     *
     * Source: https://android.googlesource.com/platform/frameworks/base/+/2df4c7d/services/core/java/com/android/server/ConnectivityService.java#887
     */
    @delegate:RequiresApi(Build.VERSION_CODES.P)
    private val defaultNetworkRequest by lazy {
        NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_RESTRICTED)
            .build()
    }

    private val connectivity by lazy { getSystemService(CONNECTIVITY_SERVICE) as ConnectivityManager }

    @delegate:RequiresApi(Build.VERSION_CODES.P)
    private val defaultNetworkCallback by lazy {
        object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                val previousNetwork = lastAvailableNetwork
                lastAvailableNetwork = network
                currentUnderlyingNetwork = network
                setUnderlyingNetworks(arrayOf(network))

                if (previousNetwork != null && previousNetwork != network) {
                    reconnectHandler.removeCallbacks(reconnectAfterNetworkChange)
                    reconnectHandler.postDelayed(reconnectAfterNetworkChange, 1_000L)
                }
            }

            override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
                if (currentUnderlyingNetwork == network) {
                    setUnderlyingNetworks(arrayOf(network))
                }
            }

            override fun onLost(network: Network) {
                if (currentUnderlyingNetwork == network) {
                    currentUnderlyingNetwork = null
                    setUnderlyingNetworks(null)
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        if (BuildConfig.DEBUG) {
            Log.d(AppConfig.DEBUG_TAG, "VPN service onCreate elapsedRealtime=${SystemClock.elapsedRealtime()}")
        }
        NotificationManager.showNotification(null, this)
        if (BuildConfig.DEBUG) {
            Log.d(AppConfig.DEBUG_TAG, "VPN startForeground completed elapsedRealtime=${SystemClock.elapsedRealtime()}")
        }
        V2RayServiceManager.serviceControl = SoftReference(this)
        val policy = StrictMode.ThreadPolicy.Builder().permitAll().build()
        StrictMode.setThreadPolicy(policy)
    }

    override fun onRevoke() {
        stopV2Ray()
    }

//    override fun onLowMemory() {
//        stopV2Ray()
//        super.onLowMemory()
//    }

    override fun onDestroy() {
        reconnectHandler.removeCallbacks(reconnectAfterNetworkChange)
        if (!stopRequested && (isRunning || V2RayServiceManager.isRunning())) {
            stopV2Ray(isForced = false)
        }
        super.onDestroy()
        NotificationManager.cancelNotification()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (BuildConfig.DEBUG) {
            Log.d(AppConfig.DEBUG_TAG, "VPN onStartCommand elapsedRealtime=${SystemClock.elapsedRealtime()}")
        }
        stopRequested = false
        V2RayServiceManager.markConnecting(this)
        if (V2RayServiceManager.startCoreLoop()) {
            startService()
        } else {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        return START_STICKY
        //return super.onStartCommand(intent, flags, startId)
    }

    override fun getService(): Service {
        return this
    }

    override fun startService() {
        setupService()
    }

    override fun stopService() {
        stopV2Ray(true)
    }

    override fun vpnProtect(socket: Int): Boolean {
        return protect(socket)
    }

    override fun attachBaseContext(newBase: Context?) {
        val context = newBase?.let {
            MyContextWrapper.wrap(newBase, SettingsManager.getLocale())
        }
        super.attachBaseContext(context)
    }

    /**
     * Sets up the VPN service.
     * Prepares the VPN and configures it if preparation is successful.
     */
    private fun setupService() {
        val prepare = prepare(this)
        if (prepare != null) {
            stopV2Ray()
            MessageUtil.sendMsg2UI(
                this,
                AppConfig.MSG_STATE_START_FAILURE,
                getString(com.v2ray.ang.R.string.connection_error_permission)
            )
            return
        }

        if (configureVpnService() != true) {
            return
        }

        runTun2socks()
        V2RayServiceManager.markConnected(this)
    }

    /**
     * Configures the VPN service.
     * @return True if the VPN service was configured successfully, false otherwise.
     */
    private fun configureVpnService(): Boolean {
        val builder = Builder()

        // Configure network settings (addresses, routing and DNS)
        configureNetworkSettings(builder)

        // Configure app-specific settings (session name and per-app proxy)
        configurePerAppProxy(builder)

        // Close the old interface since the parameters have been changed
        try {
            mInterface?.close()
            mInterface = null
        } catch (ignored: Exception) {
            // ignored
        }

        // Configure platform-specific features
        configurePlatformFeatures(builder)

        // Create a new interface using the builder and save the parameters
        try {
            mInterface = builder.establish() ?: throw IllegalStateException("VPN interface establish returned null")
            isRunning = true
            return true
        } catch (e: Exception) {
            Log.e(AppConfig.TAG, "Failed to establish VPN interface", e)
            stopV2Ray()
            MessageUtil.sendMsg2UI(
                this,
                AppConfig.MSG_STATE_START_FAILURE,
                getString(com.v2ray.ang.R.string.connection_error_vpn_interface)
            )
        }
        return false
    }

    /**
     * Configures the basic network settings for the VPN.
     * This includes IP addresses, routing rules, and DNS servers.
     *
     * @param builder The VPN Builder to configure
     */
    private fun configureNetworkSettings(builder: Builder) {
        val vpnConfig = SettingsManager.getCurrentVpnInterfaceAddressConfig()
        val bypassLan = SettingsManager.routingRulesetsBypassLan()
        val preferIpv6 = MmkvManager.decodeSettingsBool(AppConfig.PREF_PREFER_IPV6) == true

        // Configure IPv4 settings
        builder.setMtu(SettingsManager.getVpnMtu())
        builder.addAddress(vpnConfig.ipv4Client, 30)

        // Configure routing rules
        VpnRoutePlanner.ipv4Routes(bypassLan, AppConfig.ROUTED_IP_LIST).forEach {
            builder.addRoute(it.address, it.prefix)
        }

        // Configure IPv6 if enabled
        if (preferIpv6) {
            builder.addAddress(vpnConfig.ipv6Client, 126)
        }
        VpnRoutePlanner.ipv6Routes(preferIpv6, bypassLan).forEach {
            builder.addRoute(it.address, it.prefix)
        }

        // Configure DNS servers
        //if (MmkvManager.decodeSettingsBool(AppConfig.PREF_LOCAL_DNS_ENABLED) == true) {
        //  builder.addDnsServer(PRIVATE_VLAN4_ROUTER)
        //} else {
        SettingsManager.getVpnDnsServers().forEach {
            if (Utils.isPureIpAddress(it)) {
                builder.addDnsServer(it)
            }
        }

        builder.setSession(V2RayServiceManager.getRunningServerName())
    }

    /**
     * Configures platform-specific VPN features for different Android versions.
     *
     * @param builder The VPN Builder to configure
     */
    private fun configurePlatformFeatures(builder: Builder) {
        // Android P (API 28) and above: Configure network callbacks
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && !networkCallbackRegistered) {
            try {
                connectivity.requestNetwork(defaultNetworkRequest, defaultNetworkCallback)
                networkCallbackRegistered = true
            } catch (e: Exception) {
                Log.e(AppConfig.TAG, "Failed to request default network", e)
            }
        }

        // Android Q (API 29) and above: Configure metering and HTTP proxy
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            builder.setMetered(false)
            if (MmkvManager.decodeSettingsBool(AppConfig.PREF_APPEND_HTTP_PROXY)) {
                builder.setHttpProxy(ProxyInfo.buildDirectProxy(LOOPBACK, SettingsManager.getHttpPort()))
            }
        }
    }

    /**
     * Configures per-app proxy rules for the VPN builder.
     *
     * - If per-app proxy is not enabled, disallow the VPN service's own package.
     * - If no apps are selected, disallow the VPN service's own package.
     * - If bypass mode is enabled, disallow all selected apps (including self).
     * - If proxy mode is enabled, only allow the selected apps (excluding self).
     *
     * @param builder The VPN Builder to configure.
     */
    private fun configurePerAppProxy(builder: Builder) {
        val selfPackageName = BuildConfig.APPLICATION_ID
        val plan = VpnAppFilter.resolvePlan(
            selfPackageName = selfPackageName,
            whatsAppOnlyEnabled = MmkvManager.decodeSettingsBool(AppConfig.PREF_WHATSAPP_ONLY_ENABLED, false),
            allowWhatsApp = MmkvManager.decodeSettingsBool(AppConfig.PREF_WHATSAPP_ONLY_REGULAR, true),
            allowWhatsAppBusiness = MmkvManager.decodeSettingsBool(AppConfig.PREF_WHATSAPP_ONLY_BUSINESS, true),
            perAppProxyEnabled = MmkvManager.decodeSettingsBool(AppConfig.PREF_PER_APP_PROXY, false),
            perAppProxyPackages = MmkvManager.decodeSettingsStringSet(AppConfig.PREF_PER_APP_PROXY_SET),
            bypassApps = MmkvManager.decodeSettingsBool(AppConfig.PREF_BYPASS_APPS, false)
        )

        var configuredCount = 0
        plan.packages.forEach { packageName ->
            try {
                if (plan.allowOnly) {
                    builder.addAllowedApplication(packageName)
                } else {
                    builder.addDisallowedApplication(packageName)
                }
                configuredCount++
            } catch (e: PackageManager.NameNotFoundException) {
                Log.e(AppConfig.TAG, "Failed to configure app in VPN ($packageName): ${e.localizedMessage}", e)
            }
        }

        if (plan.allowOnly && configuredCount == 0) {
            Log.w(AppConfig.TAG, "No allowed apps were installed; disallowing self package to prevent VPN loop")
            try {
                builder.addDisallowedApplication(selfPackageName)
            } catch (e: PackageManager.NameNotFoundException) {
                Log.e(AppConfig.TAG, "Failed to disallow self package: ${e.localizedMessage}", e)
            }
        }
    }

    /**
     * Runs the tun2socks process.
     * Starts the tun2socks process with the appropriate parameters.
     */
    private fun runTun2socks() {
        val vpnInterface = mInterface ?: return
        //if (MmkvManager.decodeSettingsBool(AppConfig.PREF_USE_HEV_TUNNEL, true)) {
        tun2SocksService = TProxyService(
            context = applicationContext,
            vpnInterface = vpnInterface,
            isRunningProvider = { isRunning },
            restartCallback = { runTun2socks() }
        )

        tun2SocksService?.startTun2Socks()
        if (BuildConfig.DEBUG) {
            Log.d(AppConfig.DEBUG_TAG, "HevSocks5Tunnel start requested elapsedRealtime=${SystemClock.elapsedRealtime()}")
        }
    }

    /**
     * Stops the V2Ray service.
     * @param isForced Whether to force stop the service.
     */
    private fun stopV2Ray(isForced: Boolean = true) {
        stopRequested = true
        isRunning = false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && networkCallbackRegistered) {
            try {
                connectivity.unregisterNetworkCallback(defaultNetworkCallback)
            } catch (ignored: Exception) {
                // ignored
            } finally {
                networkCallbackRegistered = false
            }
        }
        reconnectHandler.removeCallbacks(reconnectAfterNetworkChange)
        lastAvailableNetwork = null
        currentUnderlyingNetwork = null

        tun2SocksService?.stopTun2Socks()
        tun2SocksService = null

        V2RayServiceManager.stopCoreLoop()

        if (isForced) {
            //stopSelf has to be called ahead of mInterface.close(). otherwise v2ray core cannot be stooped
            //It's strage but true.
            //This can be verified by putting stopself() behind and call stopLoop and startLoop
            //in a row for several times. You will find that later created v2ray core report port in use
            //which means the first v2ray core somehow failed to stop and release the port.
            stopSelf()

            try {
                mInterface?.close()
            } catch (e: Exception) {
                Log.e(AppConfig.TAG, "Failed to close VPN interface", e)
            } finally {
                mInterface = null
            }
        }
    }
}

