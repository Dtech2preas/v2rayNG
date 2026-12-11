package com.v2ray.ang.ui

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.net.Uri
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.text.InputType
import android.util.Log
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.animation.AlphaAnimation
import android.view.animation.Animation
import android.view.animation.ScaleAnimation
import android.widget.EditText
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.appcompat.app.ActionBarDrawerToggle
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.SearchView
import androidx.browser.customtabs.CustomTabsIntent
import androidx.core.content.ContextCompat
import androidx.core.view.GravityCompat
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import com.google.android.material.tabs.TabLayout
import com.v2ray.ang.AppConfig
import com.v2ray.ang.AppConfig.VPN
import com.v2ray.ang.R
import com.v2ray.ang.databinding.ActivityMainBinding
import com.v2ray.ang.dto.EConfigType
import com.v2ray.ang.dto.ProfileItem
import com.v2ray.ang.extension.toast
import com.v2ray.ang.extension.toastError
import com.v2ray.ang.extension.toastSuccess
import com.v2ray.ang.handler.AngConfigManager
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.handler.NotificationManager
import com.v2ray.ang.handler.V2RayServiceManager
import com.v2ray.ang.util.ProxyPayload
import com.v2ray.ang.util.TrafficRate
import com.v2ray.ang.util.Utils
import com.v2ray.ang.viewmodel.MainViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

class MainActivity : BaseActivity() {
    private val binding by lazy {
        ActivityMainBinding.inflate(layoutInflater)
    }

