package com.v2ray.ang.viewmodel

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.AssetManager
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.viewModelScope
import com.v2ray.ang.AngApplication
import com.v2ray.ang.AppConfig
import com.v2ray.ang.R
import com.v2ray.ang.dto.ConnectionState
import com.v2ray.ang.dto.EngineRuntimeSnapshot
import com.v2ray.ang.dto.ProfileItem
import com.v2ray.ang.dto.ServersCache
import com.v2ray.ang.extension.serializable
import com.v2ray.ang.extension.toastError
import com.v2ray.ang.extension.toastSuccess
import com.v2ray.ang.handler.AngConfigManager
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.handler.SettingsManager
import com.v2ray.ang.handler.SpeedtestManager
import com.v2ray.ang.handler.SubscriptionUpdater
import com.v2ray.ang.handler.V2RayServiceManager
import com.v2ray.ang.util.EngineStateSync
import com.v2ray.ang.util.MessageUtil
import com.v2ray.ang.util.Utils
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.util.Collections

class MainViewModel(application: Application) : AndroidViewModel(application) {
    private var serverList = MmkvManager.decodeServerList()
    var subscriptionId: String = MmkvManager.decodeSettingsString(AppConfig.CACHE_SUBSCRIPTION_ID, "").orEmpty()

    //var keywordFilter: String = MmkvManager.MmkvManager.decodeSettingsString(AppConfig.CACHE_KEYWORD_FILTER, "")?:""
    var keywordFilter = ""
    val serversCache = mutableListOf<ServersCache>()
    val connectionState by lazy { MutableLiveData(ConnectionState.DISCONNECTED) }
    val isRunning by lazy { MutableLiveData(false) }
    val isLoading by lazy { MutableLiveData(false) }
    val sessionStartTime by lazy { MutableLiveData(0L) }
    val trafficSpeed by lazy { MutableLiveData(0L to 0L) }
    val sessionTrafficTotal by lazy { MutableLiveData(0L to 0L) }
    val updateListAction by lazy { MutableLiveData<Int>() }
    val serverPingUpdated by lazy { MutableLiveData<String>() }
    val updateTestResultAction by lazy { MutableLiveData<String>() }
    val universalUpdateStatus by lazy { MutableLiveData<String>() }
    val remainingTime by lazy { MutableLiveData<String>() }
    val connectionMessage by lazy { MutableLiveData<String?>() }
    val connectionProbeResult by lazy { MutableLiveData<Boolean?>() }
    private val tcpingTestScope by lazy { CoroutineScope(Dispatchers.IO) }
    private var timePollJob: Job? = null
    private var reloadJob: Job? = null
    @Volatile
    private var lastFormattedRemainingTime: String? = null
    private var isRestarting = false
    private var pendingConnectDeadlineMs = 0L
    private var isListening = false
    private var uiVisible = false

    /**
     * Refer to the official documentation for [registerReceiver](https://developer.android.com/reference/androidx/core/content/ContextCompat#registerReceiver(android.content.Context,android.content.BroadcastReceiver,android.content.IntentFilter,int):
     * `registerReceiver(Context, BroadcastReceiver, IntentFilter, int)`.
     */
    fun startListenBroadcast() {
        if (!isListening) {
            val mFilter = IntentFilter(AppConfig.BROADCAST_ACTION_ACTIVITY)
            ContextCompat.registerReceiver(getApplication(), mMsgReceiver, mFilter, Utils.receiverFlags())
            isListening = true
        }
        synchronizeEngineState()
        MessageUtil.sendMsg2Service(getApplication(), AppConfig.MSG_REGISTER_CLIENT, "")
    }

    fun setUiVisible(visible: Boolean) {
        uiVisible = visible
        MessageUtil.sendMsg2Service(getApplication(), AppConfig.MSG_UI_VISIBILITY, visible)
        if (visible) {
            synchronizeEngineState()
            MessageUtil.sendMsg2Service(getApplication(), AppConfig.MSG_REGISTER_CLIENT, "")
        }
    }

