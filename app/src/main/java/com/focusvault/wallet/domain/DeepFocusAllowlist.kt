package com.focusvault.wallet.domain

import android.content.Context
import android.content.Intent
import android.view.inputmethod.InputMethodManager

/**
 * Deep Focus Study Allowlist: up to 5 non-launcher apps that may be used
 * without forfeiting an active Deep Focus session.
 */
object DeepFocusAllowlist {
    const val MAX_ALLOWED_APPS = 5
    private const val SYSTEM_UI_PACKAGE = "com.android.systemui"
    private const val PREFS_NAME = "focusvault_deep_focus_allowlist"
    private const val KEY_ALLOWED_APPS = "allowed_apps"
    private const val KEY_ENABLED = "allowlist_enabled"

    private val lock = Any()

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private fun readAllowed(context: Context): Set<String> {
        val stored = try {
            prefs(context).getStringSet(KEY_ALLOWED_APPS, emptySet()).orEmpty()
        } catch (_: Throwable) {
            emptySet()
        }
        val normalized = stored.asSequence()
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .distinct()
            .take(MAX_ALLOWED_APPS)
            .toSet()
        if (normalized != stored) {
            try {
                prefs(context).edit().putStringSet(KEY_ALLOWED_APPS, normalized).apply()
            } catch (_: Throwable) {
                // Ignore persistence errors.
            }
        }
        return normalized
    }

    fun getAllowedApps(context: Context): Set<String> = synchronized(lock) {
        readAllowed(context)
    }

    fun addAllowedApp(context: Context, packageName: String): Boolean = synchronized(lock) {
        val pkg = packageName.trim()
        if (pkg.isBlank()) return@synchronized false
        val current = readAllowed(context)
        if (pkg in current || current.size >= MAX_ALLOWED_APPS) return@synchronized false
        if (pkg == context.packageName || pkg in getLauncherPackages(context)) return@synchronized false
        val updated = current + pkg
        prefs(context).edit()
            .putStringSet(KEY_ALLOWED_APPS, updated)
            .putBoolean(KEY_ENABLED, true)
            .apply()
        true
    }

    fun removeAllowedApp(context: Context, packageName: String) {
        synchronized(lock) {
            val updated = readAllowed(context) - packageName.trim()
            prefs(context).edit().putStringSet(KEY_ALLOWED_APPS, updated).apply()
        }
    }

    fun clearAllowedApps(context: Context) {
        synchronized(lock) {
            prefs(context).edit().putStringSet(KEY_ALLOWED_APPS, emptySet()).apply()
        }
    }

    fun isAllowlistEnabled(context: Context): Boolean = synchronized(lock) {
        prefs(context).getBoolean(KEY_ENABLED, true) && readAllowed(context).isNotEmpty()
    }

    fun setAllowlistEnabled(context: Context, enabled: Boolean) {
        synchronized(lock) {
            prefs(context).edit().putBoolean(KEY_ENABLED, enabled).apply()
        }
    }

    fun getLauncherPackages(context: Context): Set<String> {
        return try {
            val homeIntent = Intent(Intent.ACTION_MAIN).apply {
                addCategory(Intent.CATEGORY_HOME)
            }
            context.packageManager.queryIntentActivities(homeIntent, 0)
                .mapNotNull { it.activityInfo?.packageName }
                .toSet()
        } catch (_: Throwable) {
            emptySet()
        }
    }

    fun getInputMethodPackages(context: Context): Set<String> {
        return try {
            val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            imm?.enabledInputMethodList?.mapNotNull { it.packageName }?.toSet() ?: emptySet()
        } catch (_: Throwable) {
            emptySet()
        }
    }

    /**
     * Returns true for FocusVault itself, allowlisted study apps, home launchers,
     * SystemUI (Recents / shade), and enabled keyboards.
     */
    fun isAllowedDuringDeepFocus(context: Context, packageName: String): Boolean {
        if (packageName.isBlank()) return false
        if (packageName == context.packageName || packageName == SYSTEM_UI_PACKAGE) return true
        if (packageName in getLauncherPackages(context)) return true
        if (packageName in getInputMethodPackages(context)) return true
        if (!isAllowlistEnabled(context)) return false
        return packageName in getAllowedApps(context)
    }
}
