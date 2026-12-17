package com.v2ray.ang.ui

import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.VpnService
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.gson.Gson
import com.v2ray.ang.AppConfig
import com.v2ray.ang.R
import com.v2ray.ang.dto.EConfigType
import com.v2ray.ang.dto.ProfileItem
import com.v2ray.ang.extension.toast
import com.v2ray.ang.fmt.ShadowsocksFmt
import com.v2ray.ang.fmt.TrojanFmt
import com.v2ray.ang.fmt.VlessFmt
import com.v2ray.ang.fmt.VmessFmt
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.handler.V2RayServiceManager
import com.v2ray.ang.util.MessageUtil
import com.v2ray.ang.util.SniScannerUtil
import com.v2ray.ang.util.SniScannerUtil.SavedScannerState
import com.v2ray.ang.util.SniScannerUtil.ScanResultItem
import com.v2ray.ang.util.Utils
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

class SniScannerActivity : BaseActivity() {

    private lateinit var btnBack: Button
    private lateinit var btnReset: Button
    private lateinit var btnToggleSetup: Button
    private lateinit var layoutSetupContent: LinearLayout
    private lateinit var btnUseActive: Button
    private lateinit var btnPasteConfig: Button
    private lateinit var etConfig: EditText
    private lateinit var tvAddressCount: TextView
    private lateinit var btnPasteAddresses: Button
    private lateinit var btnClearAddresses: Button
    private lateinit var etServerAddresses: EditText
    private lateinit var btnStart: Button
    private lateinit var btnStop: Button
    private lateinit var progressScan: ProgressBar
    private lateinit var tvProgressSummary: TextView
    private lateinit var tvStatus: TextView
    private lateinit var btnTabResults: Button
    private lateinit var btnTabLog: Button
    private lateinit var btnCopyAll: Button
    private lateinit var rvResults: RecyclerView
    private lateinit var scrollLog: ScrollView
    private lateinit var tvResults: TextView

    private val gson = Gson()
    private val resultItems = mutableListOf<ScanResultItem>()
    private lateinit var resultAdapter: ScanResultAdapter

    private var isScanning = false
    private var scanJob: Job? = null
    private val tempGuid = "sni_scanner_temp_profile"
    private var originalSelectedServer: String? = null
    private var activeBaseProfile: ProfileItem? = null

    private var nextIndex = 0
    private var totalCount = 0
    private var suppressTextWatcher = false

    @Volatile
    private var currentAttemptId = 0L
    private var connectedDeferred: CompletableDeferred<Boolean>? = null
    private var pingResultDeferred: CompletableDeferred<Long>? = null
    private var receiverRegistered = false

