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
import android.view.KeyEvent
import com.focusvault.wallet.domain.PermissionChecker

object MediaStopper {
    private const val PREFS_NAME = "focusvault_media_prefs"
    private const val KEY_FALLBACK_WHEN_NO_SESSION = "fallback_when_no_session"

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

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

            var controlled = false
            val handler = Handler(Looper.getMainLooper())
            for (controller in matching) {
                try {
                    controller.transportControls?.pause()
                    controlled = true
                    handler.postDelayed({
                        try {
                            val state = controller.playbackState?.state
                            if (state == PlaybackState.STATE_PLAYING || state == PlaybackState.STATE_BUFFERING) {
                                controller.transportControls?.stop()
                            }
                        } catch (_: Throwable) {
                            // Session may have disappeared.
                        }
                    }, 300L)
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
    private var focusRequest: AudioFocusRequest? = null

    fun requestAndPauseAll() {
        val am = audioManager ?: return
        try {
            val attrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                .build()
            val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(attrs)
                .setWillPauseWhenDucked(false)
                .setOnAudioFocusChangeListener { }
                .build()
            focusRequest = request
            @Suppress("DEPRECATION")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                am.requestAudioFocus(request)
            } else {
                am.requestAudioFocus(
                    { },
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
        val eventTime = android.os.SystemClock.uptimeMillis()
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
        val am = audioManager ?: return
        try {
            focusRequest?.let { request ->
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    am.abandonAudioFocusRequest(request)
                }
            }
            focusRequest = null
        } catch (_: Throwable) {
            // Ignore release failures.
        }
    }
}

