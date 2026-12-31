package com.focusvault.wallet.ui.vault

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.focusvault.wallet.BuildConfig
import com.focusvault.wallet.data.local.entity.BlockedAppEntity
import com.focusvault.wallet.domain.EconomyCalculator
import com.focusvault.wallet.domain.PermissionChecker
import com.focusvault.wallet.domain.ProtectionStatus
import com.focusvault.wallet.domain.SettingsLockPolicy
import com.focusvault.wallet.service.MediaStopper
import com.focusvault.wallet.ui.common.CachedAppIcon
import com.focusvault.wallet.ui.theme.AmberGold
import com.focusvault.wallet.ui.theme.CharcoalSurface
import com.focusvault.wallet.ui.theme.CrispWhite
import com.focusvault.wallet.ui.theme.CrimsonAlert
import com.focusvault.wallet.ui.theme.ElevatedSlate
import com.focusvault.wallet.ui.theme.EmeraldAccent
import com.focusvault.wallet.ui.theme.ObsidianBg
import com.focusvault.wallet.ui.theme.SlateBorder
import com.focusvault.wallet.ui.theme.SlateMuted
import com.focusvault.wallet.ui.theme.TabularNumericStyle
import kotlin.math.round

private enum class VaultTab { APPS, SETTINGS }