    private val mMsgReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            val attemptId = currentAttemptId
            when (intent?.getIntExtra("key", 0)) {
                AppConfig.MSG_STATE_RUNNING, AppConfig.MSG_STATE_START_SUCCESS -> {
                    if (attemptId == currentAttemptId) {
                        connectedDeferred?.complete(true)
                    }
                }
                AppConfig.MSG_STATE_START_FAILURE -> {
                    if (attemptId == currentAttemptId) {
                        connectedDeferred?.complete(false)
                        intent.getStringExtra("content")?.takeIf { it.isNotBlank() }?.let {
                            appendLog("Engine start failed: $it")
                        }
                    }
                }
                AppConfig.MSG_MEASURE_DELAY_SUCCESS -> {
                    if (attemptId == currentAttemptId) {
                        val content = intent.getSerializableExtra("content") as? String
                        onDelaySuccess(content)
                    }
                }
            }
        }
    }

    private val requestVpnPermission =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            if (it.resultCode == RESULT_OK) {
                startScan()
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_sni_scanner)

        bindViews()
        setupListeners()
        restoreSavedState()
        updateAddressCountBadge()
        updateProgressUi()
    }

    private fun bindViews() {
        btnBack = findViewById(R.id.btn_back)
        btnReset = findViewById(R.id.btn_reset)
        btnToggleSetup = findViewById(R.id.btn_toggle_setup)
        layoutSetupContent = findViewById(R.id.layout_setup_content)
        btnUseActive = findViewById(R.id.btn_use_active)
        btnPasteConfig = findViewById(R.id.btn_paste_config)
        etConfig = findViewById(R.id.et_config)
        tvAddressCount = findViewById(R.id.tv_address_count)
        btnPasteAddresses = findViewById(R.id.btn_paste_addresses)
        btnClearAddresses = findViewById(R.id.btn_clear_addresses)
        etServerAddresses = findViewById(R.id.et_server_addresses)
        btnStart = findViewById(R.id.btn_start)
        btnStop = findViewById(R.id.btn_stop)
        progressScan = findViewById(R.id.progress_scan)
        tvProgressSummary = findViewById(R.id.tv_progress_summary)
        tvStatus = findViewById(R.id.tv_status)
        btnTabResults = findViewById(R.id.btn_tab_results)
        btnTabLog = findViewById(R.id.btn_tab_log)
        btnCopyAll = findViewById(R.id.btn_copy_all)
        rvResults = findViewById(R.id.rv_results)
        scrollLog = findViewById(R.id.scroll_log)
        tvResults = findViewById(R.id.tv_results)

        resultAdapter = ScanResultAdapter(
            items = resultItems,
            onCopy = { item ->
                copyToClipboard("Server Address", item.address)
                toast("Copied ${item.address}")
            },
            onApply = { item ->
                applyWorkingResult(item)
            }
        )
        rvResults.layoutManager = LinearLayoutManager(this)
        rvResults.adapter = resultAdapter
    }

    private fun setupListeners() {
        btnBack.setOnClickListener { finish() }

        btnReset.setOnClickListener {
            if (isScanning) {
                stopScan()
            }
            nextIndex = 0
            totalCount = 0
            resultItems.clear()
            resultAdapter.notifyDataSetChanged()
            tvResults.text = ""
            tvStatus.text = "Idle"
            setSetupExpanded(true)
            updateProgressUi()
            saveScannerState()
            toast("Scanner progress cleared")
        }

        btnToggleSetup.setOnClickListener {
            val isVisible = layoutSetupContent.visibility == View.VISIBLE
            setSetupExpanded(!isVisible)
        }

        btnUseActive.setOnClickListener {
            val selectedGuid = MmkvManager.getSelectServer()
            val profile = selectedGuid?.let { MmkvManager.decodeServerConfig(it) }
            if (profile == null) {
                toast("No active server selected")
                return@setOnClickListener
            }
            activeBaseProfile = profile
            suppressTextWatcher = true
            etConfig.setText("$ACTIVE_PROFILE_PREFIX${profile.remarks}")
            suppressTextWatcher = false
            nextIndex = 0
            updateProgressUi()
            saveScannerState()
            toast("Loaded ${profile.remarks}")
        }

        btnPasteConfig.setOnClickListener {
            val clip = readClipboardText()
            if (clip.isNullOrBlank()) {
                toast("Clipboard is empty")
            } else {
                activeBaseProfile = null
                etConfig.setText(clip.trim())
            }
        }

        btnPasteAddresses.setOnClickListener {
            val clip = readClipboardText()
            if (clip.isNullOrBlank()) {
                toast("Clipboard is empty")
            } else {
                etServerAddresses.setText(clip.trim())
            }
        }

        btnClearAddresses.setOnClickListener {
            etServerAddresses.setText("")
        }

        btnStart.setOnClickListener { prepareStartScan() }
        btnStop.setOnClickListener { stopScan() }

        btnTabResults.setOnClickListener { showResultsTab(showResults = true) }
        btnTabLog.setOnClickListener { showResultsTab(showResults = false) }

        btnCopyAll.setOnClickListener {
            val working = resultItems.filter { it.working }.map { it.address }
            if (working.isEmpty()) {
                toast("No working addresses to copy")
            } else {
                copyToClipboard("Working Addresses", working.joinToString("\n"))
                toast("Copied ${working.size} working addresses")
            }
        }

        val inputWatcher = object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                if (suppressTextWatcher) return
                if (s === etConfig.text && !etConfig.text.toString().startsWith(ACTIVE_PROFILE_PREFIX)) {
                    activeBaseProfile = null
                }
                nextIndex = 0
                updateAddressCountBadge()
                updateProgressUi()
                saveScannerState()
            }
        }
        etConfig.addTextChangedListener(inputWatcher)
        etServerAddresses.addTextChangedListener(inputWatcher)
    }

    private fun setSetupExpanded(expanded: Boolean) {
        layoutSetupContent.visibility = if (expanded) View.VISIBLE else View.GONE
        btnToggleSetup.text = if (expanded) "Hide" else "Show"
    }

    private fun showResultsTab(showResults: Boolean) {
        rvResults.visibility = if (showResults) View.VISIBLE else View.GONE
        scrollLog.visibility = if (showResults) View.GONE else View.VISIBLE
        btnTabResults.setTextColor(
            ContextCompat.getColor(this, if (showResults) R.color.colorPing else R.color.colorTextSecondary)
        )
        btnTabLog.setTextColor(
            ContextCompat.getColor(this, if (!showResults) R.color.colorElectricBlue else R.color.colorTextSecondary)
        )
    }

    private fun updateAddressCountBadge() {
        val parsed = SniScannerUtil.parseServerAddressesDetailed(etServerAddresses.text.toString())
        val text = if (parsed.invalid.isEmpty()) {
            "${parsed.valid.size} valid"
        } else {
            "${parsed.valid.size} valid · ${parsed.invalid.size} invalid"
        }
        tvAddressCount.text = text
        tvAddressCount.setTextColor(
            ContextCompat.getColor(
                this,
                if (parsed.invalid.isEmpty()) R.color.colorPing else R.color.colorPingMedium
            )
        )
    }

    private fun prepareStartScan() {
        val intent = VpnService.prepare(this)
        if (intent == null) {
            startScan()
        } else {
            requestVpnPermission.launch(intent)
        }
    }

    private fun resolveBaseProfile(configStr: String): ProfileItem? {
        if (configStr.startsWith(ACTIVE_PROFILE_PREFIX)) {
            if (activeBaseProfile != null) return activeBaseProfile
            val selectedGuid = MmkvManager.getSelectServer()
            return selectedGuid?.let { MmkvManager.decodeServerConfig(it) }
        }
        return when {
            configStr.startsWith(AppConfig.VLESS) -> runCatching { VlessFmt.parse(configStr) }.getOrNull()
            configStr.startsWith(AppConfig.VMESS) -> runCatching { VmessFmt.parse(configStr) }.getOrNull()
            configStr.startsWith(AppConfig.TROJAN) -> runCatching { TrojanFmt.parse(configStr) }.getOrNull()
            configStr.startsWith(AppConfig.SHADOWSOCKS) -> runCatching { ShadowsocksFmt.parse(configStr) }.getOrNull()
            else -> null
        }
    }

    private fun startScan() {
        if (isScanning) return

        val configStr = etConfig.text.toString().trim()
        val addressesText = etServerAddresses.text.toString().trim()

        if (configStr.isEmpty()) {
            toast("Please enter a Base Config or tap Use Active")
            return
        }
        if (addressesText.isEmpty()) {
            toast(R.string.server_scanner_no_addresses)
            return
        }

        val baseProfile = resolveBaseProfile(configStr)
        if (baseProfile == null) {
            toast("Invalid config URL (supports VLESS, VMess, Trojan, SS)")
            return
        }

        val parsed = SniScannerUtil.parseServerAddressesDetailed(addressesText)
        if (parsed.valid.isEmpty()) {
            toast(R.string.server_scanner_invalid_addresses)
            return
        }

        val addresses = parsed.valid
        totalCount = addresses.size
        if (nextIndex >= totalCount) {
            nextIndex = 0
            resultItems.clear()
            resultAdapter.notifyDataSetChanged()
            tvResults.text = ""
        }

        originalSelectedServer = MmkvManager.getSelectServer()
        isScanning = true
        updateUIState(true)
        setSetupExpanded(false)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        val filter = IntentFilter(AppConfig.BROADCAST_ACTION_ACTIVITY)
        ContextCompat.registerReceiver(this, mMsgReceiver, filter, Utils.receiverFlags())
        receiverRegistered = true

        scanJob = lifecycleScope.launch(Dispatchers.Main) {
            try {
                if (parsed.invalid.isNotEmpty()) {
                    appendLog("Skipped ${parsed.invalid.size} invalid host line(s).")
                }
                appendLog(
                    if (nextIndex > 0) {
                        "Resuming scan at ${nextIndex + 1}/${addresses.size}..."
                    } else {
                        "Starting scan with ${addresses.size} server addresses..."
                    }
                )

                for (index in nextIndex until addresses.size) {
                    if (!isScanning) break
                    val address = addresses[index]
                    currentAttemptId++

                    val currentProfile = SniScannerUtil.profileForServerCandidate(baseProfile, address)
                    val endpoint = currentProfile.getServerAddressAndPort()
                    appendLog("[${index + 1}/${addresses.size}] Testing $endpoint")
                    updateStatus(endpoint, "Preparing...")

                    MmkvManager.encodeServerConfig(tempGuid, currentProfile)
                    MmkvManager.setSelectServer(tempGuid)

                    if (!stopScannerEngine(endpoint)) {
                        appendLog("Could not stop the previous engine; ending scan.")
                        break
                    }

                    updateStatus(endpoint, "Connecting...")
                    connectedDeferred = CompletableDeferred()
                    if (!V2RayServiceManager.startVService(this@SniScannerActivity)) {
                        connectedDeferred?.complete(false)
                    }

                    val isConnected = withTimeoutOrNull(15_000L) {
                        connectedDeferred?.await()
                    }

                    if (isConnected == true) {
                        updateStatus(endpoint, "Stabilizing...")
                        delay(1_000L)

                        updateStatus(endpoint, "Pinging...")
                        pingResultDeferred = CompletableDeferred()
                        MessageUtil.sendMsg2Service(this@SniScannerActivity, AppConfig.MSG_MEASURE_DELAY, "")

                        val ping = withTimeoutOrNull(5_000L) {
                            pingResultDeferred?.await()
                        }

                        if (ping != null && ping >= 0) {
                            updateStatus(endpoint, "Success: ${ping}ms")
                            appendLog("WORKING: $endpoint (${ping}ms)")
                            addWorkingResult(
                                ScanResultItem(
                                    address = address,
                                    endpoint = endpoint,
                                    latencyMs = ping,
                                    working = true,
                                    detail = "${currentProfile.configType.name} · ${currentProfile.sni ?: currentProfile.host ?: "direct"}"
                                )
                            )
                        } else {
                            updateStatus(endpoint, "Ping Failed")
                            appendLog("FAILED (ping): $endpoint")
                        }
                    } else {
                        updateStatus(endpoint, "Connection Failed")
                        appendLog("FAILED (connect): $endpoint")
                    }

                    nextIndex = index + 1
                    updateProgressUi()
                    saveScannerState()

                    delay(250L)

                    if (!stopScannerEngine(endpoint)) {
                        appendLog("Could not stop the test engine; ending scan.")
                        break
                    }
                }

                if (nextIndex >= addresses.size) {
                    tvStatus.text = "Finished"
                    appendLog("Scan Finished.")
                }
            } finally {
                cleanupScan(stopVpn = false)
                saveScannerState()
            }
        }
    }

    private fun addWorkingResult(item: ScanResultItem) {
        resultItems.removeAll { it.address == item.address }
        resultItems.add(item)
        resultItems.sortBy { it.latencyMs }
        resultAdapter.notifyDataSetChanged()
    }

    private fun applyWorkingResult(item: ScanResultItem) {
        val baseProfile = resolveBaseProfile(etConfig.text.toString().trim())
        if (baseProfile == null) {
            toast("Base config is missing or invalid")
            return
        }
        val newProfile = SniScannerUtil.profileForServerCandidate(baseProfile, item.address).apply {
            remarks = "${baseProfile.remarks.ifBlank { "D-TECH" }} (${item.address})"
        }
        val newGuid = MmkvManager.encodeServerConfig("", newProfile)
        MmkvManager.setSelectServer(newGuid)
        originalSelectedServer = newGuid
        toast("Saved & selected ${item.address}")
    }

    private suspend fun stopScannerEngine(endpoint: String): Boolean {
        if (!V2RayServiceManager.isEngineActive(this)) return true

        updateStatus(endpoint, "Stopping...")
        V2RayServiceManager.stopVService(this)
        return withTimeoutOrNull(10_000L) {
            while (V2RayServiceManager.isEngineActive(this@SniScannerActivity)) {
                delay(100L)
            }
            true
        } == true
    }

    private fun updateStatus(endpoint: String, status: String) {
        tvStatus.text = "$endpoint · $status"
    }

    private fun updateProgressUi() {
        val workingCount = resultItems.count { it.working }
        val progress = if (totalCount > 0) ((nextIndex * 100) / totalCount).coerceIn(0, 100) else 0
        progressScan.progress = progress
        tvProgressSummary.text = "$nextIndex / $totalCount tested · $workingCount working"
        btnStart.text = if (!isScanning && nextIndex in 1 until totalCount) {
            "Resume ($nextIndex/$totalCount)"
        } else {
            "Start Scan"
        }
    }

    private fun onDelaySuccess(content: String?) {
        if (pingResultDeferred?.isActive == true) {
            pingResultDeferred?.complete(SniScannerUtil.parseDelayMillis(content) ?: -1L)
        }
    }

    private fun stopScan() {
        isScanning = false
        scanJob?.cancel()
        cleanupScan(stopVpn = true)
        tvStatus.text = "Paused"
        updateProgressUi()
        saveScannerState()
    }

    private fun cleanupScan(stopVpn: Boolean) {
        isScanning = false
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        updateUIState(false)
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
            } catch (_: IllegalArgumentException) {
            }
            receiverRegistered = false
        }
    }

    override fun onPause() {
        saveScannerState()
        super.onPause()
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
        etServerAddresses.isEnabled = !scanning
        btnUseActive.isEnabled = !scanning
        btnPasteConfig.isEnabled = !scanning
        btnPasteAddresses.isEnabled = !scanning
        btnClearAddresses.isEnabled = !scanning
    }

    private fun appendLog(msg: String) {
        Log.d("SniScanner", msg)
        tvResults.append("$msg\n")
    }

    private fun saveScannerState() {
        val state = SavedScannerState(
            configText = etConfig.text.toString(),
            addressesText = etServerAddresses.text.toString(),
            nextIndex = nextIndex,
            totalCount = totalCount,
            results = resultItems.toList(),
            logText = tvResults.text.toString()
        )
        getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
            .edit()
            .putString(KEY_SAVED_STATE, gson.toJson(state))
            .apply()
    }

    private fun restoreSavedState() {
        val raw = getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
            .getString(KEY_SAVED_STATE, null)
            ?: return
        val state = runCatching { gson.fromJson(raw, SavedScannerState::class.java) }.getOrNull()
            ?: return

        suppressTextWatcher = true
        etConfig.setText(state.configText)
        etServerAddresses.setText(state.addressesText)
        suppressTextWatcher = false

        nextIndex = state.nextIndex
        totalCount = state.totalCount
        resultItems.clear()
        resultItems.addAll(state.results.sortedBy { it.latencyMs })
        resultAdapter.notifyDataSetChanged()
        tvResults.text = state.logText

        if (nextIndex in 1 until totalCount) {
            tvStatus.text = "Paused ($nextIndex/$totalCount)"
        }
    }

    private fun readClipboardText(): String? {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return null
        val clip = cm.primaryClip ?: return null
        if (clip.itemCount == 0) return null
        return clip.getItemAt(0).coerceToText(this)?.toString()
    }

    private fun copyToClipboard(label: String, text: String) {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        cm.setPrimaryClip(ClipData.newPlainText(label, text))
    }

    private class ScanResultAdapter(
        private val items: List<ScanResultItem>,
        private val onCopy: (ScanResultItem) -> Unit,
        private val onApply: (ScanResultItem) -> Unit
    ) : RecyclerView.Adapter<ScanResultAdapter.ViewHolder>() {

        class ViewHolder(view: View) : RecyclerView.ViewHolder(view) {
            val tvAddress: TextView = view.findViewById(R.id.tv_result_address)
            val tvDetail: TextView = view.findViewById(R.id.tv_result_detail)
            val tvLatency: TextView = view.findViewById(R.id.tv_result_latency)
            val btnCopy: Button = view.findViewById(R.id.btn_copy_result)
            val btnApply: Button = view.findViewById(R.id.btn_apply_result)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
            val view = LayoutInflater.from(parent.context)
                .inflate(R.layout.item_sni_scan_result, parent, false)
            return ViewHolder(view)
        }

        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            val item = items[position]
            holder.tvAddress.text = item.address
            holder.tvDetail.text = item.detail.ifBlank { item.endpoint }
            holder.tvLatency.text = "${item.latencyMs} ms"
            val colorRes = when {
                item.latencyMs < 150L -> R.color.colorPing
                item.latencyMs < 400L -> R.color.colorPingMedium
                else -> R.color.colorPingRed
            }
            holder.tvLatency.setTextColor(ContextCompat.getColor(holder.itemView.context, colorRes))
            holder.btnCopy.setOnClickListener { onCopy(item) }
            holder.btnApply.setOnClickListener { onApply(item) }
        }

        override fun getItemCount(): Int = items.size
    }

    companion object {
        private const val PREFS_NAME = "dtech_sni_scanner"
        private const val KEY_SAVED_STATE = "saved_state"
        private const val ACTIVE_PROFILE_PREFIX = "[ACTIVE] "
    }
}
