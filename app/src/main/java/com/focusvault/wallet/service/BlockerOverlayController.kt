package com.focusvault.wallet.service

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import java.util.Locale

/**
 * Dark, FocusVault-styled overlay used for the fullscreen floating-window paywall
 * shield and the 5-second Deep Focus grace countdown.
 *
 * The shield is MATCH_PARENT x MATCH_PARENT, near-opaque, and consumes all touches
 * so OEM floating/pop-up/PiP windows cannot be dragged over LockActivity or used
 * to bypass the blocker. It always prefers TYPE_ACCESSIBILITY_OVERLAY obtained from
 * the AccessibilityService instance itself (never applicationContext), so it sits
 * above OEM floating windows and works without SYSTEM_ALERT_WINDOW. Falls back to
 * TYPE_APPLICATION_OVERLAY only when overlay permission is granted and the
 * accessibility overlay cannot be added.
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
    private var graceTitleView: TextView? = null

    @Volatile
    private var graceBodyView: TextView? = null

    @Volatile
    private var shieldPackage: String? = null

    @Volatile
    private var shieldTitleView: TextView? = null

    @Volatile
    private var shieldRateView: TextView? = null

    @Volatile
    private var shieldCloseButton: Button? = null

    private val context: Context?
        get() = accessibilityService ?: fallbackContext

    fun showFloatingWindowShield(
        blockedPackage: String,
        appLabel: String,
        ratePerMin: Double,
        onClose: () -> Unit,
        onUnlock: () -> Unit,
        closeButtonText: String = "Close Window",
        onShown: (Boolean) -> Unit = {}
    ) {
        handler.post {
            // Update text in place when already showing for this package; never remove/re-add
            // the view mid-click (which would swallow button taps or cause layout flicker).
            if (overlayView != null && shieldPackage == blockedPackage) {
                shieldTitleView?.text = "$appLabel is blocked"
                shieldRateView?.text =
                    "Access rate: ${String.format(Locale.US, "%.2f", ratePerMin)} CR / min"
                shieldCloseButton?.text = closeButtonText
                onShown(true)
                return@post
            }
            dismissInternal()
            val ctx = context
            if (ctx == null) {
                onShown(false)
                return@post
            }

            // Fullscreen near-opaque scrim: consumes ALL touches, blocks drag-over bypasses.
            val root = FrameLayout(ctx).apply {
                tag = blockedPackage
                background = ColorDrawable(Color.parseColor("#F5090D16"))
                isClickable = true
                isFocusable = false
            }

            val card = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                background = cardBackground(ctx)
                val pad = dp(ctx, 20)
                setPadding(pad, pad, pad, pad)
            }

            val icon: Drawable? = try {
                ctx.packageManager.getApplicationIcon(blockedPackage)
            } catch (_: Throwable) {
                null
            }
            if (icon != null) {
                val iconSize = dp(ctx, 48)
                card.addView(
                    ImageView(ctx).apply {
                        setImageDrawable(icon)
                        contentDescription = null
                    },
                    LinearLayout.LayoutParams(iconSize, iconSize).apply {
                        gravity = Gravity.CENTER_HORIZONTAL
                        bottomMargin = dp(ctx, 10)
                    }
                )
            }

            card.addView(
                titleView(ctx, "App Locked", 18f, Color.parseColor("#F4F7FB")).apply {
                    gravity = Gravity.CENTER_HORIZONTAL
                }
            )
            val title = subtitleView(ctx, "$appLabel is blocked", Color.parseColor("#8B95A9")).apply {
                gravity = Gravity.CENTER_HORIZONTAL
            }
            shieldTitleView = title
            card.addView(title)
            val rate = subtitleView(
                ctx,
                "Access rate: ${String.format(Locale.US, "%.2f", ratePerMin)} CR / min",
                Color.parseColor("#10B981")
            ).apply {
                gravity = Gravity.CENTER_HORIZONTAL
            }
            shieldRateView = rate
            card.addView(rate)

            val actions = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, dp(ctx, 16), 0, 0)
            }
            val closeButton = actionButton(ctx, closeButtonText, primary = true)
            shieldCloseButton = closeButton
            closeButton.setOnClickListener { onClose() }
            val unlockButton = actionButton(ctx, "Pay to Unlock", primary = false)
            unlockButton.setOnClickListener { onUnlock() }
            actions.addView(
                closeButton,
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            )
            actions.addView(
                unlockButton,
                LinearLayout.LayoutParams(
                    0,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    1f
                ).apply { leftMargin = dp(ctx, 8) }
            )
            card.addView(actions)

            card.addView(
                subtitleView(
                    ctx,
                    "If it stays open, swipe or tap × to close it.",
                    Color.parseColor("#8B95A9")
                ).apply {
                    textSize = 11f
                    gravity = Gravity.CENTER_HORIZONTAL
                }
            )

            root.addView(
                card,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.CENTER
                ).apply {
                    leftMargin = dp(ctx, 20)
                    rightMargin = dp(ctx, 20)
                }
            )

            shieldPackage = blockedPackage
            onShown(attach(root, fullscreen = true))
        }
    }

    fun updateShieldCloseButton(text: String) {
        handler.post {
            if (overlayView != null) shieldCloseButton?.text = text
        }
    }

    /**
     * Shows the 5-second Deep Focus warning. The Accessibility Service owns the
     * countdown and calls [updateGraceWarning] / [updateGraceAppLabel] so systemui,
     * IME, and overlay events never reset the timer.
     */
    fun showGraceWarning(
        appLabel: String,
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

            val title = titleView(ctx, "$appLabel isn't allowed", 18f, Color.parseColor("#F59E0B"))
            graceTitleView = title
            root.addView(title)
            val body = subtitleView(
                ctx,
                "Return within ${seconds.coerceAtLeast(1)}s to keep your pending credits.",
                Color.parseColor("#F4F7FB")
            )
            graceBodyView = body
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
            actions.addView(
                goBackButton,
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            )
            actions.addView(
                forfeitButton,
                LinearLayout.LayoutParams(
                    0,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    1f
                ).apply { leftMargin = dp(ctx, 8) }
            )
            root.addView(actions)

            onShown(attach(root, fullscreen = false))
        }
    }

    fun updateGraceWarning(seconds: Int) {
        handler.post {
            val body = graceBodyView ?: return@post
            if (overlayView == null) return@post
            body.text = "Return within ${seconds.coerceAtLeast(1)}s to keep your pending credits."
        }
    }

    fun updateGraceAppLabel(appLabel: String) {
        handler.post {
            val title = graceTitleView ?: return@post
            if (overlayView == null) return@post
            title.text = "$appLabel isn't allowed"
        }
    }

    fun dismiss() {
        handler.post { dismissInternal() }
    }

    fun isShowing(): Boolean = overlayView != null

    private fun attach(view: View, fullscreen: Boolean): Boolean {
        val service = accessibilityService
        if (service != null) {
            // Obtained from the AccessibilityService instance itself: never applicationContext.
            val serviceWm = try {
                @Suppress("UNCHECKED_CAST")
                service.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
            } catch (_: Throwable) {
                null
            }
            if (serviceWm != null) {
                try {
                    serviceWm.addView(
                        view,
                        layoutParams(WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY, fullscreen)
                    )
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
            appWm.addView(
                view,
                layoutParams(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, fullscreen)
            )
            overlayView = view
            attachedWindowManager = appWm
            true
        } catch (_: Throwable) {
            false
        }
    }

    private fun layoutParams(type: Int, fullscreen: Boolean): WindowManager.LayoutParams {
        val width = if (fullscreen) ViewGroup.LayoutParams.MATCH_PARENT else ViewGroup.LayoutParams.WRAP_CONTENT
        val height = if (fullscreen) ViewGroup.LayoutParams.MATCH_PARENT else ViewGroup.LayoutParams.WRAP_CONTENT
        return WindowManager.LayoutParams(
            width,
            height,
            type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 0
            y = 0
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
    }

    private fun dismissInternal() {
        val view = overlayView
        val wm = attachedWindowManager
        overlayView = null
        attachedWindowManager = null
        graceTitleView = null
        graceBodyView = null
        shieldPackage = null
        shieldTitleView = null
        shieldRateView = null
        shieldCloseButton = null
        if (view == null || wm == null) return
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
