package com.focusvault.wallet.ui.lock

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Bundle
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Payment
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.focusvault.wallet.FocusVaultApp
import com.focusvault.wallet.MainActivity
import com.focusvault.wallet.data.local.entity.BlockedAppEntity
import com.focusvault.wallet.data.local.entity.WalletEntity
import com.focusvault.wallet.domain.EconomyCalculator
import com.focusvault.wallet.domain.PermissionChecker
import com.focusvault.wallet.service.FallbackAudioController
import com.focusvault.wallet.service.MediaStopper
import com.focusvault.wallet.ui.components.AppIconBadge
import com.focusvault.wallet.ui.components.GooglePayCheckoutSheet
import com.focusvault.wallet.ui.theme.CharcoalSurface
import com.focusvault.wallet.ui.theme.CrispWhite
import com.focusvault.wallet.ui.theme.CrimsonAlert
import com.focusvault.wallet.ui.theme.ElectricBlue
import com.focusvault.wallet.ui.theme.ElevatedSlate
import com.focusvault.wallet.ui.theme.EmeraldAccent
import com.focusvault.wallet.ui.theme.FocusVaultTheme
import com.focusvault.wallet.ui.theme.ObsidianBg
import com.focusvault.wallet.ui.theme.SlateBorder
import com.focusvault.wallet.ui.theme.SlateMuted
import com.focusvault.wallet.ui.theme.TabularNumericStyle
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

class LockActivity : FragmentActivity() {

    private val targetPackageState = mutableStateOf("")
    private val openCheckoutState = mutableStateOf(false)
    private var fallbackAudioController: FallbackAudioController? = null

    private val serviceCommands = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                ACTION_FINISH_PAYWALL -> {
                    val target = intent.getStringExtra(EXTRA_PACKAGE_NAME)
                    if (target.isNullOrBlank() || target == targetPackageState.value) {
                        finish()
                    }
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        )
        targetPackageState.value = intent?.getStringExtra(EXTRA_PACKAGE_NAME).orEmpty()
        openCheckoutState.value = intent?.getBooleanExtra(EXTRA_OPEN_CHECKOUT_IMMEDIATELY, false) == true

