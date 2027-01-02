package com.focusvault.wallet.ui.lock

import android.app.AlertDialog
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Bundle
import androidx.activity.OnBackPressedCallback
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import com.focusvault.wallet.FocusVaultApp
import com.focusvault.wallet.domain.EconomyCalculator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Lightweight translucent activity used ONLY to host BiometricPrompt while the
 * floating-window checkout overlay remains visible underneath. Performs the real
 * WalletRepository.unlockApp transaction on verified success and broadcasts the
 * result back to AppBlockerAccessibilityService.
 */
class BiometricConfirmActivity : FragmentActivity() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var targetPackage: String = ""
    private var paymentFinished = false
    private var purchaseInFlight = false
    private var resultBroadcastSent = false
    private var hasStartedAuth = false
    private var pendingAuthLaunch: (() -> Unit)? = null
    private var activePrompt: BiometricPrompt? = null
    private var activeDialog: AlertDialog? = null

    private val cancelReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == ACTION_CANCEL_BIOMETRIC) {
                try { activePrompt?.cancelAuthentication() } catch (_: Throwable) { }
                try { activeDialog?.dismiss() } catch (_: Throwable) { }
                sendResultOnce(ACTION_PAYMENT_CANCELLED)
                finish()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pkg = intent?.getStringExtra(EXTRA_PACKAGE_NAME).orEmpty()
        val minutes = intent?.getIntExtra(EXTRA_MINUTES, 15) ?: 15
        val totalCost = intent?.getDoubleExtra(EXTRA_TOTAL_COST, 0.0) ?: 0.0
        val appLabel = intent?.getStringExtra(EXTRA_APP_LABEL) ?: pkg
        val cardLast4 = intent?.getStringExtra(EXTRA_CARD_LAST4).orEmpty()
        val cardRateMultiplier = intent?.getDoubleExtra(EXTRA_CARD_MULTIPLIER, 1.0) ?: 1.0
        if (pkg.isBlank()) {
            sendResultOnce(ACTION_PAYMENT_CANCELLED)
            finish()
            return
        }
        targetPackage = pkg

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (purchaseInFlight) return
                try { activePrompt?.cancelAuthentication() } catch (_: Throwable) { }
                try { activeDialog?.dismiss() } catch (_: Throwable) { }
                sendResultOnce(ACTION_PAYMENT_CANCELLED)
                finish()
            }
        })

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(cancelReceiver, IntentFilter(ACTION_CANCEL_BIOMETRIC), Context.RECEIVER_NOT_EXPORTED)
            } else {
                @Suppress("DEPRECATION")
                registerReceiver(cancelReceiver, IntentFilter(ACTION_CANCEL_BIOMETRIC))
            }
        } catch (_: Throwable) {
            // Ignore duplicate registration.
        }

        // Wait until the translucent activity window actually has focus so OxygenOS
        // does not silently auto-cancel BiometricPrompt before rendering it.
        pendingAuthLaunch = {
            if (!isFinishing && !isDestroyed && !paymentFinished) {
                launchAuthOrFallback(
                    targetPkg = pkg,
                    appLabel = appLabel,
                    minutes = minutes,
                    totalCost = totalCost,
                    cardLast4 = cardLast4,
                    cardRateMultiplier = cardRateMultiplier
                )
            }
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && !hasStartedAuth && pendingAuthLaunch != null && !isFinishing && !isDestroyed) {
            hasStartedAuth = true
            val launch = pendingAuthLaunch
            pendingAuthLaunch = null
            window?.decorView?.post { launch?.invoke() }
        }
    }

    private fun launchAuthOrFallback(
        targetPkg: String,
        appLabel: String,
        minutes: Int,
        totalCost: Double,
        cardLast4: String,
        cardRateMultiplier: Double
    ) {
        val authenticators = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            BiometricManager.Authenticators.BIOMETRIC_STRONG or
                BiometricManager.Authenticators.DEVICE_CREDENTIAL
        } else {
            BiometricManager.Authenticators.BIOMETRIC_WEAK or
                BiometricManager.Authenticators.DEVICE_CREDENTIAL
        }
        val canAuth = BiometricManager.from(this).canAuthenticate(authenticators)
        if (canAuth != BiometricManager.BIOMETRIC_SUCCESS) {
            // No usable biometric / device credential: allow explicit confirmation
            // via AlertDialog while the overlay stays visible.
            showFallbackDialog(appLabel, minutes, totalCost, targetPkg, cardLast4, cardRateMultiplier)
            return
        }

        val executor = ContextCompat.getMainExecutor(this)
        val prompt = BiometricPrompt(
            this,
            executor,
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    activePrompt = null
                    completePurchase(targetPkg, minutes, cardLast4, cardRateMultiplier)
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    activePrompt = null
                    if (purchaseInFlight || paymentFinished) return
                    val isUserCancel = errorCode == BiometricPrompt.ERROR_USER_CANCELED ||
                        errorCode == BiometricPrompt.ERROR_NEGATIVE_BUTTON ||
                        errorCode == BiometricPrompt.ERROR_CANCELED
                    if (isUserCancel) {
                        sendResultOnce(ACTION_PAYMENT_CANCELLED)
                    } else {
                        sendResultOnce(
                            ACTION_PAYMENT_FAILED,
                            errorMessage = errString.toString().ifBlank { "Authentication cancelled." }
                        )
                    }
                    finish()
                }

                override fun onAuthenticationFailed() {
                    // Prompt stays open for retry until user succeeds or cancels (which triggers onAuthenticationError).
                }
            }
        )
        val promptInfo = BiometricPrompt.PromptInfo.Builder()
            .setTitle("Confirm Screen Time Purchase")
            .setSubtitle(
                "Pay ${EconomyCalculator.formatCredits(totalCost)} for $minutes min of $appLabel"
            )
            .setAllowedAuthenticators(authenticators)
            .build()
        activePrompt = prompt
        try {
            prompt.authenticate(promptInfo)
        } catch (_: Throwable) {
            activePrompt = null
            showFallbackDialog(appLabel, minutes, totalCost, targetPkg, cardLast4, cardRateMultiplier)
        }
    }

    private fun showFallbackDialog(
        appLabel: String,
        minutes: Int,
        totalCost: Double,
        targetPkg: String,
        cardLast4: String,
        cardRateMultiplier: Double
    ) {
        if (isFinishing || isDestroyed) {
            sendResultOnce(ACTION_PAYMENT_CANCELLED)
            return
        }
        activeDialog?.dismiss()
        activeDialog = AlertDialog.Builder(this)
            .setTitle("Confirm Screen Time Purchase")
            .setMessage("Pay ${EconomyCalculator.formatCredits(totalCost)} for $minutes min of $appLabel")
            .setPositiveButton("Confirm Pay") { _, _ ->
                activeDialog = null
                completePurchase(targetPkg, minutes, cardLast4, cardRateMultiplier)
            }
            .setNegativeButton("Cancel") { _, _ ->
                activeDialog = null
                sendResultOnce(ACTION_PAYMENT_CANCELLED)
                finish()
            }
            .setOnCancelListener {
                activeDialog = null
                if (!purchaseInFlight && !paymentFinished) {
                    sendResultOnce(ACTION_PAYMENT_CANCELLED)
                    finish()
                }
            }
            .show()
    }

    private fun completePurchase(
        targetPkg: String,
        minutes: Int,
        cardLast4: String,
        cardRateMultiplier: Double
    ) {
        if (paymentFinished || purchaseInFlight) return
        paymentFinished = true
        purchaseInFlight = true
        val app = application as FocusVaultApp
        scope.launch {
            val result = try {
                app.walletRepository.unlockApp(
                    packageName = targetPkg,
                    minutes = minutes,
                    cardLast4 = cardLast4,
                    cardRateMultiplier = cardRateMultiplier
                )
            } catch (t: Throwable) {
                Result.failure(t)
            }
            val unlockedUntil = result.getOrNull()
            if (unlockedUntil != null) {
                app.feedbackManager.playPaymentApprovedFeedback()
                sendResultOnce(ACTION_PAYMENT_SUCCEEDED, unlockedUntil = unlockedUntil)
            } else {
                val message = result.exceptionOrNull()?.message ?: "Payment failed. App remains blocked."
                sendResultOnce(ACTION_PAYMENT_FAILED, errorMessage = message)
            }
            purchaseInFlight = false
            runOnUiThread {
                if (!isFinishing && !isDestroyed) finish()
            }
        }
    }

    private fun sendResultOnce(
        action: String,
        unlockedUntil: Long = 0L,
        errorMessage: String? = null
    ) {
        if (resultBroadcastSent) return
        resultBroadcastSent = true
        // Use applicationContext.packageName (NEVER the blocked app's package name).
        val broadcast = Intent(action)
            .setPackage(applicationContext.packageName)
            .apply {
                if (targetPackage.isNotBlank()) putExtra(EXTRA_PACKAGE_NAME, targetPackage)
                if (unlockedUntil > 0L) putExtra(EXTRA_UNLOCKED_UNTIL, unlockedUntil)
                if (!errorMessage.isNullOrBlank()) putExtra(EXTRA_ERROR_MESSAGE, errorMessage)
            }
        try { sendBroadcast(broadcast) } catch (_: Throwable) { }
    }

    override fun onDestroy() {
        pendingAuthLaunch = null
        try { activeDialog?.dismiss() } catch (_: Throwable) { }
        activeDialog = null
        try { activePrompt?.cancelAuthentication() } catch (_: Throwable) { }
        activePrompt = null
        try { unregisterReceiver(cancelReceiver) } catch (_: Throwable) { }
        if (!resultBroadcastSent && !purchaseInFlight) {
            sendResultOnce(ACTION_PAYMENT_CANCELLED)
        }
        if (!purchaseInFlight) {
            scope.cancel()
        }
        super.onDestroy()
    }

    companion object {
        const val EXTRA_PACKAGE_NAME = "extra_biometric_package"
        const val EXTRA_MINUTES = "extra_biometric_minutes"
        const val EXTRA_TOTAL_COST = "extra_biometric_total_cost"
        const val EXTRA_APP_LABEL = "extra_biometric_app_label"
        const val EXTRA_CARD_LAST4 = "extra_biometric_card_last4"
        const val EXTRA_CARD_MULTIPLIER = "extra_biometric_card_multiplier"
        const val EXTRA_UNLOCKED_UNTIL = "extra_biometric_unlocked_until"
        const val EXTRA_ERROR_MESSAGE = "extra_biometric_error_message"

        const val ACTION_PAYMENT_SUCCEEDED = "com.focusvault.wallet.action.OVERLAY_PAYMENT_SUCCEEDED"
        const val ACTION_PAYMENT_FAILED = "com.focusvault.wallet.action.OVERLAY_PAYMENT_FAILED"
        const val ACTION_PAYMENT_CANCELLED = "com.focusvault.wallet.action.OVERLAY_PAYMENT_CANCELLED"
        const val ACTION_CANCEL_BIOMETRIC = "com.focusvault.wallet.action.CANCEL_BIOMETRIC"
    }
}
