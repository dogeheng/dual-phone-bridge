package com.notimirror.di

import android.app.Application
import android.bluetooth.BluetoothManager
import android.content.Context
import com.notimirror.ble.AncsClient
import com.notimirror.ble.BleConnectionManager
import com.notimirror.ble.BleScanner
import com.notimirror.bridge.AppUpdater
import com.notimirror.bridge.RelayWebSocketClient
import com.notimirror.data.AppSettings
import com.notimirror.data.NotificationRepository
import com.notimirror.service.FloatingBannerOverlay

// Manual singleton DI container — created once in NotiMirrorApp.
class AppContainer(app: Application) {
    private val bluetoothAdapter =
        (app.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter

    val settings = AppSettings(app)
    val floatingOverlay = FloatingBannerOverlay(app)
    val appUpdater = AppUpdater(app)
    val repository = NotificationRepository(app, settings, floatingOverlay)
    val bleScanner = BleScanner(bluetoothAdapter)
    val connectionManager = BleConnectionManager(app) { event ->
        repository.logDebugEvent(event)
    }
    val ancsClient = AncsClient(connectionManager, repository) // wires BLE event loop on init
    val relayClient = RelayWebSocketClient(settings) { event ->
        repository.logDebugEvent(event)
    }
}
