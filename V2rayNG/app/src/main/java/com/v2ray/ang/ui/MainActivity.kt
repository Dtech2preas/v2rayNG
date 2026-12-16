package com.v2ray.ang.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.net.Uri
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.text.InputType
import android.util.Log
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.View
import android.view.animation.Animation
import android.view.animation.LinearInterpolator
import android.view.animation.RotateAnimation
import android.view.animation.ScaleAnimation
import android.widget.CompoundButton
import android.widget.EditText
import android.widget.HorizontalScrollView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.appcompat.app.AlertDialog
import androidx.browser.customtabs.CustomTabsIntent
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import com.v2ray.ang.AppConfig
import com.v2ray.ang.AppConfig.VPN
import com.v2ray.ang.R
import com.v2ray.ang.databinding.ActivityMainBinding
import com.v2ray.ang.dto.ConnectionState
import com.v2ray.ang.dto.EConfigType
import com.v2ray.ang.dto.ProfileItem
import com.v2ray.ang.extension.toast
import com.v2ray.ang.extension.toastError
import com.v2ray.ang.extension.toastSuccess
import com.v2ray.ang.handler.AngConfigManager
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.handler.V2RayServiceManager
import com.v2ray.ang.util.ProxyPayload
import com.v2ray.ang.util.ServerAddress
import com.v2ray.ang.util.Utils
import com.v2ray.ang.util.VpnAppFilter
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

    private var serverPickerDialog: BottomSheetDialog? = null
    private var serverPickerAdapter: ServerPickerAdapter? = null
    private var serverPickerNoResults: View? = null
    private var serverPickerRecyclerView: RecyclerView? = null
    private val requestVpnPermission = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (it.resultCode == RESULT_OK) {
            startV2Ray()
        } else {
            mainViewModel.cancelConnecting(getString(R.string.connection_error_permission))
        }
    }

    // Engine state monitor job
    private var engineStateMonitorJob: Job? = null
    private var isUpdatingWhatsAppUi = false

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

    private val refreshSpinAnimation by lazy {
        RotateAnimation(
            0f, 360f,
            Animation.RELATIVE_TO_SELF, 0.5f,
            Animation.RELATIVE_TO_SELF, 0.5f
        ).apply {
            duration = 900
            repeatCount = Animation.INFINITE
            interpolator = LinearInterpolator()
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
            it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            handleConnectClick()
        }

        binding.btnErrorEditPayload.setOnClickListener {
            showAdvancedConnectionSettingsDialog()
        }

        binding.btnErrorViewLogs.setOnClickListener {
            startActivity(Intent(this, LogcatActivity::class.java))
        }

        binding.btnSelectServer.setOnClickListener {
            showServerPicker()
        }
        binding.btnSelectServer.setOnLongClickListener {
            val guid = MmkvManager.getSelectServer()
            val selected = guid?.let { MmkvManager.decodeServerConfig(it) }
            val snapshot = V2RayServiceManager.resolveRuntimeSnapshot(this)
            val running = snapshot.profile.takeIf { snapshot.state == ConnectionState.CONNECTED }
            val canEditShownProfile = selected != null && (running == null || running == selected ||
                running == runCatching { ProxyPayload.toWebSocketProfile(selected) }.getOrNull())
            if (guid != null && canEditShownProfile && showServerAddressDialog(guid)) {
                return@setOnLongClickListener true
            }
            showServerPicker()
            true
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
            if (V2RayServiceManager.isEngineRunning(this)) {
                mainViewModel.connectionProbeResult.value = null
                mainViewModel.connectionMessage.value = null
                updateConnectionStatus(getString(R.string.connection_status_engine_running))
                setTestState(getString(R.string.connection_test_testing))
                mainViewModel.testCurrentServerRealPing()
            } else {
                toast(R.string.home_connect_first_to_ping)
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

        setupWhatsAppOnlyUi()
        setupBatteryOptimizationCard()

        setupViewModel()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                requestPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }

        // Check for first run universal update
        mainViewModel.checkFirstRun()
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
        mainViewModel.reloadServerListAsync()
        updateActiveProfile()
        refreshWhatsAppOnlyUi()
        refreshBatteryOptimizationCard()

        if (waitingForReward) {
            waitingForReward = false
            val elapsed = System.currentTimeMillis() - adStartTime
            if (elapsed >= 10000) { // 10 seconds
                val current = MmkvManager.getTimeBalance()
                MmkvManager.setTimeBalance(current + 3600000) // +1 hour
                mainViewModel.refreshRemainingTime()
                toast("Reward Added: +1 Hour")
            } else {
                toast("Please watch the ad for more than 10 seconds to get a reward.")
            }
        }
    }

    override fun onStart() {
        super.onStart()
        mainViewModel.setUiVisible(true)
        mainViewModel.startTimePolling()
        when (mainViewModel.connectionState.value) {
            ConnectionState.CONNECTED -> {
                if (binding.viewPulse.animation == null) {
                    binding.viewPulse.startAnimation(pulseAnimation)
                }
                val startTime = mainViewModel.sessionStartTime.value ?: 0L
                if (startTime > 0L) {
                    binding.chronometer.base = startTime
                }
                binding.chronometer.start()
            }
            ConnectionState.CONNECTING -> {
                if (binding.viewPulse.animation == null) {
                    binding.viewPulse.startAnimation(pulseAnimation)
                }
            }
            else -> Unit
        }
        engineStateMonitorJob?.cancel()
        engineStateMonitorJob = lifecycleScope.launch {
            while (isActive) {
                mainViewModel.synchronizeEngineStateAsync()
                val pollIntervalMs = if (mainViewModel.connectionState.value == ConnectionState.CONNECTING) {
                    1_000L
                } else {
                    3_000L
                }
                delay(pollIntervalMs)
            }
        }
    }

    override fun onStop() {
        engineStateMonitorJob?.cancel()
        engineStateMonitorJob = null
        mainViewModel.stopTimePolling()
        binding.viewPulse.clearAnimation()
        binding.ivRefresh.clearAnimation()
        binding.chronometer.stop()
        mainViewModel.setUiVisible(false)
        super.onStop()
    }

    private fun handleConnectClick() {
        val snapshot = V2RayServiceManager.resolveRuntimeSnapshot(this)
        when (snapshot.state) {
            ConnectionState.CONNECTED -> {
                mainViewModel.synchronizeEngineState()
                mainViewModel.connectionMessage.value = null
                V2RayServiceManager.stopVService(this)
            }
            ConnectionState.CONNECTING -> {
                mainViewModel.cancelConnecting(getString(R.string.home_cancelling_connection))
                V2RayServiceManager.stopVService(this)
            }
            ConnectionState.DISCONNECTED -> {
                if (mainViewModel.connectionState.value == ConnectionState.CONNECTING) {
                    mainViewModel.cancelConnecting(getString(R.string.home_cancelling_connection))
                    V2RayServiceManager.stopVService(this)
                    return
                }
                mainViewModel.beginConnecting()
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

    private fun setupViewModel() {
        mainViewModel.updateListAction.observe(this) {
            refreshServerPicker()
            updateActiveProfile()
        }
        mainViewModel.serverPingUpdated.observe(this) { guid ->
            serverPickerAdapter?.notifyServerUpdated(guid)
        }
        mainViewModel.updateTestResultAction.observe(this) { setTestState(it) }
        mainViewModel.connectionProbeResult.observe(this) { result ->
            if (mainViewModel.connectionState.value == ConnectionState.CONNECTED && result != null) {
                val status = when {
                    result -> R.string.connection_status_probe_success
                    mainViewModel.connectionMessage.value.isNullOrBlank() ->
                        R.string.connection_status_probe_failure
                    else -> {
                        updateErrorActionsVisibility()
                        return@observe
                    }
                }
                updateConnectionStatus(getString(status))
            }
            updateErrorActionsVisibility()
        }
        mainViewModel.connectionMessage.observe(this) { message ->
            if (!message.isNullOrBlank()) {
                updateConnectionStatus(message)
            } else {
                val fallback = when (mainViewModel.connectionState.value) {
                    ConnectionState.CONNECTED -> getString(R.string.connection_status_engine_running)
                    ConnectionState.CONNECTING -> getString(R.string.connection_connecting)
                    else -> getString(R.string.connection_not_connected)
                }
                updateConnectionStatus(fallback)
            }
            updateErrorActionsVisibility()
        }
        mainViewModel.remainingTime.observe(this) { timeStr ->
            binding.tvRemainingTime.text = timeStr
        }
        mainViewModel.sessionStartTime.observe(this) { startTime ->
            if (mainViewModel.connectionState.value == ConnectionState.CONNECTED && startTime > 0L) {
                binding.chronometer.base = startTime
            }
        }
        mainViewModel.trafficSpeed.observe(this) { (uploadRate, downloadRate) ->
            updateTrafficUI(uploadRate, downloadRate)
        }
        mainViewModel.sessionTrafficTotal.observe(this) { (uploadBytes, downloadBytes) ->
            updateTrafficTotals(uploadBytes, downloadBytes)
        }
        mainViewModel.connectionState.observe(this) { state ->
            renderConnectionState(state)
            updateErrorActionsVisibility()
        }
        mainViewModel.universalUpdateStatus.observe(this) { status ->
            if (status.isNullOrEmpty()) {
                binding.tvUniversalStatus.visibility = View.GONE
                binding.ivRefresh.clearAnimation()
                binding.ivRefresh.isEnabled = true
                binding.ivRefresh.alpha = 1.0f
            } else {
                binding.tvUniversalStatus.visibility = View.VISIBLE
                binding.tvUniversalStatus.text = status
                if (binding.ivRefresh.animation == null) {
                    binding.ivRefresh.startAnimation(refreshSpinAnimation)
                }
                binding.ivRefresh.isEnabled = false
                binding.ivRefresh.alpha = 0.6f
            }
        }
        mainViewModel.startListenBroadcast()
        mainViewModel.initAssets(assets)
    }

    private fun renderConnectionState(state: ConnectionState) {
        when (state) {
            ConnectionState.CONNECTED -> {
                binding.btnConnectContainer.isEnabled = true
                binding.btnConnectContainer.setBackgroundResource(R.drawable.bg_connect_button_connected)
                binding.ivConnectIcon.visibility = View.VISIBLE
                binding.pbConnectLoading.visibility = View.GONE
                binding.ivConnectIcon.setImageResource(R.drawable.ic_stop_24dp)
                binding.viewPulse.setBackgroundResource(R.drawable.ic_pulse_connected)
                binding.viewPulse.visibility = View.VISIBLE
                if (binding.viewPulse.animation == null) {
                    binding.viewPulse.startAnimation(pulseAnimation)
                }

                val startTime = mainViewModel.sessionStartTime.value ?: 0L
                binding.chronometer.base = if (startTime > 0L) {
                    startTime
                } else {
                    SystemClock.elapsedRealtime()
                }
                binding.chronometer.start()

                updateActiveProfile()
                updateConnectionStatus(
                    mainViewModel.connectionMessage.value?.takeIf { it.isNotBlank() }
                        ?: getString(R.string.connection_status_engine_running)
                )
                binding.layoutTest.isFocusable = true
                binding.layoutTest.alpha = 1.0f
                mainViewModel.testCurrentServerRealPing()

                if (!hasShownAdForSession) {
                    hasShownAdForSession = true
                    openAd(false)
                }
            }

            ConnectionState.CONNECTING -> {
                binding.btnConnectContainer.isEnabled = true
                binding.btnConnectContainer.setBackgroundResource(R.drawable.bg_connect_button)
                binding.ivConnectIcon.visibility = View.GONE
                binding.pbConnectLoading.visibility = View.VISIBLE
                binding.viewPulse.setBackgroundResource(R.drawable.ic_pulse)
                binding.viewPulse.visibility = View.VISIBLE
                if (binding.viewPulse.animation == null) {
                    binding.viewPulse.startAnimation(pulseAnimation)
                }

                binding.chronometer.stop()
                binding.chronometer.base = SystemClock.elapsedRealtime()
                binding.layoutTest.isFocusable = false
                binding.layoutTest.alpha = 0.45f
                updateTrafficUI(0L, 0L)
                updateTrafficTotals(0L, 0L)
                updateConnectionStatus(
                    mainViewModel.connectionMessage.value?.takeIf { it.isNotBlank() }
                        ?: getString(R.string.connection_connecting)
                )
                updateActiveProfile()
            }

            ConnectionState.DISCONNECTED -> {
                hasShownAdForSession = false
                binding.btnConnectContainer.isEnabled = true
                binding.btnConnectContainer.setBackgroundResource(R.drawable.bg_connect_button)
                binding.ivConnectIcon.visibility = View.VISIBLE
                binding.pbConnectLoading.visibility = View.GONE
                binding.ivConnectIcon.setImageResource(R.drawable.ic_power_24dp)
                binding.viewPulse.clearAnimation()
                binding.viewPulse.visibility = View.INVISIBLE

                binding.chronometer.stop()
                binding.chronometer.base = SystemClock.elapsedRealtime()
                binding.layoutTest.isFocusable = false
                binding.layoutTest.alpha = 0.45f
                updateTrafficUI(0L, 0L)
                updateTrafficTotals(0L, 0L)
                updateConnectionStatus(
                    mainViewModel.connectionMessage.value?.takeIf { it.isNotBlank() }
                        ?: getString(R.string.connection_not_connected)
                )
                updateActiveProfile()
            }
        }
    }

    private fun updateTrafficUI(uploadRate: Long, downloadRate: Long) {
        binding.tvUploadSpeed.text = getSpeedString(uploadRate)
        binding.tvDownloadSpeed.text = getSpeedString(downloadRate)
    }

    private fun updateTrafficTotals(uploadBytes: Long, downloadBytes: Long) {
        binding.tvUploadTotal.text = formatByteSize(uploadBytes)
        binding.tvDownloadTotal.text = formatByteSize(downloadBytes)
        binding.tvSessionDataUsed.text = formatByteSize(uploadBytes + downloadBytes)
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

    private fun formatByteSize(bytes: Long): String {
        if (bytes < 1024L) return "$bytes B"
        val units = arrayOf("KB", "MB", "GB", "TB")
        var value = bytes.toDouble()
        var unit = -1
        do {
            value /= 1024.0
            unit++
        } while (value >= 1024.0 && unit < units.lastIndex)
        return String.format(Locale.getDefault(), "%.1f %s", value, units[unit])
    }

    private fun updateErrorActionsVisibility() {
        val state = mainViewModel.connectionState.value
        val hasMessage = !mainViewModel.connectionMessage.value.isNullOrBlank()
        val showErrorActions = when (state) {
            ConnectionState.CONNECTING -> false
            ConnectionState.CONNECTED -> mainViewModel.connectionProbeResult.value == false
            else -> hasMessage
        }
        binding.layoutErrorActions.isVisible = showErrorActions
    }

    private fun updateConnectionStatus(message: String) {
        binding.tvConnectionStatus.text = message
        val colorResource = when (mainViewModel.connectionState.value) {
            ConnectionState.CONNECTED -> R.color.colorPing
            ConnectionState.CONNECTING -> R.color.colorBlueBright
            else -> R.color.colorTextSecondary
        }
        binding.viewConnectionIndicator.backgroundTintList =
            ColorStateList.valueOf(ContextCompat.getColor(this, colorResource))
    }

    private fun selectedProfile() = MmkvManager.getSelectServer()
        ?.let { MmkvManager.decodeServerConfig(it) }

    fun updateActiveProfile() {
        val snapshot = V2RayServiceManager.resolveRuntimeSnapshot(this)
        val runtime = snapshot.details.takeIf { snapshot.state == ConnectionState.CONNECTED }
        val displayProfile = snapshot.profile.takeIf { snapshot.state == ConnectionState.CONNECTED }
            ?: selectedProfile()
        binding.tvServerSelectorLabel.setText(
            if (runtime == null) R.string.home_server_selection else R.string.home_engine_profile
        )
        binding.tvServerSelectorName.text = (runtime?.profileName ?: displayProfile?.remarks)
            ?.takeIf { it.isNotBlank() }
            ?: getString(R.string.home_server_no_selection)
        binding.tvServerSelectorDetails.text = if (displayProfile == null) {
            ""
        } else {
            getString(
                R.string.home_server_summary,
                runtime?.endpoint ?: displayProfile.getServerAddressAndPort(),
                displayProfile.configType.name
            )
        }
        val runtimeParts = runtime?.let {
            listOfNotNull(
                it.endpoint?.let { endpoint -> getString(R.string.home_engine_endpoint, endpoint) },
                it.network?.let { network -> getString(R.string.home_engine_transport, network) },
                it.host?.let { host -> getString(R.string.home_engine_host, host) },
                it.sni?.let { sni -> getString(R.string.home_engine_sni, sni) },
                it.path?.let { path -> getString(R.string.home_engine_path, path) }
            )
        }.orEmpty()
        binding.tvServerRuntimeDetails.isVisible = runtimeParts.isNotEmpty()
        binding.tvServerRuntimeDetails.text = if (runtimeParts.isNotEmpty()) {
            getString(R.string.home_engine_details, runtimeParts.joinToString(" · "))
        } else {
            ""
        }
        refreshAdvancedConnectionSettings()
    }

    private fun refreshServerPicker() {
        serverPickerAdapter?.submitProfiles(mainViewModel.serversCache.toList())
        val isEmpty = serverPickerAdapter?.itemCount == 0
        serverPickerNoResults?.isVisible = isEmpty
        serverPickerRecyclerView?.isVisible = isEmpty == false
    }

    private fun showServerPicker() {
        if (serverPickerDialog?.isShowing == true) return

        val dialog = BottomSheetDialog(this)
        val content = layoutInflater.inflate(R.layout.dialog_server_picker, null)
        val search = content.findViewById<EditText>(R.id.et_server_search)
        val btnTestAll = content.findViewById<MaterialButton>(R.id.btn_server_picker_test_all)
        val btnSortFastest = content.findViewById<MaterialButton>(R.id.btn_server_picker_sort_fastest)
        val recyclerView = content.findViewById<RecyclerView>(R.id.recycler_server_picker)
        val noResults = content.findViewById<View>(R.id.tv_server_picker_no_results)
        val adapter = ServerPickerAdapter(
            onSelect = { guid ->
                selectServer(guid)
                dialog.dismiss()
            },
            onEditAddress = { guid ->
                if (showServerAddressDialog(guid)) dialog.dismiss()
            },
            onEditIdentity = { guid ->
                dialog.dismiss()
                showServerIdentityDialog(guid)
            },
            onRename = { guid ->
                showRenameServerDialog(guid)
            },
            onDelete = { guid ->
                showDeleteServerDialog(guid)
            }
        )
        recyclerView.layoutManager = LinearLayoutManager(this)
        recyclerView.adapter = adapter
        adapter.submitProfiles(mainViewModel.serversCache.toList())
        noResults.isVisible = adapter.itemCount == 0
        recyclerView.isVisible = adapter.itemCount > 0
        btnTestAll.setOnClickListener {
            mainViewModel.testAllTcping()
            toast(R.string.connection_test_testing)
        }
        btnSortFastest.setOnClickListener {
            mainViewModel.sortByTestResultsAsync()
        }
        search.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                adapter.filter(s?.toString().orEmpty())
                noResults.isVisible = adapter.itemCount == 0
                recyclerView.isVisible = adapter.itemCount > 0
            }
            override fun afterTextChanged(s: android.text.Editable?) = Unit
        })
        dialog.setContentView(content)
        dialog.setOnShowListener {
            dialog.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        }
        dialog.setOnDismissListener {
            if (serverPickerDialog === dialog) {
                serverPickerDialog = null
                serverPickerAdapter = null
                serverPickerNoResults = null
                serverPickerRecyclerView = null
            }
        }
        serverPickerDialog = dialog
        serverPickerAdapter = adapter
        serverPickerNoResults = noResults
        serverPickerRecyclerView = recyclerView
        dialog.show()
    }

    private fun selectServer(guid: String) {
        val previous = MmkvManager.getSelectServer()
        if (guid == previous) return

        MmkvManager.setSelectServer(guid)
        updateActiveProfile()
        if (V2RayServiceManager.isEngineRunning(this)) {
            restartSelectedServer(guid)
        }
    }

    private fun showServerAddressDialog(guid: String): Boolean {
        val profile = MmkvManager.decodeServerConfig(guid) ?: return false
        if (!profile.hasEditableServerAddress()) return false

        val input = EditText(this).apply {
            hint = getString(R.string.server_picker_address)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setSingleLine()
            setText(profile.server)
            selectAll()
        }
        val container = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            val padding = (20 * resources.displayMetrics.density).toInt()
            setPadding(padding, 0, padding, padding)
            addView(input)
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle(R.string.server_picker_edit_address)
            .setMessage(getString(R.string.server_picker_address_port_unchanged, profile.serverPort.orEmpty()))
            .setView(container)
            .setPositiveButton(R.string.server_picker_save, null)
            .setNegativeButton(android.R.string.cancel, null)
            .show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val address = ServerAddress.normalize(input.text.toString())
            if (address == null) {
                input.error = getString(R.string.server_picker_invalid_address)
                return@setOnClickListener
            }
            val current = MmkvManager.decodeServerConfig(guid)
            if (current == null || !current.hasEditableServerAddress()) {
                toastError(R.string.home_payload_proxy_save_failed)
                return@setOnClickListener
            }
            if (current.server != address) {
                if (!saveServerProfile(guid, current.copy(server = address))) return@setOnClickListener
                updateActiveProfile()
                restartSelectedServerIfActive(guid)
            }
            dialog.dismiss()
        }
        return true
    }

    private fun showServerIdentityDialog(guid: String) {
        val profile = MmkvManager.decodeServerConfig(guid) ?: return
        val density = resources.displayMetrics.density
        val padding = (20 * density).toInt()
        val container = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(padding, (12 * density).toInt(), padding, (4 * density).toInt())
        }
        val (sniLayout, sniInput) = createOutlinedInput(
            hint = getString(R.string.server_picker_sni),
            initialValue = profile.sni.orEmpty()
        )
        val (hostLayout, hostInput) = createOutlinedInput(
            hint = getString(R.string.server_picker_host),
            initialValue = profile.host.orEmpty()
        )
        hostLayout.layoutParams = android.widget.LinearLayout.LayoutParams(
            android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
            android.widget.LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            topMargin = (12 * density).toInt()
        }
        container.addView(sniLayout)
        container.addView(hostLayout)

        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.server_picker_edit_identity)
            .setView(container)
            .setPositiveButton(R.string.server_picker_save) { _, _ ->
                profile.sni = sniInput.text?.toString()?.trim()?.takeIf { it.isNotEmpty() }
                profile.host = hostInput.text?.toString()?.trim()?.takeIf { it.isNotEmpty() }
                if (saveServerProfile(guid, profile)) {
                    updateActiveProfile()
                    restartSelectedServerIfActive(guid)
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun showRenameServerDialog(guid: String) {
        val profile = MmkvManager.decodeServerConfig(guid) ?: return
        val density = resources.displayMetrics.density
        val padding = (20 * density).toInt()
        val container = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(padding, (12 * density).toInt(), padding, (4 * density).toInt())
        }
        val (nameLayout, nameInput) = createOutlinedInput(
            hint = getString(R.string.server_picker_rename),
            initialValue = profile.remarks,
            inputType = InputType.TYPE_CLASS_TEXT
        )
        container.addView(nameLayout)

        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.server_picker_rename)
            .setView(container)
            .setPositiveButton(R.string.server_picker_save) { _, _ ->
                val newName = nameInput.text?.toString()?.trim().orEmpty()
                if (newName.isNotEmpty()) {
                    profile.remarks = newName
                    if (saveServerProfile(guid, profile)) {
                        updateActiveProfile()
                    }
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun createOutlinedInput(
        hint: String,
        initialValue: String,
        inputType: Int = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
    ): Pair<TextInputLayout, TextInputEditText> {
        val textColor = ContextCompat.getColor(this, R.color.colorTextPrimary)
        val hintColor = ColorStateList.valueOf(ContextCompat.getColor(this, R.color.colorTextSecondary))
        val strokeColor = ColorStateList.valueOf(ContextCompat.getColor(this, R.color.colorBlueBright))
        val inputLayout = TextInputLayout(
            this,
            null,
            com.google.android.material.R.attr.textInputOutlinedStyle
        ).apply {
            boxBackgroundMode = TextInputLayout.BOX_BACKGROUND_OUTLINE
            setBoxStrokeColorStateList(strokeColor)
            defaultHintTextColor = hintColor
            endIconMode = TextInputLayout.END_ICON_CLEAR_TEXT
            setEndIconTintList(hintColor)
            this.hint = hint
        }
        val editText = TextInputEditText(inputLayout.context).apply {
            setText(initialValue)
            setTextColor(textColor)
            this.inputType = inputType
        }
        inputLayout.addView(editText)
        return inputLayout to editText
    }

    private fun showDeleteServerDialog(guid: String) {
        if (guid == MmkvManager.getSelectServer()) {
            toast(R.string.toast_action_not_allowed)
            return
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.server_picker_delete)
            .setMessage(R.string.server_picker_delete_confirmation)
            .setPositiveButton(R.string.server_picker_delete) { _, _ ->
                mainViewModel.removeServer(guid)
                mainViewModel.reloadServerListAsync()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun saveServerProfile(guid: String, profile: ProfileItem): Boolean {
        try {
            val savedGuid = MmkvManager.encodeServerConfig(guid, profile)
            val savedProfile = MmkvManager.decodeServerConfig(savedGuid)
            if (savedProfile == null ||
                savedProfile.server != profile.server ||
                savedProfile.serverPort != profile.serverPort ||
                savedProfile.sni != profile.sni ||
                savedProfile.host != profile.host ||
                savedProfile.remarks != profile.remarks
            ) {
                toastError(R.string.home_payload_proxy_save_failed)
                return false
            }
            mainViewModel.reloadServerListAsync()
            return true
        } catch (e: Exception) {
            Log.e(AppConfig.TAG, "Failed to save server profile", e)
            toastError(R.string.home_payload_proxy_save_failed)
            return false
        }
    }

    private fun restartSelectedServerIfActive(guid: String) {
        if (guid == MmkvManager.getSelectServer() && V2RayServiceManager.isEngineRunning(this)) {
            restartSelectedServer(guid)
        }
    }

    private fun restartSelectedServer(guid: String) {
        if (guid != MmkvManager.getSelectServer()) return
        mainViewModel.beginReconnecting(getString(R.string.connection_reconnecting))
        V2RayServiceManager.restartVService(this)
    }

    private fun setupWhatsAppOnlyUi() {
        refreshWhatsAppOnlyUi()

        binding.rowWhatsappOnlyHeader.setOnClickListener {
            binding.switchWhatsappOnly.toggle()
        }

        binding.switchWhatsappOnly.setOnCheckedChangeListener { _, isChecked ->
            if (isUpdatingWhatsAppUi) return@setOnCheckedChangeListener
            var allowRegular = MmkvManager.decodeSettingsBool(AppConfig.PREF_WHATSAPP_ONLY_REGULAR, true)
            var allowBusiness = MmkvManager.decodeSettingsBool(AppConfig.PREF_WHATSAPP_ONLY_BUSINESS, true)
            if (isChecked && !allowRegular && !allowBusiness) {
                allowRegular = true
                allowBusiness = true
                MmkvManager.encodeSettings(AppConfig.PREF_WHATSAPP_ONLY_REGULAR, true)
                MmkvManager.encodeSettings(AppConfig.PREF_WHATSAPP_ONLY_BUSINESS, true)
            }
            MmkvManager.encodeSettings(AppConfig.PREF_WHATSAPP_ONLY_ENABLED, isChecked)
            refreshWhatsAppOnlyUi()
            if (isChecked && !hasAnySelectedWhatsAppInstalled(allowRegular, allowBusiness)) {
                toast(R.string.home_whatsapp_only_not_installed)
            }
            applyWhatsAppFilterIfConnected()
        }

        val chipListener = CompoundButton.OnCheckedChangeListener { _, _ ->
            if (!isUpdatingWhatsAppUi) {
                val allowRegular = binding.chipWhatsappRegular.isChecked
                val allowBusiness = binding.chipWhatsappBusiness.isChecked
                if (!allowRegular && !allowBusiness) {
                    MmkvManager.encodeSettings(AppConfig.PREF_WHATSAPP_ONLY_ENABLED, false)
                    MmkvManager.encodeSettings(AppConfig.PREF_WHATSAPP_ONLY_REGULAR, true)
                    MmkvManager.encodeSettings(AppConfig.PREF_WHATSAPP_ONLY_BUSINESS, true)
                } else {
                    MmkvManager.encodeSettings(AppConfig.PREF_WHATSAPP_ONLY_REGULAR, allowRegular)
                    MmkvManager.encodeSettings(AppConfig.PREF_WHATSAPP_ONLY_BUSINESS, allowBusiness)
                    if (!hasAnySelectedWhatsAppInstalled(allowRegular, allowBusiness)) {
                        toast(R.string.home_whatsapp_only_not_installed)
                    }
                }
                refreshWhatsAppOnlyUi()
                applyWhatsAppFilterIfConnected()
            }
        }
        binding.chipWhatsappRegular.setOnCheckedChangeListener(chipListener)
        binding.chipWhatsappBusiness.setOnCheckedChangeListener(chipListener)
    }

    private fun refreshWhatsAppOnlyUi() {
        val enabled = MmkvManager.decodeSettingsBool(AppConfig.PREF_WHATSAPP_ONLY_ENABLED, false)
        val allowRegular = MmkvManager.decodeSettingsBool(AppConfig.PREF_WHATSAPP_ONLY_REGULAR, true)
        val allowBusiness = MmkvManager.decodeSettingsBool(AppConfig.PREF_WHATSAPP_ONLY_BUSINESS, true)

        isUpdatingWhatsAppUi = true
        binding.switchWhatsappOnly.isChecked = enabled
        binding.chipWhatsappRegular.isChecked = allowRegular
        binding.chipWhatsappBusiness.isChecked = allowBusiness
        binding.chipGroupWhatsappApps.isVisible = enabled
        binding.tvWhatsappOnlySummary.setText(
            when {
                !enabled -> R.string.home_whatsapp_only_off
                allowRegular && allowBusiness -> R.string.home_whatsapp_only_both
                allowRegular -> R.string.home_whatsapp_only_regular
                allowBusiness -> R.string.home_whatsapp_only_business
                else -> R.string.home_whatsapp_only_off
            }
        )
        binding.cardWhatsappOnly.strokeColor = if (enabled) {
            ContextCompat.getColor(this, R.color.colorBlueBright)
        } else {
            0xFF315B8D.toInt()
        }
        isUpdatingWhatsAppUi = false
    }

    private fun hasAnySelectedWhatsAppInstalled(allowRegular: Boolean, allowBusiness: Boolean): Boolean {
        val selectedPackages = VpnAppFilter.whatsAppPackages(allowRegular, allowBusiness)
        return selectedPackages.any { isPackageInstalled(it) }
    }

    private fun isPackageInstalled(packageName: String): Boolean {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                packageManager.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(0))
            } else {
                @Suppress("DEPRECATION")
                packageManager.getPackageInfo(packageName, 0)
            }
            true
        } catch (_: PackageManager.NameNotFoundException) {
            false
        }
    }

    private fun applyWhatsAppFilterIfConnected() {
        if (!V2RayServiceManager.isEngineRunning(this)) return
        toast(R.string.home_whatsapp_only_reconnecting)
        mainViewModel.beginReconnecting(getString(R.string.connection_reconnecting))
        V2RayServiceManager.restartVService(this)
    }

    private fun setupBatteryOptimizationCard() {
        binding.btnBatteryOptimization.setOnClickListener {
            openBatteryOptimizationSettings()
        }
        refreshBatteryOptimizationCard()
    }

    private fun refreshBatteryOptimizationCard() {
        val powerManager = getSystemService(PowerManager::class.java)
        val isIgnoring = powerManager?.isIgnoringBatteryOptimizations(packageName) == true
        binding.cardBatteryOptimization.isVisible = !isIgnoring
    }

    private fun openBatteryOptimizationSettings() {
        val intents = listOf(
            Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS),
            Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package", packageName, null)
            )
        )
        for (intent in intents) {
            try {
                startActivity(intent)
                return
            } catch (_: Exception) {
                // Try fallback intent
            }
        }
        toastError(R.string.toast_failure)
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
        val clearPayloadButton = MaterialButton(this).apply {
            setText(R.string.home_payload_clear)
            isAllCaps = false
            setOnClickListener { customPayload.text?.clear() }
        }
        val presetGroup = ChipGroup(this).apply {
            isSingleLine = true
        }
        presetGroup.addView(Chip(this).apply {
            setText(R.string.home_payload_preset_standard_wss)
            isCheckable = false
            setOnClickListener {
                customPayload.setText(R.string.home_payload_template_standard_wss)
            }
        })
        presetGroup.addView(Chip(this).apply {
            setText(R.string.home_payload_preset_http_connect)
            isCheckable = false
            setOnClickListener {
                customPayload.setText(R.string.home_payload_template_http_connect)
            }
        })
        val presetScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(presetGroup)
        }
        container.addView(android.widget.TextView(this).apply {
            setText(R.string.server_lab_proxy_endpoint)
        })
        container.addView(proxyEndpoint)
        container.addView(android.widget.TextView(this).apply {
            setText(R.string.server_lab_custom_payload)
        })
        container.addView(customPayload)
        container.addView(clearPayloadButton)
        container.addView(presetScroll)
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

    private fun startV2Ray(): Boolean {
        if (MmkvManager.getSelectServer().isNullOrEmpty()) {
            if (mainViewModel.serversCache.isNotEmpty()) {
                val firstGuid = mainViewModel.serversCache[0].guid
                MmkvManager.setSelectServer(firstGuid)
                updateActiveProfile()
            } else {
                mainViewModel.cancelConnecting(getString(R.string.connection_error_no_profile))
                return false
            }
        }

        com.v2ray.ang.handler.V2rayConfigManager.overrideSni = null
        val started = V2RayServiceManager.startVService(this)
        if (!started) {
            mainViewModel.cancelConnecting(mainViewModel.connectionMessage.value)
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
                            mainViewModel.reloadServerListAsync()
                        }
                        count > 0 -> {
                            toastSuccess(getString(R.string.import_summary_profiles, count))
                            mainViewModel.reloadServerListAsync()
                        }
                        countSub > 0 -> {
                            toastSuccess(getString(R.string.import_summary_subscriptions, countSub))
                            mainViewModel.reloadServerListAsync()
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
