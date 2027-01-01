package com.focusvault.wallet.domain

import android.content.Context
import android.os.SystemClock

/**
 * Optional guard that blocks Android Settings / installer pages managing
 * FocusVault's own permissions, Device Admin, Force Stop, Clear Data, or Uninstall.
 *
 * Defaults to OFF so normal system settings are never affected unless opted in.
 */
object TamperProtection {
    private const val PREFS_NAME = "focusvault_tamper_protection"
    private const val KEY_ENABLED = "enabled"

    /** Short-lived window granted only from FocusVault's Troubleshooting Guide. */
    @Volatile
    private var appInfoSetupUntilElapsedMs: Long = 0L

    fun isEnabled(context: Context): Boolean {
        return try {
            context.applicationContext
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getBoolean(KEY_ENABLED, false)
        } catch (_: Throwable) {
            false
        }
    }

    fun setEnabled(context: Context, enabled: Boolean) {
        try {
            context.applicationContext
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_ENABLED, enabled)
                .apply()
        } catch (_: Throwable) {
            // Ignore storage errors.
        }
    }

    fun allowAppInfoForSetup(durationMs: Long = 60_000L) {
        appInfoSetupUntilElapsedMs = SystemClock.elapsedRealtime() + durationMs.coerceAtLeast(0L)
    }

    fun isAppInfoSetupAllowed(): Boolean {
        val until = appInfoSetupUntilElapsedMs
        return until > 0L && until > SystemClock.elapsedRealtime()
    }
}
