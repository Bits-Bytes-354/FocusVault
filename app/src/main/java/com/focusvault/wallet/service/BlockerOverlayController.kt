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
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import com.focusvault.wallet.domain.EconomyCalculator
import java.util.Locale

/**
 * Dark, FocusVault-styled bottom-docked overlays used for the floating-window
 * test shield and the 5-second Deep Focus grace countdown.
 *
 * Always prefers TYPE_ACCESSIBILITY_OVERLAY obtained from the AccessibilityService
 * instance itself (never applicationContext), so it sits above OEM floating windows
 * and works without SYSTEM_ALERT_WINDOW. Falls back to TYPE_APPLICATION_OVERLAY only
 * when overlay permission is granted and the accessibility overlay cannot be added.
 */
data class OverlayCardInfo(
    val id: Int,
    val cardName: String,
    val last4: String,
    val rateMultiplier: Double
)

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
    private var overlayType: Int = WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY

    @Volatile
    private var countdownRunnable: Runnable? = null

    @Volatile
    private var shieldViews: ShieldViews? = null

    @Volatile
    private var checkoutCard: LinearLayout? = null

    @Volatile
    private var checkoutOuter: FrameLayout? = null

    /** Discards stale posted view rebuilds so rapid tap/flow updates cannot clobber UI. */
    private var overlayRenderGeneration: Int = 0

    private data class ShieldViews(
        val title: TextView,
        val subtitle: TextView,
        val actionButtons: List<Button>,
        val dismissButton: Button
    )

    private val context: Context?
        get() = accessibilityService ?: fallbackContext

    fun showFloatingWindowShield(
        blockedPackage: String,
        appLabel: String,
        ratePerMin: Double,
        onUnlock: () -> Unit,
        onStartFocus: () -> Unit,
        onBackHome: () -> Unit,
        onDismissOverlay: () -> Unit,
        onShown: (Boolean) -> Unit = {}
    ) {
        val generation = ++overlayRenderGeneration
        handler.post {
            if (generation != overlayRenderGeneration) return@post
            dismissInternal()
            val ctx = context
            if (ctx == null) {
                onShown(false)
                return@post
            }
            val pad = dp(ctx, 16)
            val screenHeight = ctx.resources.displayMetrics.heightPixels
            val maxHeight = (screenHeight * 0.45f).toInt()

            val card = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
            card.tag = blockedPackage
            card.background = cardBackground(ctx, roundedTopOnly = true)
            card.setPadding(pad, pad, pad, pad)

            val headerRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
            val shieldTitle = titleView(ctx, "App Blocked", 17f, Color.parseColor("#F4F7FB"))
            headerRow.addView(
                shieldTitle,
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            )
            val dismissButton = Button(ctx).apply {
                text = "×"
                textSize = 18f
                isAllCaps = false
                setTextColor(Color.parseColor("#8B95A9"))
                background = null
                val size = dp(ctx, 32)
                layoutParams = LinearLayout.LayoutParams(size, size)
                setOnClickListener {
                    dismiss()
                    onDismissOverlay()
                }
            }
            headerRow.addView(dismissButton)
            card.addView(headerRow)

            card.addView(
                subtitleView(
                    ctx,
                    appLabel,
                    Color.parseColor("#F4F7FB"),
                    bold = true,
                    sizeSp = 15f
                )
            )
            val rateView = subtitleView(
                ctx,
                "Blocked in floating window • ${String.format(Locale.US, "%.2f", ratePerMin)} CR/min",
                Color.parseColor("#10B981")
            )
            card.addView(rateView)

            val unlockButton = actionButton(ctx, "Pay to Unlock", primary = true)
            unlockButton.setOnClickListener { onUnlock() }
            card.addView(
                unlockButton,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(ctx, 12) }
            )

            val secondaryRow = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, dp(ctx, 8), 0, 0)
            }
            val focusButton = actionButton(ctx, "Start Focus Session", primary = false)
            focusButton.setOnClickListener { onStartFocus() }
            val homeButton = actionButton(ctx, "Back to Home", primary = false)
            homeButton.setOnClickListener { onBackHome() }
            val half = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            secondaryRow.addView(focusButton, half)
            secondaryRow.addView(
                homeButton,
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    leftMargin = dp(ctx, 8)
                }
            )
            card.addView(secondaryRow)

            val outer = FrameLayout(ctx).apply {
                setPadding(pad, 0, pad, dp(ctx, 12))
                addView(
                    card,
                    FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    )
                )
            }

            shieldViews = ShieldViews(
                title = shieldTitle,
                subtitle = rateView,
                actionButtons = listOf(unlockButton, focusButton, homeButton),
                dismissButton = dismissButton
            )

            card.measure(
                View.MeasureSpec.makeMeasureSpec(ctx.resources.displayMetrics.widthPixels - pad * 2, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
            )
            val totalHeight = (card.measuredHeight + pad + dp(ctx, 12)).coerceAtMost(maxHeight)
            onShown(attach(outer, fullWidth = true, fixedHeight = totalHeight))
        }
    }

    /**
     * In-overlay checkout: keeps the bottom-half (<=45%) shield visible while the
     * user picks duration, switches cards, and pays. Never hides the overlay itself.
     */
    fun showCheckoutState(
        appLabel: String,
        ratePerMin: Double,
        availableCredits: Double,
        cards: List<OverlayCardInfo>,
        selectedCardId: Int,
        selectedMinutes: Int,
        errorMessage: String?,
        onSelectMinutes: (Int) -> Unit,
        onSelectCard: (Int) -> Unit,
        onPay: () -> Unit,
        onBack: () -> Unit,
        onDismissOverlay: () -> Unit
    ) {
        val generation = ++overlayRenderGeneration
        handler.post {
            if (generation != overlayRenderGeneration) return@post
            val ctx = context
            if (ctx == null) {
                onDismissOverlay()
                return@post
            }
            val pad = dp(ctx, 16)
            val maxHeight = (ctx.resources.displayMetrics.heightPixels * 0.45f).toInt()
            val card = checkoutCard ?: LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
            card.removeAllViews()
            card.isClickable = false
            card.background = cardBackground(ctx, roundedTopOnly = true)
            card.setPadding(pad, pad, pad, pad)
            card.tag = "checkout"

            val selectedCard = cards.firstOrNull { it.id == selectedCardId }
                ?: cards.firstOrNull()
                ?: OverlayCardInfo(1, "Focus Debit", "4092", 1.0)
            val totalCost = EconomyCalculator.calculateUnlockCost(
                durationMinutes = selectedMinutes,
                costPerMinute = ratePerMin,
                cardRateMultiplier = selectedCard.rateMultiplier
            )
            val canAfford = availableCredits >= totalCost

            val headerRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
            headerRow.addView(
                titleView(ctx, "Checkout", 17f, Color.parseColor("#F4F7FB")).apply {
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                }
            )
            val dismissButton = Button(ctx).apply {
                text = "×"
                textSize = 18f
                isAllCaps = false
                isClickable = true
                setTextColor(Color.parseColor("#8B95A9"))
                background = null
                val size = dp(ctx, 32)
                layoutParams = LinearLayout.LayoutParams(size, size)
                setOnClickListener {
                    dismiss()
                    onDismissOverlay()
                }
            }
            headerRow.addView(dismissButton)
            card.addView(headerRow)

            card.addView(
                subtitleView(
                    ctx,
                    "$appLabel • ${EconomyCalculator.formatCredits(ratePerMin)}/min",
                    Color.parseColor("#8B95A9"),
                    bold = true,
                    sizeSp = 14f
                )
            )

            val chipScroll = HorizontalScrollView(ctx).apply {
                isHorizontalScrollBarEnabled = false
                setPadding(0, dp(ctx, 8), 0, 0)
            }
            val chipRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
            listOf(1, 5, 15, 30, 60).forEach { mins ->
                val chip = actionButton(
                    ctx,
                    "${mins}m",
                    primary = mins == selectedMinutes
                ).apply {
                    isClickable = true
                    val lp = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { leftMargin = dp(ctx, 6) }
                    layoutParams = lp
                    setOnClickListener { onSelectMinutes(mins) }
                }
                chipRow.addView(chip)
            }
            chipScroll.addView(chipRow)
            card.addView(chipScroll)

            val cardRow = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                isClickable = true
                setPadding(dp(ctx, 10), dp(ctx, 8), dp(ctx, 10), dp(ctx, 8))
                background = cardBackground(ctx, roundedTopOnly = false)
                setOnClickListener { onSelectCard(selectedCard.id) }
            }
            val cardInfo = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
            cardInfo.addView(
                subtitleView(
                    ctx,
                    "${selectedCard.cardName} •••• ${selectedCard.last4} • ${selectedCard.rateMultiplier}x",
                    Color.parseColor("#F4F7FB"),
                    bold = true,
                    sizeSp = 13f
                ).apply { setPadding(0, 0, 0, 0) }
            )
            cardInfo.addView(
                subtitleView(
                    ctx,
                    "Balance: ${EconomyCalculator.formatCredits(availableCredits)}${if (canAfford) "" else " • Insufficient"}",
                    Color.parseColor(if (canAfford) "#10B981" else "#EF4444"),
                    sizeSp = 12f
                )
            )
            cardRow.addView(
                cardInfo,
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            )
            cardRow.addView(subtitleView(ctx, "Switch", Color.parseColor("#8B95A9"), sizeSp = 12f))
            card.addView(
                cardRow,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(ctx, 8) }
            )

            if (!errorMessage.isNullOrBlank()) {
                card.addView(
                    subtitleView(ctx, errorMessage, Color.parseColor("#EF4444"), sizeSp = 12f)
                )
            }

            val actions = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, dp(ctx, 8), 0, 0)
            }
            val payButton = actionButton(
                ctx,
                if (canAfford) "Pay ${EconomyCalculator.formatCredits(totalCost)}" else "Insufficient Credits",
                primary = true
            ).apply {
                isEnabled = canAfford
                isClickable = true
            }
            payButton.setOnClickListener { onPay() }
            val backButton = actionButton(ctx, "Back", primary = false).apply { isClickable = true }
            backButton.setOnClickListener { onBack() }
            val half = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            actions.addView(payButton, half)
            actions.addView(
                backButton,
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    leftMargin = dp(ctx, 8)
                }
            )
            card.addView(actions)

            card.measure(
                View.MeasureSpec.makeMeasureSpec(ctx.resources.displayMetrics.widthPixels - pad * 2, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
            )
            val totalHeight = (card.measuredHeight + pad + dp(ctx, 12)).coerceAtMost(maxHeight)
            val existingOuter = checkoutOuter
            val existingWm = attachedWindowManager
            if (overlayView == existingOuter && existingOuter != null && existingWm != null) {
                checkoutCard = card
                if (card.parent == null) {
                    existingOuter.addView(
                        card,
                        FrameLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT
                        )
                    )
                }
                val params = layoutParams(overlayType, WindowManager.LayoutParams.MATCH_PARENT, totalHeight)
                try {
                    existingWm.updateViewLayout(existingOuter, params)
                } catch (_: Throwable) {
                    // Ignore layout update failures.
                }
            } else {
                dismissInternal()
                val outer = FrameLayout(ctx).apply {
                    setPadding(pad, 0, pad, dp(ctx, 12))
                    addView(
                        card,
                        FrameLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT
                        )
                    )
                }
                checkoutCard = card
                checkoutOuter = outer
                attach(outer, fullWidth = true, fixedHeight = totalHeight)
            }
        }
    }

    /** Keeps the bottom-half shield visible with a calm "Closing app..." state. */
    fun showClosingState(
        appLabel: String,
        onDismissOverlay: () -> Unit
    ) {
        val generation = ++overlayRenderGeneration
        handler.post {
            if (generation != overlayRenderGeneration) return@post
            val views = shieldViews
            if (overlayView != null && views != null) {
                views.title.text = "Closing app..."
                views.subtitle.text = "Closing ${appLabel}..."
                views.actionButtons.forEach { it.isEnabled = false }
                views.dismissButton.isEnabled = true
                return@post
            }
            dismissInternal()
            val ctx = context ?: return@post
            val pad = dp(ctx, 16)
            val maxHeight = (ctx.resources.displayMetrics.heightPixels * 0.45f).toInt()
            val card = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
            card.background = cardBackground(ctx, roundedTopOnly = true)
            card.setPadding(pad, pad, pad, pad)

            val headerRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
            val title = titleView(ctx, "Closing app...", 17f, Color.parseColor("#F4F7FB"))
            title.layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            val dismissButton = Button(ctx).apply {
                text = "×"
                textSize = 18f
                isAllCaps = false
                setTextColor(Color.parseColor("#8B95A9"))
                background = null
                val size = dp(ctx, 32)
                layoutParams = LinearLayout.LayoutParams(size, size)
                setOnClickListener {
                    dismiss()
                    onDismissOverlay()
                }
            }
            headerRow.addView(title)
            headerRow.addView(dismissButton)
            card.addView(headerRow)
            val subtitle = subtitleView(ctx, "Closing ${appLabel}...", Color.parseColor("#8B95A9"))
            card.addView(subtitle)
            shieldViews = ShieldViews(
                title = title,
                subtitle = subtitle,
                actionButtons = emptyList(),
                dismissButton = dismissButton
            )

            val outer = FrameLayout(ctx).apply {
                setPadding(pad, 0, pad, dp(ctx, 12))
                addView(
                    card,
                    FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    )
                )
            }
            card.measure(
                View.MeasureSpec.makeMeasureSpec(ctx.resources.displayMetrics.widthPixels - pad * 2, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
            )
            val totalHeight = (card.measuredHeight + pad + dp(ctx, 12)).coerceAtMost(maxHeight)
            attach(outer, fullWidth = true, fixedHeight = totalHeight)
        }
    }

    fun showGraceWarning(
        seconds: Int = 5,
        onGoBack: () -> Unit,
        onForfeit: () -> Unit,
        onShown: (Boolean) -> Unit = {}
    ) {
        val generation = ++overlayRenderGeneration
        handler.post {
            if (generation != overlayRenderGeneration) return@post
            dismissInternal()
            val ctx = context
            if (ctx == null) {
                onShown(false)
                return@post
            }
            val pad = dp(ctx, 16)
            val root = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
            root.background = cardBackground(ctx, roundedTopOnly = true)
            root.setPadding(pad, pad, pad, pad)

            root.addView(titleView(ctx, "Unallowed App Opened", 18f, Color.parseColor("#F59E0B")))
            val body = subtitleView(
                ctx,
                "Forfeiting session in ${seconds.coerceAtLeast(1)}s unless you return.",
                Color.parseColor("#F4F7FB")
            )
            root.addView(body)

            val actions = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, dp(ctx, 12), 0, 0)
            }
            val goBackButton = actionButton(ctx, "Return to Focus Session", primary = true)
            goBackButton.setOnClickListener {
                dismiss()
                onGoBack()
            }
            val forfeitButton = actionButton(ctx, "Forfeit & Continue", primary = false, danger = true)
            forfeitButton.setOnClickListener {
                dismiss()
                onForfeit()
            }
            val half = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            actions.addView(goBackButton, half)
            actions.addView(
                forfeitButton,
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    leftMargin = dp(ctx, 8)
                }
            )
            root.addView(actions)

            val outer = FrameLayout(ctx).apply {
                setPadding(pad, 0, pad, dp(ctx, 16))
                addView(
                    root,
                    FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    )
                )
            }

            val attached = attach(outer, fullWidth = true)
            onShown(attached)
            if (attached) {
                var remaining = seconds.coerceAtLeast(1)
                val tick = object : Runnable {
                    override fun run() {
                        if (overlayView !== outer) return
                        remaining--
                        if (remaining <= 0) {
                            dismissInternal()
                            onForfeit()
                        } else {
                            body.text = "Forfeiting session in ${remaining}s unless you return."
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

    private fun attach(
        view: View,
        fullWidth: Boolean = false,
        fixedHeight: Int? = null
    ): Boolean {
        val width = if (fullWidth) WindowManager.LayoutParams.MATCH_PARENT else WindowManager.LayoutParams.WRAP_CONTENT
        val height = fixedHeight ?: WindowManager.LayoutParams.WRAP_CONTENT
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
                    serviceWm.addView(
                        view,
                        layoutParams(WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY, width, height)
                    )
                    overlayView = view
                    attachedWindowManager = serviceWm
                    overlayType = WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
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
            appWm.addView(view, layoutParams(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, width, height))
            overlayView = view
            attachedWindowManager = appWm
            overlayType = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            true
        } catch (_: Throwable) {
            false
        }
    }

    private fun layoutParams(type: Int, width: Int, height: Int): WindowManager.LayoutParams {
        return WindowManager.LayoutParams(
            width,
            height,
            type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            x = 0
            y = 0
        }
    }

    private fun dismissInternal() {
        overlayRenderGeneration++
        countdownRunnable?.let { handler.removeCallbacks(it) }
        countdownRunnable = null
        val view = overlayView ?: return
        val wm = attachedWindowManager ?: return
        overlayView = null
        attachedWindowManager = null
        shieldViews = null
        checkoutCard = null
        checkoutOuter = null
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

    private fun cardBackground(ctx: Context, roundedTopOnly: Boolean): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            val r = dp(ctx, 16).toFloat()
            cornerRadii = if (roundedTopOnly) {
                floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
            } else {
                floatArrayOf(r, r, r, r, r, r, r, r)
            }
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

    private fun subtitleView(
        ctx: Context,
        text: String,
        color: Int,
        bold: Boolean = false,
        sizeSp: Float = 13f
    ): TextView = TextView(ctx).apply {
        this.text = text
        textSize = sizeSp
        setTextColor(color)
        if (bold) typeface = android.graphics.Typeface.DEFAULT_BOLD
        val spacing = dp(ctx, 6)
        setPadding(0, spacing, 0, 0)
    }

    private fun actionButton(
        ctx: Context,
        text: String,
        primary: Boolean,
        danger: Boolean = false
    ): Button = Button(ctx).apply {
        this.text = text
        textSize = 12f
        isAllCaps = false
        val textColor = when {
            primary -> "#0B0E14"
            danger -> "#EF4444"
            else -> "#F4F7FB"
        }
        setTextColor(Color.parseColor(textColor))
        background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(ctx, 10).toFloat()
            setColor(
                Color.parseColor(
                    when {
                        primary -> "#10B981"
                        danger -> "#1A2130"
                        else -> "#1A2130"
                    }
                )
            )
            setStroke(1, Color.parseColor(if (danger) "#EF4444" else "#263044"))
        }
        val padH = dp(ctx, 8)
        val padV = dp(ctx, 9)
        setPadding(padH, padV, padH, padV)
    }

    private fun dp(ctx: Context, value: Int): Int =
        (value * ctx.resources.displayMetrics.density).toInt()
}
