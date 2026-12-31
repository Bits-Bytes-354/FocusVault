package com.focusvault.wallet.ui.vault

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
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
import com.focusvault.wallet.data.local.entity.BlockedAppEntity
import com.focusvault.wallet.domain.EconomyCalculator
import com.focusvault.wallet.domain.SettingsLockPolicy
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

@Composable
fun VaultScreen(
    onNavigateToSettings: () -> Unit,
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

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                viewModel.refreshProtectionStatus(context)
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
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Column {
                Text(
                    text = "App Blocker",
                    style = MaterialTheme.typography.headlineMedium,
                    color = CrispWhite
                )
                Text(
                    text = "${state.blockedCount} blocked • ${EconomyCalculator.formatCredits(state.wallet.blockListRemovalFee)} removal fee",
                    style = MaterialTheme.typography.bodyMedium,
                    color = SlateMuted
                )
            }

            val status = state.protectionStatus
            if (!status.accessibilityEnabled || !status.overlayGranted) {
                Surface(
                    color = AmberGold.copy(alpha = 0.10f),
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, AmberGold.copy(alpha = 0.35f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.WarningAmber,
                            contentDescription = null,
                            tint = AmberGold,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "Blocker paused — enable required permissions",
                            style = MaterialTheme.typography.bodyMedium,
                            color = AmberGold,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(
                            onClick = onNavigateToSettings,
                            modifier = Modifier.height(30.dp)
                        ) {
                            Text(
                                text = "Fix",
                                style = MaterialTheme.typography.labelMedium,
                                color = AmberGold,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }
            }

            BlockLockCard(
                lockState = state.settingsLock,
                onOpenLockDialog = { showLockDialog = true },
                onOpenEarlyUnlockDialog = { showEarlyUnlockDialog = true }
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
                        text = "Removing an app from your Blocked apps list costs a friction fee of ${EconomyCalculator.formatCredits(fee)}.",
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

    // Block Lock / Tighten Dialog
    if (showLockDialog) {
        BlockLockDialog(
            current = state.settingsLock,
            onDismiss = { showLockDialog = false },
            onConfirm = { lockedUntilWallMs, allowEarlyUnlock, fee ->
                showLockDialog = false
                viewModel.enableOrTightenLock(lockedUntilWallMs, allowEarlyUnlock, fee)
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
            title = { Text("Unlock Block Lock Early?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "Buyout fee: ${EconomyCalculator.formatCredits(fee)}",
                        style = TabularNumericStyle.copy(fontSize = 18.sp),
                        color = AmberGold
                    )
                    Text(
                        text = "Removes Block Lock only; per-app removal fees still apply separately.",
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
private fun BlockLockCard(
    lockState: SettingsLockUiState,
    onOpenLockDialog: () -> Unit,
    onOpenEarlyUnlockDialog: () -> Unit
) {
    Surface(
        color = CharcoalSurface,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, SlateBorder),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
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
                    imageVector = Icons.Rounded.Lock,
                    contentDescription = null,
                    tint = if (lockState.isActive) EmeraldAccent else SlateMuted,
                    modifier = Modifier.size(18.dp)
                )
            }
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = "Block Lock",
                        style = MaterialTheme.typography.titleMedium,
                        color = CrispWhite
                    )
                    if (lockState.isActive) {
                        Spacer(modifier = Modifier.width(8.dp))
                        Surface(
                            color = EmeraldAccent.copy(alpha = 0.14f),
                            shape = RoundedCornerShape(6.dp)
                        ) {
                            Text(
                                text = "Locked • ${formatRemainingDuration(lockState.remainingMillis)}",
                                style = MaterialTheme.typography.labelMedium,
                                color = EmeraldAccent,
                                maxLines = 1,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    }
                }
                Text(
                    text = "Stops unblocking apps or lowering rates for up to 10 days.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = SlateMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (lockState.isActive) {
                TextButton(
                    onClick = onOpenLockDialog,
                    modifier = Modifier.height(34.dp)
                ) {
                    Text(
                        text = "Manage",
                        style = MaterialTheme.typography.labelMedium,
                        color = EmeraldAccent
                    )
                }
                if (lockState.allowEarlyUnlock) {
                    TextButton(
                        onClick = onOpenEarlyUnlockDialog,
                        modifier = Modifier.height(34.dp)
                    ) {
                        Text(
                            text = "Unlock",
                            style = MaterialTheme.typography.labelMedium,
                            color = SlateMuted
                        )
                    }
                }
            } else {
                Button(
                    onClick = onOpenLockDialog,
                    shape = RoundedCornerShape(10.dp),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 0.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = ElevatedSlate,
                        contentColor = EmeraldAccent
                    ),
                    modifier = Modifier.height(34.dp)
                ) {
                    Text(
                        text = "Lock",
                        style = MaterialTheme.typography.labelMedium,
                        color = EmeraldAccent,
                        fontWeight = FontWeight.SemiBold
                    )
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
private fun BlockLockDialog(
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
        title = { Text(if (current.isActive) "Tighten / Extend Block Lock" else "Enable Block Lock") },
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
                        "Block Lock is active: rate can only be raised."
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
