package com.notimirror.bridge

import org.json.JSONObject
import java.util.UUID

sealed class RelayConnectionState {
    data object Disconnected : RelayConnectionState()
    data object Connecting : RelayConnectionState()
    data object Connected : RelayConnectionState()
    data class Error(val message: String) : RelayConnectionState()
}

data class RelayBridgeEvent(
    val id: String = UUID.randomUUID().toString(),
    val type: String = "notification",
    val source: String,
    val appId: String,
    val appName: String,
    val title: String,
    val body: String,
    val timestamp: Long = System.currentTimeMillis(),
    val pushToBark: Boolean = source == "android",
    val group: String? = null,
    val level: String? = null
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("type", type)
        put("source", source)
        put("appId", appId)
        put("appName", appName)
        put("title", title)
        put("body", body)
        put("timestamp", timestamp)
        put("pushToBark", pushToBark)
        if (!group.isNullOrBlank()) put("group", group)
        if (!level.isNullOrBlank()) put("level", level)
    }

    companion object {
        fun fromJson(obj: JSONObject): RelayBridgeEvent = RelayBridgeEvent(
            id = obj.optString("id", UUID.randomUUID().toString()),
            type = obj.optString("type", "notification"),
            source = obj.optString("source", "ios"),
            appId = obj.optString("appId", "unknown"),
            appName = obj.optString("appName", "iPhone"),
            title = obj.optString("title", ""),
            body = obj.optString("body", ""),
            timestamp = obj.optLong("timestamp", System.currentTimeMillis()),
            pushToBark = obj.optBoolean("pushToBark", false),
            group = obj.optString("group").takeIf { it.isNotBlank() },
            level = obj.optString("level").takeIf { it.isNotBlank() }
        )
    }
}

object DefaultBridgePresets {
    /**
     * Default important iOS apps mirrored from iPhone -> Samsung via BLE ANCS
     * when Whitelist Mode is enabled.
     */
    val DEFAULT_IOS_WHITELIST: Set<String> = linkedSetOf(
        "com.apple.mobilephone",
        "com.apple.MobileSMS",
        "com.apple.facetime",
        "com.tencent.xin",        // WeChat (微信)
        "com.tencent.mqq",        // QQ
        "com.tencent.ww",         // WeCom (企业微信)
        "com.bytedance.ee.lark",  // Feishu (飞书)
        "com.ss.iphone.lark",     // Lark
        "com.laiwang.DingTalk",   // DingTalk (钉钉)
        "net.whatsapp.WhatsApp",
        "ph.telegra.Telegraph"
    )

    /**
     * Default Samsung apps forwarded from Samsung -> iPhone (Bark via Cloudflare Relay).
     * Includes Samsung/Google SMS & incoming call alerts plus WeChat, QQ and common US banks.
     */
    val DEFAULT_ANDROID_FORWARD_ALLOWLIST: Set<String> = linkedSetOf(
        "com.samsung.android.messaging",             // Samsung Messages
        "com.google.android.apps.messaging",         // Google Messages
        "com.samsung.android.incallui",              // Samsung Incoming Call UI
        "com.tencent.mm",                            // WeChat (微信)
        "com.tencent.mobileqq",                      // QQ
        "com.tencent.wework",                        // WeCom (企业微信)
        "com.ss.android.lark",                       // Feishu / Lark
        "com.alibaba.android.rimet",                 // DingTalk (钉钉)
        "com.whatsapp",                              // WhatsApp
        "org.telegram.messenger",                    // Telegram
        "com.chase.sig.android",                     // Chase
        "com.infonow.bofa",                          // Bank of America
        "com.americanexpress.android.acctsvcs.us",   // Amex
        "com.konylabs.capitalone",                   // Capital One
        "com.citi.citimobile",                       // Citi
        "com.wf.wellsfargomobile",                   // Wells Fargo
        "com.usps.mobile"                            // USPS
    )

    fun parseCsv(raw: String): Set<String> =
        raw.split(",", "\n", ";")
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .toCollection(LinkedHashSet())
}
