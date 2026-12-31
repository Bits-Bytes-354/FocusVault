package com.focusvault.wallet.ui.focus

import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.PhonelinkLock
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Sensors
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.focusvault.wallet.data.repository.InstalledAppInfo
import com.focusvault.wallet.domain.DeepFocusAllowlist
import com.focusvault.wallet.domain.EconomyCalculator
import com.focusvault.wallet.service.FocusSessionState
import com.focusvault.wallet.ui.common.CachedAppIcon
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

private val PRESET_MINUTES = listOf(15, 25, 45, 60, 90)

@Composable
fun FocusScreen(
    viewModel: FocusViewModel = viewModel()
) {
    val context = LocalContext.current
    val sessionState by viewModel.sessionState.collectAsStateWithLifecycle()
    val wallet by viewModel.walletState.collectAsStateWithLifecycle()
    val selectedMinutes by viewModel.selectedMinutes.collectAsStateWithLifecycle()
    val strictAppLock by viewModel.strictAppLock.collectAsStateWithLifecycle()
    val motionDetection by viewModel.motionDetection.collectAsStateWithLifecycle()
    val allowedApps by viewModel.allowedApps.collectAsStateWithLifecycle()
    val installedApps by viewModel.installedApps.collectAsStateWithLifecycle()
    val blockedPackages by viewModel.blockedPackages.collectAsStateWithLifecycle()
    val settingsLockActive by viewModel.settingsLockActive.collectAsStateWithLifecycle()
    val accessibilityEnabled by viewModel.accessibilityEnabled.collectAsStateWithLifecycle()

    var showGiveUpDialog by remember { mutableStateOf(false) }
    var showAllowedAppPicker by remember { mutableStateOf(false) }
    var showAccessibilityWarning by remember { mutableStateOf(false) }
    var pickerQuery by remember { mutableStateOf("") }
    var pickerMessage by remember { mutableStateOf<String?>(null) }
    val lifecycleOwner = LocalLifecycleOwner.current

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                viewModel.refreshAllowlistState()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    fun requestStartSession() {
        if (allowedApps.isNotEmpty() && !accessibilityEnabled) {
            showAccessibilityWarning = true
        } else {
            viewModel.startSession(context)
        }
    }

    Scaffold(
        containerColor = ObsidianBg
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 14.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text(
                        text = "Deep Focus",
                        style = MaterialTheme.typography.headlineMedium,
                        color = CrispWhite
                    )
                    Text(
                        text = "Earn credits while staying off distracting apps",
                        style = MaterialTheme.typography.bodyMedium,
                        color = SlateMuted
                    )
                }
                Surface(
                    color = ElevatedSlate,
                    shape = CircleShape,
                    border = androidx.compose.foundation.BorderStroke(1.dp, SlateBorder)
                ) {
                    Text(
                        text = EconomyCalculator.formatCredits(wallet.availableCredits),
                        style = TabularNumericStyle.copy(fontSize = 13.sp),
                        color = EmeraldAccent,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(20.dp))

            when (val current = sessionState) {
                is FocusSessionState.Idle -> {
                    val estimatedPayout = EconomyCalculator.calculateFocusPayout(
                        durationMinutes = selectedMinutes,
                        creditsPerFocusMinute = wallet.creditsPerFocusMinute
                    )
                    IdleFocusContent(
                        selectedMinutes = selectedMinutes,
                        estimatedPayout = estimatedPayout,
                        strictAppLock = strictAppLock,
                        motionDetection = motionDetection,
                        allowedApps = allowedApps,
                        settingsLockActive = settingsLockActive,
                        accessibilityEnabled = accessibilityEnabled,
                        onSelectMinutes = { viewModel.selectMinutes(it) },
                        onToggleStrictAppLock = { viewModel.setStrictAppLock(it) },
                        onToggleMotionDetection = { viewModel.setMotionDetection(it) },
                        onOpenAllowedAppsPicker = {
                            pickerQuery = ""
                            pickerMessage = null
                            showAllowedAppPicker = true
                        },
                        onStartSession = { requestStartSession() }
                    )
                }

                is FocusSessionState.Running -> {
                    RunningFocusContent(
                        running = current,
                        creditsPerMinute = wallet.creditsPerFocusMinute,
                        onGiveUpClick = { showGiveUpDialog = true }
                    )
                }

                is FocusSessionState.ClaimableCoupon -> {
                    CouponRevealCard(
                        coupon = current,
                        onRevealCoupon = { viewModel.revealAndClaimCoupon() },
                        onDone = { viewModel.resetSessionToIdle() }
                    )
                }

                is FocusSessionState.CompletedNoCoupon -> {
                    CompletedNoCouponContent(
                        completed = current,
                        onDone = { viewModel.resetSessionToIdle() }
                    )
                }

                is FocusSessionState.Forfeited -> {
                    ForfeitedFocusContent(
                        reason = current.reason,
                        onRetry = { viewModel.resetSessionToIdle() }
                    )
                }
            }

            if (sessionState is FocusSessionState.Running) {
                Spacer(modifier = Modifier.height(12.dp))
                AllowedAppsConfigCard(
                    allowedApps = allowedApps,
                    strictAppLock = strictAppLock,
                    isSessionRunning = true,
                    settingsLockActive = settingsLockActive,
                    accessibilityEnabled = accessibilityEnabled,
                    onOpenPicker = {}
                )
            }

            Spacer(modifier = Modifier.height(20.dp))
        }
    }

    if (showGiveUpDialog) {
        AlertDialog(
            onDismissRequest = { showGiveUpDialog = false },
            containerColor = CharcoalSurface,
            titleContentColor = CrispWhite,
            textContentColor = CrispWhite,
            title = { Text("End Focus Session?") },
            text = {
                Text(
                    "Giving up early cancels the timer and forfeits all pending credits from this session.",
                    color = SlateMuted
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showGiveUpDialog = false
                        viewModel.cancelSession(context)
                    }
                ) {
                    Text("Forfeit & Stop", color = CrimsonAlert, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showGiveUpDialog = false }) {
                    Text("Keep Focusing", color = EmeraldAccent)
                }
            }
        )
    }

    if (showAccessibilityWarning) {
        AlertDialog(
            onDismissRequest = { showAccessibilityWarning = false },
            containerColor = CharcoalSurface,
            titleContentColor = CrispWhite,
            textContentColor = CrispWhite,
            title = { Text("Accessibility Service Required") },
            text = {
                Text(
                    text = "Allowed Apps are selected, but the Accessibility Service is OFF. Android cannot report which external app you open without it, so leaving FocusVault will forfeit the session. Enable Accessibility in the Settings tab to allow allowed apps.",
                    color = SlateMuted
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showAccessibilityWarning = false
                        context.startActivity(
                            Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        )
                    }
                ) {
                    Text("Enable Accessibility", color = EmeraldAccent, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        showAccessibilityWarning = false
                        viewModel.startSession(context)
                    }
                ) {
                    Text("Start Anyway (Strict Lock)", color = AmberGold)
                }
            }
        )
    }

    if (showAllowedAppPicker) {
        AllowedAppPickerDialog(
            installedApps = installedApps,
            allowedApps = allowedApps,
            blockedPackages = blockedPackages,
            query = pickerQuery,
            onQueryChange = { pickerQuery = it },
            message = pickerMessage,
            onMessageChange = { pickerMessage = it },
            onPickApp = { pkg ->
                if (pkg in blockedPackages) {
                    pickerMessage = "Already in your App Blocker list — remove it from Blocker first."
                } else if (viewModel.addAllowedApp(pkg)) {
                    pickerMessage = null
                } else if (settingsLockActive) {
                    pickerMessage = "Block Lock is active — you can remove apps but not add new ones."
                } else {
                    pickerMessage = "Could not add app (limit ${DeepFocusAllowlist.MAX_ALLOWED_APPS} apps)."
                }
            },
            onRemoveApp = { pkg -> viewModel.removeAllowedApp(pkg) },
            onDismiss = { showAllowedAppPicker = false }
        )
    }
}

