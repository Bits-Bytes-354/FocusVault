package com.focusvault.wallet.service

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import java.util.Locale

/**
 * Dark, FocusVault-styled overlay used for the floating-window paywall shield
 * and the 5-second Deep Focus grace countdown.
 *
 * Always prefers TYPE_ACCESSIBILITY_OVERLAY obtained from the AccessibilityService
 * instance itself (never applicationContext), so it sits above OEM floating windows
 * and works without SYSTEM_ALERT_WINDOW. Falls back to TYPE_APPLICATION_OVERLAY only
 * when overlay permission is granted and the accessibility overlay cannot be added.
 */
class BlockerOverlayController(
    private val accessibilityService: AccessibilityService? = null,
    private val fallbackContext: Context? = null
) {
    private val handler = Handler(Looper.getMainLooper())

    @Volatile
    private var overlayView: View? = null

    @Volatile
    private var attachedWindowManager: WindowManager? = null

    @Volatile
    private var countdownRunnable: Runnable? = null

    private val context: Context?
        get() = accessibilityService ?: fallbackContext

    fun showFloatingWindowShield(
        blockedPackage: String,
        appLabel: String,
        ratePerMin: Double,
        onClose: () -> Unit,
        onUnlock: () -> Unit,
        onShown: (Boolean) -> Unit = {}
    ) {
        handler.post {
            dismissInternal()
            val ctx = context
            if (ctx == null) {
                onShown(false)
                return@post
            }
            val root = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
            root.tag = blockedPackage
            root.background = cardBackground(ctx)
            val pad = dp(ctx, 18)
            root.setPadding(pad, pad, pad, pad)

            root.addView(titleView(ctx, "App Locked", 18f, Color.parseColor("#F4F7FB")))
            root.addView(subtitleView(ctx, "$appLabel is blocked", Color.parseColor("#8B95A9")))
            root.addView(
                subtitleView(
                    ctx,
                    "Access rate: ${String.format(Locale.US, "%.2f", ratePerMin)} CR / min",
                    Color.parseColor("#10B981")
                )
            )

            val actions = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, dp(ctx, 14), 0, 0)
            }
            val closeButton = actionButton(ctx, "Close / Go Home", primary = false)
            closeButton.setOnClickListener {
                dismiss()
                onClose()
            }
            val unlockButton = actionButton(ctx, "Pay to Unlock", primary = true)
            unlockButton.setOnClickListener {
                dismiss()
                onUnlock()
            }
            val buttonParams = LinearLayout.LayoutParams(
                0,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                1f
            )
            actions.addView(closeButton, buttonParams)
            actions.addView(
                unlockButton,
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            )
            root.addView(actions)

            onShown(attach(root))
        }
    }

    fun showGraceWarning(
        seconds: Int = 5,
        onGoBack: () -> Unit,
        onForfeit: () -> Unit,
        onShown: (Boolean) -> Unit = {}
    ) {
        handler.post {
            dismissInternal()
            val ctx = context
            if (ctx == null) {
                onShown(false)
                return@post
            }
            val root = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
            root.background = cardBackground(ctx)
            val pad = dp(ctx, 18)
            root.setPadding(pad, pad, pad, pad)

            root.addView(titleView(ctx, "Unallowed App Opened", 18f, Color.parseColor("#F59E0B")))
            val body = subtitleView(
                ctx,
                "Return within ${seconds.coerceAtLeast(1)}s to keep your pending credits.",
                Color.parseColor("#F4F7FB")
            )
            root.addView(body)

            val actions = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, dp(ctx, 14), 0, 0)
            }
            val goBackButton = actionButton(ctx, "Go Back", primary = true)
            goBackButton.setOnClickListener {
                dismiss()
                onGoBack()
            }
            val forfeitButton = actionButton(ctx, "End & Forfeit", primary = false)
            forfeitButton.setOnClickListener {
                dismiss()
                onForfeit()
            }
            val buttonParams = LinearLayout.LayoutParams(
                0,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                1f
            )
            actions.addView(goBackButton, buttonParams)
            actions.addView(
                forfeitButton,
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            )
            root.addView(actions)

            val attached = attach(root)
            onShown(attached)
            if (attached) {
                var remaining = seconds.coerceAtLeast(1)
                val tick = object : Runnable {
                    override fun run() {
                        if (overlayView !== root) return
                        remaining--
                        if (remaining <= 0) {
                            dismissInternal()
                            onForfeit()
                        } else {
                            body.text = "Return within ${remaining}s to keep your pending credits."
                            countdownRunnable = this
                            handler.postDelayed(this, 1000L)
                        }
                    }
                }
                countdownRunnable = tick
                handler.postDelayed(tick, 1000L)
            }
        }
    }

    fun dismiss() {
        handler.post { dismissInternal() }
    }

    fun isShowing(): Boolean = overlayView != null

    private fun attach(view: View): Boolean {
        val service = accessibilityService
        if (service != null) {
            val serviceWm = try {
                @Suppress("UNCHECKED_CAST")
                service.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
            } catch (_: Throwable) {
                null
            }
            if (serviceWm != null) {
                try {
                    serviceWm.addView(view, layoutParams(WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY))
                    overlayView = view
                    attachedWindowManager = serviceWm
                    return true
                } catch (_: Throwable) {
                    // Fall through to TYPE_APPLICATION_OVERLAY.
                }
            }
        }
        val ctx = context ?: return false
        if (!Settings.canDrawOverlays(ctx)) return false
        val appWm = try {
            @Suppress("UNCHECKED_CAST")
            ctx.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
        } catch (_: Throwable) {
            null
        } ?: return false
        return try {
            appWm.addView(view, layoutParams(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY))
            overlayView = view
            attachedWindowManager = appWm
            true
        } catch (_: Throwable) {
            false
        }
    }

    private fun layoutParams(type: Int): WindowManager.LayoutParams {
        return WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.CENTER
            x = 0
            y = 0
        }
    }

    private fun dismissInternal() {
        countdownRunnable?.let { handler.removeCallbacks(it) }
        countdownRunnable = null
        val view = overlayView ?: return
        val wm = attachedWindowManager ?: return
        overlayView = null
        attachedWindowManager = null
        if (view.isAttachedToWindow) {
            try {
                wm.removeView(view)
            } catch (_: IllegalArgumentException) {
                // Already removed by the system.
            } catch (_: Throwable) {
                // Never crash the accessibility service on overlay cleanup.
            }
        }
    }

    private fun cardBackground(ctx: Context): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(ctx, 16).toFloat()
        setColor(Color.parseColor("#121722"))
        setStroke(1, Color.parseColor("#263044"))
    }

    private fun titleView(ctx: Context, text: String, sizeSp: Float, color: Int): TextView =
        TextView(ctx).apply {
            this.text = text
            textSize = sizeSp
            setTextColor(color)
            typeface = android.graphics.Typeface.DEFAULT_BOLD
        }

    private fun subtitleView(ctx: Context, text: String, color: Int): TextView =
        TextView(ctx).apply {
            this.text = text
            textSize = 13f
            setTextColor(color)
            val spacing = dp(ctx, 6)
            setPadding(0, spacing, 0, 0)
        }

    private fun actionButton(ctx: Context, text: String, primary: Boolean): Button =
        Button(ctx).apply {
            this.text = text
            textSize = 13f
            isAllCaps = false
            setTextColor(Color.parseColor(if (primary) "#0B0E14" else "#F4F7FB"))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(ctx, 10).toFloat()
                setColor(Color.parseColor(if (primary) "#10B981" else "#1A2130"))
                setStroke(1, Color.parseColor("#263044"))
            }
            val padH = dp(ctx, 10)
            val padV = dp(ctx, 9)
            setPadding(padH, padV, padH, padV)
        }

    private fun dp(ctx: Context, value: Int): Int =
        (value * ctx.resources.displayMetrics.density).toInt()
}
