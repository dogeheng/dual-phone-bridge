package com.notimirror.viewmodel

import android.bluetooth.le.ScanResult
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.notimirror.ble.BleConnectionManager
import com.notimirror.ble.BleScanner
import com.notimirror.ble.ConnectionState
import com.notimirror.ble.ScanEvent
import com.notimirror.bridge.AppUpdater
import com.notimirror.bridge.DefaultBridgePresets
import com.notimirror.bridge.RelayConnectionState
import com.notimirror.bridge.RelayWebSocketClient
import com.notimirror.bridge.UpdateState
import com.notimirror.data.AppSettings
import com.notimirror.data.IPhoneNotification
import com.notimirror.data.NotificationRepository
import com.notimirror.di.AppContainer
import com.notimirror.service.FloatingBannerOverlay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

class MainViewModel(
    val repository: NotificationRepository,
    val connectionManager: BleConnectionManager,
    val bleScanner: BleScanner,
    val settings: AppSettings,
    val relayClient: RelayWebSocketClient,
    val floatingOverlay: FloatingBannerOverlay,
    val appUpdater: AppUpdater
) : ViewModel() {

    val notifications: StateFlow<List<IPhoneNotification>> = repository.notifications
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val connectionState: StateFlow<ConnectionState> = connectionManager.connectionState
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), ConnectionState.Disconnected)

    val debugEvents: StateFlow<List<String>> = repository.debugEvents
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val showBody: StateFlow<Boolean> = settings.showBody
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), true)

    val keepScreenAwake: StateFlow<Boolean> = settings.keepScreenAwake
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)

    val autoReconnect: StateFlow<Boolean> = settings.autoReconnect
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), true)

    val filteredApps: StateFlow<Set<String>> = settings.filteredApps
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptySet())

    val showAndroidNotifications: StateFlow<Boolean> = settings.showAndroidNotifications
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), true)

    val verboseDebugLogging: StateFlow<Boolean> = settings.verboseDebugLogging
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)

    val lastDeviceAddress: StateFlow<String?> = settings.lastDeviceAddress
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    val ancsWhitelistMode: StateFlow<Boolean> = settings.ancsWhitelistMode
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), true)

    val ancsAllowedApps: StateFlow<Set<String>> = settings.ancsAllowedApps
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), DefaultBridgePresets.DEFAULT_IOS_WHITELIST)

    val relayConnectionState: StateFlow<RelayConnectionState> = relayClient.connectionState
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), RelayConnectionState.Disconnected)

    val relayEnabled: StateFlow<Boolean> = settings.relayEnabled
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)

    val relayBaseUrl: StateFlow<String> = settings.relayBaseUrl
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), "")

    val relayToken: StateFlow<String> = settings.relayToken
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), "")

    val relaySyncAncs: StateFlow<Boolean> = settings.relaySyncAncs
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)

    val androidForwardEnabled: StateFlow<Boolean> = settings.androidForwardEnabled
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), true)

    val androidForwardPackages: StateFlow<Set<String>> = settings.androidForwardPackages
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), DefaultBridgePresets.DEFAULT_ANDROID_FORWARD_ALLOWLIST)

    val floatingOverlayEnabled: StateFlow<Boolean> = settings.floatingOverlayEnabled
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), true)

    val updateState: StateFlow<UpdateState> = appUpdater.state
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), UpdateState.Idle)

    private val _scanResults = MutableStateFlow<List<ScanResult>>(emptyList())
    val scanResults: StateFlow<List<ScanResult>> = _scanResults.asStateFlow()

    private val _isScanning = MutableStateFlow(false)
    val isScanning: StateFlow<Boolean> = _isScanning.asStateFlow()

    fun startScan() {
        _scanResults.update { emptyList() }
        _isScanning.update { true }
        viewModelScope.launch {
            bleScanner.scanForAllDevices().collect { event ->
                when (event) {
                    is ScanEvent.DeviceFound -> {
                        _scanResults.update { current ->
                            val existing = current.indexOfFirst { it.device.address == event.result.device.address }
                            if (existing >= 0) current else current + event.result
                        }
                    }
                    is ScanEvent.ScanFailed -> _isScanning.update { false }
                }
            }
        }
    }

    fun stopScan() { _isScanning.update { false } }

    fun clearNotifications() = repository.clear()
    fun clearDebugEvents() = repository.clearDebugEvents()

    fun setShowBody(v: Boolean) = viewModelScope.launch { settings.setShowBody(v) }
    fun setKeepScreenAwake(v: Boolean) = viewModelScope.launch { settings.setKeepScreenAwake(v) }
    fun setAutoReconnect(v: Boolean) = viewModelScope.launch { settings.setAutoReconnect(v) }
    fun setShowAndroidNotifications(v: Boolean) = viewModelScope.launch { settings.setShowAndroidNotifications(v) }
    fun setVerboseDebugLogging(v: Boolean) = viewModelScope.launch { settings.setVerboseDebugLogging(v) }
    fun toggleFilteredApp(bundleId: String) = viewModelScope.launch { settings.toggleFilteredApp(bundleId) }
    fun setLastDeviceAddress(address: String) = viewModelScope.launch { settings.setLastDeviceAddress(address) }

    fun setAncsWhitelistMode(v: Boolean) = viewModelScope.launch { settings.setAncsWhitelistMode(v) }
    fun setAncsAllowedApps(csv: String) = viewModelScope.launch { settings.setAncsAllowedApps(csv) }
    fun setRelayEnabled(v: Boolean) = viewModelScope.launch { settings.setRelayEnabled(v) }
    fun setRelayBaseUrl(url: String) = viewModelScope.launch { settings.setRelayBaseUrl(url) }
    fun setRelayToken(token: String) = viewModelScope.launch { settings.setRelayToken(token) }
    fun setRelaySyncAncs(v: Boolean) = viewModelScope.launch { settings.setRelaySyncAncs(v) }
    fun setAndroidForwardEnabled(v: Boolean) = viewModelScope.launch { settings.setAndroidForwardEnabled(v) }
    fun setAndroidForwardPackages(csv: String) = viewModelScope.launch { settings.setAndroidForwardPackages(csv) }
    fun setFloatingOverlayEnabled(v: Boolean) = viewModelScope.launch { settings.setFloatingOverlayEnabled(v) }
    fun testFloatingOverlay() {
        floatingOverlay.show(
            appName = "DualPhone Bridge",
            title = "Cyber 实时悬浮窗测试",
            body = "收到 iPhone 微信、短信或来电时，会在顶部实时弹出本状态窗！"
        )
    }
    fun checkForAppUpdate() = viewModelScope.launch { appUpdater.checkForUpdate() }
    fun downloadAndInstallUpdate(version: String, url: String) = viewModelScope.launch {
        appUpdater.downloadAndInstall(version, url)
    }
    fun sendRelayTestNotification() = relayClient.sendTestToBark()
    fun reconnectRelay() = relayClient.connect()

    class Factory(private val container: AppContainer) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T =
            MainViewModel(
                container.repository,
                container.connectionManager,
                container.bleScanner,
                container.settings,
                container.relayClient,
                container.floatingOverlay,
                container.appUpdater
            ) as T
    }
}