@Composable
private fun IdleFocusContent(
    selectedMinutes: Int,
    estimatedPayout: Double,
    strictAppLock: Boolean,
    motionDetection: Boolean,
    allowedApps: Set<String>,
    settingsLockActive: Boolean,
    accessibilityEnabled: Boolean,
    onSelectMinutes: (Int) -> Unit,
    onToggleStrictAppLock: (Boolean) -> Unit,
    onToggleMotionDetection: (Boolean) -> Unit,
    onOpenAllowedAppsPicker: () -> Unit,
    onStartSession: () -> Unit
) {
    // Radial Dial Display
    Box(
        modifier = Modifier.size(220.dp),
        contentAlignment = Alignment.Center
    ) {
        val dialProgress = (selectedMinutes / 120f).coerceIn(0.05f, 1f)
        Canvas(modifier = Modifier.fillMaxSize()) {
            val strokeWidth = 18.dp.toPx()
            drawArc(
                color = ElevatedSlate,
                startAngle = 0f,
                sweepAngle = 360f,
                useCenter = false,
                style = Stroke(width = strokeWidth, cap = StrokeCap.Round)
            )
            drawArc(
                brush = Brush.sweepGradient(
                    colors = listOf(EmeraldAccent, ElectricBlue, EmeraldAccent)
                ),
                startAngle = -90f,
                sweepAngle = 360f * dialProgress,
                useCenter = false,
                style = Stroke(width = strokeWidth, cap = StrokeCap.Round)
            )
        }

        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                text = "${selectedMinutes}m",
                style = TabularNumericStyle.copy(fontSize = 44.sp),
                color = CrispWhite
            )
            Spacer(modifier = Modifier.height(4.dp))
            Surface(
                color = EmeraldAccent.copy(alpha = 0.14f),
                shape = CircleShape
            ) {
                Text(
                    text = "$selectedMinutes min = +${EconomyCalculator.formatCredits(estimatedPayout)}",
                    style = MaterialTheme.typography.labelMedium,
                    color = EmeraldAccent,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                )
            }
        }
    }

    Spacer(modifier = Modifier.height(18.dp))

    // Quick-select Duration Pills
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally)
    ) {
        PRESET_MINUTES.forEach { mins ->
            val selected = mins == selectedMinutes
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = if (selected) EmeraldAccent else ElevatedSlate,
                border = androidx.compose.foundation.BorderStroke(
                    width = 1.dp,
                    color = if (selected) EmeraldAccent else SlateBorder
                ),
                modifier = Modifier
                    .defaultMinSize(minHeight = 36.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .clickable { onSelectMinutes(mins) }
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 8.dp)
                ) {
                    Text(
                        text = "${mins}m",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = if (selected) ObsidianBg else SlateMuted,
                        softWrap = false,
                        maxLines = 1
                    )
                }
            }
        }
    }

    Spacer(modifier = Modifier.height(8.dp))

    // Custom Slider
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text("Custom Duration", style = MaterialTheme.typography.labelMedium, color = SlateMuted)
            Text(
                text = "$selectedMinutes min",
                style = TabularNumericStyle.copy(fontSize = 13.sp),
                color = CrispWhite
            )
        }
        Slider(
            value = selectedMinutes.toFloat(),
            onValueChange = { onSelectMinutes(it.toInt()) },
            valueRange = 5f..120f,
            colors = SliderDefaults.colors(
                thumbColor = EmeraldAccent,
                activeTrackColor = EmeraldAccent,
                inactiveTrackColor = ElevatedSlate
            )
        )
    }

    Spacer(modifier = Modifier.height(10.dp))

    // Session Guard Configuration
    FocusConfigCard(
        icon = Icons.Rounded.PhonelinkLock,
        title = "Strict App Lock",
        subtitle = if (allowedApps.isNotEmpty()) {
            "Leaving for any app except your allowed apps forfeits credits."
        } else {
            "Leaving the Focus screen or app cancels the session and forfeits pending credits."
        },
        trailing = {
            Switch(
                checked = strictAppLock,
                onCheckedChange = onToggleStrictAppLock,
                colors = SwitchDefaults.colors(
                    checkedThumbColor = ObsidianBg,
                    checkedTrackColor = EmeraldAccent
                )
            )
        }
    )
    Spacer(modifier = Modifier.height(10.dp))
    FocusConfigCard(
        icon = Icons.Rounded.Sensors,
        title = "Motion Detection",
        subtitle = "Accelerometer detects phone pickup/movement and warns for 5s before forfeiting.",
        trailing = {
            Switch(
                checked = motionDetection,
                onCheckedChange = onToggleMotionDetection,
                colors = SwitchDefaults.colors(
                    checkedThumbColor = ObsidianBg,
                    checkedTrackColor = EmeraldAccent
                )
            )
        }
    )
    Spacer(modifier = Modifier.height(10.dp))
    AllowedAppsConfigCard(
        allowedApps = allowedApps,
        strictAppLock = strictAppLock,
        isSessionRunning = false,
        settingsLockActive = settingsLockActive,
        accessibilityEnabled = accessibilityEnabled,
        onOpenPicker = onOpenAllowedAppsPicker
    )

    Spacer(modifier = Modifier.height(22.dp))

    Button(
        onClick = onStartSession,
        shape = CircleShape,
        colors = ButtonDefaults.buttonColors(
            containerColor = EmeraldAccent,
            contentColor = ObsidianBg
        ),
        modifier = Modifier
            .fillMaxWidth()
            .height(54.dp)
    ) {
        Icon(
            imageVector = Icons.Rounded.Bolt,
            contentDescription = null,
            modifier = Modifier.size(20.dp)
        )
        Spacer(modifier = Modifier.width(6.dp))
        Text(
            text = "Start Focus Session (+${EconomyCalculator.formatCredits(estimatedPayout)})",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold
        )
    }
}