    fun beginConnecting() {
        isRestarting = false
        pendingConnectDeadlineMs = SystemClock.elapsedRealtime() + EngineStateSync.STARTUP_GRACE_MS
        connectionProbeResult.value = null
        connectionMessage.value = null
        applyConnectionState(ConnectionState.CONNECTING)
    }

    fun cancelConnecting(errorMessage: String? = null) {
        isRestarting = false
        pendingConnectDeadlineMs = 0L
        connectionMessage.value = errorMessage
        applyConnectionState(ConnectionState.DISCONNECTED)
    }

    fun beginReconnecting(message: String) {
        isRestarting = true
        pendingConnectDeadlineMs = SystemClock.elapsedRealtime() + EngineStateSync.STARTUP_GRACE_MS
        connectionProbeResult.value = null
        connectionMessage.value = message
        applyConnectionState(ConnectionState.CONNECTING)
    }

    private fun applyConnectionState(
        newState: ConnectionState,
        startTime: Long = 0L,
        clearMessageOnConnect: Boolean = true
    ) {
        when (newState) {
            ConnectionState.CONNECTED -> {
                isRestarting = false
                pendingConnectDeadlineMs = 0L
                if (connectionState.value != ConnectionState.CONNECTED && clearMessageOnConnect) {
                    connectionMessage.value = null
                    connectionProbeResult.value = null
                }
                if (sessionStartTime.value != startTime) {
                    sessionStartTime.value = startTime
                }
                if (isLoading.value != false) {
                    isLoading.value = false
                }
                if (isRunning.value != true) {
                    isRunning.value = true
                }
                if (connectionState.value != ConnectionState.CONNECTED) {
                    connectionState.value = ConnectionState.CONNECTED
                    if (uiVisible) {
                        startTimePolling()
                    }
                }
            }

            ConnectionState.CONNECTING -> {
                if (sessionStartTime.value != 0L) {
                    sessionStartTime.value = 0L
                }
                if (trafficSpeed.value != (0L to 0L)) {
                    trafficSpeed.value = 0L to 0L
                }
                if (sessionTrafficTotal.value != (0L to 0L)) {
                    sessionTrafficTotal.value = 0L to 0L
                }
                if (isRunning.value != false) {
                    isRunning.value = false
                }
                if (isLoading.value != true) {
                    isLoading.value = true
                }
                if (connectionState.value != ConnectionState.CONNECTING) {
                    connectionState.value = ConnectionState.CONNECTING
                    if (uiVisible) {
                        stopTimePolling()
                        refreshRemainingTime()
                    }
                }
            }

            ConnectionState.DISCONNECTED -> {
                isRestarting = false
                pendingConnectDeadlineMs = 0L
                if (connectionProbeResult.value != null) {
                    connectionProbeResult.value = null
                }
                if (sessionStartTime.value != 0L) {
                    sessionStartTime.value = 0L
                }
                if (trafficSpeed.value != (0L to 0L)) {
                    trafficSpeed.value = 0L to 0L
                }
                if (sessionTrafficTotal.value != (0L to 0L)) {
                    sessionTrafficTotal.value = 0L to 0L
                }
                if (isLoading.value != false) {
                    isLoading.value = false
                }
                if (isRunning.value != false) {
                    isRunning.value = false
                }
                if (connectionState.value != ConnectionState.DISCONNECTED) {
                    connectionState.value = ConnectionState.DISCONNECTED
                    if (uiVisible) {
                        stopTimePolling()
                        refreshRemainingTime()
                    }
                }
            }
        }
    }

    fun synchronizeEngineState(force: Boolean = false) {
        val snapshot = V2RayServiceManager.resolveRuntimeSnapshot(getApplication())
        applyRuntimeSnapshot(snapshot, force)
    }

    suspend fun synchronizeEngineStateAsync(force: Boolean = false) {
        val snapshot = withContext(Dispatchers.IO) {
            V2RayServiceManager.resolveRuntimeSnapshot(getApplication())
        }
        applyRuntimeSnapshot(snapshot, force)
    }

