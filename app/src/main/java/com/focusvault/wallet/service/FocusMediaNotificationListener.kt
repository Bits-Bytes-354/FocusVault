package com.focusvault.wallet.service

import android.content.ComponentName
import android.content.Context
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.service.notification.NotificationListenerService

/**
 * Targeted-mode notification listener. Intentionally never reads, stores, or logs
 * notification text, titles, or contents. It exists solely to unlock
 * MediaSessionManager active sessions and watch playback resumption of guarded apps.
 */
class FocusMediaNotificationListener : NotificationListenerService() {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val controllerCallbacks = mutableMapOf<MediaController, MediaController.Callback>()
    private val lastPauseAttempt = mutableMapOf<String, Long>()
    private var sessionsChangedListener: MediaSessionManager.OnActiveSessionsChangedListener? = null

    private val guardListener = MediaStopper.OnGuardChangedListener {
        refreshCallbacks()
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        try {
            val manager = getSystemService(Context.MEDIA_SESSION_SERVICE) as? MediaSessionManager
                ?: return
            val listener = ComponentName(this, FocusMediaNotificationListener::class.java)
            val sessionsListener = MediaSessionManager.OnActiveSessionsChangedListener {
                refreshCallbacks()
            }
            sessionsChangedListener = sessionsListener
            manager.addOnActiveSessionsChangedListener(sessionsListener, listener, mainHandler)
            MediaStopper.setGuardChangeListener(guardListener)
            refreshCallbacks()
        } catch (_: SecurityException) {
            // Notification Access was revoked.
        } catch (_: Throwable) {
            // Never crash on media session service errors.
        }
    }

    override fun onListenerDisconnected() {
        cleanup()
        super.onListenerDisconnected()
    }

    override fun onDestroy() {
        cleanup()
        super.onDestroy()
    }

    private fun cleanup() {
        MediaStopper.setGuardChangeListener(null)
        try {
            val manager = getSystemService(Context.MEDIA_SESSION_SERVICE) as? MediaSessionManager
            sessionsChangedListener?.let { manager?.removeOnActiveSessionsChangedListener(it) }
        } catch (_: Throwable) {
            // Ignore unregister errors.
        }
        sessionsChangedListener = null
        synchronized(controllerCallbacks) {
            controllerCallbacks.forEach { (controller, callback) ->
                try {
                    controller.unregisterCallback(callback)
                } catch (_: Throwable) {
                    // Ignore unregister errors.
                }
            }
            controllerCallbacks.clear()
        }
        synchronized(lastPauseAttempt) {
            lastPauseAttempt.clear()
        }
        mainHandler.removeCallbacksAndMessages(null)
    }

    private fun refreshCallbacks() {
        try {
            val manager = getSystemService(Context.MEDIA_SESSION_SERVICE) as? MediaSessionManager
                ?: return
            val listener = ComponentName(this, FocusMediaNotificationListener::class.java)
            val active = manager.getActiveSessions(listener)
            val guarded = MediaStopper.getGuardedPackages(this)
            val desired = active.filter { it.packageName in guarded }.toSet()

            synchronized(controllerCallbacks) {
                val stale = controllerCallbacks.keys - desired
                stale.forEach { controller ->
                    val callback = controllerCallbacks.remove(controller)
                    try {
                        callback?.let { controller.unregisterCallback(it) }
                    } catch (_: Throwable) {
                        // Ignore unregister errors.
                    }
                }
                desired.forEach { controller ->
                    if (controller !in controllerCallbacks) {
                        val callback = GuardedControllerCallback(controller)
                        try {
                            controller.registerCallback(callback, mainHandler)
                            controllerCallbacks[controller] = callback
                            mainHandler.post { checkInitialPlayback(controller) }
                        } catch (_: Throwable) {
                            // Ignore register errors.
                        }
                    }
                }
            }
        } catch (_: SecurityException) {
            // Notification Access was revoked.
        } catch (_: Throwable) {
            // Never crash on media session enumeration errors.
        }
    }

    private fun checkInitialPlayback(controller: MediaController) {
        val state = try { controller.playbackState?.state } catch (_: Throwable) { null } ?: return
        if (state == PlaybackState.STATE_PLAYING || state == PlaybackState.STATE_BUFFERING) {
            pauseIfGuarded(controller)
        }
    }

    private inner class GuardedControllerCallback(
        private val controller: MediaController
    ) : MediaController.Callback() {
        override fun onPlaybackStateChanged(state: PlaybackState?) {
            val playbackState = state?.state ?: return
            if (playbackState == PlaybackState.STATE_PLAYING ||
                playbackState == PlaybackState.STATE_BUFFERING
            ) {
                pauseIfGuarded(controller)
            }
        }
    }

    private fun pauseIfGuarded(controller: MediaController) {
        val pkg = try { controller.packageName } catch (_: Throwable) { null } ?: return
        if (!MediaStopper.isPackageGuarded(this, pkg)) return

        val now = SystemClock.elapsedRealtime()
        synchronized(lastPauseAttempt) {
            val last = lastPauseAttempt[pkg] ?: 0L
            if (now - last < 250L) return
            lastPauseAttempt[pkg] = now
        }

        try {
            controller.transportControls?.pause()
            mainHandler.postDelayed({
                try {
                    val state = controller.playbackState?.state
                    if (MediaStopper.isPackageGuarded(this@FocusMediaNotificationListener, pkg) &&
                        (state == PlaybackState.STATE_PLAYING || state == PlaybackState.STATE_BUFFERING)
                    ) {
                        controller.transportControls?.stop()
                    }
                } catch (_: Throwable) {
                    // Session may have disappeared.
                }
            }, 300L)
        } catch (_: Throwable) {
            // Session control failure should never crash the listener.
        }
    }
}
