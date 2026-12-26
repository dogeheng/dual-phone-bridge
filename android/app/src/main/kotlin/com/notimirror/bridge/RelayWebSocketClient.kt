package com.notimirror.bridge

import android.util.Log
import com.notimirror.data.AppSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

private const val TAG = "RelayWebSocketClient"
private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

/**
 * Maintains a persistent WebSocket connection to the Cloudflare Workers Durable Object relay.
 * - Uses lightweight "ping" heartbeats handled at the Cloudflare edge (0 hibernation compute cost).
 * - Automatically falls back to HTTP POST /api/android-notify if the socket is temporarily reconnecting.
 * - Receives remote iOS events (e.g. iOS Shortcuts SMS fallback) and emits them on [incomingEvents].
 */
class RelayWebSocketClient(
    private val settings: AppSettings,
    private val logEvent: (String) -> Unit
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val okHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS) // required for long-lived WebSockets
        .writeTimeout(15, TimeUnit.SECONDS)
        .build()

    private val _connectionState = MutableStateFlow<RelayConnectionState>(RelayConnectionState.Disconnected)
    val connectionState: StateFlow<RelayConnectionState> = _connectionState.asStateFlow()

    private val _incomingEvents = MutableSharedFlow<RelayBridgeEvent>(extraBufferCapacity = 32)
    val incomingEvents: SharedFlow<RelayBridgeEvent> = _incomingEvents.asSharedFlow()

    @Volatile
    private var webSocket: WebSocket? = null
    @Volatile
    private var enabled = false
    @Volatile
    private var baseUrl = ""
    @Volatile
    private var token = ""

    private var heartbeatJob: Job? = null
    private var reconnectJob: Job? = null
    private var reconnectAttempt = 0

    init {
        combine(
            settings.relayEnabled,
            settings.relayBaseUrl,
            settings.relayToken
        ) { isEnabled, url, secret ->
            Triple(isEnabled, normalizeBaseUrl(url), secret.trim())
        }
            .distinctUntilChanged()
            .onEach { (isEnabled, url, secret) ->
                enabled = isEnabled
                baseUrl = url
                token = secret
                reconnectAttempt = 0
                if (enabled && baseUrl.isNotBlank() && token.isNotBlank()) {
                    connect()
                } else {
                    disconnect()
                }
            }
            .launchIn(scope)
    }

    fun connect() {
        val currentUrl = baseUrl
        val currentToken = token
        if (!enabled || currentUrl.isBlank() || currentToken.isBlank()) {
            _connectionState.value = RelayConnectionState.Disconnected
            return
        }

        cancelJobs()
        closeSocketQuietly()

        val wsUrl = toWebSocketUrl(currentUrl)
        _connectionState.value = RelayConnectionState.Connecting
        logEvent("🌐 Relay: connecting to $wsUrl")

        val request = Request.Builder()
            .url(wsUrl)
            .header("Authorization", "Bearer $currentToken")
            .build()

        webSocket = okHttpClient.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(ws: WebSocket, response: Response) {
                reconnectAttempt = 0
                _connectionState.value = RelayConnectionState.Connected
                logEvent("🌐 Relay: WebSocket connected")
                startHeartbeat(ws)
            }

            override fun onMessage(ws: WebSocket, text: String) {
                if (text == "pong") return
                handleServerMessage(ws, text)
            }

            override fun onClosing(ws: WebSocket, code: Int, reason: String) {
                ws.close(1000, null)
            }

            override fun onClosed(ws: WebSocket, code: Int, reason: String) {
                if (ws !== webSocket) return
                heartbeatJob?.cancel()
                webSocket = null
                _connectionState.value = RelayConnectionState.Disconnected
                logEvent("🌐 Relay: disconnected ($code $reason)")
                scheduleReconnect()
            }

            override fun onFailure(ws: WebSocket, t: Throwable, response: Response?) {
                if (ws !== webSocket) return
                heartbeatJob?.cancel()
                webSocket = null
                val msg = response?.code?.let { "HTTP $it: ${t.message}" } ?: (t.message ?: "connection failed")
                Log.w(TAG, "WebSocket failure: $msg", t)
                _connectionState.value = RelayConnectionState.Error(msg)
                logEvent("🌐 Relay error: $msg")
                scheduleReconnect()
            }
        })
    }

    fun disconnect() {
        cancelJobs()
        closeSocketQuietly()
        _connectionState.value = RelayConnectionState.Disconnected
    }

    /**
     * Sends a bridge event over WebSocket if connected; falls back to HTTP POST for Android->iPhone events.
     */
    fun sendEvent(event: RelayBridgeEvent) {
        if (!enabled || baseUrl.isBlank() || token.isBlank()) return

        val envelope = JSONObject().apply {
            put("action", "event")
            put("event", event.toJson())
        }

        val sentOverWs = webSocket?.send(envelope.toString()) == true
        if (sentOverWs) {
            logEvent("📤 Relay WS -> ${event.appName}: ${event.title}")
            return
        }

        // HTTP fallback so notifications aren't lost during a brief WS reconnect
        if (event.source == "android") {
            scope.launch {
                postEventFallback(event)
            }
        }
    }

    fun sendTestToBark() {
        val testEvent = RelayBridgeEvent(
            type = "notification",
            source = "android",
            appId = "com.dualphonebridge.test",
            appName = "DualPhone Bridge",
            title = "中继连通测试成功",
            body = "来自三星的测试通知，已通过 Cloudflare Workers 转发至 iPhone Bark。",
            pushToBark = true,
            level = "timeSensitive"
        )
        if (!enabled || baseUrl.isBlank() || token.isBlank()) {
            logEvent("⚠️ Relay 未启用或未填写 URL / Token")
            return
        }
        sendEvent(testEvent)
    }

    private fun handleServerMessage(ws: WebSocket, text: String) {
        try {
            val json = JSONObject(text)
            when (json.optString("action")) {
                "event" -> {
                    val eventObj = json.optJSONObject("event") ?: return
                    val event = RelayBridgeEvent.fromJson(eventObj)
                    _incomingEvents.tryEmit(event)
                    logEvent("📥 Relay WS <- ${event.appName}: ${event.title}")

                    // Acknowledge receipt so Durable Object removes it from pending queue
                    val ack = JSONObject().apply {
                        put("action", "ack")
                        put("eventIds", JSONArray().put(event.id))
                    }
                    ws.send(ack.toString())
                }
                "ack" -> {
                    val forwarded = json.optBoolean("forwardedToBark", false)
                    val dedup = json.optBoolean("deduplicated", false)
                    if (forwarded) {
                        logEvent("✅ Bark 推送已送达 iPhone")
                    } else if (dedup) {
                        logEvent("♻️ Relay 去重跳过重复通知")
                    }
                }
                "error" -> {
                    logEvent("⚠️ Relay 服务端报错: ${json.optString("error")}")
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to parse server message: $text", e)
        }
    }

    private fun postEventFallback(event: RelayBridgeEvent) {
        val currentUrl = baseUrl
        val currentToken = token
        if (currentUrl.isBlank() || currentToken.isBlank()) return

        val request = Request.Builder()
            .url("$currentUrl/api/android-notify")
            .header("Authorization", "Bearer $currentToken")
            .post(event.toJson().toString().toRequestBody(JSON_MEDIA_TYPE))
            .build()

        try {
            okHttpClient.newCall(request).execute().use { resp ->
                if (resp.isSuccessful) {
                    logEvent("📤 Relay HTTP 兜底发送成功 -> ${event.appName}")
                } else {
                    logEvent("⚠️ Relay HTTP 兜底失败: HTTP ${resp.code}")
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "HTTP fallback failed", e)
            logEvent("⚠️ Relay HTTP 兜底异常: ${e.message}")
        }
    }

    private fun startHeartbeat(ws: WebSocket) {
        heartbeatJob?.cancel()
        heartbeatJob = scope.launch {
            while (true) {
                delay(25_000)
                if (webSocket !== ws) break
                val ok = ws.send("ping")
                if (!ok) break
            }
        }
    }

    private fun scheduleReconnect() {
        if (!enabled || baseUrl.isBlank() || token.isBlank()) return
        if (reconnectJob?.isActive == true) return

        val delayMs = minOf(3_000L * (1L shl minOf(reconnectAttempt, 4)), 30_000L)
        reconnectAttempt++
        reconnectJob = scope.launch {
            delay(delayMs)
            connect()
        }
    }

    private fun cancelJobs() {
        heartbeatJob?.cancel()
        heartbeatJob = null
        reconnectJob?.cancel()
        reconnectJob = null
    }

    private fun closeSocketQuietly() {
        try {
            webSocket?.close(1000, "reconnecting")
        } catch (_: Exception) {
        } finally {
            webSocket = null
        }
    }

    private fun normalizeBaseUrl(raw: String): String {
        val trimmed = raw.trim().trimEnd('/')
        if (trimmed.isBlank()) return ""
        return when {
            trimmed.startsWith("https://") || trimmed.startsWith("http://") -> trimmed
            trimmed.startsWith("wss://") -> "https://" + trimmed.removePrefix("wss://")
            trimmed.startsWith("ws://") -> "http://" + trimmed.removePrefix("ws://")
            else -> "https://$trimmed"
        }
    }

    private fun toWebSocketUrl(httpBaseUrl: String): String {
        val wsBase = when {
            httpBaseUrl.startsWith("https://") -> "wss://" + httpBaseUrl.removePrefix("https://")
            httpBaseUrl.startsWith("http://") -> "ws://" + httpBaseUrl.removePrefix("http://")
            else -> "wss://$httpBaseUrl"
        }
        return "$wsBase/ws?role=android"
    }
}
