package com.focusvault.wallet.service

import android.content.ComponentName
import android.content.Context
import android.content.SharedPreferences
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import com.focusvault.wallet.domain.PermissionChecker

object MediaStopper {
    private const val PREFS_NAME = "focusvault_media_prefs"
    private const val KEY_FALLBACK_WHEN_NO_SESSION = "fallback_when_no_session"
    private const val KEY_GUARDED_PACKAGES = "guarded_packages"

    fun interface OnGuardChangedListener {
        fun onGuardChanged(guardedPackages: Set<String>)
    }

    private val guardLock = Any()
    private val mainHandler = Handler(Looper.getMainLooper())
    @Volatile
    private var guardedSnapshot: Set<String> = emptySet()
    private var guardChangeListener: OnGuardChangedListener? = null

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun setGuardChangeListener(listener: OnGuardChangedListener?) {
        synchronized(guardLock) {
            guardChangeListener = listener
        }
    }

    private fun currentGuarded(context: Context): Set<String> {
        synchronized(guardLock) {
            if (guardedSnapshot.isEmpty()) {
                val stored = try {
                    prefs(context).getStringSet(KEY_GUARDED_PACKAGES, emptySet()) ?: emptySet()
                } catch (_: Throwable) {
                    emptySet()
                }
                guardedSnapshot = stored.toSet()
            }
            return guardedSnapshot
        }
    }

    private fun updateGuarded(context: Context, transform: (Set<String>) -> Set<String>) {
        val updated = synchronized(guardLock) {
            val base = if (guardedSnapshot.isEmpty()) {
                val stored = try {
                    prefs(context).getStringSet(KEY_GUARDED_PACKAGES, emptySet()) ?: emptySet()
                } catch (_: Throwable) {
                    emptySet()
                }
                stored.toSet()
            } else {
                guardedSnapshot
            }
            val next = transform(base)
            guardedSnapshot = next
            try {
                prefs(context).edit().putStringSet(KEY_GUARDED_PACKAGES, next).apply()
            } catch (_: Throwable) {
                // Preference failure should not break in-memory guarding.
            }
            next
        }
        val listener = synchronized(guardLock) { guardChangeListener }
        mainHandler.post { listener?.onGuardChanged(updated) }
    }

    fun guardBlockedPackage(context: Context, packageName: String) {
        if (packageName.isBlank()) return
        updateGuarded(context) { it + packageName }
    }

    fun releaseBlockedPackage(context: Context, packageName: String) {
        if (packageName.isBlank()) return
        updateGuarded(context) { it - packageName }
    }

    fun isPackageGuarded(context: Context, packageName: String): Boolean {
        return packageName.isNotBlank() && packageName in currentGuarded(context)
    }

    fun getGuardedPackages(context: Context): Set<String> = currentGuarded(context)

    fun shouldFallbackWhenNoSession(context: Context): Boolean =
        prefs(context).getBoolean(KEY_FALLBACK_WHEN_NO_SESSION, false)

    fun setFallbackWhenNoSession(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_FALLBACK_WHEN_NO_SESSION, enabled).apply()
    }

    /**
     * Pauses/stops only media sessions owned by [blockedPackage].
     * Requires Notification Access so MediaSessionManager can list active sessions.
     * Returns true if at least one matching session was found and controlled.
     */
    fun stopTargetedMedia(context: Context, blockedPackage: String): Boolean {
        if (blockedPackage.isBlank() || !PermissionChecker.hasNotificationAccess(context)) return false

        return try {
            val manager = context.getSystemService(Context.MEDIA_SESSION_SERVICE) as? MediaSessionManager
                ?: return false
            val listener = ComponentName(context, FocusMediaNotificationListener::class.java)
            val controllers = manager.getActiveSessions(listener)
            val matching = controllers.filter { it.packageName == blockedPackage }
            if (matching.isEmpty()) return false

            val appCtx = context.applicationContext
            var controlled = false
            for (controller in matching) {
                try {
                    controller.transportControls?.pause()
                    controlled = true
                    mainHandler.postDelayed({
                        try {
                            val state = controller.playbackState?.state
                            if (isPackageGuarded(appCtx, blockedPackage) &&
                                (state == PlaybackState.STATE_PLAYING || state == PlaybackState.STATE_BUFFERING)
                            ) {
                                controller.transportControls?.pause()
                            }
                        } catch (_: Throwable) {
                            // Session may have disappeared.
                        }
                    }, 120L)
                    mainHandler.postDelayed({
                        try {
                            val state = controller.playbackState?.state
                            if (isPackageGuarded(appCtx, blockedPackage) &&
                                (state == PlaybackState.STATE_PLAYING || state == PlaybackState.STATE_BUFFERING)
                            ) {
                                controller.transportControls?.stop()
                            }
                        } catch (_: Throwable) {
                            // Session may have disappeared.
                        }
                    }, 350L)
                } catch (_: Throwable) {
                    // Individual session control failure should not abort others.
                }
            }
            controlled
        } catch (_: SecurityException) {
            false
        } catch (_: Throwable) {
            false
        }
    }
}