@Composable
fun VaultScreen(
    viewModel: VaultViewModel = viewModel()
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val pendingRemovalApp by viewModel.pendingRemovalApp.collectAsStateWithLifecycle()
    val editingRateApp by viewModel.editingRateApp.collectAsStateWithLifecycle()
    val feedbackMessage by viewModel.feedbackMessage.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }

    var activeTab by remember { mutableStateOf(VaultTab.APPS) }
    var showLockDialog by remember { mutableStateOf(false) }
    var showEarlyUnlockDialog by remember { mutableStateOf(false) }
    var hasNotificationAccess by remember {
        mutableStateOf(PermissionChecker.hasNotificationAccess(context))
    }
    var showNotificationDisclosure by remember { mutableStateOf(false) }
    var fallbackNoSession by remember {
        mutableStateOf(MediaStopper.shouldFallbackWhenNoSession(context))
    }

    val notificationLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) {
        viewModel.refreshProtectionStatus(context)
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                viewModel.refreshProtectionStatus(context)
                hasNotificationAccess = PermissionChecker.hasNotificationAccess(context)
                fallbackNoSession = MediaStopper.shouldFallbackWhenNoSession(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(feedbackMessage) {
        val msg = feedbackMessage
        if (!msg.isNullOrBlank()) {
            snackbarHostState.showSnackbar(msg)
            viewModel.clearFeedbackMessage()
        }
    }

    Scaffold(
        containerColor = ObsidianBg,
        snackbarHost = { SnackbarHost(snackbarHostState) }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // Minimal header
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text(
                        text = "App Vault",
                        style = MaterialTheme.typography.headlineMedium,
                        color = CrispWhite
                    )
                    Text(
                        text = "${state.blockedCount} blocked • ${EconomyCalculator.formatCredits(state.wallet.blockListRemovalFee)} removal fee",
                        style = MaterialTheme.typography.bodyMedium,
                        color = SlateMuted
                    )
                }
                if (BuildConfig.QA_MODE) {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = ElevatedSlate,
                        border = BorderStroke(1.dp, SlateBorder),
                        modifier = Modifier.clickable { viewModel.grantQaTestCredits(500.0) }
                    ) {
                        Text(
                            text = "+500 QA",
                            style = MaterialTheme.typography.labelMedium,
                            color = EmeraldAccent,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp)
                        )
                    }
                }
            }

            // Segmented switcher
            SegmentedSwitcher(
                selected = activeTab,
                onSelect = { activeTab = it }
            )

            if (activeTab == VaultTab.APPS) {
                // Slim status strip — tap to open Settings
                StatusStrip(
                    settingsLock = state.settingsLock,
                    hasNotificationAccess = hasNotificationAccess,
                    status = state.protectionStatus,
                    onClick = { activeTab = VaultTab.SETTINGS }
                )

                OutlinedTextField(
                    value = state.searchQuery,
                    onValueChange = { viewModel.updateSearchQuery(it) },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Rounded.Search,
                            contentDescription = "Search apps",
                            tint = SlateMuted,
                            modifier = Modifier.size(18.dp)
                        )
                    },
                    placeholder = { Text("Search installed apps...", color = SlateMuted) },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = EmeraldAccent.copy(alpha = 0.6f),
                        unfocusedBorderColor = SlateBorder,
                        focusedContainerColor = CharcoalSurface,
                        unfocusedContainerColor = CharcoalSurface,
                        focusedTextColor = CrispWhite,
                        unfocusedTextColor = CrispWhite
                    ),
                    modifier = Modifier.fillMaxWidth()
                )

                if (state.isLoadingApps) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        CircularProgressIndicator(color = EmeraldAccent)
                        Spacer(modifier = Modifier.height(10.dp))
                        Text("Scanning installed apps...", color = SlateMuted)
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f),
                        contentPadding = PaddingValues(vertical = 2.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        items(
                            items = state.apps,
                            key = { it.packageName },
                            contentType = { "app_row" }
                        ) { row ->
                            VaultAppItemRow(
                                row = row,
                                settingsLocked = state.settingsLock.isActive,
                                onToggle = { checked -> viewModel.onToggleBlock(row, checked) },
                                onEditRate = { viewModel.openRateEditor(row) }
                            )
                        }
                        item { Spacer(modifier = Modifier.height(8.dp)) }
                    }
                }
            } else {
                SettingsTabContent(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    lockState = state.settingsLock,
                    hasNotificationAccess = hasNotificationAccess,
                    fallbackNoSession = fallbackNoSession,
                    status = state.protectionStatus,
                    onToggleFallbackNoSession = { enabled ->
                        MediaStopper.setFallbackWhenNoSession(context, enabled)
                        fallbackNoSession = enabled
                    },
                    onOpenLockDialog = { showLockDialog = true },
                    onOpenEarlyUnlockDialog = { showEarlyUnlockDialog = true },
                    onRequestNotificationAccess = { showNotificationDisclosure = true },
                    onOpenAppInfo = { context.startActivity(PermissionChecker.appInfoSettingsIntent(context)) },
                    onGrantAccessibility = {
                        context.startActivity(PermissionChecker.accessibilitySettingsIntent())
                    },
                    onGrantOverlay = {
                        context.startActivity(PermissionChecker.overlaySettingsIntent(context))
                    },
                    onGrantBattery = {
                        context.startActivity(PermissionChecker.batteryOptimizationIntent(context))
                    },
                    onGrantDeviceAdmin = {
                        context.startActivity(PermissionChecker.deviceAdminIntent(context))
                    },
                    onGrantNotifications = {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                        }
                    }
                )
            }
        }
    }

    // Blocklist Removal Friction Dialog
    pendingRemovalApp?.let { target ->
        val fee = state.wallet.blockListRemovalFee
        val canAfford = state.wallet.availableCredits >= fee
        AlertDialog(
            onDismissRequest = { viewModel.dismissRemovalDialog() },
            containerColor = CharcoalSurface,
            titleContentColor = CrispWhite,
            textContentColor = CrispWhite,
            title = { Text("Remove ${target.appName}?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "Removing an app from your Vault costs a friction fee of ${EconomyCalculator.formatCredits(fee)}.",
                        color = SlateMuted
                    )
                    Text(
                        text = "Your balance: ${EconomyCalculator.formatCredits(state.wallet.availableCredits)}",
                        style = TabularNumericStyle.copy(fontSize = 14.sp),
                        color = if (canAfford) EmeraldAccent else CrimsonAlert
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = { viewModel.confirmRemovalWithFee() },
                    enabled = canAfford,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = CrimsonAlert,
                        contentColor = CrispWhite
                    )
                ) {
                    Text(
                        if (canAfford) "Pay ${EconomyCalculator.formatCredits(fee)} & Remove"
                        else "Insufficient Credits"
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { viewModel.dismissRemovalDialog() }) {
                    Text("Keep Blocked", color = CrispWhite)
                }
            }
        )
    }

    // Per-App Cost Rate Editor Dialog
    editingRateApp?.let { appEntity ->
        RateEditorDialog(
            app = appEntity,
            settingsLocked = state.settingsLock.isActive,
            onDismiss = { viewModel.dismissRateEditor() },
            onSave = { newRate -> viewModel.saveAppRate(appEntity.packageName, newRate) }
        )
    }

    // Settings Lock / Tighten Dialog
    if (showLockDialog) {
        SettingsLockDialog(
            current = state.settingsLock,
            onDismiss = { showLockDialog = false },
            onConfirm = { lockedUntilWallMs, allowEarlyUnlock, fee ->
                showLockDialog = false
                viewModel.enableOrTightenLock(lockedUntilWallMs, allowEarlyUnlock, fee)
            }
        )
    }

    // Notification Access Disclosure Dialog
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

    // Early Unlock Confirmation Dialog
    if (showEarlyUnlockDialog) {
        val fee = state.settingsLock.earlyUnlockFee
        val canAfford = state.wallet.availableCredits >= fee
        AlertDialog(
            onDismissRequest = { showEarlyUnlockDialog = false },
            containerColor = CharcoalSurface,
            titleContentColor = CrispWhite,
            textContentColor = CrispWhite,
            title = { Text("Unlock Settings Early?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "Buyout fee: ${EconomyCalculator.formatCredits(fee)}",
                        style = TabularNumericStyle.copy(fontSize = 18.sp),
                        color = AmberGold
                    )
                    Text(
                        text = "This removes the Settings Lock only. Normal per-app removal fees still apply separately if you remove an app.",
                        color = SlateMuted
                    )
                    Text(
                        text = "Your balance: ${EconomyCalculator.formatCredits(state.wallet.availableCredits)}",
                        style = TabularNumericStyle.copy(fontSize = 14.sp),
                        color = if (canAfford) EmeraldAccent else CrimsonAlert
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        showEarlyUnlockDialog = false
                        viewModel.unlockSettingsEarly()
                    },
                    enabled = canAfford,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = EmeraldAccent,
                        contentColor = ObsidianBg
                    )
                ) {
                    Text(
                        if (canAfford) "Pay ${EconomyCalculator.formatCredits(fee)} & Unlock"
                        else "Insufficient Credits"
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { showEarlyUnlockDialog = false }) {
                    Text("Keep Locked", color = CrispWhite)
                }
            }
        )
    }
}

