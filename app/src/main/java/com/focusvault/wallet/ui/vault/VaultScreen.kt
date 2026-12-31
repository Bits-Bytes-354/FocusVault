package com.focusvault.wallet.ui.vault

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AccessibilityNew
import androidx.compose.material.icons.rounded.AdminPanelSettings
import androidx.compose.material.icons.rounded.BatterySaver
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.graphics.vector.ImageVector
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
import com.focusvault.wallet.ui.components.AppIconBadge
import com.focusvault.wallet.ui.theme.AmberGold
import com.focusvault.wallet.ui.theme.CharcoalSurface
import com.focusvault.wallet.ui.theme.CrispWhite
import com.focusvault.wallet.ui.theme.CrimsonAlert
import com.focusvault.wallet.ui.theme.ElectricBlue
import com.focusvault.wallet.ui.theme.ElevatedSlate
import com.focusvault.wallet.ui.theme.EmeraldAccent
import com.focusvault.wallet.ui.theme.ObsidianBg
import com.focusvault.wallet.ui.theme.SlateBorder
import com.focusvault.wallet.ui.theme.SlateMuted
import com.focusvault.wallet.ui.theme.TabularNumericStyle
import kotlin.math.round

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
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            item {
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
                            text = "${state.blockedCount} apps locked • ${EconomyCalculator.formatCredits(state.wallet.blockListRemovalFee)} removal fee",
                            style = MaterialTheme.typography.bodyMedium,
                            color = SlateMuted
                        )
                    }
                    if (BuildConfig.QA_MODE) {
                        OutlinedButton(
                            onClick = { viewModel.grantQaTestCredits(500.0) }
                        ) {
                            Text("+500 CR (QA)", color = EmeraldAccent, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }

            // Settings Lock Card
            item {
                SettingsLockCard(
                    lockState = state.settingsLock,
                    onOpenLockDialog = { showLockDialog = true },
                    onOpenEarlyUnlockDialog = { showEarlyUnlockDialog = true }
                )
            }

            // Media & Reliability Card
            item {
                MediaReliabilityCard(
                    hasNotificationAccess = hasNotificationAccess,
                    fallbackNoSession = fallbackNoSession,
                    onToggleFallbackNoSession = { enabled ->
                        MediaStopper.setFallbackWhenNoSession(context, enabled)
                        fallbackNoSession = enabled
                    },
                    onRequestNotificationAccess = { showNotificationDisclosure = true },
                    onOpenAppInfo = { context.startActivity(PermissionChecker.appInfoSettingsIntent(context)) }
                )
            }

            // Hardcore Protection Dashboard
            item {
                ProtectionDashboardCard(
                    status = state.protectionStatus,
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

            // Search Bar
            item {
                OutlinedTextField(
                    value = state.searchQuery,
                    onValueChange = { viewModel.updateSearchQuery(it) },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Rounded.Search,
                            contentDescription = "Search apps",
                            tint = SlateMuted
                        )
                    },
                    placeholder = {
                        Text("Search installed apps...", color = SlateMuted)
                    },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = ElectricBlue,
                        unfocusedBorderColor = SlateBorder,
                        focusedContainerColor = CharcoalSurface,
                        unfocusedContainerColor = CharcoalSurface,
                        focusedTextColor = CrispWhite,
                        unfocusedTextColor = CrispWhite
                    ),
                    modifier = Modifier.fillMaxWidth()
                )
            }

            if (state.isLoadingApps) {
                item {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(32.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        CircularProgressIndicator(color = EmeraldAccent)
                        Spacer(modifier = Modifier.height(10.dp))
                        Text("Scanning installed apps...", color = SlateMuted)
                    }
                }
            } else {
                items(
                    items = state.apps,
                    key = { it.packageName }
                ) { row ->
                    VaultAppItemRow(
                        row = row,
                        settingsLocked = state.settingsLock.isActive,
                        onToggle = { checked -> viewModel.onToggleBlock(row, checked) },
                        onEditRate = { viewModel.openRateEditor(row) }
                    )
                }
            }

            item { Spacer(modifier = Modifier.height(16.dp)) }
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
                        text = "Adding apps is free, but removing an app from your Vault costs a friction fee of ${EconomyCalculator.formatCredits(fee)}.",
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
                        containerColor = AmberGold,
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
private fun SettingsLockCard(
    lockState: SettingsLockUiState,
    onOpenLockDialog: () -> Unit,
    onOpenEarlyUnlockDialog: () -> Unit
) {
    Surface(
        color = CharcoalSurface,
        shape = RoundedCornerShape(18.dp),
        border = androidx.compose.foundation.BorderStroke(
            1.dp,
            if (lockState.isActive) AmberGold.copy(alpha = 0.6f) else SlateBorder
        ),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = if (lockState.isActive) Icons.Rounded.Lock else Icons.Rounded.LockOpen,
                        contentDescription = null,
                        tint = if (lockState.isActive) AmberGold else EmeraldAccent,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Settings Lock",
                        style = MaterialTheme.typography.titleMedium,
                        color = CrispWhite
                    )
                }
                Text(
                    text = if (lockState.isActive) "Locked • ${formatRemainingDuration(lockState.remainingMillis)}" else "Unlocked",
                    style = MaterialTheme.typography.labelMedium,
                    color = if (lockState.isActive) AmberGold else EmeraldAccent
                )
            }

            Text(
                text = if (lockState.isActive) {
                    if (lockState.allowEarlyUnlock) {
                        "Tightening-only mode active. Early unlock fee: ${EconomyCalculator.formatCredits(lockState.earlyUnlockFee)}."
                    } else {
                        "Tightening-only mode active. Early unlock is disabled."
                    }
                } else {
                    "Prevent removing blocked apps or lowering rates for up to 10 days."
                },
                style = MaterialTheme.typography.bodyMedium,
                color = SlateMuted
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = onOpenLockDialog,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (lockState.isActive) ElevatedSlate else EmeraldAccent,
                        contentColor = if (lockState.isActive) CrispWhite else ObsidianBg
                    ),
                    modifier = Modifier.weight(1f)
                ) {
                    Text(if (lockState.isActive) "Tighten / Extend Lock" else "Lock Settings")
                }
                if (lockState.isActive && lockState.allowEarlyUnlock) {
                    OutlinedButton(
                        onClick = onOpenEarlyUnlockDialog,
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Unlock Settings Early", color = AmberGold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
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
            ((current.remainingMillis + 3_599_999L) / 3_600_000L).coerceIn(1L, SettingsLockPolicy.MAX_LOCK_DURATION_HOURS)
        } else {
            1L
        }
    }
    var durationHours by remember { mutableFloatStateOf(maxOf(minHours.toFloat(), if (current.isActive) minHours.toFloat() else 24f)) }
    var allowEarlyUnlock by remember { mutableStateOf(current.allowEarlyUnlock) }
    var feeText by remember { mutableStateOf(String.format("%.2f", current.earlyUnlockFee.coerceAtLeast(SettingsLockPolicy.MIN_EARLY_UNLOCK_FEE))) }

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
                    color = AmberGold
                )
                Slider(
                    value = durationHours,
                    onValueChange = { durationHours = it },
                    valueRange = minHours.toFloat()..SettingsLockPolicy.MAX_LOCK_DURATION_HOURS.toFloat(),
                    colors = SliderDefaults.colors(
                        thumbColor = AmberGold,
                        activeTrackColor = AmberGold,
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
                    containerColor = AmberGold,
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
private fun MediaReliabilityCard(
    hasNotificationAccess: Boolean,
    fallbackNoSession: Boolean,
    onToggleFallbackNoSession: (Boolean) -> Unit,
    onRequestNotificationAccess: () -> Unit,
    onOpenAppInfo: () -> Unit
) {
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

    Surface(
        color = CharcoalSurface,
        shape = RoundedCornerShape(18.dp),
        border = androidx.compose.foundation.BorderStroke(1.dp, SlateBorder),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Media & Reliability",
                    style = MaterialTheme.typography.titleMedium,
                    color = CrispWhite
                )
                Text(
                    text = if (hasNotificationAccess) "Targeted" else "Fallback",
                    style = MaterialTheme.typography.labelMedium,
                    color = if (hasNotificationAccess) EmeraldAccent else AmberGold
                )
            }

            Text(
                text = if (hasNotificationAccess) {
                    "Notification Access enabled • Pauses only the blocked app"
                } else {
                    "Fallback active • Pauses ALL playing audio"
                },
                style = MaterialTheme.typography.bodyMedium,
                color = if (hasNotificationAccess) EmeraldAccent else AmberGold
            )

            OutlinedButton(
                onClick = onRequestNotificationAccess,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = if (hasNotificationAccess) "Manage Notification Access" else "Grant Notification Access",
                    color = CrispWhite
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Pause all audio if blocked app has no media session",
                    style = MaterialTheme.typography.bodyMedium,
                    color = CrispWhite,
                    modifier = Modifier.weight(1f)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Switch(
                    checked = fallbackNoSession,
                    onCheckedChange = onToggleFallbackNoSession
                )
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { expanded = !expanded }
                    .padding(vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Setup help (Restricted settings & Battery)",
                    style = MaterialTheme.typography.bodyMedium,
                    color = ElectricBlue,
                    modifier = Modifier.weight(1f)
                )
                Icon(
                    imageVector = if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                    contentDescription = null,
                    tint = ElectricBlue
                )
            }

            if (expanded) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(text = restrictedSteps, style = MaterialTheme.typography.bodySmall, color = SlateMuted)
                    Text(text = brandBatterySteps, style = MaterialTheme.typography.bodySmall, color = SlateMuted)
                    TextButton(onClick = onOpenAppInfo) {
                        Text("Open App Info", color = EmeraldAccent)
                    }
                }
            }
        }
    }
}

