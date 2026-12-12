package com.v2ray.ang.handler

import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.VpnService
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import com.v2ray.ang.AppConfig
import com.v2ray.ang.BuildConfig
import com.v2ray.ang.R
import com.v2ray.ang.dto.EConfigType
import com.v2ray.ang.dto.ProfileItem
import com.v2ray.ang.extension.toast
import com.v2ray.ang.service.CustomPayloadSocksProxy
import com.v2ray.ang.service.ServiceControl
import com.v2ray.ang.service.V2RayProxyOnlyService
import com.v2ray.ang.service.V2RayVpnService
import com.v2ray.ang.util.ConnectionDiagnostics
import com.v2ray.ang.util.MessageUtil
import com.v2ray.ang.util.ProxyPayload
import com.v2ray.ang.util.Utils
import go.Seq
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import libv2ray.CoreCallbackHandler
import libv2ray.CoreController
import libv2ray.Libv2ray
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.lang.ref.SoftReference
import java.net.Socket

object V2RayServiceManager {

    data class RunningConnectionDetails(
        val profileName: String,
        val endpoint: String?,
        val network: String?,
        val host: String?,
        val sni: String?,
        val path: String?
    )

    private val coreController: CoreController = Libv2ray.newCoreController(CoreCallback())
    private val mMsgReceive = ReceiveMessageHandler()
    @Volatile
    private var currentConfig: ProfileItem? = null
    @Volatile
    private var runningConnectionDetails: RunningConnectionDetails? = null
    @Volatile
    private var stopLoopJob: Job? = null
    var startTime: Long = 0
    private var timeMonitorJob: Job? = null
    private var networkRestartJob: Job? = null

    var serviceControl: SoftReference<ServiceControl>? = null
        set(value) {
            field = value
            Seq.setContext(value?.get()?.getService()?.applicationContext)
            Libv2ray.initCoreEnv(Utils.userAssetPath(value?.get()?.getService()), Utils.getDeviceIdForXUDPBaseKey())
        }

    /**
     * Starts the V2Ray service from a toggle action.
     * @param context The context from which the service is started.
     * @return True if the service was started successfully, false otherwise.
     */
    fun startVServiceFromToggle(context: Context): Boolean {
        if (MmkvManager.getSelectServer().isNullOrEmpty()) {
            context.toast(R.string.app_tile_first_use)
            return false
        }
        return startContextService(context)
    }

    /**
     * Starts the V2Ray service.
     * @param context The context from which the service is started.
     * @param guid The GUID of the server configuration to use (optional).
     */
    fun startVService(context: Context, guid: String? = null): Boolean {
        if (guid != null) {
            MmkvManager.setSelectServer(guid)
        }
        return startContextService(context)
    }

    /**
     * Stops the V2Ray service.
     * @param context The context from which the service is stopped.
     */
    fun stopVService(context: Context) {
        networkRestartJob?.cancel()
        context.toast(R.string.toast_services_stop)
        MessageUtil.sendMsg2Service(context, AppConfig.MSG_STATE_STOP, "")
    }

    fun restartVService(context: Context) {
        MessageUtil.sendMsg2Service(context, AppConfig.MSG_STATE_RESTART, "")
    }

    /**
     * Checks if the V2Ray service is running.
     * @return True if the service is running, false otherwise.
     */
    fun isRunning() = coreController.isRunning

    fun getRunningProfile(): ProfileItem? = currentConfig.takeIf { coreController.isRunning }

    fun getRunningConnectionDetails(): RunningConnectionDetails? =
        runningConnectionDetails.takeIf { coreController.isRunning }

    /**
     * Gets the name of the currently running server.
     * @return The name of the running server.
     */
    fun getRunningServerName() = currentConfig?.remarks.orEmpty()