@Composable
private fun SegmentedSwitcher(
    selected: VaultTab,
    onSelect: (VaultTab) -> Unit
) {
    Surface(
        color = CharcoalSurface,
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, SlateBorder),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(modifier = Modifier.padding(3.dp)) {
            VaultTab.entries.forEach { tab ->
                val isSelected = tab == selected
                Surface(
                    color = if (isSelected) ElevatedSlate else Color.Transparent,
                    shape = RoundedCornerShape(9.dp),
                    modifier = Modifier
                        .weight(1f)
                        .clickable { onSelect(tab) }
                ) {
                    Text(
                        text = if (tab == VaultTab.APPS) "Apps" else "Settings",
                        style = MaterialTheme.typography.labelLarge,
                        color = if (isSelected) CrispWhite else SlateMuted,
                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                        modifier = Modifier.padding(vertical = 9.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun StatusStrip(
    settingsLock: SettingsLockUiState,
    hasNotificationAccess: Boolean,
    status: ProtectionStatus,
    onClick: () -> Unit
) {
    val grantedCount = listOf(
        status.accessibilityEnabled,
        status.overlayGranted,
        status.batteryOptimizationIgnored,
        status.deviceAdminEnabled,
        status.notificationsGranted
    ).count { it }
    Surface(
        color = CharcoalSurface,
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, SlateBorder),
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            StatusPill(
                text = if (settingsLock.isActive) "Locked" else "Unlocked",
                positive = !settingsLock.isActive
            )
            StatusPill(
                text = if (hasNotificationAccess) "Targeted" else "Fallback",
                positive = hasNotificationAccess
            )
            StatusPill(text = "Protection $grantedCount/5", positive = grantedCount == 5)
            Spacer(modifier = Modifier.weight(1f))
            Icon(
                imageVector = Icons.Rounded.ChevronRight,
                contentDescription = null,
                tint = SlateMuted,
                modifier = Modifier.size(16.dp)
            )
        }
    }
}

@Composable
private fun StatusPill(text: String, positive: Boolean) {
    Surface(
        color = ElevatedSlate,
        shape = RoundedCornerShape(8.dp)
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelMedium,
            color = if (positive) EmeraldAccent else SlateMuted,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
        )
    }
}

@Composable
private fun SettingsTabContent(
    modifier: Modifier,
    lockState: SettingsLockUiState,
    hasNotificationAccess: Boolean,
    fallbackNoSession: Boolean,
    status: ProtectionStatus,
    onToggleFallbackNoSession: (Boolean) -> Unit,
    onOpenLockDialog: () -> Unit,
    onOpenEarlyUnlockDialog: () -> Unit,
    onRequestNotificationAccess: () -> Unit,
    onOpenAppInfo: () -> Unit,
    onGrantAccessibility: () -> Unit,
    onGrantOverlay: () -> Unit,
    onGrantBattery: () -> Unit,
    onGrantDeviceAdmin: () -> Unit,
    onGrantNotifications: () -> Unit
) {
    LazyColumn(
        modifier = modifier,
        contentPadding = PaddingValues(vertical = 2.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            SettingsGroup(title = "Vault Lock") {
                SettingsRow(
                    title = "Settings Lock",
                    subtitle = if (lockState.isActive) {
                        "Locked • ${formatRemainingDuration(lockState.remainingMillis)}"
                    } else {
                        "Unlocked"
                    },
                    actionText = when {
                        !lockState.isActive -> "Lock"
                        lockState.allowEarlyUnlock -> "Unlock"
                        else -> "Manage"
                    },
                    onAction = {
                        if (lockState.isActive && lockState.allowEarlyUnlock) {
                            onOpenEarlyUnlockDialog()
                        } else {
                            onOpenLockDialog()
                        }
                    }
                )
            }
        }

        item {
            SettingsGroup(title = "Media Blocking") {
                SettingsRow(
                    title = "Notification Access",
                    subtitle = if (hasNotificationAccess) {
                        "Targeted • pauses only the blocked app"
                    } else {
                        "Fallback: pauses all audio"
                    },
                    statusPositive = hasNotificationAccess,
                    actionText = if (hasNotificationAccess) "Manage" else "Enable",
                    onAction = onRequestNotificationAccess
                )
                HorizontalDivider(thickness = 1.dp, color = SlateBorder.copy(alpha = 0.6f))
                SettingsToggleRow(
                    title = "Pause all audio if no media session",
                    checked = fallbackNoSession,
                    onCheckedChange = onToggleFallbackNoSession
                )
                HorizontalDivider(thickness = 1.dp, color = SlateBorder.copy(alpha = 0.6f))
                SetupHelpRow(onOpenAppInfo = onOpenAppInfo)
            }
        }

        item {
            SettingsGroup(title = "App Protection") {
                SettingsRow(
                    title = "Accessibility Service",
                    subtitle = "Instant app launch interception",
                    granted = status.accessibilityEnabled,
                    onClick = onGrantAccessibility
                )
                HorizontalDivider(thickness = 1.dp, color = SlateBorder.copy(alpha = 0.6f))
                SettingsRow(
                    title = "Display Over Other Apps",
                    subtitle = "Lock screen overlay support",
                    granted = status.overlayGranted,
                    onClick = onGrantOverlay
                )
                HorizontalDivider(thickness = 1.dp, color = SlateBorder.copy(alpha = 0.6f))
                SettingsRow(
                    title = "Battery Exemption",
                    subtitle = "Keeps blocker & timer alive",
                    granted = status.batteryOptimizationIgnored,
                    onClick = onGrantBattery
                )
                HorizontalDivider(thickness = 1.dp, color = SlateBorder.copy(alpha = 0.6f))
                SettingsRow(
                    title = "Uninstall Lock (Device Admin)",
                    subtitle = "Optional anti-uninstall guard",
                    granted = status.deviceAdminEnabled,
                    onClick = onGrantDeviceAdmin
                )
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    HorizontalDivider(thickness = 1.dp, color = SlateBorder.copy(alpha = 0.6f))
                    SettingsRow(
                        title = "Timer Notifications",
                        subtitle = "Shows live focus countdown",
                        granted = status.notificationsGranted,
                        onClick = onGrantNotifications
                    )
                }
            }
        }
        item { Spacer(modifier = Modifier.height(8.dp)) }
    }
}

@Composable
private fun SettingsGroup(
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
    title: String,
    subtitle: String,
    granted: Boolean? = null,
    statusPositive: Boolean = false,
    actionText: String? = null,
    onAction: (() -> Unit)? = null,
    onClick: (() -> Unit)? = null
) {
    val clickModifier = if (onClick != null) {
        Modifier.clickable(onClick = onClick)
    } else {
        Modifier
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(clickModifier)
            .padding(horizontal = 14.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                color = CrispWhite
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = SlateMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        if (granted != null) {
            Spacer(modifier = Modifier.width(8.dp))
            StatusPill(
                text = if (granted) "Granted" else "Missing",
                positive = granted
            )
            if (!granted) {
                Icon(
                    imageVector = Icons.Rounded.ChevronRight,
                    contentDescription = null,
                    tint = SlateMuted,
                    modifier = Modifier.size(16.dp)
                )
            }
        } else if (actionText != null && onAction != null) {
            Spacer(modifier = Modifier.width(8.dp))
            TextButton(
                onClick = onAction,
                modifier = Modifier.height(34.dp)
            ) {
                Text(
                    text = actionText,
                    style = MaterialTheme.typography.labelMedium,
                    color = if (statusPositive) SlateMuted else EmeraldAccent
                )
            }
        }
    }
}

@Composable
private fun SettingsToggleRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.bodyLarge,
            color = CrispWhite,
            modifier = Modifier.weight(1f)
        )
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = ObsidianBg,
                checkedTrackColor = EmeraldAccent
            )
        )
    }
}