    private fun applyRuntimeSnapshot(snapshot: EngineRuntimeSnapshot, force: Boolean) {
        val nowElapsed = SystemClock.elapsedRealtime()
        when (snapshot.state) {
            ConnectionState.CONNECTED -> {
                if (isRestarting && !force) return
                applyConnectionState(ConnectionState.CONNECTED, startTime = snapshot.startTime)
            }

            ConnectionState.CONNECTING -> {
                if (!snapshot.statusMessage.isNullOrBlank()) {
                    connectionMessage.value = snapshot.statusMessage
                }
                applyConnectionState(ConnectionState.CONNECTING)
            }

            ConnectionState.DISCONNECTED -> {
                val reconciled = EngineStateSync.reconcileUiState(
                    snapshot = snapshot,
                    isPendingConnect = pendingConnectDeadlineMs > 0L,
                    pendingConnectDeadlineMs = pendingConnectDeadlineMs,
                    isRestarting = isRestarting,
                    nowElapsedMs = nowElapsed
                )
                if (reconciled.state == ConnectionState.CONNECTING) {
                    applyConnectionState(ConnectionState.CONNECTING)
                } else {
                    val previousState = connectionState.value
                    if (reconciled.timedOutStartup) {
                        connectionMessage.value =
                            getApplication<AngApplication>().getString(R.string.connection_error_generic)
                    } else if (previousState == ConnectionState.CONNECTED) {
                        connectionMessage.value = null
                    }
                    applyConnectionState(ConnectionState.DISCONNECTED)
                }
            }
        }
    }

    /**
     * Called when the ViewModel is cleared.
     */
    override fun onCleared() {
        getApplication<AngApplication>().unregisterReceiver(mMsgReceiver)
        isListening = false
        tcpingTestScope.coroutineContext[Job]?.cancelChildren()
        timePollJob?.cancel()
        reloadJob?.cancel()
        SpeedtestManager.closeAllTcpSockets()
        Log.i(AppConfig.TAG, "Main ViewModel is cleared")
        super.onCleared()
    }

    fun refreshRemainingTime() {
        viewModelScope.launch(Dispatchers.IO) {
            postRemainingTimeIfChanged(MmkvManager.getTimeBalance())
        }
    }

    fun startTimePolling() {
        timePollJob?.cancel()
        timePollJob = viewModelScope.launch(Dispatchers.IO) {
            postRemainingTimeIfChanged(MmkvManager.getTimeBalance())
            while (isActive && connectionState.value == ConnectionState.CONNECTED) {
                delay(1_000L)
                postRemainingTimeIfChanged(MmkvManager.getTimeBalance())
            }
        }
    }

    fun stopTimePolling() {
        timePollJob?.cancel()
        timePollJob = null
    }

    private fun postRemainingTimeIfChanged(balance: Long) {
        val seconds = balance.coerceAtLeast(0L) / 1000L
        val h = seconds / 3600L
        val m = (seconds % 3600L) / 60L
        val s = seconds % 60L
        val timeStr = String.format("%02d:%02d:%02d", h, m, s)
        val formatted = getApplication<Application>().getString(R.string.home_time_left, timeStr)
        if (formatted != lastFormattedRemainingTime) {
            lastFormattedRemainingTime = formatted
            remainingTime.postValue(formatted)
        }
    }

    /**
     * Reloads the server list.
     */
    fun reloadServerList() {
        reloadJob?.cancel()
        serverList = MmkvManager.decodeServerList()
        updateCache()
        updateListAction.value = -1
    }

    /**
     * Reloads the server list off the main thread to keep UI transitions smooth.
     */
    fun reloadServerListAsync() {
        reloadJob?.cancel()
        val activeSubscriptionId = subscriptionId
        val activeFilter = keywordFilter.lowercase()
        reloadJob = viewModelScope.launch(Dispatchers.IO) {
            val decodedList = MmkvManager.decodeServerList()
            val builtCache = ArrayList<ServersCache>(decodedList.size)
            for (guid in decodedList) {
                val profile = MmkvManager.decodeServerConfig(guid) ?: continue
                if (activeSubscriptionId.isNotEmpty() && activeSubscriptionId != profile.subscriptionId) {
                    continue
                }
                if (activeFilter.isEmpty() || profile.remarks.lowercase().contains(activeFilter)) {
                    builtCache.add(ServersCache(guid, profile))
                }
            }
            withContext(Dispatchers.Main) {
                serverList = decodedList
                synchronized(this@MainViewModel) {
                    serversCache.clear()
                    serversCache.addAll(builtCache)
                }
                updateListAction.value = -1
            }
        }
    }

