package com.focusvault.wallet.service

import android.service.notification.NotificationListenerService

/**
 * Targeted-mode notification listener. Intentionally empty: it exists solely so
 * MediaSessionManager.getActiveSessions() can be called for the blocked app's package.
 * Notification text, titles, and contents are never read, stored, or logged.
 */
class FocusMediaNotificationListener : NotificationListenerService()
