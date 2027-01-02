package com.focusvault.wallet.service

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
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
    private var lastAttachedHeight: Int = 0

    @Volatile
    private var countdownRunnable: Runnable? = null

    @Volatile
    private var shieldViews: ShieldViews? = null

    @Volatile
    private var checkoutViews: CheckoutViews? = null

    @Volatile
    private var checkoutCallbacks: CheckoutCallbacks? = null

    @Volatile
    private var currentCheckoutCardId: Int = 1

    private data class ShieldViews(
        val title: TextView,
        val subtitle: TextView,
        val actionButtons: List<TextView>,
        val dismissButton: TextView
    )

    private class CheckoutCallbacks(
        var onSelectMinutes: (Int) -> Unit,
        var onSelectCard: (Int) -> Unit,
        var onPay: () -> Unit,
        var onBack: () -> Unit,
        var onDismissOverlay: () -> Unit
    )

    private data class CheckoutViews(
        val outer: FrameLayout,
        val card: LinearLayout,
        val subtitle: TextView,
        val chips: Map<Int, TextView>,
        val cardRow: LinearLayout,
        val cardTitle: TextView,
        val cardBalance: TextView,
        val errorView: TextView,
        val payButton: TextView,
        val backButton: TextView,
        val dismissButton: TextView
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
        handler.post {
            dismissInternal()
            val ctx = context
            if (ctx == null) {
                onShown(false)
                return@post
            }
            val pad = dp(ctx, 16)
            val screenHeight = ctx.resources.displayMetrics.heightPixels
            val maxHeight = (screenHeight * 0.45f).toInt()

            val card = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                tag = blockedPackage
                background = cardBackground(ctx, roundedTopOnly = true)
                setPadding(pad, pad, pad, pad)
            }

            val headerRow = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val shieldTitle = titleView(ctx, "App Blocked", 17f, Color.parseColor("#F4F7FB"))
            headerRow.addView(
                shieldTitle,
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            )
            val dismissButton = closeButton(ctx) {
                dismiss()
                onDismissOverlay()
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

            val unlockButton = actionButton(ctx, "Pay to Unlock", primary = true).apply {
                setOnClickListener { onUnlock() }
            }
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
            val focusButton = actionButton(ctx, "Start Focus Session", primary = false).apply {
                setOnClickListener { onStartFocus() }
            }
            val homeButton = actionButton(ctx, "Back to Home", primary = false).apply {
                setOnClickListener { onBackHome() }
            }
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

            val totalHeight = measureCardHeight(ctx, card, pad, maxHeight)
            onShown(attach(outer, fullWidth = true, fixedHeight = totalHeight))
        }
    }

    /**
     * In-overlay checkout: keeps the bottom-half (<=45%) shield visible while the
     * user picks duration, switches cards, and pays. Reuses persistent child views
     * across refreshes so taps, scroll position, and state updates never drop.
     */
    fun showCheckoutState(
        appLabel: String,
        ratePerMin: Double,
        availableCredits: Double,
        cards: List<OverlayCardInfo>,
        selectedCardId: Int,
        selectedMinutes: Int,
        isSubmitting: Boolean = false,
        errorMessage: String?,
        onSelectMinutes: (Int) -> Unit,
        onSelectCard: (Int) -> Unit,
        onPay: () -> Unit,
        onBack: () -> Unit,
        onDismissOverlay: () -> Unit
    ) {
        handler.post {
            val ctx = context
            if (ctx == null) {
                onDismissOverlay()
                return@post
            }
            val pad = dp(ctx, 16)
            val maxHeight = (ctx.resources.displayMetrics.heightPixels * 0.45f).toInt()

            val callbacks = checkoutCallbacks ?: CheckoutCallbacks(
                onSelectMinutes = onSelectMinutes,
                onSelectCard = onSelectCard,
                onPay = onPay,
                onBack = onBack,
                onDismissOverlay = onDismissOverlay
            ).also { checkoutCallbacks = it }
            callbacks.onSelectMinutes = onSelectMinutes
            callbacks.onSelectCard = onSelectCard
            callbacks.onPay = onPay
            callbacks.onBack = onBack
            callbacks.onDismissOverlay = onDismissOverlay

            val existing = checkoutViews
            val views = if (existing != null && overlayView === existing.outer) {
                existing
            } else {
                buildCheckoutViews(ctx, pad, callbacks)
            }

            bindCheckoutViews(
                ctx = ctx,
                views = views,
                appLabel = appLabel,
                ratePerMin = ratePerMin,
                availableCredits = availableCredits,
                cards = cards,
                selectedCardId = selectedCardId,
                selectedMinutes = selectedMinutes,
                isSubmitting = isSubmitting,
                errorMessage = errorMessage
            )

            val totalHeight = measureCardHeight(ctx, views.card, pad, maxHeight)
            val existingWm = attachedWindowManager
            if (overlayView === views.outer && existingWm != null) {
                if (totalHeight != lastAttachedHeight && views.outer.isAttachedToWindow) {
                    val params = layoutParams(overlayType, WindowManager.LayoutParams.MATCH_PARENT, totalHeight)
                    try {
                        existingWm.updateViewLayout(views.outer, params)
                        lastAttachedHeight = totalHeight
                    } catch (_: Throwable) {
                        // Ignore layout update failures.
                    }
                }
            } else {
                dismissInternal()
                checkoutCallbacks = callbacks
                checkoutViews = views
                attach(views.outer, fullWidth = true, fixedHeight = totalHeight)
            }
        }
    }

    private fun buildCheckoutViews(
        ctx: Context,
        pad: Int,
        callbacks: CheckoutCallbacks
    ): CheckoutViews {
        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            tag = "checkout"
            background = cardBackground(ctx, roundedTopOnly = true)
            setPadding(pad, pad, pad, pad)
        }

        val headerRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        headerRow.addView(
            titleView(ctx, "Checkout", 17f, Color.parseColor("#F4F7FB")).apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
        )
        val dismissButton = closeButton(ctx) {
            val cb = callbacks.onDismissOverlay
            dismiss()
            cb()
        }
        headerRow.addView(dismissButton)
        card.addView(headerRow)

        val subtitle = subtitleView(
            ctx,
            "",
            Color.parseColor("#8B95A9"),
            bold = true,
            sizeSp = 13f
        )
        card.addView(subtitle)

        val chipScroll = HorizontalScrollView(ctx).apply {
            isHorizontalScrollBarEnabled = false
            isFillViewport = false
            setPadding(0, dp(ctx, 10), 0, 0)
        }
        val chipRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val chips = LinkedHashMap<Int, TextView>()
        DURATION_CHIPS.forEachIndexed { index, mins ->
            val chip = chipButton(ctx, "${mins}m", selected = false).apply {
                val lp = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    dp(ctx, 38)
                ).apply {
                    if (index > 0) leftMargin = dp(ctx, 8)
                }
                layoutParams = lp
                setOnClickListener {
                    callbacks.onSelectMinutes(mins)
                }
            }
            chips[mins] = chip
            chipRow.addView(chip)
        }
        chipScroll.addView(chipRow)
        card.addView(chipScroll)

        val cardRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true
            isFocusable = true
            minimumHeight = dp(ctx, 48)
            setPadding(dp(ctx, 12), dp(ctx, 10), dp(ctx, 12), dp(ctx, 10))
            background = cardRowBackground(ctx)
            setOnClickListener {
                callbacks.onSelectCard(currentCheckoutCardId)
            }
        }
        val cardInfo = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            isClickable = false
            isFocusable = false
        }
        val cardTitle = subtitleView(
            ctx,
            "",
            Color.parseColor("#F4F7FB"),
            bold = true,
            sizeSp = 13f
        ).apply {
            setPadding(0, 0, 0, 0)
            isClickable = false
        }
        val cardBalance = subtitleView(
            ctx,
            "",
            Color.parseColor("#10B981"),
            sizeSp = 12f
        ).apply {
            setPadding(0, dp(ctx, 2), 0, 0)
            isClickable = false
        }
        cardInfo.addView(cardTitle)
        cardInfo.addView(cardBalance)
        cardRow.addView(
            cardInfo,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        )
        val switchLabel = TextView(ctx).apply {
            text = "Switch"
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#10B981"))
            isClickable = false
            isFocusable = false
            setPadding(dp(ctx, 10), dp(ctx, 5), dp(ctx, 10), dp(ctx, 5))
            background = roundedDrawable(ctx, Color.parseColor("#162925"), "#10B981", 8)
        }
        cardRow.addView(switchLabel)
        card.addView(
            cardRow,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(ctx, 10) }
        )

        val errorView = subtitleView(
            ctx,
            "",
            Color.parseColor("#EF4444"),
            sizeSp = 12f
        ).apply {
            visibility = View.GONE
            setPadding(0, dp(ctx, 6), 0, 0)
        }
        card.addView(errorView)

        val actions = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(ctx, 10), 0, 0)
        }
        val payButton = actionButton(ctx, "", primary = true).apply {
            setOnClickListener {
                if (isEnabled) callbacks.onPay()
            }
        }
        val backButton = actionButton(ctx, "Back", primary = false).apply {
            setOnClickListener {
                callbacks.onBack()
            }
        }
        val half = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        actions.addView(payButton, half)
        actions.addView(
            backButton,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                leftMargin = dp(ctx, 8)
            }
        )
        card.addView(actions)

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

        return CheckoutViews(
            outer = outer,
            card = card,
            subtitle = subtitle,
            chips = chips,
            cardRow = cardRow,
            cardTitle = cardTitle,
            cardBalance = cardBalance,
            errorView = errorView,
            payButton = payButton,
            backButton = backButton,
            dismissButton = dismissButton
        )
    }

    private fun bindCheckoutViews(
        ctx: Context,
        views: CheckoutViews,
        appLabel: String,
        ratePerMin: Double,
        availableCredits: Double,
        cards: List<OverlayCardInfo>,
        selectedCardId: Int,
        selectedMinutes: Int,
        isSubmitting: Boolean,
        errorMessage: String?
    ) {
        val selectedCard = cards.firstOrNull { it.id == selectedCardId }
            ?: cards.firstOrNull()
            ?: OverlayCardInfo(1, "Focus Debit", "4092", 1.0)
        currentCheckoutCardId = selectedCard.id

        val totalCost = EconomyCalculator.calculateUnlockCost(
            durationMinutes = selectedMinutes,
            costPerMinute = ratePerMin,
            cardRateMultiplier = selectedCard.rateMultiplier
        )
        val canAfford = availableCredits >= totalCost

        views.subtitle.text = "$appLabel • ${EconomyCalculator.formatCredits(ratePerMin)}/min"

        views.chips.forEach { (mins, chip) ->
            val selected = mins == selectedMinutes
            styleChipButton(ctx, chip, selected)
            chip.isEnabled = !isSubmitting
            chip.alpha = if (isSubmitting) 0.65f else 1f
        }

        views.cardTitle.text = "${selectedCard.cardName} •••• ${selectedCard.last4} • ${selectedCard.rateMultiplier}x"
        views.cardBalance.text = "Balance: ${EconomyCalculator.formatCredits(availableCredits)}${if (canAfford) "" else " • Insufficient"}"
        views.cardBalance.setTextColor(Color.parseColor(if (canAfford) "#10B981" else "#EF4444"))
        views.cardRow.isEnabled = !isSubmitting
        views.cardRow.alpha = if (isSubmitting) 0.65f else 1f

        if (!errorMessage.isNullOrBlank()) {
            views.errorView.text = errorMessage
            views.errorView.visibility = View.VISIBLE
        } else {
            views.errorView.text = ""
            views.errorView.visibility = View.GONE
        }

        val payEnabled = canAfford && !isSubmitting
        views.payButton.text = when {
            isSubmitting -> "Confirming..."
            canAfford -> "Pay ${EconomyCalculator.formatCredits(totalCost)}"
            else -> "Insufficient Credits"
        }
        views.payButton.isEnabled = payEnabled
        views.payButton.alpha = if (payEnabled) 1f else 0.7f
        styleActionButton(ctx, views.payButton, primary = payEnabled, danger = false)

        // Back and dismiss always remain enabled so the user can never get trapped.
        views.backButton.isEnabled = true
        views.backButton.alpha = 1f
        views.dismissButton.isEnabled = true
        views.dismissButton.alpha = 1f
    }

    /** Keeps the bottom-half shield visible with a calm "Closing app..." state. */
    fun showClosingState(
        appLabel: String,
        onDismissOverlay: () -> Unit
    ) {
        handler.post {
            val views = shieldViews
            if (overlayView != null && views != null) {
                views.title.text = "Closing app..."
                views.subtitle.text = "Closing ${appLabel}..."
                views.actionButtons.forEach {
                    it.isEnabled = false
                    it.alpha = 0.6f
                }
                views.dismissButton.isEnabled = true
                return@post
            }
            dismissInternal()
            val ctx = context ?: return@post
            val pad = dp(ctx, 16)
            val maxHeight = (ctx.resources.displayMetrics.heightPixels * 0.45f).toInt()
            val card = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                background = cardBackground(ctx, roundedTopOnly = true)
                setPadding(pad, pad, pad, pad)
            }

            val headerRow = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val title = titleView(ctx, "Closing app...", 17f, Color.parseColor("#F4F7FB"))
            title.layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            val dismissButton = closeButton(ctx) {
                dismiss()
                onDismissOverlay()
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
            val totalHeight = measureCardHeight(ctx, card, pad, maxHeight)
            attach(outer, fullWidth = true, fixedHeight = totalHeight)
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
            val pad = dp(ctx, 16)
            val root = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                background = cardBackground(ctx, roundedTopOnly = true)
                setPadding(pad, pad, pad, pad)
            }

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
            val goBackButton = actionButton(ctx, "Return to Focus Session", primary = true).apply {
                setOnClickListener {
                    dismiss()
                    onGoBack()
                }
            }
            val forfeitButton = actionButton(ctx, "Forfeit & Continue", primary = false, danger = true).apply {
                setOnClickListener {
                    dismiss()
                    onForfeit()
                }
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

    fun dismissImmediately() {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            dismissInternal()
        } else {
            handler.post { dismissInternal() }
        }
    }

    fun isShowing(): Boolean = overlayView != null

    private fun measureCardHeight(ctx: Context, card: View, pad: Int, maxHeight: Int): Int {
        card.measure(
            View.MeasureSpec.makeMeasureSpec(
                (ctx.resources.displayMetrics.widthPixels - pad * 2).coerceAtLeast(1),
                View.MeasureSpec.EXACTLY
            ),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        )
        return (card.measuredHeight + pad + dp(ctx, 12)).coerceAtMost(maxHeight)
    }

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
                    lastAttachedHeight = height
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
            lastAttachedHeight = height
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
        countdownRunnable?.let { handler.removeCallbacks(it) }
        countdownRunnable = null
        val view = overlayView
        val wm = attachedWindowManager
        overlayView = null
        attachedWindowManager = null
        lastAttachedHeight = 0
        shieldViews = null
        checkoutViews = null
        checkoutCallbacks = null
        if (view != null && wm != null && view.isAttachedToWindow) {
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

    private fun cardRowBackground(ctx: Context): StateListDrawable {
        val normal = roundedDrawable(ctx, Color.parseColor("#161D2B"), "#263044", 12)
        val pressed = roundedDrawable(ctx, Color.parseColor("#202B3F"), "#10B981", 12)
        return StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_pressed), pressed)
            addState(intArrayOf(), normal)
        }
    }

    private fun roundedDrawable(
        ctx: Context,
        fillColor: Int,
        strokeColorHex: String,
        radiusDp: Int
    ): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(ctx, radiusDp).toFloat()
        setColor(fillColor)
        setStroke(1, Color.parseColor(strokeColorHex))
    }

    private fun titleView(ctx: Context, text: String, sizeSp: Float, color: Int): TextView =
        TextView(ctx).apply {
            this.text = text
            textSize = sizeSp
            setTextColor(color)
            typeface = Typeface.DEFAULT_BOLD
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
        if (bold) typeface = Typeface.DEFAULT_BOLD
        val spacing = dp(ctx, 6)
        setPadding(0, spacing, 0, 0)
    }

    private fun closeButton(ctx: Context, onClick: () -> Unit): TextView = TextView(ctx).apply {
        text = "×"
        textSize = 20f
        gravity = Gravity.CENTER
        isClickable = true
        isFocusable = true
        contentDescription = "Dismiss overlay"
        setTextColor(Color.parseColor("#8B95A9"))
        val normal = roundedDrawable(ctx, Color.TRANSPARENT, "#00000000", 20)
        val pressed = roundedDrawable(ctx, Color.parseColor("#263044"), "#263044", 20)
        background = StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_pressed), pressed)
            addState(intArrayOf(), normal)
        }
        val size = dp(ctx, 40)
        layoutParams = LinearLayout.LayoutParams(size, size)
        setPadding(0, 0, 0, 0)
        setOnClickListener { onClick() }
    }

    private fun chipButton(ctx: Context, label: String, selected: Boolean): TextView =
        TextView(ctx).apply {
            text = label
            textSize = 13f
            gravity = Gravity.CENTER
            isClickable = true
            isFocusable = true
            minWidth = dp(ctx, 52)
            setPadding(dp(ctx, 14), dp(ctx, 6), dp(ctx, 14), dp(ctx, 6))
            styleChipButton(ctx, this, selected)
        }

    private fun styleChipButton(ctx: Context, view: TextView, selected: Boolean) {
        view.setTextColor(Color.parseColor(if (selected) "#0B0E14" else "#F4F7FB"))
        view.typeface = if (selected) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        val normal = roundedDrawable(
            ctx,
            Color.parseColor(if (selected) "#10B981" else "#1A2130"),
            if (selected) "#10B981" else "#263044",
            10
        )
        val pressed = roundedDrawable(
            ctx,
            Color.parseColor(if (selected) "#0D9B6C" else "#283348"),
            if (selected) "#10B981" else "#3B4A66",
            10
        )
        view.background = StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_pressed), pressed)
            addState(intArrayOf(), normal)
        }
    }

    private fun actionButton(
        ctx: Context,
        text: String,
        primary: Boolean,
        danger: Boolean = false
    ): TextView = TextView(ctx).apply {
        this.text = text
        textSize = 13f
        gravity = Gravity.CENTER
        isClickable = true
        isFocusable = true
        minimumHeight = dp(ctx, 44)
        setPadding(dp(ctx, 10), dp(ctx, 10), dp(ctx, 10), dp(ctx, 10))
        styleActionButton(ctx, this, primary, danger)
    }

    private fun styleActionButton(
        ctx: Context,
        view: TextView,
        primary: Boolean,
        danger: Boolean
    ) {
        val textColor = when {
            primary -> "#0B0E14"
            danger -> "#EF4444"
            else -> "#F4F7FB"
        }
        view.setTextColor(Color.parseColor(textColor))
        view.typeface = if (primary) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        val normal = roundedDrawable(
            ctx,
            Color.parseColor(if (primary) "#10B981" else "#1A2130"),
            if (danger) "#EF4444" else if (primary) "#10B981" else "#263044",
            10
        )
        val pressed = roundedDrawable(
            ctx,
            Color.parseColor(if (primary) "#0D9B6C" else "#283348"),
            if (danger) "#EF4444" else if (primary) "#10B981" else "#3B4A66",
            10
        )
        view.background = StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_pressed), pressed)
            addState(intArrayOf(), normal)
        }
    }

    private fun dp(ctx: Context, value: Int): Int =
        (value * ctx.resources.displayMetrics.density).toInt()

    private companion object {
        val DURATION_CHIPS = listOf(1, 5, 15, 30, 60)
    }
}