    /**
     * Removes a server by its GUID.
     * @param guid The GUID of the server to remove.
     */
    fun removeServer(guid: String) {
        serverList.remove(guid)
        MmkvManager.removeServer(guid)
        val index = getPosition(guid)
        if (index >= 0) {
            serversCache.removeAt(index)
        }
    }

//    /**
//     * Appends a custom configuration server.
//     * @param server The server configuration to append.
//     * @return True if the server was successfully appended, false otherwise.
//     */
//    fun appendCustomConfigServer(server: String): Boolean {
//        if (server.contains("inbounds")
//            && server.contains("outbounds")
//            && server.contains("routing")
//        ) {
//            try {
//                val config = CustomFmt.parse(server) ?: return false
//                config.subscriptionId = subscriptionId
//                val key = MmkvManager.encodeServerConfig("", config)
//                MmkvManager.encodeServerRaw(key, server)
//                serverList.add(0, key)
////                val profile = ProfileLiteItem(
////                    configType = config.configType,
////                    subscriptionId = config.subscriptionId,
////                    remarks = config.remarks,
////                    server = config.getProxyOutbound()?.getServerAddress(),
////                    serverPort = config.getProxyOutbound()?.getServerPort(),
////                )
//                serversCache.add(0, ServersCache(key, config))
//                return true
//            } catch (e: Exception) {
//                e.printStackTrace()
//            }
//        }
//        return false
//    }

    /**
     * Swaps the positions of two servers.
     * @param fromPosition The initial position of the server.
     * @param toPosition The target position of the server.
     */
    fun swapServer(fromPosition: Int, toPosition: Int) {
        if (subscriptionId.isEmpty()) {
            Collections.swap(serverList, fromPosition, toPosition)
        } else {
            val fromPosition2 = serverList.indexOf(serversCache[fromPosition].guid)
            val toPosition2 = serverList.indexOf(serversCache[toPosition].guid)
            Collections.swap(serverList, fromPosition2, toPosition2)
        }
        Collections.swap(serversCache, fromPosition, toPosition)
        MmkvManager.encodeServerList(serverList)
    }

    /**
     * Updates the cache of servers.
     */
    @Synchronized
    fun updateCache() {
        serversCache.clear()
        for (guid in serverList) {
            var profile = MmkvManager.decodeServerConfig(guid) ?: continue
//            var profile = MmkvManager.decodeProfileConfig(guid)
//            if (profile == null) {
//                val config = MmkvManager.decodeServerConfig(guid) ?: continue
//                profile = ProfileLiteItem(
//                    configType = config.configType,
//                    subscriptionId = config.subscriptionId,
//                    remarks = config.remarks,
//                    server = config.getProxyOutbound()?.getServerAddress(),
//                    serverPort = config.getProxyOutbound()?.getServerPort(),
//                )
//                MmkvManager.encodeServerConfig(guid, config)
//            }

            if (subscriptionId.isNotEmpty() && subscriptionId != profile.subscriptionId) {
                continue
            }

            if (keywordFilter.isEmpty() || profile.remarks.lowercase().contains(keywordFilter.lowercase())) {
                serversCache.add(ServersCache(guid, profile))
            }
        }
    }

    /**
     * Updates the configuration via subscription for all servers.
     * @return The number of updated configurations.
     */
    fun updateConfigViaSubAll(): Int {
        viewModelScope.launch(Dispatchers.IO) {
            val count = AngConfigManager.updateConfigViaSubAll()
            withContext(Dispatchers.Main) {
                if (count > 0) {
                    reloadServerList()
                    getApplication<AngApplication>().toastSuccess(R.string.toast_success)
                } else {
                    getApplication<AngApplication>().toastSuccess(R.string.toast_success)
                }
            }
        }
        return 0
    }