@Composable
private fun FocusConfigCard(
    icon: ImageVector,
    title: String,
    subtitle: String,
    dimmed: Boolean = false,
    trailing: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(CharcoalSurface)
            .border(1.dp, SlateBorder, RoundedCornerShape(16.dp))
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(CircleShape)
                .background(ElectricBlue.copy(alpha = 0.14f)),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (dimmed) SlateMuted else ElectricBlue
            )
        }
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = if (dimmed) SlateMuted else CrispWhite
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = SlateMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Spacer(modifier = Modifier.width(8.dp))
        trailing()
    }
}

@Composable
private fun AllowedAppsConfigCard(
    allowedApps: Set<String>,
    strictAppLock: Boolean,
    isSessionRunning: Boolean,
    settingsLockActive: Boolean,
    accessibilityEnabled: Boolean,
    onOpenPicker: () -> Unit
) {
    val canEdit = strictAppLock && !isSessionRunning
    val subtitle = when {
        isSessionRunning -> "Locked during active session"
        !strictAppLock -> "Enable Strict App Lock to pick apps"
        settingsLockActive ->
            "${allowedApps.size}/${DeepFocusAllowlist.MAX_ALLOWED_APPS} selected • Block Lock: removals only"
        !accessibilityEnabled && allowedApps.isNotEmpty() ->
            "${allowedApps.size}/${DeepFocusAllowlist.MAX_ALLOWED_APPS} selected • Accessibility OFF"
        else ->
            "${allowedApps.size}/${DeepFocusAllowlist.MAX_ALLOWED_APPS} selected • Home launcher always allowed"
    }
    FocusConfigCard(
        icon = Icons.Rounded.Apps,
        title = "Allowed Apps",
        subtitle = subtitle,
        dimmed = !canEdit,
        trailing = {
            TextButton(
                onClick = onOpenPicker,
                enabled = canEdit,
                modifier = Modifier.height(34.dp)
            ) {
                Text(
                    text = if (allowedApps.isEmpty()) "Add" else "Edit",
                    style = MaterialTheme.typography.labelMedium,
                    color = if (canEdit) EmeraldAccent else SlateMuted
                )
            }
        }
    )
}