@Composable
private fun SetupHelpRow(onOpenAppInfo: () -> Unit) {
    var expanded by remember { mutableStateOf(false) }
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

    Column {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { expanded = !expanded }
                .padding(horizontal = 14.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Setup help (Restricted settings & Battery)",
                style = MaterialTheme.typography.bodyLarge,
                color = CrispWhite,
                modifier = Modifier.weight(1f)
            )
            Icon(
                imageVector = if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                contentDescription = null,
                tint = SlateMuted
            )
        }
        if (expanded) {
            Column(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(text = restrictedSteps, style = MaterialTheme.typography.bodySmall, color = SlateMuted)
                Text(text = brandBatterySteps, style = MaterialTheme.typography.bodySmall, color = SlateMuted)
                TextButton(onClick = onOpenAppInfo) {
                    Text("Open App Info", color = EmeraldAccent)
                }
            }
        }
    }
}

private fun formatRemainingDuration(millis: Long): String {
    val totalMinutes = (millis / 60_000L).coerceAtLeast(0L)
    val days = totalMinutes / (60L * 24L)
    val hours = (totalMinutes % (60L * 24L)) / 60L
    val minutes = totalMinutes % 60L
    return when {
        days > 0 -> "${days}d ${hours}h left"
        hours > 0 -> "${hours}h ${minutes}m left"
        else -> "${minutes.coerceAtLeast(1L)}m left"
    }
}