    /**
     * Starts the context service for V2Ray.
     * Chooses between VPN service or Proxy-only service based on user settings.
     * @param context The context from which the service is started.
     */
    private fun startContextService(context: Context): Boolean {
        if (coreController.isRunning) {
            return true
        }
        val guid = MmkvManager.getSelectServer()
            ?: return reportStartFailure(context, R.string.connection_error_no_profile)
        val config = MmkvManager.decodeServerConfig(guid)
            ?: return reportStartFailure(context, R.string.connection_error_invalid_profile)
        if (config.configType != EConfigType.CUSTOM
            && config.configType != EConfigType.POLICYGROUP
            && !Utils.isValidUrl(config.server)
            && !Utils.isPureIpAddress(config.server.orEmpty())
        ) return reportStartFailure(context, R.string.connection_error_invalid_profile)
//        val result = V2rayConfigUtil.getV2rayConfig(context, guid)
//        if (!result.status) return

        if (MmkvManager.decodeSettingsBool(AppConfig.PREF_PROXY_SHARING)) {
            context.toast(R.string.toast_warning_pref_proxysharing_short)
        } else {
            context.toast(R.string.toast_services_start)
        }
        val intent = if ((MmkvManager.decodeSettingsString(AppConfig.PREF_MODE) ?: AppConfig.VPN) == AppConfig.VPN) {
            Intent(context.applicationContext, V2RayVpnService::class.java)
        } else {
            Intent(context.applicationContext, V2RayProxyOnlyService::class.java)
        }
        return try {
            if (BuildConfig.DEBUG) {
                Log.d(AppConfig.DEBUG_TAG, "startForegroundService requested elapsedRealtime=${SystemClock.elapsedRealtime()}")
            }
            ContextCompat.startForegroundService(context, intent)
            true
        } catch (e: Exception) {
            Log.e(AppConfig.TAG, "Failed to start V2Ray foreground service", e)
            reportStartFailure(context, R.string.connection_error_generic)
        }
    }

    private fun reportStartFailure(context: Context, messageRes: Int): Boolean {
        MessageUtil.sendMsg2UI(context, AppConfig.MSG_STATE_START_FAILURE, context.getString(messageRes))
        return false
    }