    fun startUniversalUpdate() {
        viewModelScope.launch(Dispatchers.IO) {
            SubscriptionUpdater.updateUniversalSubscription { status ->
                 universalUpdateStatus.postValue(status)
            }
            withContext(Dispatchers.Main) {
                universalUpdateStatus.value = "" // Clear status when done
                reloadServerListAsync()
                MmkvManager.encodeSettings(AppConfig.PREF_UNIVERSAL_INIT, true)
            }
        }
    }

    fun checkFirstRun() {
        val isInit = MmkvManager.decodeSettingsBool(AppConfig.PREF_UNIVERSAL_INIT, false)
        if (!isInit) {
            startUniversalUpdate()
        }
    }

    /**
     * Exports all servers.
     * @return The number of exported servers.
     */
    fun exportAllServer(): Int {
        val serverListCopy =
            if (subscriptionId.isEmpty() && keywordFilter.isEmpty()) {
                serverList
            } else {
                serversCache.map { it.guid }.toList()
            }

        val ret = AngConfigManager.shareNonCustomConfigsToClipboard(
            getApplication<AngApplication>(),
            serverListCopy
        )
        return ret
    }

    /**
     * Tests the TCP ping for all servers.
     */
    fun testAllTcping() {
        tcpingTestScope.coroutineContext[Job]?.cancelChildren()
        SpeedtestManager.closeAllTcpSockets()
        val serversCopy = serversCache.toList()
        MmkvManager.clearAllTestDelayResults(serversCopy.map { it.guid })
        updateListAction.value = -1

        val concurrencyLimiter = Semaphore(MAX_CONCURRENT_TCPINGS)
        for (item in serversCopy) {
            item.profile.let { outbound ->
                val serverAddress = outbound.server
                val serverPort = outbound.serverPort?.toIntOrNull()
                if (serverAddress != null && serverPort != null) {
                    tcpingTestScope.launch {
                        val testResult = concurrencyLimiter.withPermit {
                            SpeedtestManager.tcping(serverAddress, serverPort)
                        }
                        MmkvManager.encodeServerTestDelayMillis(item.guid, testResult)
                        serverPingUpdated.postValue(item.guid)
                    }
                }
            }
        }
    }

    /**
     * Tests the real ping for all servers.
     */
    fun testAllRealPing() {
        MessageUtil.sendMsg2TestService(getApplication(), AppConfig.MSG_MEASURE_CONFIG_CANCEL, "")
        MmkvManager.clearAllTestDelayResults(serversCache.map { it.guid }.toList())
        updateListAction.value = -1

        val serversCopy = serversCache.toList()
        viewModelScope.launch(Dispatchers.Default) {
            for (item in serversCopy) {
                MessageUtil.sendMsg2TestService(getApplication(), AppConfig.MSG_MEASURE_CONFIG, item.guid)
            }
        }
    }

    /**
     * Tests the real ping for the current server.
     */
    fun testCurrentServerRealPing() {
        MessageUtil.sendMsg2Service(getApplication(), AppConfig.MSG_MEASURE_DELAY, "")
    }

    /**
     * Changes the subscription ID.
     * @param id The new subscription ID.
     */
    fun subscriptionIdChanged(id: String) {
        if (subscriptionId != id) {
            subscriptionId = id
            MmkvManager.encodeSettings(AppConfig.CACHE_SUBSCRIPTION_ID, subscriptionId)
            reloadServerList()
        }
    }

    /**
     * Gets the subscriptions.
     * @param context The context.
     * @return A pair of lists containing the subscription IDs and remarks.
     */
    fun getSubscriptions(context: Context): Pair<MutableList<String>?, MutableList<String>?> {
        val subscriptions = MmkvManager.decodeSubscriptions()
        if (subscriptionId.isNotEmpty()
            && !subscriptions.map { it.first }.contains(subscriptionId)
        ) {
            subscriptionIdChanged("")
        }
        if (subscriptions.isEmpty()) {
            return null to null
        }
        val listId = subscriptions.map { it.first }.toMutableList()
        listId.add(0, "")
        val listRemarks = subscriptions.map { it.second.remarks }.toMutableList()
        listRemarks.add(0, context.getString(R.string.filter_config_all))

        return listId to listRemarks
    }