@Composable
private fun SettingsLockDialog(
    current: SettingsLockUiState,
    onDismiss: () -> Unit,
    onConfirm: (lockedUntilWallMs: Long, allowEarlyUnlock: Boolean, fee: Double) -> Unit
) {
    val nowWall = remember { System.currentTimeMillis() }
    val minHours = remember(current.isActive, current.remainingMillis) {
        if (current.isActive) {
            ((current.remainingMillis + 3_599_999L) / 3_600_000L)
                .coerceIn(1L, SettingsLockPolicy.MAX_LOCK_DURATION_HOURS)
        } else {
            1L
        }
    }
    var durationHours by remember { mutableFloatStateOf(maxOf(minHours.toFloat(), if (current.isActive) minHours.toFloat() else 24f)) }
    var allowEarlyUnlock by remember { mutableStateOf(current.allowEarlyUnlock) }
    var feeText by remember {
        mutableStateOf(String.format("%.2f", current.earlyUnlockFee.coerceAtLeast(SettingsLockPolicy.MIN_EARLY_UNLOCK_FEE)))
    }

    val selectedHours = durationHours.toLong().coerceIn(minHours, SettingsLockPolicy.MAX_LOCK_DURATION_HOURS)
    val proposedUntilWallMs = maxOf(
        if (current.isActive) current.lockedUntilWallMs else 0L,
        nowWall + selectedHours * 3_600_000L
    ).coerceAtMost(nowWall + SettingsLockPolicy.MAX_LOCK_DURATION_MS)
    val parsedFee = feeText.toDoubleOrNull()

    val validationError = when {
        allowEarlyUnlock && parsedFee == null -> "Enter a valid buyout fee."
        allowEarlyUnlock && parsedFee!! < SettingsLockPolicy.MIN_EARLY_UNLOCK_FEE ->
            "Minimum fee is ${EconomyCalculator.formatCredits(SettingsLockPolicy.MIN_EARLY_UNLOCK_FEE)}."
        current.isActive && allowEarlyUnlock && parsedFee!! < current.earlyUnlockFee ->
            "Fee cannot be lowered below ${EconomyCalculator.formatCredits(current.earlyUnlockFee)}."
        current.isActive && !current.allowEarlyUnlock && allowEarlyUnlock ->
            "Early unlock cannot be re-enabled once disabled."
        else -> null
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = CharcoalSurface,
        titleContentColor = CrispWhite,
        textContentColor = CrispWhite,
        title = { Text(if (current.isActive) "Tighten / Extend Lock" else "Lock Settings") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "Duration: ${selectedHours / 24}d ${selectedHours % 24}h (${selectedHours}h / 240h max)",
                    style = TabularNumericStyle.copy(fontSize = 15.sp),
                    color = EmeraldAccent
                )
                Slider(
                    value = durationHours,
                    onValueChange = { durationHours = it },
                    valueRange = minHours.toFloat()..SettingsLockPolicy.MAX_LOCK_DURATION_HOURS.toFloat(),
                    colors = SliderDefaults.colors(
                        thumbColor = EmeraldAccent,
                        activeTrackColor = EmeraldAccent,
                        inactiveTrackColor = ElevatedSlate
                    )
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Allow paid early unlock",
                        color = if (current.isActive && !current.allowEarlyUnlock) SlateMuted else CrispWhite
                    )
                    Switch(
                        checked = allowEarlyUnlock,
                        onCheckedChange = { allowEarlyUnlock = it },
                        enabled = !(current.isActive && !current.allowEarlyUnlock)
                    )
                }
                if (allowEarlyUnlock) {
                    OutlinedTextField(
                        value = feeText,
                        onValueChange = { feeText = it },
                        label = { Text("Early unlock buyout fee (CR)") },
                        singleLine = true,
                        isError = validationError != null,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                if (validationError != null) {
                    Text(
                        text = validationError,
                        style = MaterialTheme.typography.bodySmall,
                        color = CrimsonAlert
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val effectiveFee = if (allowEarlyUnlock) parsedFee!! else current.earlyUnlockFee
                    onConfirm(proposedUntilWallMs, allowEarlyUnlock, effectiveFee)
                },
                enabled = validationError == null,
                colors = ButtonDefaults.buttonColors(
                    containerColor = EmeraldAccent,
                    contentColor = ObsidianBg
                )
            ) {
                Text(if (current.isActive) "Save Tightening" else "Enable Lock")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", color = SlateMuted)
            }
        }
    )
}

