package com.focusvault.wallet.ui.settings

import android.Manifest
import android.content.Context
import android.content.ClipData
import android.content.ClipboardManager
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AccessibilityNew
import androidx.compose.material.icons.rounded.BatteryChargingFull
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.PauseCircle
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.focusvault.wallet.BuildConfig
import com.focusvault.wallet.FocusVaultApp
import com.focusvault.wallet.domain.PermissionChecker
import com.focusvault.wallet.domain.SettingsLockPolicy
import com.focusvault.wallet.domain.SettingsLockState
import com.focusvault.wallet.domain.TamperProtection
import com.focusvault.wallet.service.FocusSessionCoordinator
import com.focusvault.wallet.service.FocusSessionState
import com.focusvault.wallet.service.MediaStopper
import com.focusvault.wallet.service.QaDebugLog
import com.focusvault.wallet.ui.theme.AmberGold
import com.focusvault.wallet.ui.theme.CharcoalSurface
import com.focusvault.wallet.ui.theme.CrispWhite
import com.focusvault.wallet.ui.theme.ElectricBlue
import com.focusvault.wallet.ui.theme.ElevatedSlate
import com.focusvault.wallet.ui.theme.EmeraldAccent
import com.focusvault.wallet.ui.theme.ObsidianBg
import com.focusvault.wallet.ui.theme.SlateBorder
import com.focusvault.wallet.ui.theme.SlateMuted

private enum class PillTone { ON, REQUIRED_OFF, OPTIONAL_OFF, ACTION }