/**
 * Foreground-only fallback audio controller for LockActivity.
 * Audio focus + media key dispatch must run while the app is in the foreground,
 * as Android 15+ blocks background audio focus requests.
 */
class FallbackAudioController(private val context: Context) {
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    private val handler = Handler(Looper.getMainLooper())
    @Volatile
    private var active = false
    private var focusRequest: AudioFocusRequest? = null
    private val retryTimestamps = ArrayDeque<Long>()

    private val focusChangeListener = AudioManager.OnAudioFocusChangeListener { change ->
        if (!active) return@OnAudioFocusChangeListener
        if (change == AudioManager.AUDIOFOCUS_LOSS ||
            change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT
        ) {
            handler.removeCallbacks(retryRunnable)
            handler.postDelayed(retryRunnable, 150L)
        }
    }

    private val retryRunnable = Runnable {
        if (!active) return@Runnable
        val now = SystemClock.elapsedRealtime()
        while (retryTimestamps.isNotEmpty() && now - retryTimestamps.first() > 3_000L) {
            retryTimestamps.removeFirst()
        }
        if (retryTimestamps.size >= 5) return@Runnable
        retryTimestamps.addLast(now)
        requestFocusAndPause()
    }

    fun requestAndPauseAll() {
        active = true
        handler.removeCallbacks(retryRunnable)
        retryTimestamps.clear()
        requestFocusAndPause()
    }

    private fun requestFocusAndPause() {
        val am = audioManager ?: return
        try {
            val attrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                .build()
            val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(attrs)
                .setWillPauseWhenDucked(false)
                .setOnAudioFocusChangeListener(focusChangeListener)
                .build()
            focusRequest = request
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                am.requestAudioFocus(request)
            } else {
                @Suppress("DEPRECATION")
                am.requestAudioFocus(
                    focusChangeListener,
                    AudioManager.STREAM_MUSIC,
                    AudioManager.AUDIOFOCUS_GAIN
                )
            }
            dispatchKey(KeyEvent.KEYCODE_MEDIA_PAUSE)
        } catch (_: Throwable) {
            // Audio hardware / focus failures should never crash the lock screen.
        }
    }

    private fun dispatchKey(keyCode: Int) {
        val am = audioManager ?: return
        val eventTime = SystemClock.uptimeMillis()
        try {
            am.dispatchMediaKeyEvent(
                KeyEvent(eventTime, eventTime, KeyEvent.ACTION_DOWN, keyCode, 0)
            )
            am.dispatchMediaKeyEvent(
                KeyEvent(eventTime, eventTime, KeyEvent.ACTION_UP, keyCode, 0)
            )
        } catch (_: Throwable) {
            // Ignore unsupported media key dispatch.
        }
    }

    fun release() {
        active = false
        handler.removeCallbacks(retryRunnable)
        retryTimestamps.clear()
        val am = audioManager ?: return
        try {
            focusRequest?.let { request ->
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    am.abandonAudioFocusRequest(request)
                }
            }
            @Suppress("DEPRECATION")
            am.abandonAudioFocus(focusChangeListener)
            focusRequest = null
        } catch (_: Throwable) {
            // Ignore release failures.
        }
    }
}
