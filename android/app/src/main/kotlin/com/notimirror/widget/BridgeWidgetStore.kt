package com.notimirror.widget

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

data class WidgetMessageItem(
    val id: String,
    val appName: String,
    val title: String,
    val body: String,
    val timeLabel: String
)

object BridgeWidgetStore {
    private const val PREFS_NAME = "dualphone_widget_store"
    private const val KEY_MESSAGES = "messages_json"
    private const val KEY_STATUS = "connection_status"
    private const val MAX_ITEMS = 25

    private val timeFormatter: DateTimeFormatter =
        DateTimeFormatter.ofPattern("HH:mm").withZone(ZoneId.systemDefault())

    fun saveMessages(context: Context, items: List<WidgetMessageItem>) {
        val arr = JSONArray()
        items.take(MAX_ITEMS).forEach { item ->
            arr.put(
                JSONObject().apply {
                    put("id", item.id)
                    put("appName", item.appName)
                    put("title", item.title)
                    put("body", item.body)
                    put("timeLabel", item.timeLabel)
                }
            )
        }
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_MESSAGES, arr.toString())
            .apply()
    }

    fun prependMessage(
        context: Context,
        id: String,
        appName: String,
        title: String,
        body: String,
        timestampMillis: Long = System.currentTimeMillis()
    ) {
        val existing = loadMessages(context).filterNot { it.id == id }
        val newItem = WidgetMessageItem(
            id = id,
            appName = appName,
            title = title,
            body = body,
            timeLabel = timeFormatter.format(Instant.ofEpochMilli(timestampMillis))
        )
        saveMessages(context, listOf(newItem) + existing)
    }

    fun loadMessages(context: Context): List<WidgetMessageItem> {
        val raw = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_MESSAGES, null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            buildList(arr.length()) {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    add(
                        WidgetMessageItem(
                            id = obj.optString("id"),
                            appName = obj.optString("appName"),
                            title = obj.optString("title"),
                            body = obj.optString("body"),
                            timeLabel = obj.optString("timeLabel")
                        )
                    )
                }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun saveStatus(context: Context, status: String) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_STATUS, status)
            .apply()
    }

    fun loadStatus(context: Context): String =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_STATUS, "STANDBY") ?: "STANDBY"
}