@Composable
fun SettingsScreen() {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    var status by remember { mutableStateOf(PermissionChecker.checkStatus(context)) }
    var hasNotificationAccess by remember {
        mutableStateOf(PermissionChecker.hasNotificationAccess(context))
    }
    var fallbackNoSession by remember {
        mutableStateOf(MediaStopper.shouldFallbackWhenNoSession(context))
    }
    var showNotificationDisclosure by remember { mutableStateOf(false) }
    var showTroubleshooting by remember { mutableStateOf(false) }
    var tamperProtection by remember { mutableStateOf(TamperProtection.isEnabled(context)) }
    var showTamperConfirmation by remember { mutableStateOf(false) }
    var showQaDiagnostics by remember { mutableStateOf(false) }
    var qaLogText by remember { mutableStateOf("") }
    var refreshTick by remember { mutableStateOf(0) }

    val app = context.applicationContext as FocusVaultApp
    val settingsLockState by app.walletRepository.settingsLockFlow
        .collectAsStateWithLifecycle(initialValue = SettingsLockState())
    val focusSessionState by FocusSessionCoordinator.state.collectAsStateWithLifecycle()
    val isFocusSessionActive = focusSessionState is FocusSessionState.Running
    val bootCount = remember {
        try {
            Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, 0)
        } catch (_: Throwable) {
            0
        }
    }
    @Suppress("UNUSED_VARIABLE")
    val tick = refreshTick
    val blockLockActive = SettingsLockPolicy.isLockActive(
        settingsLockState,
        System.currentTimeMillis(),
        SystemClock.elapsedRealtime(),
        bootCount
    )
    val tamperLocked = tamperProtection && (blockLockActive || isFocusSessionActive)

    val notificationLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) {
        status = PermissionChecker.checkStatus(context)
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                status = PermissionChecker.checkStatus(context)
                hasNotificationAccess = PermissionChecker.hasNotificationAccess(context)
                fallbackNoSession = MediaStopper.shouldFallbackWhenNoSession(context)
                tamperProtection = TamperProtection.isEnabled(context)
                refreshTick += 1
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    Scaffold(containerColor = ObsidianBg) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            item {
                Text(
                    text = "Settings",
                    style = MaterialTheme.typography.headlineMedium,
                    color = CrispWhite
                )
                Text(
                    text = "Permissions, media control & troubleshooting",
                    style = MaterialTheme.typography.bodyMedium,
                    color = SlateMuted
                )
            }

            item {
                SettingsSection(title = "Required Permissions") {
                    SettingsRow(
                        icon = Icons.Rounded.AccessibilityNew,
                        title = "Accessibility Service",
                        subtitle = "Instant app launch interception",
                        trailing = {
                            StatusPill(
                                text = if (status.accessibilityEnabled) "On" else "Off",
                                tone = if (status.accessibilityEnabled) PillTone.ON else PillTone.REQUIRED_OFF
                            )
                        },
                        onClick = {
                            context.startActivity(PermissionChecker.accessibilitySettingsIntent())
                        }
                    )
                    HorizontalDivider(thickness = 1.dp, color = SlateBorder.copy(alpha = 0.6f))
                    SettingsRow(
                        icon = Icons.Rounded.Layers,
                        title = "Display Over Other Apps",
                        subtitle = "Lock screen overlay support",
                        trailing = {
                            StatusPill(
                                text = if (status.overlayGranted) "On" else "Off",
                                tone = if (status.overlayGranted) PillTone.ON else PillTone.REQUIRED_OFF
                            )
                        },
                        onClick = {
                            context.startActivity(PermissionChecker.overlaySettingsIntent(context))
                        }
                    )
                    HorizontalDivider(thickness = 1.dp, color = SlateBorder.copy(alpha = 0.6f))
                    SettingsRow(
                        icon = Icons.Rounded.BatteryChargingFull,
                        title = "Battery Optimization Exemption",
                        subtitle = "Keeps blocker & timers alive",
                        trailing = {
                            StatusPill(
                                text = if (status.batteryOptimizationIgnored) "On" else "Off",
                                tone = if (status.batteryOptimizationIgnored) PillTone.ON else PillTone.REQUIRED_OFF
                            )
                        },
                        onClick = {
                            context.startActivity(PermissionChecker.batteryOptimizationIntent(context))
                        }
                    )
                }
            }

            item {
                SettingsSection(title = "Optional Safeguards") {
                    SettingsRow(
                        icon = Icons.Rounded.Security,
                        title = "Uninstall Lock / Device Admin",
                        subtitle = "Optional anti-uninstall guard",
                        trailing = {
                            StatusPill(
                                text = if (status.deviceAdminEnabled) "On" else "Off",
                                tone = if (status.deviceAdminEnabled) PillTone.ON else PillTone.OPTIONAL_OFF
                            )
                        },
                        onClick = {
                            context.startActivity(PermissionChecker.deviceAdminIntent(context))
                        }
                    )
                    HorizontalDivider(thickness = 1.dp, color = SlateBorder.copy(alpha = 0.6f))
                    SettingsRow(
                        icon = Icons.Rounded.NotificationsActive,
                        title = "Timer Notifications",
                        subtitle = "Shows live focus countdown",
                        dimmed = !status.notificationsGranted,
                        trailing = {
                            StatusPill(
                                text = if (status.notificationsGranted) "On" else "Off",
                                tone = if (status.notificationsGranted) PillTone.ON else PillTone.OPTIONAL_OFF
                            )
                        },
                        onClick = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            {
                                notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                            }
                        } else {
                            null
                        }
                    )
                    HorizontalDivider(thickness = 1.dp, color = SlateBorder.copy(alpha = 0.6f))
                    SettingsRow(
                        icon = Icons.Rounded.Shield,
                        title = "Tamper Protection",
                        dimmed = tamperLocked,
                        subtitle = if (tamperLocked) {
                            "Locked while Block Lock or Deep Focus is active."
                        } else {
                            "Protects FocusVault's Settings & Admin pages. Turn off here to make changes."
                        },
                        trailing = {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                if (tamperLocked) {
                                    Icon(
                                        imageVector = Icons.Rounded.Lock,
                                        contentDescription = "Tamper Protection locked",
                                        tint = AmberGold,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                                Switch(
                                    checked = tamperProtection,
                                    enabled = !tamperLocked,
                                    onCheckedChange = { desired ->
                                        if (desired) {
                                            showTamperConfirmation = true
                                        } else {
                                            TamperProtection.setEnabled(context, false)
                                            tamperProtection = false
                                        }
                                    },
                                    colors = SwitchDefaults.colors(
                                        checkedThumbColor = ObsidianBg,
                                        checkedTrackColor = EmeraldAccent
                                    )
                                )
                            }
                        }
                    )
                }
            }

            item {
                SettingsSection(title = "Media Blocking") {
                    SettingsRow(
                        icon = Icons.Rounded.GraphicEq,
                        title = "Pause only blocked app",
                        subtitle = "Uses read-free Notification Access. Without it, pauses all audio.",
                        trailing = {
                            StatusPill(
                                text = if (hasNotificationAccess) "On" else "Allow",
                                tone = if (hasNotificationAccess) PillTone.ON else PillTone.ACTION
                            )
                        },
                        onClick = {
                            if (hasNotificationAccess) {
                                context.startActivity(PermissionChecker.notificationListenerSettingsIntent())
                            } else {
                                showNotificationDisclosure = true
                            }
                        }
                    )
                    HorizontalDivider(thickness = 1.dp, color = SlateBorder.copy(alpha = 0.6f))
                    SettingsRow(
                        icon = Icons.Rounded.PauseCircle,
                        title = "Force-pause stubborn apps",
                        subtitle = "Pause all audio if a blocked app ignores standard controls.",
                        trailing = {
                            Switch(
                                checked = fallbackNoSession,
                                onCheckedChange = { enabled ->
                                    MediaStopper.setFallbackWhenNoSession(context, enabled)
                                    fallbackNoSession = enabled
                                },
                                colors = SwitchDefaults.colors(
                                    checkedThumbColor = ObsidianBg,
                                    checkedTrackColor = EmeraldAccent
                                )
                            )
                        }
                    )
                }
            }

            item {
                SettingsSection(title = "Help & About") {
                    SettingsRow(
                        icon = Icons.Rounded.Build,
                        title = "Troubleshooting & Battery Guide",
                        subtitle = "Restricted settings & manufacturer battery tips",
                        trailing = {
                            Icon(
                                imageVector = if (showTroubleshooting) {
                                    Icons.Rounded.ExpandLess
                                } else {
                                    Icons.Rounded.ExpandMore
                                },
                                contentDescription = null,
                                tint = SlateMuted,
                                modifier = Modifier.size(20.dp)
                            )
                        },
                        onClick = { showTroubleshooting = !showTroubleshooting },
                        expandedContent = if (showTroubleshooting) {
                            {
                                TroubleshootingContent(
                                    onOpenAppInfo = {
                                        context.startActivity(PermissionChecker.appInfoSettingsIntent(context))
                                    }
                                )
                            }
                        } else {
                            null
                        }
                    )
                    if (BuildConfig.QA_MODE) {
                        HorizontalDivider(thickness = 1.dp, color = SlateBorder.copy(alpha = 0.6f))
                        SettingsRow(
                            icon = Icons.Rounded.BugReport,
                            title = "QA Diagnostics",
                            subtitle = "Last 60 Accessibility Service log lines",
                            trailing = {
                                StatusPill(text = "QA", tone = PillTone.ACTION)
                            },
                            onClick = {
                                qaLogText = QaDebugLog.dump().ifBlank { "No QA diagnostics recorded yet." }
                                showQaDiagnostics = true
                            }
                        )
                    }
                    HorizontalDivider(thickness = 1.dp, color = SlateBorder.copy(alpha = 0.6f))
                    SettingsRow(
                        icon = Icons.Rounded.Info,
                        title = "FocusVault • ${BuildConfig.VERSION_NAME}",
                        subtitle = "100% offline • Zero data leaves your phone • Fork of voidfrz/FocusVault (MIT)"
                    )
                }
            }
        }
    }

    if (showTamperConfirmation) {
        AlertDialog(
            onDismissRequest = { showTamperConfirmation = false },
            containerColor = CharcoalSurface,
            titleContentColor = CrispWhite,
            textContentColor = CrispWhite,
            title = { Text("Enable Tamper Protection?") },
            text = {
                Text(
                    text = "Normal Android settings (Wi-Fi, Bluetooth, other apps, and first-time permission activation) stay accessible. To disable or uninstall FocusVault later, turn Tamper Protection off here (unavailable during Block Lock or Deep Focus). Safe Mode / ADB can still bypass on non-root phones.",
                    color = SlateMuted
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showTamperConfirmation = false
                        TamperProtection.setEnabled(context, true)
                        tamperProtection = true
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = EmeraldAccent,
                        contentColor = ObsidianBg
                    )
                ) {
                    Text("Enable")
                }
            },
            dismissButton = {
                TextButton(onClick = { showTamperConfirmation = false }) {
                    Text("Cancel", color = SlateMuted)
                }
            }
        )
    }

    if (showNotificationDisclosure) {
        AlertDialog(
            onDismissRequest = { showNotificationDisclosure = false },
            containerColor = CharcoalSurface,
            titleContentColor = CrispWhite,
            textContentColor = CrispWhite,
            title = { Text("Notification Access") },
            text = {
                Text(
                    text = "Grant Notification Access so FocusVault pauses ONLY the blocked app. If you skip this, FocusVault falls back to pausing ALL playing audio (including music or podcasts).",
                    color = SlateMuted
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showNotificationDisclosure = false
                        context.startActivity(PermissionChecker.notificationListenerSettingsIntent())
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = EmeraldAccent,
                        contentColor = ObsidianBg
                    )
                ) {
                    Text("Continue to Settings")
                }
            },
            dismissButton = {
                TextButton(onClick = { showNotificationDisclosure = false }) {
                    Text("Keep Fallback", color = CrispWhite)
                }
            }
        )
    }

    if (showQaDiagnostics) {
        AlertDialog(
            onDismissRequest = { showQaDiagnostics = false },
            containerColor = CharcoalSurface,
            titleContentColor = CrispWhite,
            textContentColor = CrispWhite,
            title = { Text("QA Diagnostics") },
            text = {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "Last 60 Accessibility Service events (QA builds only)",
                        style = MaterialTheme.typography.bodySmall,
                        color = SlateMuted
                    )
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(ObsidianBg, RoundedCornerShape(10.dp))
                            .padding(10.dp)
                    ) {
                        Text(
                            text = qaLogText,
                            style = MaterialTheme.typography.bodySmall,
                            color = CrispWhite
                        )
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE)
                            as? ClipboardManager
                        if (clipboard != null) {
                            clipboard.setPrimaryClip(
                                ClipData.newPlainText("FocusVault QA Diagnostics", qaLogText)
                            )
                            Toast.makeText(context, "QA log copied", Toast.LENGTH_SHORT).show()
                        }
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = EmeraldAccent,
                        contentColor = ObsidianBg
                    )
                ) {
                    Text("Copy")
                }
            },
            dismissButton = {
                Row {
                    TextButton(
                        onClick = {
                            QaDebugLog.clear()
                            qaLogText = "No QA diagnostics recorded yet."
                        }
                    ) {
                        Text("Clear", color = AmberGold)
                    }
                    TextButton(onClick = { showQaDiagnostics = false }) {
                        Text("Close", color = SlateMuted)
                    }
                }
            }
        )
    }
}