    private val adapter by lazy { MainRecyclerAdapter(this) }
    private val requestVpnPermission = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (it.resultCode == RESULT_OK) {
            startV2Ray()
        } else {
            mainViewModel.isLoading.value = false
            mainViewModel.connectionMessage.value = getString(R.string.connection_error_permission)
        }
    }

    // Traffic monitor job
    private var trafficMonitorJob: Job? = null

    // Ad Logic
    private var adStartTime: Long = 0
    private var waitingForReward = false
    private val adUrl = "https://otieu.com/4/9515888"

    // Pulse animation
    private val pulseAnimation by lazy {
        ScaleAnimation(
            1f, 1.2f, 1f, 1.2f,
            Animation.RELATIVE_TO_SELF, 0.5f,
            Animation.RELATIVE_TO_SELF, 0.5f
        ).apply {
            duration = 1000
            repeatCount = Animation.INFINITE
            repeatMode = Animation.REVERSE
        }
    }

    // Kept to avoid breaking initGroupTab but it's hidden now
    private val tabGroupListener = object : TabLayout.OnTabSelectedListener {
        override fun onTabSelected(tab: TabLayout.Tab?) {
            val selectId = tab?.tag.toString()
            if (selectId != mainViewModel.subscriptionId) {
                mainViewModel.subscriptionIdChanged(selectId)
            }
        }

        override fun onTabUnselected(tab: TabLayout.Tab?) {
        }

        override fun onTabReselected(tab: TabLayout.Tab?) {
        }
    }

    val mainViewModel: MainViewModel by viewModels()

    // register activity result for requesting permission
    private val requestPermissionLauncher =
        registerForActivityResult(
            ActivityResultContracts.RequestPermission()
        ) { isGranted: Boolean ->
            if (isGranted) {
                // Pending actions
            } else {
                toast(R.string.toast_permission_denied)
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(binding.root)

        // Connect Button logic (Using new container)
        binding.btnConnectContainer.setOnClickListener {
            handleConnectClick()
        }

        binding.btnSelectServer.setOnClickListener {
            showServerSelectionDialog()
        }

        binding.btnAdvancedConnectionSettings.setOnClickListener {
            showAdvancedConnectionSettingsDialog()
        }

        binding.btnOpenLogs.setOnClickListener {
            startActivity(Intent(this, LogcatActivity::class.java))
        }

        // Import Button logic
        binding.btnImportConfig.setOnClickListener {
             showImportConfigDialog()
        }

        binding.btnTester.setOnClickListener {
            startActivity(Intent(this, SniScannerActivity::class.java))
        }

        binding.layoutTest.setOnClickListener {
            if (mainViewModel.isRunning.value == true) {
                setTestState(getString(R.string.connection_test_testing))
                mainViewModel.testCurrentServerRealPing()
            }
        }

        // Settings icon logic
        binding.ivSettings.setOnClickListener {
             startActivity(Intent(this, SettingsActivity::class.java))
        }

        // Refresh (Universal Update) logic
        binding.ivRefresh.setOnClickListener {
            mainViewModel.startUniversalUpdate()
        }

        // Add Time Button Logic
        binding.btnAddTime.setOnClickListener {
            openAd(true)
        }

        binding.recyclerView.setHasFixedSize(true)
        binding.recyclerView.layoutManager = GridLayoutManager(this, 1)
        binding.recyclerView.adapter = adapter

        // Lock Drawer
        binding.drawerLayout.setDrawerLockMode(androidx.drawerlayout.widget.DrawerLayout.LOCK_MODE_LOCKED_CLOSED)

        setupViewModel()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                requestPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }

        // Check for first run universal update
        mainViewModel.checkFirstRun()

        // Start polling time
        mainViewModel.startTimePolling()
    }

    private fun openAd(forReward: Boolean) {
        try {
            val intent = CustomTabsIntent.Builder().build()
            intent.launchUrl(this, Uri.parse(adUrl))
            if (forReward) {
                adStartTime = System.currentTimeMillis()
                waitingForReward = true
            }
        } catch (e: Exception) {
            toastError("Could not open Ad link")
        }
    }

    override fun onResume() {
        super.onResume()
        mainViewModel.reloadServerList()
        updateActiveProfile()

        if (waitingForReward) {
            waitingForReward = false
            val elapsed = System.currentTimeMillis() - adStartTime
            if (elapsed >= 10000) { // 10 seconds
                val current = MmkvManager.getTimeBalance()
                MmkvManager.setTimeBalance(current + 3600000) // +1 hour
                toast("Reward Added: +1 Hour")
            } else {
                toast("Please watch the ad for more than 10 seconds to get a reward.")
            }
        }
    }

    override fun onStart() {
        super.onStart()
        NotificationManager.setMainActivityVisible(true, selectedProfile())
        if (mainViewModel.isRunning.value == true) {
            startTrafficMonitor()
        }
    }

    override fun onStop() {
        stopTrafficMonitor()
        NotificationManager.setMainActivityVisible(false, selectedProfile())
        super.onStop()
    }

    private fun handleConnectClick() {
        if (mainViewModel.isRunning.value == true) {
            mainViewModel.connectionMessage.value = null
            mainViewModel.isLoading.value = false
            V2RayServiceManager.stopVService(this)
            return
        }

        mainViewModel.connectionMessage.value = null
        mainViewModel.isLoading.value = true
        if ((MmkvManager.decodeSettingsString(AppConfig.PREF_MODE) ?: VPN) == VPN) {
            val intent = VpnService.prepare(this)
            if (intent == null) {
                startV2Ray()
            } else {
                requestVpnPermission.launch(intent)
            }
        } else {
            startV2Ray()
        }
    }

    private fun showImportConfigDialog() {
        val etParams = android.widget.LinearLayout.LayoutParams(
            android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
            android.widget.LinearLayout.LayoutParams.WRAP_CONTENT
        )
        etParams.setMargins(50, 0, 50, 0)
        val etConfig = EditText(this)
        etConfig.layoutParams = etParams
        etConfig.hint = "Paste VLESS URL here"
        etConfig.setTextColor(ContextCompat.getColor(this, R.color.colorTextPrimary))
        etConfig.setHintTextColor(ContextCompat.getColor(this, R.color.colorTextSecondary))


        val container = android.widget.LinearLayout(this)
        container.orientation = android.widget.LinearLayout.VERTICAL
        container.addView(etConfig)
        container.setPadding(32, 32, 32, 32)

        AlertDialog.Builder(this)
            .setTitle("Import Config")
            .setView(container)
            .setPositiveButton("Import") { _, _ ->
                val configStr = etConfig.text.toString()
                if (configStr.isNotEmpty()) {
                    importBatchConfig(configStr)
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    @SuppressLint("NotifyDataSetChanged")
    private fun setupViewModel() {
        mainViewModel.updateListAction.observe(this) { index ->
            if (index >= 0) {
                adapter.notifyItemChanged(index)
            } else {
                adapter.notifyDataSetChanged()
            }
        }
        mainViewModel.updateTestResultAction.observe(this) { setTestState(it) }
        mainViewModel.connectionMessage.observe(this) { message ->
            if (!message.isNullOrBlank()) {
                updateConnectionStatus(message)
            }
        }
        mainViewModel.remainingTime.observe(this) { timeStr ->
            binding.tvRemainingTime.text = timeStr
        }
        mainViewModel.isRunning.observe(this) { isRunning ->
            adapter.isRunning = isRunning
            if (isRunning) {
                // Connected State
                binding.ivConnectIcon.setImageResource(R.drawable.ic_stop_24dp)
                binding.viewPulse.visibility = View.VISIBLE
                binding.viewPulse.startAnimation(pulseAnimation)

                // Timer Logic
                if (V2RayServiceManager.startTime > 0) {
                    binding.chronometer.base = V2RayServiceManager.startTime
                } else {
                    binding.chronometer.base = SystemClock.elapsedRealtime()
                }
                binding.chronometer.start()

                updateActiveProfile()
                updateConnectionStatus(getString(R.string.connection_status_connected))
                binding.layoutTest.isFocusable = true
                startTrafficMonitor()
                mainViewModel.testCurrentServerRealPing()

                // Auto Open Ad on Connect
                // We use a flag or check if we just transitioned?
                // Since this runs on observation, we need to be careful not to spam.
                // But V2RayServiceManager.startTime > 0 implies fresh connection?
                // A better way is to use a dedicated flag in ViewModel, but for now:
                // If it's running and we just started, we can open.
                // But the user might rotate screen.
                // Let's rely on V2RayServiceManager to send a message or just open here if not already opened?
                // Simpler: Just open it. To avoid rotation re-open, we can check if service startTime is very recent?
                // Or just use a static/member flag "hasShownAdForSession".
                if (!hasShownAdForSession) {
                     hasShownAdForSession = true
                     openAd(false)
                }

            } else {
                hasShownAdForSession = false
                // Disconnected State
                binding.ivConnectIcon.setImageResource(R.drawable.ic_power_24dp)
                binding.viewPulse.clearAnimation()
                binding.viewPulse.visibility = View.INVISIBLE

                // Timer Logic
                binding.chronometer.stop()
                binding.chronometer.base = SystemClock.elapsedRealtime()

                if (mainViewModel.isLoading.value == true) {
                    updateConnectionStatus(
                        mainViewModel.connectionMessage.value
                            ?: getString(R.string.connection_connecting)
                    )
                } else {
                    updateConnectionStatus(
                        mainViewModel.connectionMessage.value
                            ?: getString(R.string.connection_not_connected)
                    )
                }
                binding.layoutTest.isFocusable = false
                stopTrafficMonitor()
                binding.tvUploadSpeed.text = getSpeedString(0)
                binding.tvDownloadSpeed.text = getSpeedString(0)
                updateActiveProfile()
            }
        }
        mainViewModel.isLoading.observe(this) { isLoading ->
            binding.btnConnectContainer.isEnabled = !isLoading
            if (isLoading) {
                updateConnectionStatus(
                    mainViewModel.connectionMessage.value
                        ?: getString(R.string.connection_connecting)
                )
                binding.viewPulse.visibility = View.VISIBLE
                binding.viewPulse.startAnimation(pulseAnimation)
            } else if (mainViewModel.isRunning.value == false) {
                updateConnectionStatus(
                    mainViewModel.connectionMessage.value
                        ?: getString(R.string.connection_not_connected)
                )
                binding.viewPulse.clearAnimation()
                binding.viewPulse.visibility = View.INVISIBLE
            }
        }
        mainViewModel.universalUpdateStatus.observe(this) { status ->
            if (status.isNullOrEmpty()) {
                binding.tvUniversalStatus.visibility = View.GONE
            } else {
                binding.tvUniversalStatus.visibility = View.VISIBLE
                binding.tvUniversalStatus.text = status
            }
        }
        mainViewModel.startListenBroadcast()
        mainViewModel.initAssets(assets)
    }

    private fun startTrafficMonitor() {
        if (trafficMonitorJob?.isActive == true) return

        trafficMonitorJob?.cancel()
        trafficMonitorJob = lifecycleScope.launch(Dispatchers.IO) {
            var lastSampleTime = SystemClock.elapsedRealtime()
            var hasBaseline = false
            while (isActive) {
                val uploadedBytes = queryTrafficBytes(AppConfig.UPLINK)
                val downloadedBytes = queryTrafficBytes(AppConfig.DOWNLINK)
                val sampleTime = SystemClock.elapsedRealtime()
                val elapsedMillis = (sampleTime - lastSampleTime).coerceAtLeast(1L)
                lastSampleTime = sampleTime

                withContext(Dispatchers.Main) {
                    // The handoff sample may span longer than the UI polling interval.
                    val uploadRate = if (hasBaseline) {
                        TrafficRate.bytesPerSecond(uploadedBytes, elapsedMillis)
                    } else {
                        0L
                    }
                    val downloadRate = if (hasBaseline) {
                        TrafficRate.bytesPerSecond(downloadedBytes, elapsedMillis)
                    } else {
                        0L
                    }
                    updateTrafficUI(uploadRate, downloadRate)
                }
                hasBaseline = true
                delay(1_000L)
            }
        }
    }

    private fun queryTrafficBytes(direction: String): Long {
        val tags = selectedProfile()?.getAllOutboundTags().orEmpty()
            .filterNot { it == AppConfig.TAG_BLOCKED }
        return tags.sumOf { tag ->
            V2RayServiceManager.queryStats(tag, direction).coerceAtLeast(0L)
        }
    }

    private fun updateTrafficUI(uploadRate: Long, downloadRate: Long) {
        binding.tvUploadSpeed.text = getSpeedString(uploadRate)
        binding.tvDownloadSpeed.text = getSpeedString(downloadRate)
    }

    private fun getSpeedString(bytes: Long): String {
        if (bytes < 1024) return "$bytes B/s"

        val units = arrayOf("KB/s", "MB/s", "GB/s")
        var value = bytes.toDouble()
        var unit = -1
        do {
            value /= 1024
            unit++
        } while (value >= 1024 && unit < units.lastIndex)

        return String.format(Locale.getDefault(), "%.1f %s", value, units[unit])
    }

    private fun updateConnectionStatus(message: String) {
        binding.tvConnectionStatus.text = message
        val colorResource = when {
            mainViewModel.isRunning.value == true -> R.color.colorPing
            mainViewModel.isLoading.value == true -> R.color.colorBlueBright
            else -> R.color.colorTextSecondary
        }
        binding.viewConnectionIndicator.backgroundTintList =
            ColorStateList.valueOf(ContextCompat.getColor(this, colorResource))
    }

    private fun selectedProfile() = MmkvManager.getSelectServer()
        ?.let { MmkvManager.decodeServerConfig(it) }

    fun updateActiveProfile() {
        val selected = MmkvManager.getSelectServer()
            ?.let { MmkvManager.decodeServerConfig(it)?.remarks }
            ?.takeIf { it.isNotBlank() }
            ?: getString(R.string.connection_no_profile)
        binding.tvActiveProfile.text = getString(R.string.connection_active_profile, selected)
        refreshAdvancedConnectionSettings()
    }

    private fun refreshAdvancedConnectionSettings() {
        val profile = selectedProfile()
        val supportsPayload = profile != null && profile.configType !in setOf(
            EConfigType.CUSTOM,
            EConfigType.POLICYGROUP,
            EConfigType.HYSTERIA2,
            EConfigType.WIREGUARD
        )
        binding.btnAdvancedConnectionSettings.isVisible = supportsPayload
        binding.tvAdvancedConnectionSettingsSummary.isVisible = supportsPayload
        if (!supportsPayload || profile == null) return

        val savedProxyEndpoint = profile.proxyEndpoint?.takeIf { it.isNotBlank() }
            ?: getString(R.string.home_payload_proxy_not_set)
        val savedCustomPayload = profile.customPayload?.takeIf { it.isNotBlank() }
            ?: getString(R.string.home_payload_proxy_not_set)
        binding.tvAdvancedConnectionSettingsSummary.text = getString(
            R.string.home_payload_proxy_saved_summary,
            savedProxyEndpoint,
            savedCustomPayload
        )
    }

    private fun showServerSelectionDialog() {
        val servers = mainViewModel.serversCache
        if (servers.isEmpty()) {
            toast(R.string.connection_error_no_profile)
            return
        }

        val labels = servers.map { server ->
            server.profile.remarks.takeIf { it.isNotBlank() }
                ?: server.profile.getServerAddressAndPort()
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.home_select_server)
            .setItems(labels.toTypedArray()) { _, which ->
                adapter.selectServer(servers[which].guid)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun showAdvancedConnectionSettingsDialog() {
        val guid = MmkvManager.getSelectServer()
        if (guid.isNullOrBlank()) {
            toast(R.string.connection_error_no_profile)
            return
        }
        val profile = MmkvManager.decodeServerConfig(guid)
        if (profile == null || profile.configType in setOf(
                EConfigType.CUSTOM,
                EConfigType.POLICYGROUP,
                EConfigType.HYSTERIA2,
                EConfigType.WIREGUARD
            )
        ) {
            toast(R.string.connection_error_invalid_profile)
            return
        }

        val container = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            val padding = (16 * resources.displayMetrics.density).toInt()
            setPadding(padding, padding, padding, padding)
        }
        val proxyEndpoint = EditText(this).apply {
            hint = getString(R.string.server_lab_proxy_endpoint_hint)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setText(profile.proxyEndpoint.orEmpty())
        }
        val customPayload = EditText(this).apply {
            hint = getString(R.string.server_lab_custom_payload_hint)
            inputType = InputType.TYPE_CLASS_TEXT or
                InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            gravity = Gravity.TOP
            minLines = 4
            maxLines = 12
            setText(profile.customPayload.orEmpty())
        }
        container.addView(android.widget.TextView(this).apply {
            setText(R.string.server_lab_proxy_endpoint)
        })
        container.addView(proxyEndpoint)
        container.addView(android.widget.TextView(this).apply {
            setText(R.string.server_lab_custom_payload)
        })
        container.addView(customPayload)
        container.addView(android.widget.TextView(this).apply {
            setText(R.string.home_payload_proxy_apply_hint)
        })

        val dialog = AlertDialog.Builder(this)
            .setTitle(R.string.home_payload_proxy_settings)
            .setView(container)
            .setPositiveButton(R.string.home_payload_proxy_save, null)
            .setNegativeButton(android.R.string.cancel, null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                if (saveAdvancedConnectionSettings(
                        guid,
                        profile,
                        proxyEndpoint.text.toString(),
                        customPayload.text.toString()
                    )
                ) {
                    dialog.dismiss()
                }
            }
        }
        dialog.show()
    }

    private fun saveAdvancedConnectionSettings(
        guid: String,
        profile: ProfileItem,
        proxyEndpointInput: String,
        customPayloadInput: String
    ): Boolean {
        val proxyEndpoint = proxyEndpointInput.trim().takeIf { it.isNotEmpty() }
        try {
            ProxyPayload.parseEndpoint(proxyEndpoint)
        } catch (_: IllegalArgumentException) {
            toast(R.string.server_lab_proxy_endpoint_invalid)
            return false
        }

        val updatedProfile = profile.copy(
            wsHeaders = profile.wsHeaders.orEmpty(),
            proxyEndpoint = proxyEndpoint,
            customPayload = customPayloadInput.takeIf { it.isNotBlank() }
        )
        try {
            ProxyPayload.toWebSocketProfile(updatedProfile)
        } catch (_: IllegalArgumentException) {
            toast(R.string.server_lab_custom_payload_invalid)
            return false
        }

        try {
            val savedGuid = MmkvManager.encodeServerConfig(guid, updatedProfile)
            val savedProfile = MmkvManager.decodeServerConfig(savedGuid)
            if (savedProfile == null ||
                savedProfile.proxyEndpoint != proxyEndpoint ||
                savedProfile.customPayload != updatedProfile.customPayload
            ) {
                toastError(getString(R.string.home_payload_proxy_save_failed))
                return false
            }
        } catch (e: Exception) {
            Log.e(AppConfig.TAG, "Failed to save payload and proxy settings", e)
            toastError(getString(R.string.home_payload_proxy_save_failed))
            return false
        }

        refreshAdvancedConnectionSettings()
        toastSuccess(R.string.toast_success)
        return true
    }

    private fun stopTrafficMonitor() {
        trafficMonitorJob?.cancel()
        trafficMonitorJob = null
    }


    private fun initGroupTab() {
        // ... (Logic kept if needed, but not used in UI)
    }

    private fun startV2Ray(): Boolean {
        if (MmkvManager.getSelectServer().isNullOrEmpty()) {
            if (mainViewModel.serversCache.isNotEmpty()) {
                val firstGuid = mainViewModel.serversCache[0].guid
                MmkvManager.setSelectServer(firstGuid)
                adapter.notifyDataSetChanged()
            } else {
                mainViewModel.isLoading.value = false
                mainViewModel.connectionMessage.value = getString(R.string.connection_error_no_profile)
                return false
            }
        }

        com.v2ray.ang.handler.V2rayConfigManager.overrideSni = null
        val started = V2RayServiceManager.startVService(this)
        if (!started) {
            mainViewModel.isLoading.value = false
        }
        return started
    }

    private var hasShownAdForSession = false
    // ... (Other methods remain similar)

    private fun importBatchConfig(server: String?) {
        binding.pbWaiting.show()

        lifecycleScope.launch(Dispatchers.IO) {
            try {
                val (count, countSub) = AngConfigManager.importBatchConfig(server, mainViewModel.subscriptionId, true)
                delay(500L)
                withContext(Dispatchers.Main) {
                    when {
                        count > 0 && countSub > 0 -> {
                            toastSuccess(getString(R.string.import_summary_profiles_and_subscriptions, count, countSub))
                            mainViewModel.reloadServerList()
                        }
                        count > 0 -> {
                            toastSuccess(getString(R.string.import_summary_profiles, count))
                            mainViewModel.reloadServerList()
                        }
                        countSub > 0 -> {
                            toastSuccess(getString(R.string.import_summary_subscriptions, countSub))
                            mainViewModel.reloadServerList()
                        }
                        else -> toastError(R.string.import_summary_none)
                    }
                    binding.pbWaiting.hide()
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    toastError(R.string.toast_failure)
                    binding.pbWaiting.hide()
                }
                Log.e(AppConfig.TAG, "Failed to import batch config", e)
            }
        }
    }

    private fun setTestState(content: String?) {
        binding.tvTestState.text = content
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_BACK || keyCode == KeyEvent.KEYCODE_BUTTON_B) {
            moveTaskToBack(false)
            return true
        }
        return super.onKeyDown(keyCode, event)
    }
}
