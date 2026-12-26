package com.notimirror.ui

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.notimirror.BuildConfig
import com.notimirror.bridge.RelayConnectionState
import com.notimirror.bridge.UpdateState
import com.notimirror.viewmodel.MainViewModel
import com.notimirror.utils.AppNameFormatter

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(vm: MainViewModel, onBack: () -> Unit) {
    val showBody by vm.showBody.collectAsState()
    val keepScreenAwake by vm.keepScreenAwake.collectAsState()
    val autoReconnect by vm.autoReconnect.collectAsState()
    val showAndroidNotifications by vm.showAndroidNotifications.collectAsState()
    val verboseDebugLogging by vm.verboseDebugLogging.collectAsState()
    val filteredApps by vm.filteredApps.collectAsState()
    val notifications by vm.notifications.collectAsState()
    val ancsWhitelistMode by vm.ancsWhitelistMode.collectAsState()
    val ancsAllowedApps by vm.ancsAllowedApps.collectAsState()
    val relayConnectionState by vm.relayConnectionState.collectAsState()
    val relayEnabled by vm.relayEnabled.collectAsState()
    val relayBaseUrl by vm.relayBaseUrl.collectAsState()
    val relayToken by vm.relayToken.collectAsState()
    val relaySyncAncs by vm.relaySyncAncs.collectAsState()
    val androidForwardEnabled by vm.androidForwardEnabled.collectAsState()
    val androidForwardPackages by vm.androidForwardPackages.collectAsState()
    val floatingOverlayEnabled by vm.floatingOverlayEnabled.collectAsState()
    val updateState by vm.updateState.collectAsState()

    val context = LocalContext.current
    var urlInput by remember(relayBaseUrl) { mutableStateOf(relayBaseUrl) }
    var tokenInput by remember(relayToken) { mutableStateOf(relayToken) }
    var iosWhitelistInput by remember(ancsAllowedApps) { mutableStateOf(ancsAllowedApps.joinToString(", ")) }
    var androidForwardInput by remember(androidForwardPackages) { mutableStateOf(androidForwardPackages.joinToString(", ")) }

    // Collect distinct app identifiers seen in current notification history
    val knownApps = remember(notifications) {
        notifications.map { it.appIdentifier }
            .filter { it.isNotBlank() }
            .distinct()
            .sorted()
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Settings") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                }
            )
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentPadding = PaddingValues(vertical = 8.dp)
        ) {
            item { SectionHeader("Display") }

            item {
                ToggleRow(
                    icon = Icons.Default.Visibility,
                    title = "Show notification body",
                    subtitle = "Display message text in notification cards",
                    checked = showBody,
                    onToggle = { vm.setShowBody(it) }
                )
            }

            item {
                ToggleRow(
                    icon = Icons.Default.Notifications,
                    title = "Show Android notifications",
                    subtitle = "Mirror iPhone notifications in Android notification shade",
                    checked = showAndroidNotifications,
                    onToggle = { vm.setShowAndroidNotifications(it) }
                )
            }

            item {
                ToggleRow(
                    icon = Icons.Default.Layers,
                    title = "Cyber 实时悬浮状态窗（推荐三星开启）",
                    subtitle = "绕过 One UI 折叠限制，收到 iPhone 消息立刻在屏幕顶部弹出深色悬浮卡片",
                    checked = floatingOverlayEnabled,
                    onToggle = { vm.setFloatingOverlayEnabled(it) }
                )
            }

            item {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(onClick = {
                        val intent = Intent(
                            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                            Uri.parse("package:${context.packageName}")
                        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        context.startActivity(intent)
                    }) {
                        Text(if (vm.floatingOverlay.canDrawOverlays()) "悬浮窗权限已授权" else "授权悬浮窗权限")
                    }
                    OutlinedButton(onClick = { vm.testFloatingOverlay() }) {
                        Text("测试悬浮弹窗")
                    }
                }
            }

            item {
                ToggleRow(
                    icon = Icons.Default.ScreenLockPortrait,
                    title = "Keep screen awake",
                    subtitle = "Prevent screen from sleeping while app is open",
                    checked = keepScreenAwake,
                    onToggle = { vm.setKeepScreenAwake(it) }
                )
            }

            item { HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp)) }
            item { SectionHeader("Connection") }

            item {
                ToggleRow(
                    icon = Icons.Default.Replay,
                    title = "Auto-reconnect",
                    subtitle = "Automatically reconnect if Bluetooth drops",
                    checked = autoReconnect,
                    onToggle = { vm.setAutoReconnect(it) }
                )
            }

            item { HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp)) }
            item { SectionHeader("Cloudflare Workers Relay (WebSocket 中控)") }

            item {
                val statusText = when (val st = relayConnectionState) {
                    RelayConnectionState.Connected -> "已连接 (WebSocket 在线)"
                    RelayConnectionState.Connecting -> "正在连接中继服务器…"
                    RelayConnectionState.Disconnected -> "未连接"
                    is RelayConnectionState.Error -> "连接异常: ${st.message}"
                }
                ListItem(
                    headlineContent = { Text("中继状态") },
                    supportingContent = { Text(statusText) },
                    leadingContent = { Icon(Icons.Default.Cloud, contentDescription = null) }
                )
            }

            item {
                ToggleRow(
                    icon = Icons.Default.Sync,
                    title = "启用 Cloudflare WebSocket 中继",
                    subtitle = "保持云端长连：转发三星微信/QQ/银行通知到 iPhone Bark，并接收远端 iPhone 短信",
                    checked = relayEnabled,
                    onToggle = { vm.setRelayEnabled(it) }
                )
            }

            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedTextField(
                        value = urlInput,
                        onValueChange = { urlInput = it },
                        label = { Text("Relay 域名 (如 https://relay.yourdomain.com)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = tokenInput,
                        onValueChange = { tokenInput = it },
                        label = { Text("BRIDGE_TOKEN (鉴权密钥)") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = {
                            vm.setRelayBaseUrl(urlInput)
                            vm.setRelayToken(tokenInput)
                            vm.reconnectRelay()
                        }) {
                            Text("保存并重连")
                        }
                        OutlinedButton(onClick = { vm.sendRelayTestNotification() }) {
                            Text("测试推到 Bark")
                        }
                    }
                }
            }

            item {
                ToggleRow(
                    icon = Icons.Default.SendToMobile,
                    title = "转发三星第三方 App 通知到 iPhone",
                    subtitle = "监听下方白名单 App（Pairline 已负责电话和短信）",
                    checked = androidForwardEnabled,
                    onToggle = { vm.setAndroidForwardEnabled(it) }
                )
            }

            item {
                ListItem(
                    headlineContent = { Text("开启三星「通知使用权」") },
                    supportingContent = { Text("点击跳转系统设置，勾选 DualPhone Bridge 以允许读取三星通知") },
                    leadingContent = { Icon(Icons.Default.NotificationsActive, contentDescription = null) },
                    modifier = Modifier.clickable {
                        context.startActivity(
                            Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        )
                    }
                )
            }

            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    OutlinedTextField(
                        value = androidForwardInput,
                        onValueChange = { androidForwardInput = it },
                        label = { Text("三星转发白名单包名 (逗号分隔)") },
                        minLines = 2,
                        maxLines = 4,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedButton(onClick = { vm.setAndroidForwardPackages(androidForwardInput) }) {
                        Text("保存三星转发白名单")
                    }
                }
            }

            item {
                ToggleRow(
                    icon = Icons.Default.History,
                    title = "同步 iPhone ANCS 通知到云端历史",
                    subtitle = "可选：将 iPhone 通知归档一份到 Worker SQLite（不会重复推回 Bark）",
                    checked = relaySyncAncs,
                    onToggle = { vm.setRelaySyncAncs(it) }
                )
            }

            item { HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp)) }
            item { SectionHeader("iPhone ANCS 重要应用白名单") }

            item {
                ToggleRow(
                    icon = Icons.Default.FilterList,
                    title = "仅镜像重要 iPhone 应用",
                    subtitle = "开启后只弹电话/短信/微信/QQ 等白名单应用，屏蔽营销广告",
                    checked = ancsWhitelistMode,
                    onToggle = { vm.setAncsWhitelistMode(it) }
                )
            }

            if (ancsWhitelistMode) {
                item {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        OutlinedTextField(
                            value = iosWhitelistInput,
                            onValueChange = { iosWhitelistInput = it },
                            label = { Text("iOS Bundle ID 白名单 (逗号分隔)") },
                            minLines = 2,
                            maxLines = 4,
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedButton(onClick = { vm.setAncsAllowedApps(iosWhitelistInput) }) {
                            Text("保存 iPhone 白名单")
                        }
                    }
                }
            }

            if (knownApps.isNotEmpty()) {
                item { HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp)) }
                item { SectionHeader("Filtered Apps") }
                item {
                    Text(
                        "Tap an app to hide its notifications",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f),
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
                    )
                }
                items(knownApps) { bundleId ->
                    AppFilterRow(
                        bundleId = bundleId,
                        isFiltered = bundleId in filteredApps,
                        onToggle = { vm.toggleFilteredApp(bundleId) }
                    )
                }
            }

            item { HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp)) }
            item { SectionHeader("Debug") }

            item {
                ToggleRow(
                    icon = Icons.Default.BugReport,
                    title = "Verbose BLE logging",
                    subtitle = "Include raw packet hex and parsed attribute details in Debug",
                    checked = verboseDebugLogging,
                    onToggle = { vm.setVerboseDebugLogging(it) }
                )
            }

            item { HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp)) }
            item { SectionHeader("Data") }

            item {
                val clearSource = remember { MutableInteractionSource() }
                ListItem(
                    headlineContent = { Text("Clear all notifications") },
                    supportingContent = { Text("Remove all mirrored notifications from the dashboard") },
                    leadingContent = {
                        Icon(Icons.Default.DeleteSweep, contentDescription = null,
                            tint = MaterialTheme.colorScheme.error)
                    },
                    modifier = Modifier.clickable(
                        interactionSource = clearSource,
                        indication = null
                    ) { vm.clearNotifications() }
                )
            }

            item { HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp)) }
            item { SectionHeader("热更新 & 关于 (GitHub Releases)") }

            item {
                ListItem(
                    headlineContent = { Text("当前版本") },
                    supportingContent = { Text("${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}) · 支持应用内直接覆盖热更新") },
                    leadingContent = {
                        Icon(Icons.Default.Info, contentDescription = null)
                    }
                )
            }

            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    when (val st = updateState) {
                        UpdateState.Idle -> {
                            Button(onClick = { vm.checkForAppUpdate() }) {
                                Text("检查在线更新")
                            }
                        }
                        UpdateState.Checking -> {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                                Text("正在检查 GitHub 最新版本…")
                            }
                        }
                        is UpdateState.UpToDate -> {
                            Text("已是最新版本 (${st.currentVersion})", style = MaterialTheme.typography.bodySmall)
                            OutlinedButton(onClick = { vm.checkForAppUpdate() }) {
                                Text("重新检查")
                            }
                        }
                        is UpdateState.Available -> {
                            Text(
                                "发现新版本 ${st.latestVersion}：${st.releaseNotes.take(120)}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                            Button(onClick = { vm.downloadAndInstallUpdate(st.latestVersion, st.downloadUrl) }) {
                                Text("立即下载并覆盖更新 ${st.latestVersion}")
                            }
                        }
                        is UpdateState.Downloading -> {
                            Text("正在下载 ${st.latestVersion} (${st.progressPercent}%)…")
                            LinearProgressIndicator(
                                progress = { st.progressPercent / 100f },
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                        is UpdateState.Error -> {
                            Text(st.message, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                            OutlinedButton(onClick = { vm.checkForAppUpdate() }) {
                                Text("重试检查更新")
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SectionHeader(title: String) {
    Text(
        title,
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
    )
}

@Composable
private fun ToggleRow(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    subtitle: String,
    checked: Boolean,
    onToggle: (Boolean) -> Unit
) {
    ListItem(
        headlineContent = { Text(title) },
        supportingContent = { Text(subtitle) },
        leadingContent = { Icon(icon, contentDescription = null) },
        trailingContent = {
            Switch(checked = checked, onCheckedChange = onToggle)
        }
    )
}

@Composable
private fun AppFilterRow(bundleId: String, isFiltered: Boolean, onToggle: () -> Unit) {
    ListItem(
        headlineContent = { Text(AppNameFormatter.format(bundleId)) },
        supportingContent = { Text(bundleId, style = MaterialTheme.typography.bodySmall) },
        leadingContent = {
            Icon(Icons.Default.Apps, contentDescription = null)
        },
        trailingContent = {
            Switch(checked = isFiltered, onCheckedChange = { onToggle() })
        }
    )
}