@Composable
private fun TroubleshootingContent(onOpenAppInfo: () -> Unit) {
    val manufacturer = Build.MANUFACTURER.lowercase()
    val restrictedSteps = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        "Android 13+ sideloaded Restricted Settings: try turning on Accessibility / Notification Access → open App Info → tap the ⋮ menu → Allow restricted settings → go back and toggle it on."
    } else {
        "Restricted Settings mainly applies to Android 13+ sideloaded installs."
    }
    val brandBatterySteps = when {
        manufacturer in setOf("oneplus", "oppo", "realme") ->
            "OnePlus / OPPO / realme: Allow background activity, Allow auto-launch, Lock in Recents, and disable \"Pause app activity if unused\"."
        manufacturer in setOf("xiaomi", "redmi", "poco") ->
            "Xiaomi / Redmi / POCO: Enable Autostart and set Battery saver to \"No restrictions\"."
        manufacturer == "samsung" ->
            "Samsung: Set Battery to \"Unrestricted\" and add FocusVault to \"Never sleeping apps\"."
        else ->
            "Pixel / others: Set Battery to \"Unrestricted\"."
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(text = restrictedSteps, style = MaterialTheme.typography.bodySmall, color = SlateMuted)
        Text(text = brandBatterySteps, style = MaterialTheme.typography.bodySmall, color = SlateMuted)
        TextButton(onClick = onOpenAppInfo) {
            Text("Open App Info", color = EmeraldAccent)
        }
    }
}

