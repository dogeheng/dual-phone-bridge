package com.notimirror.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import com.notimirror.MainActivity
import com.notimirror.NotiMirrorApp
import com.notimirror.R
import com.notimirror.ble.AncsClient
import com.notimirror.ble.BleConnectionManager
import com.notimirror.ble.BleScanner
import com.notimirror.ble.ConnectionState
import com.notimirror.ble.ScanEvent
import com.notimirror.bridge.RelayBridgeEvent
import com.notimirror.bridge.RelayWebSocketClient
import com.notimirror.data.AppSettings
import com.notimirror.utils.AppNameFormatter
import com.notimirror.widget.BridgeWidgetProvider
import com.notimirror.widget.BridgeWidgetStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch

private const val TAG = "AncsForegroundService"
private const val CHANNEL_ID = "ancs_service"
private const val NOTIFICATION_ID = 1

const val ACTION_CONNECT = "com.notimirror.action.CONNECT"
const val ACTION_DISCONNECT = "com.notimirror.action.DISCONNECT"
const val EXTRA_DEVICE_ADDRESS = "device_address"

class AncsForegroundService : Service() {

    private val app get() = application as NotiMirrorApp
    private val bleScanner: BleScanner get() = app.container.bleScanner
    private val connectionManager: BleConnectionManager get() = app.container.connectionManager
    @Suppress("unused") // referenced to force init of BLE event loop
    private val ancsClient: AncsClient get() = app.container.ancsClient
    private val relayClient: RelayWebSocketClient get() = app.container.relayClient
    private val settings: AppSettings get() = app.container.settings
    private lateinit var notificationHelper: NotificationHelper
    @Volatile
    private var relaySyncAncs = false

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var targetAddress: String? = null
    private var reconnectEnabled = true
    private var reconnectJob: Job? = null

