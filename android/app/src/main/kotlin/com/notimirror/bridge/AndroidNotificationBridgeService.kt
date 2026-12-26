package com.notimirror.bridge

import android.app.Notification
import android.content.pm.PackageManager
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import com.notimirror.NotiMirrorApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach

private const val TAG = "AndroidNotiBridge"

/**
 * Listens for third-party notifications posted on Samsung (e.g. WeChat, QQ, US banking apps)
 * and forwards matching allowlisted packages to Cloudflare Workers Relay -> iPhone Bark.
 *
 * Pairline handles Samsung SIM calls & SMS natively, so this service intentionally skips
 * Pairline & our own mirrored iOS notifications to prevent infinite feedback loops.
 */
class AndroidNotificationBridgeService : NotificationListenerService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var relayEnabled = false
    @Volatile
    private var forwardEnabled = true
    @Volatile
    private var allowedPackages: Set<String> = DefaultBridgePresets.DEFAULT_ANDROID_FORWARD_ALLOWLIST

    private val app get() = application as NotiMirrorApp

    override fun onCreate() {
        super.onCreate()
        val settings = app.container.settings
        settings.relayEnabled.onEach { relayEnabled = it }.launchIn(scope)
        settings.androidForwardEnabled.onEach { forwardEnabled = it }.launchIn(scope)
        settings.androidForwardPackages.onEach { allowedPackages = it }.launchIn(scope)
        Log.d(TAG, "AndroidNotificationBridgeService created")
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        sbn ?: return
        if (!relayEnabled || !forwardEnabled) return

        val pkg = sbn.packageName ?: return

        // Never forward our own notifications (including mirrored ANCS notifications!) or Pairline
        if (pkg == packageName || pkg == "com.notimirror" || pkg.contains("pairline", ignoreCase = true)) {
            return
        }

        // Only forward packages in the user's allowlist
        if (pkg !in allowedPackages) {
            return
        }

        val notification = sbn.notification ?: return
        // Ignore ongoing foreground services & grouped summary shells
        if (sbn.isOngoing || (notification.flags and Notification.FLAG_GROUP_SUMMARY) != 0) {
            return
        }

        val extras = notification.extras ?: return
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val bigText = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()?.trim().orEmpty()
        val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim().orEmpty()
        val body = bigText.ifBlank { text }

        if (title.isBlank() && body.isBlank()) {
            return
        }

        val appName = resolveAppLabel(pkg)
        val event = RelayBridgeEvent(
            type = "notification",
            source = "android",
            appId = pkg,
            appName = appName,
            title = title.ifBlank { appName },
            body = body,
            timestamp = sbn.postTime,
            pushToBark = true,
            group = appName
        )

        app.container.relayClient.sendEvent(event)
    }

    private fun resolveAppLabel(pkg: String): String {
        return try {
            val info = packageManager.getApplicationInfo(pkg, 0)
            packageManager.getApplicationLabel(info).toString()
        } catch (_: PackageManager.NameNotFoundException) {
            pkg.substringAfterLast('.')
        }
    }
}