    /**
     * Gets the position of a server by its GUID.
     * @param guid The GUID of the server.
     * @return The position of the server.
     */
    fun getPosition(guid: String): Int {
        serversCache.forEachIndexed { index, it ->
            if (it.guid == guid)
                return index
        }
        return -1
    }

    /**
     * Removes duplicate servers.
     * @return The number of removed servers.
     */
    fun removeDuplicateServer(): Int {
        val serversCacheCopy = mutableListOf<Pair<String, ProfileItem>>()
        for (it in serversCache) {
            val config = MmkvManager.decodeServerConfig(it.guid) ?: continue
            serversCacheCopy.add(Pair(it.guid, config))
        }

        val deleteServer = mutableListOf<String>()
        serversCacheCopy.forEachIndexed { index, it ->
            val outbound = it.second
            serversCacheCopy.forEachIndexed { index2, it2 ->
                if (index2 > index) {
                    val outbound2 = it2.second
                    if (outbound.equals(outbound2) && !deleteServer.contains(it2.first)) {
                        deleteServer.add(it2.first)
                    }
                }
            }
        }
        for (it in deleteServer) {
            MmkvManager.removeServer(it)
        }

        return deleteServer.count()
    }

    /**
     * Removes all servers.
     * @return The number of removed servers.
     */
    fun removeAllServer(): Int {
        val count =
            if (subscriptionId.isEmpty() && keywordFilter.isEmpty()) {
                MmkvManager.removeAllServer()
            } else {
                val serversCopy = serversCache.toList()
                for (item in serversCopy) {
                    MmkvManager.removeServer(item.guid)
                }
                serversCache.toList().count()
            }
        return count
    }

    /**
     * Removes invalid servers.
     * @return The number of removed servers.
     */
    fun removeInvalidServer(): Int {
        var count = 0
        if (subscriptionId.isEmpty() && keywordFilter.isEmpty()) {
            count += MmkvManager.removeInvalidServer("")
        } else {
            val serversCopy = serversCache.toList()
            for (item in serversCopy) {
                count += MmkvManager.removeInvalidServer(item.guid)
            }
        }
        return count
    }

    fun sortByTestResultsAsync() {
        viewModelScope.launch(Dispatchers.IO) {
            sortByTestResults()
            withContext(Dispatchers.Main) {
                reloadServerListAsync()
            }
        }
    }

    /**
     * Sorts servers by their test results.
     */
    fun sortByTestResults() {
        data class ServerDelay(var guid: String, var testDelayMillis: Long)

        val serverDelays = mutableListOf<ServerDelay>()
        val serverList = MmkvManager.decodeServerList()
        serverList.forEach { key ->
            val delay = MmkvManager.decodeServerAffiliationInfo(key)?.testDelayMillis ?: 0L
            serverDelays.add(ServerDelay(key, if (delay <= 0L) 999999 else delay))
        }
        serverDelays.sortBy { it.testDelayMillis }

        serverDelays.forEach {
            serverList.remove(it.guid)
            serverList.add(it.guid)
        }

        MmkvManager.encodeServerList(serverList)
    }

    /**
     * Initializes assets.
     * @param assets The asset manager.
     */
    fun initAssets(assets: AssetManager) {
        viewModelScope.launch(Dispatchers.Default) {
            SettingsManager.initAssets(getApplication<AngApplication>(), assets)
        }
    }

    /**
     * Filters the configuration by a keyword.
     * @param keyword The keyword to filter by.
     */
    fun filterConfig(keyword: String) {
        if (keyword == keywordFilter) {
            return
        }
        keywordFilter = keyword
        MmkvManager.encodeSettings(AppConfig.CACHE_KEYWORD_FILTER, keywordFilter)
        reloadServerList()
    }