    /**
     * Refer to the official documentation for [registerReceiver](https://developer.android.com/reference/androidx/core/content/ContextCompat#registerReceiver(android.content.Context,android.content.BroadcastReceiver,android.content.IntentFilter,int):
     * `registerReceiver(Context, BroadcastReceiver, IntentFilter, int)`.
     * Starts the V2Ray core service.
     */
    fun startCoreLoop(): Boolean {
        if (coreController.isRunning) {
            return false
        }

        val service = getService() ?: return false
        val guid = MmkvManager.getSelectServer()
            ?: return reportStartFailure(service, R.string.connection_error_no_profile)
        val config = MmkvManager.decodeServerConfig(guid)
            ?: return reportStartFailure(service, R.string.connection_error_invalid_profile)
        val payloadProxyPort = try {
            if (!config.customPayload.isNullOrBlank() && !ProxyPayload.isWebSocketPayload(config)) {
                val protectSocket: (Socket) -> Boolean = { socket ->
                    val vpnService = service as? VpnService
                    vpnService == null || vpnService.protect(socket)
                }
                CustomPayloadSocksProxy.start(config, protectSocket)
            } else {
                CustomPayloadSocksProxy.stop()
                null
            }
        } catch (e: Exception) {
            Log.e(AppConfig.TAG, "Failed to start custom payload proxy", e)
            return reportStartFailure(service, R.string.connection_error_config)
        }
        val result = V2rayConfigManager.getV2rayConfig(service, guid, payloadProxyPort)
        if (!result.status) {
            CustomPayloadSocksProxy.stop()
            return reportStartFailure(service, R.string.connection_error_config)
        }

        try {
            val mFilter = IntentFilter(AppConfig.BROADCAST_ACTION_SERVICE)
            mFilter.addAction(Intent.ACTION_SCREEN_ON)
            mFilter.addAction(Intent.ACTION_SCREEN_OFF)
            mFilter.addAction(Intent.ACTION_USER_PRESENT)
            ContextCompat.registerReceiver(service, mMsgReceive, mFilter, Utils.receiverFlags())
        } catch (e: Exception) {
            Log.e(AppConfig.TAG, "Failed to register broadcast receiver", e)
            CustomPayloadSocksProxy.stop()
            return reportStartFailure(service, R.string.connection_error_generic)
        }

        try {
            if (MmkvManager.decodeSettingsBool(AppConfig.PREF_VERBOSE_DEBUG_LOGGING, false)) {
                logSanitizedOutbounds(result.content)
            }
            if (BuildConfig.DEBUG) {
                Log.d(AppConfig.DEBUG_TAG, "Starting Xray core elapsedRealtime=${SystemClock.elapsedRealtime()}")
            }
            coreController.startLoop(result.content)
            if (BuildConfig.DEBUG) {
                Log.d(AppConfig.DEBUG_TAG, "Xray core start returned isRunning=${coreController.isRunning} elapsedRealtime=${SystemClock.elapsedRealtime()}")
            }
        } catch (e: Exception) {
            Log.e(AppConfig.TAG, "Failed to start Core loop", e)
            stopCoreLoop()
            return reportStartFailure(
                service,
                ConnectionDiagnostics.hintResource(e.toString()) ?: R.string.connection_error_core
            )
        }

        if (coreController.isRunning == false) {
            stopCoreLoop()
            return reportStartFailure(service, R.string.connection_error_core)
        }

        val activeConfig = ProxyPayload.toWebSocketProfile(config) ?: config
        currentConfig = activeConfig
        runningConnectionDetails = buildRunningConnectionDetails(activeConfig, result.content)

        try {
            MessageUtil.sendMsg2UI(service, AppConfig.MSG_STATE_START_SUCCESS, "")
            NotificationManager.showNotification(currentConfig)
            NotificationManager.startSpeedNotification(currentConfig)
            startTime = SystemClock.elapsedRealtime()

            // Initialize time balance if needed
            var balance = MmkvManager.getTimeBalance()
            if (balance <= 0) {
                balance = 120000 // 2 minutes
                MmkvManager.setTimeBalance(balance)
                service.toast("Cycle started: 2 mins free")
            }

            // Start time monitor
            startTimeMonitor(service)

            PluginServiceManager.runPlugin(service, config, result.socksPort)
        } catch (e: Exception) {
            Log.e(AppConfig.TAG, "Failed to startup service", e)
            stopCoreLoop()
            return reportStartFailure(service, R.string.connection_error_generic)
        }
        return true
    }

    private fun startTimeMonitor(context: Context) {
        timeMonitorJob?.cancel()
        timeMonitorJob = CoroutineScope(Dispatchers.IO).launch {
            while (isActive && coreController.isRunning) {
                delay(1000)
                var balance = MmkvManager.getTimeBalance()
                balance -= 1000
                if (balance < 0) balance = 0
                MmkvManager.setTimeBalance(balance)

                if (balance <= 0) {
                    launch(Dispatchers.Main) {
                        context.toast("Time Expired")
                        stopVService(context)
                    }
                    break
                }
            }
        }
    }

    private fun logSanitizedOutbounds(config: String) {
        try {
            val outbounds = JSONObject(config).optJSONArray("outbounds") ?: return
            redactDiagnosticSecrets(outbounds)
            Log.d(AppConfig.DEBUG_TAG, "Sanitized Xray outbounds: $outbounds")
        } catch (e: JSONException) {
            Log.w(AppConfig.DEBUG_TAG, "Unable to parse generated Xray outbounds for diagnostics", e)
        }
    }