        setContent {
            FocusVaultTheme {
                LockScreenContent(
                    packageName = targetPackageState.value,
                    openCheckoutImmediately = openCheckoutState.value,
                    onGoHome = { goToDeviceHome() },
                    onStartFocus = { openFocusTab() },
                    onCheckoutClosed = { notifyCheckoutClosed() },
                    onUnlocked = {
                        notifyCheckoutClosed()
                        finish()
                    }
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(
                serviceCommands,
                IntentFilter(ACTION_FINISH_PAYWALL),
                Context.RECEIVER_NOT_EXPORTED
            )
        } else {
            @Suppress("DEPRECATION")
            registerReceiver(serviceCommands, IntentFilter(ACTION_FINISH_PAYWALL))
        }
        val targetedHandled = intent?.getBooleanExtra(EXTRA_TARGETED_MEDIA_HANDLED, false) == true
        val shouldFallback = !PermissionChecker.hasNotificationAccess(this) ||
            (!targetedHandled && MediaStopper.shouldFallbackWhenNoSession(this))
        if (shouldFallback) {
            releaseFallbackAudio()
            FallbackAudioController(this).also {
                fallbackAudioController = it
                it.requestAndPauseAll()
            }
        }
    }

    override fun onPause() {
        try { unregisterReceiver(serviceCommands) } catch (_: Throwable) { }
        super.onPause()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val pkg = intent.getStringExtra(EXTRA_PACKAGE_NAME).orEmpty()
        if (pkg.isNotBlank()) {
            targetPackageState.value = pkg
            // Immediately pause any resumed playback if the blocked app pushed a new activity.
            MediaStopper.guardBlockedPackage(this, pkg)
            MediaStopper.stopTargetedMedia(this, pkg)
        }
        if (intent.getBooleanExtra(EXTRA_OPEN_CHECKOUT_IMMEDIATELY, false)) {
            openCheckoutState.value = true
        }
    }

    private fun goToDeviceHome() {
        val pkg = targetPackageState.value
        val exitNotice = Intent(ACTION_PAYWALL_EXIT_HOME)
            .setPackage(packageName)
            .putExtra(EXTRA_PACKAGE_NAME, pkg)
        try { sendBroadcast(exitNotice) } catch (_: Throwable) { }
        val homeIntent = Intent(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_HOME)
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED
        }
        startActivity(homeIntent)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            overrideActivityTransition(Activity.OVERRIDE_TRANSITION_CLOSE, 0, 0)
        } else {
            @Suppress("DEPRECATION")
            overridePendingTransition(0, 0)
        }
        try {
            finishAndRemoveTask()
        } catch (_: Throwable) {
            finish()
        }
    }

    private fun openFocusTab() {
        val focusIntent = Intent(this, MainActivity::class.java).apply {
            putExtra(MainActivity.EXTRA_START_TAB, MainActivity.TAB_FOCUS)
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        startActivity(focusIntent)
        finish()
    }

    override fun onStop() {
        releaseFallbackAudio()
        super.onStop()
    }

    override fun onDestroy() {
        notifyCheckoutClosed()
        releaseFallbackAudio()
        super.onDestroy()
    }

    private fun notifyCheckoutClosed() {
        val broadcast = Intent(ACTION_CHECKOUT_CLOSED).setPackage(packageName)
        try { sendBroadcast(broadcast) } catch (_: Throwable) { }
    }

    private fun releaseFallbackAudio() {
        fallbackAudioController?.release()
        fallbackAudioController = null
    }

    companion object {
        const val EXTRA_PACKAGE_NAME = "extra_locked_package_name"
        const val EXTRA_TARGETED_MEDIA_HANDLED = "extra_targeted_media_handled"
        const val EXTRA_OPEN_CHECKOUT_IMMEDIATELY = "extra_open_checkout_immediately"

        const val ACTION_FINISH_PAYWALL = "com.focusvault.wallet.action.FINISH_PAYWALL"
        const val ACTION_CHECKOUT_CLOSED = "com.focusvault.wallet.action.CHECKOUT_CLOSED"
        const val ACTION_PAYWALL_EXIT_HOME = "com.focusvault.wallet.action.PAYWALL_EXIT_HOME"
    }
}