@Composable
private fun ProtectionDashboardCard(
    status: ProtectionStatus,
    onGrantAccessibility: () -> Unit,
    onGrantOverlay: () -> Unit,
    onGrantBattery: () -> Unit,
    onGrantDeviceAdmin: () -> Unit,
    onGrantNotifications: () -> Unit
) {
    Surface(
        color = CharcoalSurface,
        shape = RoundedCornerShape(18.dp),
        border = androidx.compose.foundation.BorderStroke(1.dp, SlateBorder),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = "Hardcore Protection",
                style = MaterialTheme.typography.titleMedium,
                color = CrispWhite
            )
            ProtectionItemRow(
                icon = Icons.Rounded.AccessibilityNew,
                title = "Accessibility Service",
                subtitle = "Instant app launch interception",
                granted = status.accessibilityEnabled,
                onClick = onGrantAccessibility
            )
            ProtectionItemRow(
                icon = Icons.Rounded.Layers,
                title = "Display Over Other Apps",
                subtitle = "Lock screen overlay support",
                granted = status.overlayGranted,
                onClick = onGrantOverlay
            )
            ProtectionItemRow(
                icon = Icons.Rounded.BatterySaver,
                title = "Battery Exemption",
                subtitle = "Keeps blocker & timer alive",
                granted = status.batteryOptimizationIgnored,
                onClick = onGrantBattery
            )
            ProtectionItemRow(
                icon = Icons.Rounded.AdminPanelSettings,
                title = "Uninstall Lock (Device Admin)",
                subtitle = "Optional anti-uninstall guard",
                granted = status.deviceAdminEnabled,
                onClick = onGrantDeviceAdmin
            )
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                ProtectionItemRow(
                    icon = Icons.Rounded.NotificationsActive,
                    title = "Timer Notifications",
                    subtitle = "Shows live focus countdown",
                    granted = status.notificationsGranted,
                    onClick = onGrantNotifications
                )
            }
        }
    }
}