    private fun redactDiagnosticSecrets(value: Any?) {
        when (value) {
            is JSONObject -> {
                val keys = value.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    if (key.equals("id", true) || key.equals("uuid", true) ||
                        key.contains("password", true) || key.contains("secret", true) ||
                        key.contains("token", true)
                    ) {
                        value.put(key, "<redacted>")
                    } else {
                        redactDiagnosticSecrets(value.opt(key))
                    }
                }
            }
            is JSONArray -> {
                for (index in 0 until value.length()) {
                    redactDiagnosticSecrets(value.opt(index))
                }
            }
        }
    }

    private fun buildRunningConnectionDetails(profile: ProfileItem, config: String): RunningConnectionDetails {
        val root = try {
            JSONObject(config)
        } catch (e: JSONException) {
            Log.w(AppConfig.TAG, "Unable to parse active config for runtime details", e)
            return RunningConnectionDetails(profile.remarks, null, null, null, null, null)
        }
        val outbound = root.optJSONArray("outbounds")?.optJSONObject(0)
        val settings = outbound?.optJSONObject("settings")
        val vnext = settings?.optJSONArray("vnext")?.optJSONObject(0)
        val server = settings?.optJSONArray("servers")?.optJSONObject(0)
        val endpointHost = vnext?.optString("address")?.takeIf { it.isNotBlank() }
            ?: server?.optString("address")?.takeIf { it.isNotBlank() }
        val endpointPort = when {
            vnext?.has("port") == true -> vnext.optInt("port").toString()
            server?.has("port") == true -> server.optInt("port").toString()
            else -> null
        }
        val streamSettings = outbound?.optJSONObject("streamSettings")
        val wsSettings = streamSettings?.optJSONObject("wsSettings")
            ?: streamSettings?.optJSONObject("httpupgradeSettings")
            ?: streamSettings?.optJSONObject("xhttpSettings")
        val httpSettings = streamSettings?.optJSONObject("httpSettings")
        val tcpHeaders = streamSettings?.optJSONObject("tcpSettings")
            ?.optJSONObject("header")
            ?.optJSONObject("request")
            ?.optJSONObject("headers")
        val grpcSettings = streamSettings?.optJSONObject("grpcSettings")
        val kcpSettings = streamSettings?.optJSONObject("kcpSettings")
        val tlsSettings = streamSettings?.optJSONObject("tlsSettings")
            ?: streamSettings?.optJSONObject("realitySettings")

        return RunningConnectionDetails(
            profileName = profile.remarks,
            endpoint = if (endpointHost != null && endpointPort != null) "$endpointHost:$endpointPort" else null,
            network = streamSettings?.optString("network")?.takeIf { it.isNotBlank() },
            host = wsSettings?.optString("host")?.takeIf { it.isNotBlank() }
                ?: httpSettings?.optJSONArray("host")?.optString(0)?.takeIf { it.isNotBlank() }
                ?: tcpHeaders?.optJSONArray("Host")?.optString(0)?.takeIf { it.isNotBlank() }
                ?: grpcSettings?.optString("authority")?.takeIf { it.isNotBlank() }
                ?: kcpSettings?.optJSONObject("header")?.optString("domain")?.takeIf { it.isNotBlank() },
            sni = tlsSettings?.optString("serverName")?.takeIf { it.isNotBlank() },
            path = wsSettings?.optString("path")?.takeIf { it.isNotBlank() }
                ?: httpSettings?.optString("path")?.takeIf { it.isNotBlank() }
                ?: streamSettings?.optJSONObject("tcpSettings")
                    ?.optJSONObject("header")
                    ?.optJSONObject("request")
                    ?.optJSONArray("path")
                    ?.optString(0)
                    ?.takeIf { it.isNotBlank() }
                ?: grpcSettings?.optString("serviceName")?.takeIf { it.isNotBlank() }
        )
    }

    /**
     * Stops the V2Ray core service.
     * Unregisters broadcast receivers, stops notifications, and shuts down plugins.
     * @return True if the core was stopped successfully, false otherwise.
     */
    fun stopCoreLoop(): Boolean {
        CustomPayloadSocksProxy.stop()
        val service = getService() ?: return false

        timeMonitorJob?.cancel()
        if (coreController.isRunning) {
            if (stopLoopJob?.isActive != true) {
                stopLoopJob = CoroutineScope(Dispatchers.IO).launch {
                    try {
                        coreController.stopLoop()
                    } catch (e: Exception) {
                        Log.e(AppConfig.TAG, "Failed to stop V2Ray loop", e)
                    } finally {
                        val stopped = withTimeoutOrNull(5_000L) {
                            while (coreController.isRunning) {
                                delay(50L)
                            }
                            true
                        } == true
                        if (stopped) {
                            currentConfig = null
                            runningConnectionDetails = null
                            MessageUtil.sendMsg2UI(service, AppConfig.MSG_STATE_STOP_SUCCESS, "")
                        } else {
                            Log.e(AppConfig.TAG, "Xray core still reports running after stopLoop")
                        }
                    }
                }
            }
        } else {
            currentConfig = null
            runningConnectionDetails = null
            MessageUtil.sendMsg2UI(service, AppConfig.MSG_STATE_STOP_SUCCESS, "")
        }

        NotificationManager.cancelNotification()
        startTime = 0

        try {
            service.unregisterReceiver(mMsgReceive)
        } catch (e: Exception) {
            Log.e(AppConfig.TAG, "Failed to unregister broadcast receiver", e)
        }
        PluginServiceManager.stopPlugin()

        return true
    }

    /**
     * Reads and resets bytes accumulated for a given tag and link since the previous query.
     * @param tag The tag to query.
     * @param link The link to query.
     * @return Bytes accumulated since the previous query, or zero when no counter is available.
     */
    fun queryStats(tag: String, link: String): Long {
        return coreController.queryStats(tag, link)
    }

    /**
     * Measures the connection delay for the current V2Ray configuration.
     * Tests with primary URL first, then falls back to alternative URL if needed.
     * Also fetches remote IP information if the delay test was successful.
     */
    private fun measureV2rayDelay() {
        if (coreController.isRunning == false) {
            return
        }

        CoroutineScope(Dispatchers.IO).launch {
            val service = getService() ?: return@launch
            var time = -1L
            var errorMessage = ""

            try {
                time = coreController.measureDelay(SettingsManager.getDelayTestUrl())
            } catch (e: Exception) {
                Log.e(AppConfig.TAG, "Failed to measure delay with primary URL", e)
                errorMessage = diagnosticText(e)
            }
            if (time == -1L) {
                try {
                    time = coreController.measureDelay(SettingsManager.getDelayTestUrl(true))
                } catch (e: Exception) {
                    Log.e(AppConfig.TAG, "Failed to measure delay with alternative URL", e)
                    errorMessage = diagnosticText(e)
                }
            }

            val result = if (time >= 0) {
                MessageUtil.sendMsg2UI(service, AppConfig.MSG_CONNECTION_PROBE_RESULT, true)
                service.getString(R.string.connection_test_available, time)
            } else {
                MessageUtil.sendMsg2UI(service, AppConfig.MSG_CONNECTION_PROBE_RESULT, false)
                val hintResource = ConnectionDiagnostics.hintResource(errorMessage)
                if (hintResource != null) {
                    MessageUtil.sendMsg2UI(
                        service,
                        AppConfig.MSG_CONNECTION_DIAGNOSTIC_HINT,
                        service.getString(hintResource)
                    )
                    service.getString(hintResource)
                } else {
                    service.getString(R.string.connection_test_error, errorMessage)
                }
            }
            MessageUtil.sendMsg2UI(service, AppConfig.MSG_MEASURE_DELAY_SUCCESS, result)

            // Only fetch IP info if the delay test was successful
            if (time >= 0) {
                SpeedtestManager.getRemoteIPInfo()?.let { ip ->
                    MessageUtil.sendMsg2UI(service, AppConfig.MSG_MEASURE_DELAY_SUCCESS, "$result\n$ip")
                }
            }
        }
    }

    private fun diagnosticText(error: Throwable): String =
        generateSequence(error) { it.cause }
            .mapNotNull { it.message }
            .joinToString(" ")

    /**
     * Gets the current service instance.
     * @return The current service instance, or null if not available.
     */
    private fun getService(): Service? {
        return serviceControl?.get()?.getService()
    }

    /**
     * Core callback handler implementation for handling V2Ray core events.
     * Handles startup, shutdown, socket protection, and status emission.
     */
    private class CoreCallback : CoreCallbackHandler {
        /**
         * Called when V2Ray core starts up.
         * @return 0 for success, any other value for failure.
         */
        override fun startup(): Long {
            return 0
        }

        /**
         * Called when V2Ray core shuts down.
         * @return 0 for success, any other value for failure.
         */
        override fun shutdown(): Long {
            val serviceControl = serviceControl?.get() ?: return -1
            return try {
                serviceControl.stopService()
                0
            } catch (e: Exception) {
                Log.e(AppConfig.TAG, "Failed to stop service in callback", e)
                -1
            }
        }

        /**
         * Called when V2Ray core emits status information.
         * @param l Status code.
         * @param s Status message.
         * @return Always returns 0.
         */
        override fun onEmitStatus(l: Long, s: String?): Long {
            val hintResource = ConnectionDiagnostics.hintResource(s) ?: return 0
            val service = getService() ?: return 0
            MessageUtil.sendMsg2UI(
                service,
                AppConfig.MSG_CONNECTION_DIAGNOSTIC_HINT,
                service.getString(hintResource)
            )
            return 0
        }
    }

    /**
     * Broadcast receiver for handling messages sent to the service.
     * Handles registration, service control, and screen events.
     */
    private class ReceiveMessageHandler : BroadcastReceiver() {
        /**
         * Handles received broadcast messages.
         * Processes service control messages and screen state changes.
         * @param ctx The context in which the receiver is running.
         * @param intent The intent being received.
         */
        override fun onReceive(ctx: Context?, intent: Intent?) {
            val serviceControl = serviceControl?.get() ?: return
            when (intent?.getIntExtra("key", 0)) {
                AppConfig.MSG_REGISTER_CLIENT -> {
                    if (coreController.isRunning) {
                        MessageUtil.sendMsg2UI(serviceControl.getService(), AppConfig.MSG_STATE_RUNNING, "")
                    } else {
                        MessageUtil.sendMsg2UI(serviceControl.getService(), AppConfig.MSG_STATE_NOT_RUNNING, "")
                    }
                }

                AppConfig.MSG_UNREGISTER_CLIENT -> {
                    // nothing to do
                }

                AppConfig.MSG_STATE_START -> {
                    // nothing to do
                }

                AppConfig.MSG_STATE_STOP -> {
                    Log.i(AppConfig.TAG, "Stop Service")
                    serviceControl.stopService()
                }

                AppConfig.MSG_STATE_RESTART -> {
                    Log.i(AppConfig.TAG, "Restart Service")
                    val service = serviceControl.getService()
                    val context = service.applicationContext
                    networkRestartJob?.cancel()
                    MessageUtil.sendMsg2UI(
                        service,
                        AppConfig.MSG_STATE_RESTART,
                        service.getString(R.string.connection_reconnecting)
                    )
                    networkRestartJob = CoroutineScope(Dispatchers.Main).launch {
                        serviceControl.stopService()
                        val stopped = withTimeoutOrNull(10_000L) {
                            stopLoopJob?.join()
                            while (coreController.isRunning) {
                                delay(100L)
                            }
                            true
                        } == true
                        if (stopped) {
                            startVService(context)
                        } else if (coreController.isRunning) {
                            MessageUtil.sendMsg2UI(context, AppConfig.MSG_STATE_RUNNING, "")
                            MessageUtil.sendMsg2UI(
                                context,
                                AppConfig.MSG_CONNECTION_DIAGNOSTIC_HINT,
                                context.getString(R.string.connection_error_restart_timeout)
                            )
                        } else {
                            reportStartFailure(context, R.string.connection_error_core)
                        }
                    }
                }

                AppConfig.MSG_MEASURE_DELAY -> {
                    measureV2rayDelay()
                }
            }

            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF -> {
                    Log.i(AppConfig.TAG, "SCREEN_OFF, stop querying stats")
                    NotificationManager.stopSpeedNotification(currentConfig)
                }

                Intent.ACTION_SCREEN_ON -> {
                    Log.i(AppConfig.TAG, "SCREEN_ON, start querying stats")
                    NotificationManager.startSpeedNotification(currentConfig)
                }
            }
        }
    }
}