@Composable
private fun LockScreenContent(
    packageName: String,
    openCheckoutImmediately: Boolean,
    onGoHome: () -> Unit,
    onStartFocus: () -> Unit,
    onCheckoutClosed: () -> Unit,
    onUnlocked: () -> Unit
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val app = context.applicationContext as FocusVaultApp
    val scope = rememberCoroutineScope()

    val wallet by produceState<WalletEntity?>(initialValue = null) {
        value = app.walletRepository.walletFlow.first()
    }
    val cards by app.walletRepository.cardsFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    val blockedAppFromDb by app.walletRepository.observeBlockedApp(packageName)
        .collectAsStateWithLifecycle(initialValue = null)

    val fallbackLabel by produceState<String?>(initialValue = null, key1 = packageName) {
        if (packageName.isNotBlank()) {
            value = app.installedAppsRepository.getAppLabel(packageName)
        }
    }

    var showCheckoutSheet by remember { mutableStateOf(openCheckoutImmediately) }
    LaunchedEffect(openCheckoutImmediately) {
        if (openCheckoutImmediately) showCheckoutSheet = true
    }

    BackHandler(enabled = true) {
        if (showCheckoutSheet) {
            showCheckoutSheet = false
            onCheckoutClosed()
        } else {
            onGoHome()
        }
    }

    if (wallet == null || (blockedAppFromDb == null && fallbackLabel == null)) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(color = EmeraldAccent)
        }
        return
    }

    val loadedWallet = wallet!!
    val effectiveTarget = blockedAppFromDb ?: BlockedAppEntity(
        packageName = packageName,
        appName = fallbackLabel ?: packageName,
        costPerMinute = loadedWallet.creditsPerUnlockMinute
    )

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    colors = listOf(ObsidianBg, Color(0xFF101727), ObsidianBg)
                )
            )
            .systemBarsPadding()
            .padding(horizontal = 24.dp, vertical = 28.dp)
    ) {
        Column(
            modifier = Modifier.fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            // Top Balance Pill
            Surface(
                color = ElevatedSlate,
                shape = CircleShape,
                border = androidx.compose.foundation.BorderStroke(1.dp, SlateBorder)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "WALLET BALANCE",
                        style = MaterialTheme.typography.labelMedium,
                        color = SlateMuted
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Text(
                        text = EconomyCalculator.formatCredits(loadedWallet.availableCredits),
                        style = TabularNumericStyle.copy(fontSize = 15.sp),
                        color = EmeraldAccent
                    )
                }
            }

            // Center Locked App Card
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier
                    .fillMaxWidth()
                    .background(CharcoalSurface, RoundedCornerShape(26.dp))
                    .border(1.dp, SlateBorder, RoundedCornerShape(26.dp))
                    .padding(horizontal = 24.dp, vertical = 32.dp)
            ) {
                AppIconBadge(
                    packageName = effectiveTarget.packageName,
                    appName = effectiveTarget.appName,
                    size = 76.dp
                )
                Spacer(modifier = Modifier.height(18.dp))

                Surface(
                    color = CrimsonAlert.copy(alpha = 0.16f),
                    shape = CircleShape,
                    border = androidx.compose.foundation.BorderStroke(1.dp, CrimsonAlert.copy(alpha = 0.5f))
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Lock,
                            contentDescription = null,
                            tint = CrimsonAlert,
                            modifier = Modifier.size(15.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "APP LOCKED",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.ExtraBold,
                            color = CrimsonAlert
                        )
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))
                Text(
                    text = effectiveTarget.appName,
                    style = MaterialTheme.typography.headlineMedium,
                    color = CrispWhite,
                    textAlign = TextAlign.Center
                )
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "Access rate: ${EconomyCalculator.formatCredits(effectiveTarget.costPerMinute)} / min",
                    style = MaterialTheme.typography.bodyLarge,
                    color = SlateMuted,
                    textAlign = TextAlign.Center
                )
            }

            // Bottom Actions
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Button(
                    onClick = { showCheckoutSheet = true },
                    shape = CircleShape,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = CrispWhite,
                        contentColor = ObsidianBg
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(56.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Payment,
                        contentDescription = null,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Pay to Unlock",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                }

                OutlinedButton(
                    onClick = onStartFocus,
                    shape = CircleShape,
                    border = androidx.compose.foundation.BorderStroke(1.dp, EmeraldAccent.copy(alpha = 0.65f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(54.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Bolt,
                        contentDescription = null,
                        tint = EmeraldAccent,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Start Focus Session",
                        style = MaterialTheme.typography.titleMedium,
                        color = EmeraldAccent,
                        fontWeight = FontWeight.SemiBold
                    )
                }

                Text(
                    text = "Press Back to return to Home",
                    style = MaterialTheme.typography.bodyMedium,
                    color = SlateMuted,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp)
                )
            }
        }
    }

    if (showCheckoutSheet) {
        GooglePayCheckoutSheet(
            targetApp = effectiveTarget,
            availableCredits = loadedWallet.availableCredits,
            cards = cards,
            onSelectCard = { cardId ->
                scope.launch {
                    app.walletRepository.selectCard(cardId)
                }
            },
            onDismiss = {
                showCheckoutSheet = false
                onCheckoutClosed()
            },
            onUnlocked = {
                showCheckoutSheet = false
                onUnlocked()
            }
        )
    }
}
