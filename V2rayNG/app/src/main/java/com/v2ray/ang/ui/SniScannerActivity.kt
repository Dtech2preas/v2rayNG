package com.v2ray.ang.ui

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.text.TextUtils
import android.util.Log
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import com.v2ray.ang.AppConfig
import com.v2ray.ang.R
import com.v2ray.ang.dto.ProfileItem
import com.v2ray.ang.extension.toast
import com.v2ray.ang.fmt.VlessFmt
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.handler.V2RayServiceManager
import com.v2ray.ang.util.MessageUtil
import com.v2ray.ang.util.SniScannerUtil
import kotlinx.coroutines.*

class SniScannerActivity : BaseActivity() {

    private lateinit var etConfig: EditText
    private lateinit var etHosts: EditText
    private lateinit var btnStart: Button
    private lateinit var btnStop: Button
    private lateinit var tvResults: TextView
    private lateinit var tvStatus: TextView

    private var isScanning = false
    private var scanJob: Job? = null
    private val tempGuid = "sni_scanner_temp_profile"

    // To verify "Original" logic, we capture the original selected server to restore it later
    private var originalSelectedServer: String? = null

    // Defer for service connection
    private var connectedDeferred: CompletableDeferred<Boolean>? = null
    // Defer for ping result
    private var pingResultDeferred: CompletableDeferred<Long>? = null
    private var receiverRegistered = false