@Composable
private fun VaultAppItemRow(
    row: AppVaultRow,
    settingsLocked: Boolean,
    onToggle: (Boolean) -> Unit,
    onEditRate: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(CharcoalSurface)
            .border(
                width = 1.dp,
                color = if (row.isBlocked) SlateBorder else SlateBorder.copy(alpha = 0.5f),
                shape = RoundedCornerShape(14.dp)
            )
            .clickable(enabled = row.isBlocked, onClick = onEditRate)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        CachedAppIcon(
            packageName = row.packageName,
            contentDescription = row.appName,
            size = 36.dp
        )
        Spacer(modifier = Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = row.appName,
                style = MaterialTheme.typography.bodyLarge,
                color = CrispWhite,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = if (row.isBlocked) {
                    "Locked • ${EconomyCalculator.formatCredits(row.costPerMinute)}/min"
                } else {
                    row.packageName
                },
                style = MaterialTheme.typography.bodyMedium,
                color = if (row.isBlocked) EmeraldAccent else SlateMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Spacer(modifier = Modifier.width(6.dp))
        Switch(
            checked = row.isBlocked,
            onCheckedChange = onToggle,
            enabled = !(settingsLocked && row.isBlocked),
            colors = SwitchDefaults.colors(
                checkedThumbColor = ObsidianBg,
                checkedTrackColor = EmeraldAccent
            )
        )
    }
}