    override fun onCreate() {
        super.onCreate()
        // Touch ancsClient & relayClient to ensure their init {} blocks run before events arrive
        app.container.ancsClient
        notificationHelper = NotificationHelper(this)
        createNotificationChannel()
        startForeground(NOTIFICATION_ID, buildNotification("Waiting for iPhone…"))
        observeConnectionState()
        observeRelayBridge()

        // Load last connected device from settings
        scope.launch {
            targetAddress = settings.lastDeviceAddress.first()
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_CONNECT -> {
                cancelPendingReconnect()
                reconnectEnabled = true
                val address = intent.getStringExtra(EXTRA_DEVICE_ADDRESS)
                if (address != null) {
                    targetAddress = address
                    scope.launch { settings.setLastDeviceAddress(address) }
                    reconnectToAddress(address)
                } else {
                    scanAndConnect()
                }
            }
            ACTION_DISCONNECT -> {
                reconnectEnabled = false
                cancelPendingReconnect()
                connectionManager.disconnect()
                stopSelf()
            }
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        app.container.repository.onMirroredNotification = null
        cancelPendingReconnect()
        scope.cancel()
        connectionManager.disconnect()
        super.onDestroy()
    }

    private fun observeRelayBridge() {
        settings.relaySyncAncs.onEach { enabled ->
            relaySyncAncs = enabled
        }.launchIn(scope)

        // Optionally mirror iPhone ANCS notifications to Cloudflare Relay history (not pushed back to Bark)
        app.container.repository.onMirroredNotification = { n ->
            if (relaySyncAncs) {
                relayClient.sendEvent(
                    RelayBridgeEvent(
                        type = when (n.categoryId.name) {
                            "IncomingCall", "MissedCall" -> "call"
                            else -> if (n.appIdentifier == "com.apple.MobileSMS") "sms" else "notification"
                        },
                        source = "ios",
                        appId = n.appIdentifier,
                        appName = AppNameFormatter.format(n.appIdentifier, app.container.repository),
                        title = n.title,
                        body = n.message.ifBlank { n.subtitle },
                        pushToBark = false
                    )
                )
            }
        }

        // Receive remote iOS events (e.g. iOS Shortcuts SMS fallback when BLE is out of range)
        relayClient.incomingEvents.onEach { event ->
            if (event.source == "ios") {
                notificationHelper.showRemoteRelayNotification(
                    appName = event.appName,
                    title = event.title,
                    body = event.body,
                    notificationId = event.id.hashCode()
                )
                BridgeWidgetStore.prependMessage(
                    context = this,
                    id = "relay_${event.id}",
                    appName = event.appName,
                    title = event.title,
                    body = event.body,
                    timestampMillis = event.timestamp
                )
                BridgeWidgetProvider.refreshAll(this)
                if (settings.floatingOverlayEnabled.first()) {
                    app.container.floatingOverlay.show(
                        appName = event.appName,
                        title = event.title,
                        body = event.body
                    )
                }
            }
        }.launchIn(scope)
    }

    private fun reconnectToAddress(address: String) {
        scope.launch {
            @Suppress("MissingPermission")
            val adapter = (getSystemService(BLUETOOTH_SERVICE) as BluetoothManager).adapter
            val device = adapter.getRemoteDevice(address)
            connectionManager.connect(device)
        }
    }

    /**
     * Scans for a BLE peripheral advertising the ANCS service UUID and connects
     * to the first one found.  This works only after the iPhone is already bonded.
     */
    private fun scanAndConnect() {
        scope.launch {
            cancelPendingReconnect()
            updateNotification("Scanning for iPhone…")
            val event = bleScanner.scanForAncsDevices()
                .filterIsInstance<ScanEvent.DeviceFound>()
                .first()

            val device = event.result.device
            targetAddress = device.address
            settings.setLastDeviceAddress(device.address)
            Log.d(TAG, "Found ANCS device: ${device.address}")
            updateNotification("Connecting to ${device.name ?: device.address}…")
            connectionManager.connect(device)
        }
    }

    private fun observeConnectionState() {
        connectionManager.connectionState.onEach { state ->
            when (state) {
                is ConnectionState.ServiceDiscovered -> {
                    cancelPendingReconnect()
                    val statusText = if (state.hasAncs) "iPhone connected" else "Connected (no ANCS)"
                    updateNotification(statusText)
                    BridgeWidgetStore.saveStatus(this, if (state.hasAncs) "ANCS LIVE" else "NO ANCS")
                    BridgeWidgetProvider.refreshAll(this)
                }
                ConnectionState.Disconnected -> {
                    updateNotification("Disconnected")
                    BridgeWidgetStore.saveStatus(this, "OFFLINE")
                    BridgeWidgetProvider.refreshAll(this)
                    maybeReconnect()
                }
                ConnectionState.Connecting -> {
                    cancelPendingReconnect()
                    updateNotification("Connecting…")
                }
                ConnectionState.Connected -> {
                    cancelPendingReconnect()
                    updateNotification("Discovering services…")
                }
                is ConnectionState.Error -> {
                    updateNotification("Error: ${state.message}")
                    maybeReconnect()
                }
            }
        }.launchIn(scope)
    }

    private fun maybeReconnect() {
        if (!reconnectEnabled) return
        val address = targetAddress ?: return
        if (reconnectJob?.isActive == true) return

        reconnectJob = scope.launch {
            val autoReconnect = settings.autoReconnect.first()
            if (!autoReconnect) return@launch
            Log.d(TAG, "Auto-reconnecting in 5s…")
            delay(5_000)
            reconnectToAddress(address)
        }
    }

    private fun cancelPendingReconnect() {
        reconnectJob?.cancel()
        reconnectJob = null
    }

    private fun createNotificationChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            "ANCS Background Service",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Keeps the Bluetooth connection to your iPhone alive"
        }
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    private fun buildNotification(text: String): Notification {
        val openIntent = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("DualPhone Bridge")
            .setContentText(text)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentIntent(openIntent)
            .setOngoing(true)
            .setSilent(true)
            .build()
    }

    private fun updateNotification(text: String) {
        getSystemService(NotificationManager::class.java)
            .notify(NOTIFICATION_ID, buildNotification(text))
    }
}