@Composable
private fun ProtectionItemRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    granted: Boolean,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(ElevatedSlate)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = if (granted) EmeraldAccent else AmberGold,
            modifier = Modifier.size(22.dp)
        )
        Spacer(modifier = Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
                color = CrispWhite
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = SlateMuted
            )
        }
        Spacer(modifier = Modifier.width(8.dp))
        Surface(
            color = (if (granted) EmeraldAccent else AmberGold).copy(alpha = 0.16f),
            shape = CircleShape
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = if (granted) Icons.Rounded.CheckCircle else Icons.Rounded.WarningAmber,
                    contentDescription = null,
                    tint = if (granted) EmeraldAccent else AmberGold,
                    modifier = Modifier.size(14.dp)
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text(
                    text = if (granted) "Granted" else "Missing",
                    style = MaterialTheme.typography.labelMedium,
                    color = if (granted) EmeraldAccent else AmberGold
                )
            }
        }
        if (!granted) {
            Icon(
                imageVector = Icons.Rounded.ChevronRight,
                contentDescription = null,
                tint = SlateMuted,
                modifier = Modifier.size(18.dp)
            )
        }
    }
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
            .clip(RoundedCornerShape(16.dp))
            .background(CharcoalSurface)
            .border(
                width = 1.dp,
                color = if (row.isBlocked) ElectricBlue.copy(alpha = 0.5f) else SlateBorder,
                shape = RoundedCornerShape(16.dp)
            )
            .clickable(enabled = row.isBlocked, onClick = onEditRate)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        AppIconBadge(
            packageName = row.packageName,
            appName = row.appName,
            size = 42.dp
        )
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = row.appName,
                style = MaterialTheme.typography.titleMedium,
                color = CrispWhite,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = if (row.isBlocked) {
                    "Locked • ${EconomyCalculator.formatCredits(row.costPerMinute)}/min (tap to edit)"
                } else {
                    row.packageName
                },
                style = MaterialTheme.typography.bodyMedium,
                color = if (row.isBlocked) ElectricBlue else SlateMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Spacer(modifier = Modifier.width(8.dp))
        Switch(
            checked = row.isBlocked,
            onCheckedChange = onToggle,
            enabled = !(settingsLocked && row.isBlocked),
            colors = SwitchDefaults.colors(
                checkedThumbColor = ObsidianBg,
                checkedTrackColor = ElectricBlue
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
    var sliderRate by remember(app.packageName) { mutableFloatStateOf(app.costPerMinute.toFloat().coerceIn(minRate, 10.0f)) }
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
                    color = ElectricBlue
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
                        thumbColor = ElectricBlue,
                        activeTrackColor = ElectricBlue,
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