@Composable
private fun RateEditorDialog(
    app: BlockedAppEntity,
    settingsLocked: Boolean,
    onDismiss: () -> Unit,
    onSave: (Double) -> Unit
) {
    val minRate = if (settingsLocked) app.costPerMinute.toFloat().coerceAtMost(10.0f) else 0.5f
    var sliderRate by remember(app.packageName) {
        mutableFloatStateOf(app.costPerMinute.toFloat().coerceIn(minRate, 10.0f))
    }
    val snappedRate = round(sliderRate * 2f) / 2.0

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = CharcoalSurface,
        titleContentColor = CrispWhite,
        textContentColor = CrispWhite,
        title = { Text("Unlock Rate — ${app.appName}") },
        text = {
            Column {
                Text(
                    text = "${EconomyCalculator.formatCredits(snappedRate)} / min",
                    style = TabularNumericStyle.copy(fontSize = 24.sp),
                    color = EmeraldAccent
                )
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = if (settingsLocked) {
                        "Settings Lock is active: rate can only be raised."
                    } else {
                        "Set how many credits 1 minute of ${app.appName} costs."
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (settingsLocked) AmberGold else SlateMuted
                )
                Spacer(modifier = Modifier.height(10.dp))
                Slider(
                    value = sliderRate,
                    onValueChange = { sliderRate = it },
                    valueRange = minRate..10.0f,
                    colors = SliderDefaults.colors(
                        thumbColor = EmeraldAccent,
                        activeTrackColor = EmeraldAccent,
                        inactiveTrackColor = ElevatedSlate
                    )
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(snappedRate) }) {
                Text("Save Rate", color = EmeraldAccent, fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", color = SlateMuted)
            }
        }
    )
}