    private val mMsgReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            when (intent?.getIntExtra("key", 0)) {
                AppConfig.MSG_STATE_RUNNING -> {
                    synchronizeEngineState(force = true)
                }

                AppConfig.MSG_STATE_CONNECTING -> {
                    val message = intent.getStringExtra("content")?.takeIf { it.isNotBlank() }
                    if (message != null) {
                        connectionMessage.value = message
                    }
                    if (pendingConnectDeadlineMs <= 0L) {
                        pendingConnectDeadlineMs = SystemClock.elapsedRealtime() + EngineStateSync.STARTUP_GRACE_MS
                    }
                    applyConnectionState(ConnectionState.CONNECTING)
                }

                AppConfig.MSG_STATE_NOT_RUNNING -> {
                    pendingConnectDeadlineMs = 0L
                    isRestarting = false
                    synchronizeEngineState()
                }

                AppConfig.MSG_STATE_START_SUCCESS -> {
                    getApplication<AngApplication>().toastSuccess(R.string.toast_services_success)
                    val snapshot = V2RayServiceManager.resolveRuntimeSnapshot(getApplication())
                    applyConnectionState(ConnectionState.CONNECTED, startTime = snapshot.startTime)
                    MessageUtil.sendMsg2Service(getApplication(), AppConfig.MSG_UI_VISIBILITY, uiVisible)
                }

                AppConfig.MSG_STATE_START_FAILURE -> {
                    val message = intent.getStringExtra("content")
                        ?.takeIf { it.isNotBlank() }
                        ?: getApplication<AngApplication>().getString(R.string.connection_error_generic)
                    val snapshot = V2RayServiceManager.resolveRuntimeSnapshot(getApplication())
                    if (snapshot.state == ConnectionState.CONNECTED) {
                        applyConnectionState(
                            ConnectionState.CONNECTED,
                            startTime = snapshot.startTime,
                            clearMessageOnConnect = false
                        )
                    } else {
                        applyConnectionState(ConnectionState.DISCONNECTED)
                    }
                    connectionMessage.value = message
                    connectionProbeResult.value = null
                    getApplication<AngApplication>().toastError(message)
                }

                AppConfig.MSG_STATE_RESTART -> {
                    val message = intent.getStringExtra("content")
                        ?.takeIf { it.isNotBlank() }
                        ?: getApplication<AngApplication>().getString(R.string.connection_reconnecting)
                    beginReconnecting(message)
                }

                AppConfig.MSG_STATE_STOP_SUCCESS -> {
                    isRestarting = false
                    pendingConnectDeadlineMs = 0L
                    connectionMessage.value = null
                    applyConnectionState(ConnectionState.DISCONNECTED)
                }

                AppConfig.MSG_TRAFFIC_STATS -> {
                    val stats = (intent.getSerializableExtra("content") as? LongArray)
                        ?: intent.getLongArrayExtra("content")
                    if (stats != null && stats.size >= 2 && connectionState.value == ConnectionState.CONNECTED) {
                        trafficSpeed.value = stats[0] to stats[1]
                        if (stats.size >= 4) {
                            sessionTrafficTotal.value = stats[2] to stats[3]
                        }
                    }
                }

                AppConfig.MSG_MEASURE_DELAY_SUCCESS -> {
                    updateTestResultAction.value = intent.getStringExtra("content")
                }

                AppConfig.MSG_CONNECTION_DIAGNOSTIC_HINT -> {
                    connectionMessage.value = intent.getStringExtra("content")
                }

                AppConfig.MSG_CONNECTION_PROBE_RESULT -> {
                    connectionProbeResult.value = intent.getBooleanExtra("content", false)
                }

                AppConfig.MSG_MEASURE_CONFIG_SUCCESS -> {
                    val resultPair = intent.serializable<Pair<String, Long>>("content") ?: return
                    MmkvManager.encodeServerTestDelayMillis(resultPair.first, resultPair.second)
                    serverPingUpdated.value = resultPair.first
                }
            }
        }
    }

    private companion object {
        const val MAX_CONCURRENT_TCPINGS = 12
    }
}