    // Broadcast Receiver
    private val mMsgReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            when (intent?.getIntExtra("key", 0)) {
                AppConfig.MSG_STATE_RUNNING, AppConfig.MSG_STATE_START_SUCCESS -> {
                    connectedDeferred?.complete(true)
                }
                AppConfig.MSG_STATE_START_FAILURE -> {
                    connectedDeferred?.complete(false)
                    intent.getStringExtra("content")?.takeIf { it.isNotBlank() }?.let {
                        appendLog("Engine start failed: $it")
                    }
                }
                AppConfig.MSG_MEASURE_DELAY_SUCCESS -> {
                    val content = intent.getSerializableExtra("content") as? String
                    onDelaySuccess(content)
                }
            }
        }
    }

    private val requestVpnPermission = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (it.resultCode == RESULT_OK) {
            startScan()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_sni_scanner)

        etConfig = findViewById(R.id.et_config)
        etHosts = findViewById(R.id.et_hosts)
        btnStart = findViewById(R.id.btn_start)
        btnStop = findViewById(R.id.btn_stop)
        tvResults = findViewById(R.id.tv_results)
        tvStatus = findViewById(R.id.tv_status)

        btnStart.setOnClickListener {
            prepareStartScan()
        }

        btnStop.setOnClickListener {
            stopScan()
        }
    }

    override fun onDestroy() {
        cleanupScan(stopVpn = isScanning)
        super.onDestroy()
    }

    private fun prepareStartScan() {
        val intent = VpnService.prepare(this)
        if (intent == null) {
            startScan()
        } else {
            requestVpnPermission.launch(intent)
        }
    }

    private fun startScan() {
        if (isScanning) return

        val configStr = etConfig.text.toString().trim()
        val hostsStr = etHosts.text.toString().trim()

        if (TextUtils.isEmpty(configStr)) {
            toast("Please enter a Base VLESS Config")
            return
        }
        if (TextUtils.isEmpty(hostsStr)) {
            toast("Please enter at least one Host")
            return
        }

        // Parse Base Config
        val baseProfile: ProfileItem? = if (configStr.startsWith(AppConfig.VLESS)) {
             VlessFmt.parse(configStr)
        } else {
            null
        }

        if (baseProfile == null) {
            toast("Invalid VLESS Config")
            return
        }

        val hosts = SniScannerUtil.parseHosts(hostsStr)
        if (hosts.isEmpty()) {
            toast("No valid hosts found")
            return
        }

        // Save original selection
        originalSelectedServer = MmkvManager.getSelectServer()

        isScanning = true
        updateUIState(true)
        tvResults.text = "" // Clear previous results
        tvStatus.text = "Status: Preparing..."

        // Register Receiver
        val filter = IntentFilter(AppConfig.BROADCAST_ACTION_ACTIVITY)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(mMsgReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(mMsgReceiver, filter)
        }
        receiverRegistered = true

        scanJob = lifecycleScope.launch(Dispatchers.Main) {
            appendLog("Starting Scan with ${hosts.size} hosts...")

            for (host in hosts) {
                if (!isScanning) break

                appendLog("Testing host=$host sni=$host server=${baseProfile.server}:${baseProfile.serverPort}")
                updateStatus(host, "Preparing...")
                delay(1000) // Visual Delay

                val currentProfile = SniScannerUtil.profileForHostCandidate(baseProfile, host)

                MmkvManager.encodeServerConfig(tempGuid, currentProfile)
                MmkvManager.setSelectServer(tempGuid)

                if (!stopScannerEngine(host)) {
                    appendLog("Could not stop the previous engine; ending scan.")
                    break
                }

                updateStatus(host, "Connecting...")
                connectedDeferred = CompletableDeferred()
                if (!V2RayServiceManager.startVService(this@SniScannerActivity)) {
                    connectedDeferred?.complete(false)
                }

                val isConnected = withTimeoutOrNull(15_000L) {
                    connectedDeferred?.await()
                }

                if (isConnected == true) {
                    updateStatus(host, "Connected. Stabilizing...")
                    delay(2000) // Wait for key icon / stabilization

                    updateStatus(host, "Pinging...")
                    pingResultDeferred = CompletableDeferred()
                    MessageUtil.sendMsg2Service(this@SniScannerActivity, AppConfig.MSG_MEASURE_DELAY, "")

                    val ping = withTimeoutOrNull(5000) {
                        pingResultDeferred?.await()
                    }

                    if (ping != null && ping >= 0) {
                        updateStatus(host, "Success: ${ping}ms")
                        tvResults.append("$host (${ping}ms)\n")
                    } else {
                         updateStatus(host, "Ping Failed/Timeout")
                    }
                } else {
                    updateStatus(host, "Connection Failed")
                }

                // Wait a bit to let user see result
                delay(1000)

                if (!stopScannerEngine(host)) {
                    appendLog("Could not stop the test engine; ending scan.")
                    break
                }
            }

            isScanning = false
            cleanupScan(stopVpn = false)
            tvStatus.text = "Status: Scan Finished."
            appendLog("Scan Finished.")
        }
    }

    private suspend fun stopScannerEngine(host: String): Boolean {
        if (!V2RayServiceManager.isRunning()) return true

        updateStatus(host, "Stopping engine...")
        V2RayServiceManager.stopVService(this)
        return withTimeoutOrNull(10_000L) {
            while (V2RayServiceManager.isRunning()) {
                delay(100L)
            }
            true
        } == true
    }

    private fun updateStatus(host: String, status: String) {
        tvStatus.text = "Testing: $host\nStatus: $status"
    }

    // Called from Receiver
    private fun onDelaySuccess(content: String?) {
        if (pingResultDeferred?.isActive == true) {
            pingResultDeferred?.complete(SniScannerUtil.parseDelayMillis(content) ?: -1L)
        }
    }

    private fun stopScan() {
        isScanning = false
        scanJob?.cancel()
        cleanupScan(stopVpn = true)
    }

    private fun cleanupScan(stopVpn: Boolean) {
        isScanning = false
        scanJob?.cancel()
        updateUIState(false)
        tvStatus.text = if (stopVpn) "Status: Stopped by user" else "Status: Scan stopped"
        pingResultDeferred?.cancel()
        connectedDeferred?.cancel()

        if (stopVpn) {
            V2RayServiceManager.stopVService(this)
        }
        originalSelectedServer?.let { MmkvManager.setSelectServer(it) }
        MmkvManager.removeServer(tempGuid)
        if (receiverRegistered) {
            try {
                unregisterReceiver(mMsgReceiver)
            } catch (e: IllegalArgumentException) {
                // Receiver was already unregistered.
            }
            receiverRegistered = false
        }
    }

    override fun onStop() {
        if (isFinishing) {
            cleanupScan(stopVpn = isScanning)
        }
        super.onStop()
    }

    private fun updateUIState(scanning: Boolean) {
        btnStart.isEnabled = !scanning
        btnStop.isEnabled = scanning
        etConfig.isEnabled = !scanning
        etHosts.isEnabled = !scanning
    }

    private fun appendLog(msg: String) {
        Log.d("SniScanner", msg)
    }
}