@Composable
private fun SettingsSection(
    title: String,
    content: @Composable ColumnScope.() -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            text = title,
            style = MaterialTheme.typography.labelMedium,
            color = SlateMuted,
            modifier = Modifier.padding(horizontal = 4.dp)
        )
        Surface(
            color = CharcoalSurface,
            shape = RoundedCornerShape(16.dp),
            border = BorderStroke(1.dp, SlateBorder),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(content = content)
        }
    }
}

@Composable
private fun SettingsRow(
    icon: ImageVector,
    title: String,
    subtitle: String? = null,
    dimmed: Boolean = false,
    trailing: (@Composable RowScope.() -> Unit)? = null,
    onClick: (() -> Unit)? = null,
    expandedContent: (@Composable ColumnScope.() -> Unit)? = null
) {
    Column {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 64.dp)
                .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .background(ElevatedSlate),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = if (dimmed) SlateMuted else ElectricBlue,
                    modifier = Modifier.size(20.dp)
                )
            }
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyLarge,
                    color = if (dimmed) SlateMuted else CrispWhite,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (subtitle != null) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodyMedium,
                        color = SlateMuted,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            if (trailing != null) {
                Spacer(modifier = Modifier.width(8.dp))
                trailing()
            }
        }
        if (expandedContent != null) {
            HorizontalDivider(thickness = 1.dp, color = SlateBorder.copy(alpha = 0.6f))
            Column(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                content = expandedContent
            )
        }
    }
}

@Composable
private fun StatusPill(text: String, tone: PillTone) {
    val (background, contentColor) = when (tone) {
        PillTone.ON -> EmeraldAccent.copy(alpha = 0.14f) to EmeraldAccent
        PillTone.REQUIRED_OFF -> AmberGold.copy(alpha = 0.12f) to AmberGold
        PillTone.OPTIONAL_OFF -> ElevatedSlate to SlateMuted
        PillTone.ACTION -> EmeraldAccent.copy(alpha = 0.14f) to EmeraldAccent
    }
    Surface(
        color = background,
        shape = RoundedCornerShape(8.dp)
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelMedium,
            color = contentColor,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
        )
    }
}
