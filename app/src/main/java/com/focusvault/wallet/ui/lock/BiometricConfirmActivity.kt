package com.focusvault.wallet.ui.lock

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Bundle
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
    private var paymentFinished = false

    private val cancelReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == ACTION_CANCEL_BIOMETRIC) finish()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val packageName = intent?.getStringExtra(EXTRA_PACKAGE_NAME).orEmpty()
        val minutes = intent?.getIntExtra(EXTRA_MINUTES, 15) ?: 15
        val totalCost = intent?.getDoubleExtra(EXTRA_TOTAL_COST, 0.0) ?: 0.0
        val appLabel = intent?.getStringExtra(EXTRA_APP_LABEL) ?: packageName
        val cardLast4 = intent?.getStringExtra(EXTRA_CARD_LAST4).orEmpty()
        val cardRateMultiplier = intent?.getDoubleExtra(EXTRA_CARD_MULTIPLIER, 1.0) ?: 1.0
        if (packageName.isBlank()) {
            finish()
            return
        }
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
            showFallbackDialog(appLabel, minutes, totalCost, packageName, cardLast4, cardRateMultiplier)
            return
        }

        val executor = ContextCompat.getMainExecutor(this)
        val prompt = BiometricPrompt(
            this,
            executor,
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    completePurchase(packageName, minutes, cardLast4, cardRateMultiplier)
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    finish()
                }

                override fun onAuthenticationFailed() {
                    // Prompt stays open for retry.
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
        try {
            prompt.authenticate(promptInfo)
        } catch (_: Throwable) {
            showFallbackDialog(appLabel, minutes, totalCost, packageName, cardLast4, cardRateMultiplier)
        }
    }

    private fun showFallbackDialog(
        appLabel: String,
        minutes: Int,
        totalCost: Double,
        packageName: String,
        cardLast4: String,
        cardRateMultiplier: Double
    ) {
        android.app.AlertDialog.Builder(this)
            .setTitle("Confirm Screen Time Purchase")
            .setMessage("Pay ${EconomyCalculator.formatCredits(totalCost)} for $minutes min of $appLabel")
            .setPositiveButton("Confirm Pay") { _, _ ->
                completePurchase(packageName, minutes, cardLast4, cardRateMultiplier)
            }
            .setNegativeButton("Cancel") { _, _ -> finish() }
            .setOnCancelListener { finish() }
            .show()
    }

    private fun completePurchase(
        packageName: String,
        minutes: Int,
        cardLast4: String,
        cardRateMultiplier: Double
    ) {
        if (paymentFinished) return
        paymentFinished = true
        val app = application as FocusVaultApp
        scope.launch {
            val result = app.walletRepository.unlockApp(
                packageName = packageName,
                minutes = minutes,
                cardLast4 = cardLast4,
                cardRateMultiplier = cardRateMultiplier
            )
            if (result.isSuccess) {
                app.feedbackManager.playPaymentApprovedFeedback()
                val broadcast = Intent(ACTION_PAYMENT_SUCCEEDED)
                    .setPackage(packageName)
                    .putExtra(EXTRA_PACKAGE_NAME, packageName)
                try { sendBroadcast(broadcast) } catch (_: Throwable) { }
            } else {
                val broadcast = Intent(ACTION_PAYMENT_FAILED)
                    .setPackage(packageName)
                    .putExtra(EXTRA_PACKAGE_NAME, packageName)
                try { sendBroadcast(broadcast) } catch (_: Throwable) { }
            }
            scope.launch(Dispatchers.Main) { finish() }
        }
    }

    override fun onDestroy() {
        try { unregisterReceiver(cancelReceiver) } catch (_: Throwable) { }
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        const val EXTRA_PACKAGE_NAME = "extra_biometric_package"
        const val EXTRA_MINUTES = "extra_biometric_minutes"
        const val EXTRA_TOTAL_COST = "extra_biometric_total_cost"
        const val EXTRA_APP_LABEL = "extra_biometric_app_label"
        const val EXTRA_CARD_LAST4 = "extra_biometric_card_last4"
        const val EXTRA_CARD_MULTIPLIER = "extra_biometric_card_multiplier"

        const val ACTION_PAYMENT_SUCCEEDED = "com.focusvault.wallet.action.OVERLAY_PAYMENT_SUCCEEDED"
        const val ACTION_PAYMENT_FAILED = "com.focusvault.wallet.action.OVERLAY_PAYMENT_FAILED"
        const val ACTION_CANCEL_BIOMETRIC = "com.focusvault.wallet.action.CANCEL_BIOMETRIC"
    }
}
