package com.focusvault.wallet.domain

import android.content.Context

/**
 * Optional guard that blocks Android Settings / installer pages managing
 * FocusVault's own permissions, Device Admin, Force Stop, Clear Data, or Uninstall
 * while a Block Lock or strict Deep Focus session is active.
 *
 * Defaults to OFF so normal system settings are never affected unless opted in.
 */
object TamperProtection {
    private const val PREFS_NAME = "focusvault_tamper_protection"
    private const val KEY_ENABLED = "enabled"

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
}