@Composable
private fun RunningFocusContent(
    running: FocusSessionState.Running,
    creditsPerMinute: Double,
    onGiveUpClick: () -> Unit
) {
    val progress = if (running.totalMillis > 0L) {
        (running.remainingMillis.toFloat() / running.totalMillis.toFloat()).coerceIn(0f, 1f)
    } else {
        0f
    }
    val pendingPayout = EconomyCalculator.calculateFocusPayout(running.durationMinutes, creditsPerMinute)

    if (running.motionWarningSecondsLeft != null) {
        Surface(
            color = CrimsonAlert.copy(alpha = 0.16f),
            shape = RoundedCornerShape(16.dp),
            border = androidx.compose.foundation.BorderStroke(1.dp, CrimsonAlert),
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 16.dp)
        ) {
            Row(
                modifier = Modifier.padding(14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Rounded.WarningAmber,
                    contentDescription = null,
                    tint = CrimsonAlert,
                    modifier = Modifier.size(28.dp)
                )
                Spacer(modifier = Modifier.width(12.dp))
                Column {
                    Text(
                        text = "Motion Detected! (${running.motionWarningSecondsLeft}s)",
                        style = MaterialTheme.typography.titleMedium,
                        color = CrimsonAlert
                    )
                    Text(
                        text = "Phone movement will forfeit pending credits.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = CrispWhite
                    )
                }
            }
        }
    }

    Box(
        modifier = Modifier.size(250.dp),
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val strokeWidth = 18.dp.toPx()
            drawArc(
                color = ElevatedSlate,
                startAngle = 0f,
                sweepAngle = 360f,
                useCenter = false,
                style = Stroke(width = strokeWidth, cap = StrokeCap.Round)
            )
            drawArc(
                brush = Brush.sweepGradient(
                    colors = listOf(EmeraldAccent, ElectricBlue, EmeraldAccent)
                ),
                startAngle = -90f,
                sweepAngle = 360f * progress,
                useCenter = false,
                style = Stroke(width = strokeWidth, cap = StrokeCap.Round)
            )
        }

        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                text = EconomyCalculator.formatCountdown(running.remainingMillis),
                style = TabularNumericStyle.copy(fontSize = 46.sp),
                color = CrispWhite
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = "Pending: +${EconomyCalculator.formatCredits(pendingPayout)}",
                style = MaterialTheme.typography.labelLarge,
                color = EmeraldAccent
            )
        }
    }

    Spacer(modifier = Modifier.height(22.dp))

    Row(
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (running.strictAppLock) {
            ShieldPill(icon = Icons.Rounded.Lock, text = "Strict App Lock")
        }
        if (running.motionDetection) {
            ShieldPill(icon = Icons.Rounded.Sensors, text = "Motion Guard")
        }
    }

    Spacer(modifier = Modifier.height(28.dp))

    OutlinedButton(
        onClick = onGiveUpClick,
        shape = CircleShape,
        border = androidx.compose.foundation.BorderStroke(1.dp, CrimsonAlert.copy(alpha = 0.6f)),
        modifier = Modifier
            .fillMaxWidth()
            .height(50.dp)
    ) {
        Text("Give Up & Forfeit", color = CrimsonAlert, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun ShieldPill(icon: ImageVector, text: String) {
    Surface(
        color = ElevatedSlate,
        shape = CircleShape,
        border = androidx.compose.foundation.BorderStroke(1.dp, SlateBorder)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = ElectricBlue,
                modifier = Modifier.size(16.dp)
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(text = text, style = MaterialTheme.typography.labelMedium, color = CrispWhite)
        }
    }
}

@Composable
private fun CompletedNoCouponContent(
    completed: FocusSessionState.CompletedNoCoupon,
    onDone: () -> Unit
) {
    Surface(
        color = CharcoalSurface,
        shape = RoundedCornerShape(22.dp),
        border = androidx.compose.foundation.BorderStroke(1.dp, EmeraldAccent.copy(alpha = 0.45f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Icon(
                imageVector = Icons.Rounded.Bolt,
                contentDescription = null,
                tint = EmeraldAccent,
                modifier = Modifier.size(48.dp)
            )
            Spacer(modifier = Modifier.height(12.dp))
            Text(
                text = "Focus Session Complete!",
                style = MaterialTheme.typography.headlineMedium,
                color = CrispWhite,
                textAlign = TextAlign.Center
            )
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = "+${EconomyCalculator.formatCredits(completed.baseCredits)} credited (${completed.durationMinutes}m)",
                style = TabularNumericStyle.copy(fontSize = 20.sp),
                color = EmeraldAccent,
                textAlign = TextAlign.Center
            )
            Spacer(modifier = Modifier.height(10.dp))
            Text(
                text = if (completed.dailyLimitReached) {
                    "Daily bonus limit reached (2/2)"
                } else {
                    "Sessions under 45 min earn flat base credits. Focus 45+ min to unlock bonus coupons."
                },
                style = MaterialTheme.typography.bodyMedium,
                color = if (completed.dailyLimitReached) AmberGold else SlateMuted,
                textAlign = TextAlign.Center
            )
            Spacer(modifier = Modifier.height(22.dp))
            Button(
                onClick = onDone,
                shape = CircleShape,
                colors = ButtonDefaults.buttonColors(
                    containerColor = EmeraldAccent,
                    contentColor = ObsidianBg
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(50.dp)
            ) {
                Text("Done — Back to Focus", fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
private fun ForfeitedFocusContent(
    reason: String,
    onRetry: () -> Unit
) {
    Surface(
        color = CharcoalSurface,
        shape = RoundedCornerShape(22.dp),
        border = androidx.compose.foundation.BorderStroke(1.dp, CrimsonAlert.copy(alpha = 0.5f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Icon(
                imageVector = Icons.Rounded.WarningAmber,
                contentDescription = null,
                tint = CrimsonAlert,
                modifier = Modifier.size(52.dp)
            )
            Spacer(modifier = Modifier.height(12.dp))
            Text(
                text = "Session Forfeited",
                style = MaterialTheme.typography.headlineMedium,
                color = CrimsonAlert
            )
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = reason,
                style = MaterialTheme.typography.bodyLarge,
                color = SlateMuted,
                textAlign = TextAlign.Center
            )
            Spacer(modifier = Modifier.height(20.dp))
            Button(
                onClick = onRetry,
                shape = CircleShape,
                colors = ButtonDefaults.buttonColors(
                    containerColor = ElectricBlue,
                    contentColor = CrispWhite
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(50.dp)
            ) {
                Text("Try Another Session", fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
private fun AllowedAppPickerDialog(
    installedApps: List<InstalledAppInfo>,
    allowedApps: Set<String>,
    blockedPackages: Set<String>,
    query: String,
    onQueryChange: (String) -> Unit,
    message: String?,
    onMessageChange: (String?) -> Unit,
    onPickApp: (String) -> Unit,
    onRemoveApp: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val labelByPackage = remember(installedApps) { installedApps.associateBy { it.packageName } }
    val filtered = remember(installedApps, allowedApps, query) {
        val trimmed = query.trim()
        installedApps
            .filter { it.packageName !in allowedApps }
            .filter {
                trimmed.isEmpty() ||
                    it.appName.contains(trimmed, ignoreCase = true) ||
                    it.packageName.contains(trimmed, ignoreCase = true)
            }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = CharcoalSurface,
        titleContentColor = CrispWhite,
        textContentColor = CrispWhite,
        title = { Text("Allowed Apps (${allowedApps.size}/${DeepFocusAllowlist.MAX_ALLOWED_APPS})") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (message != null) {
                    Text(text = message, style = MaterialTheme.typography.bodySmall, color = CrimsonAlert)
                }
                LazyColumn(modifier = Modifier.heightIn(max = 320.dp)) {
                    if (allowedApps.isNotEmpty()) {
                        item(key = "allowed_header", contentType = "header") {
                            Text(
                                text = "Allowed",
                                style = MaterialTheme.typography.labelMedium,
                                color = SlateMuted,
                                modifier = Modifier.padding(vertical = 4.dp)
                            )
                        }
                        items(
                            items = allowedApps.sorted(),
                            key = { "allowed_$it" },
                            contentType = { "app_row" }
                        ) { pkg ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 4.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                CachedAppIcon(
                                    packageName = pkg,
                                    contentDescription = null,
                                    size = 30.dp
                                )
                                Spacer(modifier = Modifier.width(10.dp))
                                Text(
                                    text = labelByPackage[pkg]?.appName ?: pkg,
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = CrispWhite,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                                TextButton(onClick = { onRemoveApp(pkg) }) {
                                    Text("Remove", color = CrimsonAlert)
                                }
                            }
                        }
                    }

                    item(key = "available_header", contentType = "header") {
                        Text(
                            text = "Add from installed apps",
                            style = MaterialTheme.typography.labelMedium,
                            color = SlateMuted,
                            modifier = Modifier.padding(top = 8.dp, bottom = 4.dp)
                        )
                    }
                    item(key = "available_search", contentType = "search") {
                        OutlinedTextField(
                            value = query,
                            onValueChange = onQueryChange,
                            placeholder = { Text("Search installed apps...", color = SlateMuted) },
                            leadingIcon = {
                                Icon(Icons.Rounded.Search, contentDescription = null, tint = SlateMuted)
                            },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    if (filtered.isEmpty()) {
                        item(key = "available_empty", contentType = "empty") {
                            Text(
                                text = "No available apps found.",
                                color = SlateMuted,
                                modifier = Modifier.padding(vertical = 12.dp)
                            )
                        }
                    } else {
                        items(
                            items = filtered,
                            key = { "available_${it.packageName}" },
                            contentType = { "app_row" }
                        ) { info ->
                            val inVault = info.packageName in blockedPackages
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickable {
                                        if (inVault) {
                                            onMessageChange("Already in your App Blocker list — remove it from Blocker first.")
                                        } else {
                                            onPickApp(info.packageName)
                                        }
                                    }
                                    .padding(horizontal = 6.dp, vertical = 7.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                CachedAppIcon(
                                    packageName = info.packageName,
                                    contentDescription = info.appName,
                                    size = 30.dp
                                )
                                Spacer(modifier = Modifier.width(10.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = info.appName,
                                        style = MaterialTheme.typography.bodyLarge,
                                        color = CrispWhite,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    if (inVault) {
                                        Text(
                                            text = "In App Blocker",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = CrimsonAlert
                                        )
                                    }
                                }
                                Icon(
                                    imageVector = if (inVault) Icons.Rounded.Close else Icons.Rounded.Add,
                                    contentDescription = null,
                                    tint = if (inVault) CrimsonAlert else EmeraldAccent
                                )
                            }
                        }
                    }
                }
                HorizontalDivider(thickness = 1.dp, color = SlateBorder)
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("Done", color = EmeraldAccent)
            }
        }
    )
}
