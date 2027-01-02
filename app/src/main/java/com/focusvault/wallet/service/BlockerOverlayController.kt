package com.focusvault.wallet.service

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.TextUtils
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.focusvault.wallet.domain.EconomyCalculator

data class OverlayCardInfo(
    val id: Int,
    val cardName: String,
    val last4: String,
    val rateMultiplier: Double,
    val themeStyle: String = "OBSIDIAN"
)

/**
 * Fullscreen FocusVault paywall + G Pay-style checkout twin for floating/PiP windows,
 * calm fullscreen closing state during Home-first Force-Stop, and redesigned bottom-docked
 * 5-second Deep Focus grace warning card.
 *
 * Always prefers TYPE_ACCESSIBILITY_OVERLAY obtained from the AccessibilityService
 * instance itself (never applicationContext), so it sits above OEM floating/PiP windows
 * and works without SYSTEM_ALERT_WINDOW.
 *
 * Window focus rules:
 * - Fullscreen paywall & Checkout Review are focusable so KEYCODE_BACK is intercepted cleanly.
 * - Immediately restores FLAG_NOT_FOCUSABLE via updateViewLayout before BiometricConfirmActivity
 *   or pendingForceStop App Info Force-Stop dialogs launch, so they are never starved of focus.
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
    private var overlayType: Int = WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY

    @Volatile
    private var isFullscreenAttached: Boolean = false

    @Volatile
    private var isCurrentlyFocusable: Boolean = false

    @Volatile
    private var countdownRunnable: Runnable? = null

    @Volatile
    private var approvedSequenceRunnable: Runnable? = null

    @Volatile
    private var finishSequenceRunnable: Runnable? = null

    @Volatile
    private var paywallViews: FullscreenPaywallViews? = null

    @Volatile
    private var paywallCallbacks: PaywallCallbacks? = null

    @Volatile
    private var showingCheckout: Boolean = false

    @Volatile
    private var showingCardPicker: Boolean = false

    @Volatile
    private var showingClosing: Boolean = false

    @Volatile
    private var showingApprovedFlow: Boolean = false

    @Volatile
    private var lastCardSignature: String = ""

    private class PaywallCallbacks(
        var onUnlock: () -> Unit,
        var onStartFocus: () -> Unit,
        var onBackHome: () -> Unit,
        var onSelectMinutes: (Int) -> Unit,
        var onSelectCard: (Int) -> Unit,
        var onPay: () -> Unit,
        var onCancelAuth: () -> Unit,
        var onCloseCheckout: () -> Unit,
        var onDismissOverlay: () -> Unit
    )

    private data class FullscreenPaywallViews(
        val root: BackInterceptFrameLayout,
        val mainContent: LinearLayout,
        val balanceValue: TextView,
        val heroIconContainer: FrameLayout,
        val heroAppName: TextView,
        val heroRate: TextView,
        val checkoutBackdrop: FrameLayout,
        val checkoutSheet: LinearLayout,
        val reviewContainer: LinearLayout,
        val chipViews: Map<Int, TextView>,
        val cardRow: LinearLayout,
        val miniCardArt: FrameLayout,
        val cardTitle: TextView,
        val cardBalance: TextView,
        val orderIconContainer: FrameLayout,
        val orderTitle: TextView,
        val orderRate: TextView,
        val orderTotal: TextView,
        val errorView: TextView,
        val payButton: TextView,
        val cardPickerContainer: LinearLayout,
        val cardPickerList: LinearLayout,
        val authContainer: LinearLayout,
        val authSummary: TextView,
        val statusContainer: LinearLayout,
        val statusSpinner: ProgressBar,
        val statusCheckCircle: FrameLayout,
        val statusTitle: TextView,
        val statusSubtitle: TextView,
        val closingOverlay: FrameLayout,
        val closingTitle: TextView,
        val closingSubtitle: TextView
    )

    private class BackInterceptFrameLayout(
        context: Context,
        private val onBackKey: () -> Boolean
    ) : FrameLayout(context) {
        override fun dispatchKeyEvent(event: KeyEvent): Boolean {
            if (event.keyCode == KeyEvent.KEYCODE_BACK &&
                event.action == KeyEvent.ACTION_UP &&
                !event.isCanceled
            ) {
                if (onBackKey()) return true
            }
            return super.dispatchKeyEvent(event)
        }
    }

    private val context: Context?
        get() = accessibilityService ?: fallbackContext

    /** Shows or refreshes the fullscreen paywall twin completely covering floating/PiP windows. */
    fun showFloatingWindowShield(
        blockedPackage: String,
        appLabel: String,
        ratePerMin: Double,
        availableCredits: Double = 0.0,
        onUnlock: () -> Unit,
        onStartFocus: () -> Unit,
        onBackHome: () -> Unit,
        onDismissOverlay: () -> Unit,
        onShown: (Boolean) -> Unit = {}
    ) {
        handler.post {
            val ctx = context
            if (ctx == null) {
                onShown(false)
                return@post
            }
            val existing = paywallViews
            if (existing != null && overlayView === existing.root && !showingClosing && !showingApprovedFlow) {
                val cb = paywallCallbacks
                if (cb != null) {
                    cb.onUnlock = onUnlock
                    cb.onStartFocus = onStartFocus
                    cb.onBackHome = onBackHome
                    cb.onDismissOverlay = onDismissOverlay
                }
                showingCheckout = false
                showingCardPicker = false
                existing.checkoutBackdrop.visibility = View.GONE
                existing.closingOverlay.visibility = View.GONE
                existing.mainContent.visibility = View.VISIBLE
                existing.balanceValue.text = EconomyCalculator.formatCredits(availableCredits)
                existing.heroAppName.text = appLabel
                existing.heroRate.text = "Access rate: ${EconomyCalculator.formatCredits(ratePerMin)} / min"
                bindAppIcon(ctx, existing.heroIconContainer, blockedPackage, appLabel, 76, 18)
                bindAppIcon(ctx, existing.orderIconContainer, blockedPackage, appLabel, 40, 10)
                setOverlayFocusableInternal(true)
                onShown(true)
                return@post
            }

            dismissInternal()
            val callbacks = PaywallCallbacks(
                onUnlock = onUnlock,
                onStartFocus = onStartFocus,
                onBackHome = onBackHome,
                onSelectMinutes = {},
                onSelectCard = {},
                onPay = {},
                onCancelAuth = {},
                onCloseCheckout = {},
                onDismissOverlay = onDismissOverlay
            )
            paywallCallbacks = callbacks
            showingCheckout = false
            showingCardPicker = false
            showingClosing = false
            showingApprovedFlow = false
            lastCardSignature = ""

            val views = buildFullscreenPaywallViews(ctx, blockedPackage, appLabel, ratePerMin, availableCredits, callbacks)
            paywallViews = views
            val attached = attachFullscreen(views.root, focusable = true)
            if (attached) {
                views.root.post {
                    if (isCurrentlyFocusable && overlayView === views.root) {
                        views.root.requestFocus()
                    }
                }
            } else {
                paywallViews = null
                paywallCallbacks = null
            }
            onShown(attached)
        }
    }

    /** Updates the balance pill on the main fullscreen paywall if visible. */
    fun updateBalance(availableCredits: Double) {
        handler.post {
            paywallViews?.balanceValue?.text = EconomyCalculator.formatCredits(availableCredits)
        }
    }

    /**
     * Opens or updates the G Pay-style Checkout sheet over the dimmed fullscreen paywall.
     * Reuses persistent child views across refreshes so taps, scroll position, and state never drop.
     */
    fun showCheckoutState(
        blockedPackage: String,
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
        onCancelAuth: () -> Unit = {},
        onBack: () -> Unit,
        onDismissOverlay: () -> Unit
    ) {
        handler.post {
            val ctx = context
            if (ctx == null) {
                onDismissOverlay()
                return@post
            }
            if (showingClosing || showingApprovedFlow) return@post

            var views = paywallViews
            var callbacks = paywallCallbacks
            if (views == null || callbacks == null || overlayView !== views.root) {
                dismissInternal()
                callbacks = PaywallCallbacks(
                    onUnlock = {},
                    onStartFocus = {},
                    onBackHome = onBack,
                    onSelectMinutes = onSelectMinutes,
                    onSelectCard = onSelectCard,
                    onPay = onPay,
                    onCancelAuth = onCancelAuth,
                    onCloseCheckout = onBack,
                    onDismissOverlay = onDismissOverlay
                )
                paywallCallbacks = callbacks
                views = buildFullscreenPaywallViews(ctx, blockedPackage, appLabel, ratePerMin, availableCredits, callbacks)
                paywallViews = views
                showingClosing = false
                showingApprovedFlow = false
                lastCardSignature = ""
                if (!attachFullscreen(views.root, focusable = !isSubmitting)) {
                    paywallViews = null
                    paywallCallbacks = null
                    return@post
                }
            } else {
                callbacks.onSelectMinutes = onSelectMinutes
                callbacks.onSelectCard = onSelectCard
                callbacks.onPay = onPay
                callbacks.onCancelAuth = onCancelAuth
                callbacks.onCloseCheckout = onBack
                callbacks.onDismissOverlay = onDismissOverlay
            }

            showingCheckout = true
            views.balanceValue.text = EconomyCalculator.formatCredits(availableCredits)
            views.closingOverlay.visibility = View.GONE
            views.mainContent.visibility = View.VISIBLE
            views.checkoutBackdrop.visibility = View.VISIBLE

            val effectiveCards = if (cards.isNotEmpty()) {
                cards
            } else {
                listOf(OverlayCardInfo(1, "Focus Debit", "4092", 1.0, "OBSIDIAN"))
            }
            val selectedCard = effectiveCards.firstOrNull { it.id == selectedCardId }
                ?: effectiveCards.first()
            val totalCost = EconomyCalculator.calculateUnlockCost(
                durationMinutes = selectedMinutes,
                costPerMinute = ratePerMin,
                cardRateMultiplier = selectedCard.rateMultiplier
            )
            val canAfford = availableCredits >= totalCost

            // Update stage visibility
            views.statusContainer.visibility = View.GONE
            if (isSubmitting) {
                showingCardPicker = false
                views.reviewContainer.visibility = View.GONE
                views.cardPickerContainer.visibility = View.GONE
                views.authContainer.visibility = View.VISIBLE
                views.authSummary.text = "Pay ${EconomyCalculator.formatCredits(totalCost)} for $selectedMinutes min of $appLabel"
                setOverlayFocusableInternal(false)
            } else if (showingCardPicker) {
                views.reviewContainer.visibility = View.GONE
                views.authContainer.visibility = View.GONE
                views.cardPickerContainer.visibility = View.VISIBLE
                bindCardPicker(ctx, views, effectiveCards, selectedCard.id, availableCredits, callbacks)
                setOverlayFocusableInternal(true)
            } else {
                views.cardPickerContainer.visibility = View.GONE
                views.authContainer.visibility = View.GONE
                views.reviewContainer.visibility = View.VISIBLE
                setOverlayFocusableInternal(true)
            }

            // Always keep review views fresh
            views.chipViews.forEach { (mins, chip) ->
                styleDurationChip(ctx, chip, selected = mins == selectedMinutes)
                chip.isEnabled = !isSubmitting
            }

            bindMiniCardArt(ctx, views.miniCardArt, selectedCard.themeStyle)
            views.cardTitle.text = "${selectedCard.cardName} •••• ${selectedCard.last4}"
            views.cardBalance.text = "Balance: ${EconomyCalculator.formatCredits(availableCredits)}${if (canAfford) "" else " • Insufficient"}"
            views.cardBalance.setTextColor(Color.parseColor(if (canAfford) COLOR_EMERALD else COLOR_CRIMSON))
            views.cardRow.isEnabled = !isSubmitting

            bindAppIcon(ctx, views.orderIconContainer, blockedPackage, appLabel, 40, 10)
            views.orderTitle.text = "$selectedMinutes Min Access Pass — $appLabel"
            views.orderRate.text = "Rate: ${EconomyCalculator.formatCredits(ratePerMin)}/min"
            views.orderTotal.text = EconomyCalculator.formatCredits(totalCost)

            if (!errorMessage.isNullOrBlank()) {
                views.errorView.text = errorMessage
                views.errorView.visibility = View.VISIBLE
            } else {
                views.errorView.text = ""
                views.errorView.visibility = View.GONE
            }

            val payEnabled = canAfford && !isSubmitting
            views.payButton.text = if (canAfford) {
                "Pay ${EconomyCalculator.formatCredits(totalCost)}"
            } else {
                "Insufficient Credits"
            }
            views.payButton.isEnabled = payEnabled
            stylePillButton(
                ctx = ctx,
                view = views.payButton,
                fillHex = if (payEnabled) COLOR_WHITE else COLOR_ELEVATED,
                pressedHex = if (payEnabled) "#DDE5F0" else COLOR_ELEVATED,
                textHex = if (payEnabled) COLOR_BG else COLOR_MUTED,
                strokeHex = if (payEnabled) null else COLOR_BORDER,
                radiusDp = 28
            )
            views.payButton.alpha = if (payEnabled) 1f else 0.72f
        }
    }

    /** Shows Authorizing transaction... spinner → Approved teal checkmark → auto-dismiss. */
    fun showCheckoutProcessingThenApproved(
        appLabel: String,
        minutes: Int,
        totalCost: Double,
        onComplete: () -> Unit
    ) {
        handler.post {
            val views = paywallViews
            if (views == null || overlayView !== views.root) {
                onComplete()
                return@post
            }
            clearSequenceRunnables()
            showingApprovedFlow = true
            showingCheckout = true
            showingCardPicker = false
            showingClosing = false

            views.closingOverlay.visibility = View.GONE
            views.checkoutBackdrop.visibility = View.VISIBLE
            views.reviewContainer.visibility = View.GONE
            views.cardPickerContainer.visibility = View.GONE
            views.authContainer.visibility = View.GONE
            views.statusContainer.visibility = View.VISIBLE

            views.statusSpinner.visibility = View.VISIBLE
            views.statusCheckCircle.visibility = View.GONE
            views.statusTitle.text = "Authorizing transaction..."
            views.statusTitle.setTextColor(Color.parseColor(COLOR_WHITE))
            views.statusSubtitle.visibility = View.GONE

            val showApproved = Runnable {
                val current = paywallViews ?: run {
                    onComplete()
                    return@Runnable
                }
                if (overlayView !== current.root) {
                    onComplete()
                    return@Runnable
                }
                current.statusSpinner.visibility = View.GONE
                current.statusCheckCircle.visibility = View.VISIBLE
                current.statusTitle.text = "Approved"
                current.statusTitle.setTextColor(Color.parseColor(COLOR_EMERALD))
                current.statusSubtitle.text =
                    "$minutes min unlocked for $appLabel • ${EconomyCalculator.formatCredits(totalCost)}"
                current.statusSubtitle.visibility = View.VISIBLE

                val finish = Runnable {
                    showingApprovedFlow = false
                    dismissInternal()
                    onComplete()
                }
                finishSequenceRunnable = finish
                handler.postDelayed(finish, 700L)
            }
            approvedSequenceRunnable = showApproved
            handler.postDelayed(showApproved, 650L)
        }
    }

    /**
     * Keeps the fullscreen overlay up with a calm "Closing <App>..." state while
     * immediately restoring FLAG_NOT_FOCUSABLE so App Info / Force Stop dialogs stay interactive.
     */
    fun showClosingState(
        appLabel: String,
        onDismissOverlay: () -> Unit
    ) {
        // Restore FLAG_NOT_FOCUSABLE synchronously when called from the main thread.
        if (Looper.myLooper() == Looper.getMainLooper()) {
            setOverlayFocusableInternal(false)
        }
        handler.post {
            clearSequenceRunnables()
            showingClosing = true
            showingCheckout = false
            showingCardPicker = false
            showingApprovedFlow = false

            val views = paywallViews
            if (views != null && overlayView === views.root) {
                paywallCallbacks?.onDismissOverlay = onDismissOverlay
                setOverlayFocusableInternal(false)
                views.checkoutBackdrop.visibility = View.GONE
                views.mainContent.visibility = View.GONE
                views.closingTitle.text = "Closing $appLabel..."
                views.closingSubtitle.text = "Closing safely and returning you back."
                views.closingOverlay.visibility = View.VISIBLE
                return@post
            }

            dismissInternal()
            val ctx = context ?: return@post
            val callbacks = PaywallCallbacks(
                onUnlock = {},
                onStartFocus = {},
                onBackHome = {},
                onSelectMinutes = {},
                onSelectCard = {},
                onPay = {},
                onCancelAuth = {},
                onCloseCheckout = {},
                onDismissOverlay = onDismissOverlay
            )
            paywallCallbacks = callbacks
            showingClosing = true
            val fresh = buildFullscreenPaywallViews(ctx, "", appLabel, 1.0, 0.0, callbacks)
            paywallViews = fresh
            fresh.mainContent.visibility = View.GONE
            fresh.checkoutBackdrop.visibility = View.GONE
            fresh.closingTitle.text = "Closing $appLabel..."
            fresh.closingSubtitle.text = "Closing safely and returning you back."
            fresh.closingOverlay.visibility = View.VISIBLE
            attachFullscreen(fresh.root, focusable = false)
        }
    }

    /** Immediately toggles FLAG_NOT_FOCUSABLE via updateViewLayout (safe for Force-Stop & Biometrics). */
    fun setOverlayFocusable(focusable: Boolean) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            setOverlayFocusableInternal(focusable)
        } else {
            handler.post { setOverlayFocusableInternal(focusable) }
        }
    }

    private fun setOverlayFocusableInternal(focusable: Boolean) {
        val view = overlayView ?: return
        val wm = attachedWindowManager ?: return
        if (!isFullscreenAttached || isCurrentlyFocusable == focusable) return
        if (!view.isAttachedToWindow) {
            isCurrentlyFocusable = focusable
            return
        }
        val params = fullscreenLayoutParams(overlayType, focusable)
        try {
            wm.updateViewLayout(view, params)
            isCurrentlyFocusable = focusable
            if (focusable) {
                view.isFocusableInTouchMode = true
                view.requestFocus()
            } else {
                view.clearFocus()
            }
        } catch (_: Throwable) {
            // Never crash accessibility service on WindowManager relayout race.
        }
    }

    /** Redesigned bottom-docked 5-second Deep Focus grace warning card matching #111A24 theme. */
    fun showGraceWarning(
        seconds: Int = 5,
        pendingCredits: Double = 0.0,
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
            val startSeconds = seconds.coerceAtLeast(1)
            val card = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                background = roundedDrawable(
                    ctx = ctx,
                    fillColor = Color.parseColor(COLOR_CARD),
                    strokeColorHex = "#59F59E0B",
                    radiusDp = 22
                )
                val p = dp(ctx, 18)
                setPadding(p, p, p, p)
            }

            // Header: UNALLOWED APP amber badge + bold countdown pill
            val headerRow = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val badge = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = roundedDrawable(
                    ctx = ctx,
                    fillColor = Color.parseColor("#2B2010"),
                    strokeColorHex = "#80F59E0B",
                    radiusDp = 99
                )
                setPadding(dp(ctx, 10), dp(ctx, 5), dp(ctx, 10), dp(ctx, 5))
                addView(
                    LockOrAlertDotView(ctx, Color.parseColor(COLOR_AMBER)),
                    LinearLayout.LayoutParams(dp(ctx, 8), dp(ctx, 8)).apply { rightMargin = dp(ctx, 6) }
                )
                addView(TextView(ctx).apply {
                    text = "UNALLOWED APP"
                    textSize = 11f
                    typeface = Typeface.DEFAULT_BOLD
                    setTextColor(Color.parseColor(COLOR_AMBER))
                    letterSpacing = 0.06f
                })
            }
            val badgeHolder = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                addView(badge)
            }
            headerRow.addView(
                badgeHolder,
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            )
            val countdownPill = TextView(ctx).apply {
                text = "${startSeconds}s"
                textSize = 14f
                typeface = Typeface.DEFAULT_BOLD
                fontFeatureSettings = "tnum"
                setTextColor(Color.parseColor(COLOR_AMBER))
                gravity = Gravity.CENTER
                background = roundedDrawable(
                    ctx = ctx,
                    fillColor = Color.parseColor("#2B2010"),
                    strokeColorHex = "#80F59E0B",
                    radiusDp = 99
                )
                setPadding(dp(ctx, 12), dp(ctx, 5), dp(ctx, 12), dp(ctx, 5))
            }
            headerRow.addView(countdownPill)
            card.addView(headerRow)

            card.addView(TextView(ctx).apply {
                text = "Return to Deep Focus"
                textSize = 18f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(Color.parseColor(COLOR_WHITE))
                setPadding(0, dp(ctx, 12), 0, 0)
            })

            val bodyCopy = if (pendingCredits > 0.0) {
                "Your ${EconomyCalculator.formatCredits(pendingCredits)} session payout will be forfeited unless you return now."
            } else {
                "Your active Focus Session credits at stake will be forfeited unless you return now."
            }
            card.addView(TextView(ctx).apply {
                text = bodyCopy
                textSize = 13f
                setTextColor(Color.parseColor(COLOR_MUTED))
                setPadding(0, dp(ctx, 6), 0, 0)
                setLineSpacing(dp(ctx, 2).toFloat(), 1f)
            })

            val actions = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, dp(ctx, 16), 0, 0)
            }
            val goBackButton = TextView(ctx).apply {
                text = "Return to Focus Session"
                textSize = 14f
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                isClickable = true
                isFocusable = true
                minimumHeight = dp(ctx, 46)
                stylePillButton(ctx, this, COLOR_EMERALD, "#0D9B6C", COLOR_BG, null, 24)
                setOnClickListener {
                    dismiss()
                    onGoBack()
                }
            }
            val forfeitButton = TextView(ctx).apply {
                text = "Forfeit & Continue"
                textSize = 13f
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                isClickable = true
                isFocusable = true
                minimumHeight = dp(ctx, 44)
                stylePillButton(ctx, this, COLOR_ELEVATED, "#252E42", COLOR_CRIMSON, COLOR_BORDER, 24)
                setOnClickListener {
                    dismiss()
                    onForfeit()
                }
            }
            actions.addView(
                goBackButton,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(ctx, 46))
            )
            actions.addView(
                forfeitButton,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(ctx, 44)).apply {
                    topMargin = dp(ctx, 8)
                }
            )
            card.addView(actions)

            val outer = FrameLayout(ctx).apply {
                val navFallback = getDimenPx(ctx, "navigation_bar_height", dp(ctx, 18))
                setPadding(dp(ctx, 16), 0, dp(ctx, 16), navFallback + dp(ctx, 16))
                addView(
                    card,
                    FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    )
                )
            }
            ViewCompat.setOnApplyWindowInsetsListener(outer) { v, insets ->
                val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
                v.setPadding(dp(ctx, 16), 0, dp(ctx, 16), maxOf(bars.bottom, dp(ctx, 12)) + dp(ctx, 16))
                insets
            }

            val attached = attachBottomCard(outer)
            onShown(attached)
            if (attached) {
                var remaining = startSeconds
                val tick = object : Runnable {
                    override fun run() {
                        if (overlayView !== outer) return
                        remaining--
                        if (remaining <= 0) {
                            dismissInternal()
                            onForfeit()
                        } else {
                            countdownPill.text = "${remaining}s"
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

    private fun buildFullscreenPaywallViews(
        ctx: Context,
        blockedPackage: String,
        appLabel: String,
        ratePerMin: Double,
        availableCredits: Double,
        callbacks: PaywallCallbacks
    ): FullscreenPaywallViews {
        val root = BackInterceptFrameLayout(ctx) {
            if (showingClosing || showingApprovedFlow || !isCurrentlyFocusable) {
                false
            } else if (showingCheckout) {
                if (showingCardPicker) {
                    showingCardPicker = false
                    paywallViews?.let { v ->
                        v.cardPickerContainer.visibility = View.GONE
                        v.reviewContainer.visibility = View.VISIBLE
                    }
                    true
                } else {
                    showingCheckout = false
                    paywallViews?.checkoutBackdrop?.visibility = View.GONE
                    callbacks.onCloseCheckout()
                    true
                }
            } else {
                callbacks.onBackHome()
                true
            }
        }.apply {
            isFocusable = true
            isFocusableInTouchMode = true
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(
                    Color.parseColor("#0B0E14"),
                    Color.parseColor("#101727"),
                    Color.parseColor(COLOR_BG)
                )
            )
        }

        val statusFallback = getDimenPx(ctx, "status_bar_height", dp(ctx, 28))
        val navFallback = getDimenPx(ctx, "navigation_bar_height", dp(ctx, 18))

        // ---------------- Main Fullscreen Paywall Layer ----------------
        val mainContent = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(ctx, 24), statusFallback + dp(ctx, 20), dp(ctx, 24), navFallback + dp(ctx, 22))
        }

        // Top Balance Pill
        val balancePill = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = roundedDrawable(ctx, Color.parseColor(COLOR_ELEVATED), COLOR_BORDER, 99)
            setPadding(dp(ctx, 16), dp(ctx, 9), dp(ctx, 16), dp(ctx, 9))
            addView(TextView(ctx).apply {
                text = "WALLET BALANCE"
                textSize = 11f
                typeface = Typeface.DEFAULT_BOLD
                letterSpacing = 0.05f
                setTextColor(Color.parseColor(COLOR_MUTED))
            })
            addView(View(ctx), LinearLayout.LayoutParams(dp(ctx, 10), 1))
        }
        val balanceValue = TextView(ctx).apply {
            text = EconomyCalculator.formatCredits(availableCredits)
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            fontFeatureSettings = "tnum"
            setTextColor(Color.parseColor(COLOR_EMERALD))
        }
        balancePill.addView(balanceValue)
        mainContent.addView(
            balancePill,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        )

        // Spacer pushing card to vertical center
        mainContent.addView(View(ctx), LinearLayout.LayoutParams(1, 0, 1f))

        // Center Locked App Card (#111A24 surface + thin slate border)
        val heroCard = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            background = roundedDrawable(ctx, Color.parseColor(COLOR_CARD), COLOR_BORDER, 26)
            setPadding(dp(ctx, 24), dp(ctx, 32), dp(ctx, 24), dp(ctx, 32))
        }
        val heroIconContainer = FrameLayout(ctx)
        heroCard.addView(
            heroIconContainer,
            LinearLayout.LayoutParams(dp(ctx, 76), dp(ctx, 76))
        )
        bindAppIcon(ctx, heroIconContainer, blockedPackage, appLabel, 76, 18)

        // Red-tinted padlock APP LOCKED pill
        val lockedPill = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = roundedDrawable(ctx, Color.parseColor("#2B171B"), "#80EF4444", 99)
            setPadding(dp(ctx, 12), dp(ctx, 5), dp(ctx, 12), dp(ctx, 5))
            addView(
                SimpleIconView(ctx, SimpleIconType.LOCK, Color.parseColor(COLOR_CRIMSON)),
                LinearLayout.LayoutParams(dp(ctx, 14), dp(ctx, 14)).apply { rightMargin = dp(ctx, 6) }
            )
            addView(TextView(ctx).apply {
                text = "APP LOCKED"
                textSize = 11f
                typeface = Typeface.DEFAULT_BOLD
                letterSpacing = 0.05f
                setTextColor(Color.parseColor(COLOR_CRIMSON))
            })
        }
        heroCard.addView(
            lockedPill,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(ctx, 18)
            }
        )

        val heroAppName = TextView(ctx).apply {
            text = appLabel
            textSize = 24f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor(COLOR_WHITE))
            gravity = Gravity.CENTER
            setPadding(0, dp(ctx, 14), 0, 0)
        }
        heroCard.addView(heroAppName)

        val heroRate = TextView(ctx).apply {
            text = "Access rate: ${EconomyCalculator.formatCredits(ratePerMin)} / min"
            textSize = 15f
            setTextColor(Color.parseColor(COLOR_MUTED))
            gravity = Gravity.CENTER
            setPadding(0, dp(ctx, 6), 0, 0)
        }
        heroCard.addView(heroRate)

        mainContent.addView(
            heroCard,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        )

        // Spacer pushing actions to bottom
        mainContent.addView(View(ctx), LinearLayout.LayoutParams(1, 0, 1f))

        // Bottom Actions
        val payToUnlockBtn = iconPillButton(
            ctx = ctx,
            label = "Pay to Unlock",
            iconType = SimpleIconType.CARD,
            fillHex = COLOR_WHITE,
            pressedHex = "#DDE5F0",
            textHex = COLOR_BG,
            strokeHex = null,
            heightDp = 56
        ) { callbacks.onUnlock() }
        mainContent.addView(
            payToUnlockBtn,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(ctx, 56))
        )

        val startFocusBtn = iconPillButton(
            ctx = ctx,
            label = "Start Focus Session",
            iconType = SimpleIconType.BOLT,
            fillHex = "#00000000",
            pressedHex = "#1A10B981",
            textHex = COLOR_EMERALD,
            strokeHex = "#A610B981",
            heightDp = 54
        ) { callbacks.onStartFocus() }
        mainContent.addView(
            startFocusBtn,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(ctx, 54)).apply {
                topMargin = dp(ctx, 12)
            }
        )

        val backHomeBtn = TextView(ctx).apply {
            text = "Back to Home"
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor(COLOR_MUTED))
            gravity = Gravity.CENTER
            isClickable = true
            isFocusable = true
            minimumHeight = dp(ctx, 44)
            background = StateListDrawable().apply {
                addState(
                    intArrayOf(android.R.attr.state_pressed),
                    roundedDrawable(ctx, Color.parseColor("#1A2130"), "#00000000", 22)
                )
                addState(intArrayOf(), roundedDrawable(ctx, Color.TRANSPARENT, "#00000000", 22))
            }
            setOnClickListener { callbacks.onBackHome() }
        }
        mainContent.addView(
            backHomeBtn,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(ctx, 44)).apply {
                topMargin = dp(ctx, 6)
            }
        )

        root.addView(
            mainContent,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )

        // ---------------- Dimmed Checkout Sheet Layer ----------------
        val checkoutBackdrop = FrameLayout(ctx).apply {
            setBackgroundColor(Color.parseColor("#99000000"))
            visibility = View.GONE
            isClickable = true
            isFocusable = true
            setOnClickListener {
                if (!showingApprovedFlow && !showingClosing) {
                    showingCheckout = false
                    showingCardPicker = false
                    visibility = View.GONE
                    callbacks.onCloseCheckout()
                }
            }
        }

        val checkoutSheet = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            isClickable = true
            isFocusable = true
            background = topRoundedSheetDrawable(ctx, Color.parseColor(COLOR_SHEET), COLOR_BORDER, 24)
            setPadding(dp(ctx, 20), dp(ctx, 18), dp(ctx, 20), navFallback + dp(ctx, 20))
        }

        // --- Stage 1: Review ---
        val reviewContainer = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }

        val sheetHeader = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val gpayBadge = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = roundedDrawable(ctx, Color.parseColor(COLOR_WHITE), "#00000000", 8)
            setPadding(dp(ctx, 9), dp(ctx, 4), dp(ctx, 9), dp(ctx, 4))
            addView(TextView(ctx).apply {
                text = "G"
                textSize = 15f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(Color.parseColor(COLOR_BLUE))
            })
            addView(TextView(ctx).apply {
                text = " Pay"
                textSize = 14f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(Color.parseColor(COLOR_BG))
            })
        }
        sheetHeader.addView(gpayBadge)
        sheetHeader.addView(TextView(ctx).apply {
            text = "FocusVault Checkout"
            textSize = 16f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor(COLOR_WHITE))
            setPadding(dp(ctx, 10), 0, 0, 0)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        sheetHeader.addView(closeButton(ctx) {
            showingCheckout = false
            showingCardPicker = false
            checkoutBackdrop.visibility = View.GONE
            callbacks.onCloseCheckout()
        })
        reviewContainer.addView(sheetHeader)

        reviewContainer.addView(TextView(ctx).apply {
            text = "ACCESS DURATION"
            textSize = 11f
            typeface = Typeface.DEFAULT_BOLD
            letterSpacing = 0.05f
            setTextColor(Color.parseColor(COLOR_MUTED))
            setPadding(0, dp(ctx, 14), 0, dp(ctx, 8))
        })

        val chipScroll = HorizontalScrollView(ctx).apply {
            isHorizontalScrollBarEnabled = false
            isFillViewport = false
        }
        val chipRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val chipViews = LinkedHashMap<Int, TextView>()
        DURATION_CHIPS.forEachIndexed { index, mins ->
            val chip = TextView(ctx).apply {
                text = "$mins min"
                textSize = 13f
                gravity = Gravity.CENTER
                isClickable = true
                isFocusable = true
                minimumHeight = dp(ctx, 38)
                setPadding(dp(ctx, 14), dp(ctx, 8), dp(ctx, 14), dp(ctx, 8))
                styleDurationChip(ctx, this, selected = mins == 15)
                setOnClickListener { callbacks.onSelectMinutes(mins) }
            }
            chipViews[mins] = chip
            chipRow.addView(
                chip,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(ctx, 38)).apply {
                    if (index > 0) leftMargin = dp(ctx, 8)
                }
            )
        }
        chipScroll.addView(chipRow)
        reviewContainer.addView(chipScroll)

        reviewContainer.addView(divider(ctx, topMarginDp = 14, bottomMarginDp = 12))

        // Interactive Card Selector Row
        val cardRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true
            isFocusable = true
            minimumHeight = dp(ctx, 56)
            setPadding(dp(ctx, 14), dp(ctx, 12), dp(ctx, 14), dp(ctx, 12))
            background = StateListDrawable().apply {
                addState(
                    intArrayOf(android.R.attr.state_pressed),
                    roundedDrawable(ctx, Color.parseColor("#242E42"), COLOR_BLUE, 14)
                )
                addState(
                    intArrayOf(),
                    roundedDrawable(ctx, Color.parseColor(COLOR_ELEVATED), COLOR_BORDER, 14)
                )
            }
            setOnClickListener {
                showingCardPicker = true
                paywallViews?.let { v ->
                    v.reviewContainer.visibility = View.GONE
                    v.cardPickerContainer.visibility = View.VISIBLE
                }
                callbacks.onSelectCard(-1) // Request refresh to populate picker
            }
        }
        val miniCardArt = FrameLayout(ctx)
        cardRow.addView(miniCardArt, LinearLayout.LayoutParams(dp(ctx, 44), dp(ctx, 28)))

        val cardInfoCol = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            isClickable = false
            setPadding(dp(ctx, 12), 0, dp(ctx, 8), 0)
        }
        val cardTitle = TextView(ctx).apply {
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor(COLOR_WHITE))
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            isClickable = false
        }
        val cardBalance = TextView(ctx).apply {
            textSize = 13f
            setTextColor(Color.parseColor(COLOR_EMERALD))
            isClickable = false
        }
        cardInfoCol.addView(cardTitle)
        cardInfoCol.addView(cardBalance)
        cardRow.addView(cardInfoCol, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        cardRow.addView(TextView(ctx).apply {
            text = "›"
            textSize = 22f
            setTextColor(Color.parseColor(COLOR_MUTED))
            isClickable = false
        })
        reviewContainer.addView(cardRow)

        reviewContainer.addView(divider(ctx, topMarginDp = 12, bottomMarginDp = 14))

        // Order Summary Row
        val orderRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val orderIconContainer = FrameLayout(ctx)
        orderRow.addView(orderIconContainer, LinearLayout.LayoutParams(dp(ctx, 40), dp(ctx, 40)))
        bindAppIcon(ctx, orderIconContainer, blockedPackage, appLabel, 40, 10)

        val orderInfo = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(ctx, 12), 0, dp(ctx, 10), 0)
        }
        val orderTitle = TextView(ctx).apply {
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor(COLOR_WHITE))
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        }
        val orderRate = TextView(ctx).apply {
            textSize = 12f
            setTextColor(Color.parseColor(COLOR_MUTED))
        }
        orderInfo.addView(orderTitle)
        orderInfo.addView(orderRate)
        orderRow.addView(orderInfo, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        val orderTotal = TextView(ctx).apply {
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            fontFeatureSettings = "tnum"
            setTextColor(Color.parseColor(COLOR_WHITE))
        }
        orderRow.addView(orderTotal)
        reviewContainer.addView(orderRow)

        val errorView = TextView(ctx).apply {
            textSize = 12f
            setTextColor(Color.parseColor(COLOR_CRIMSON))
            visibility = View.GONE
            setPadding(0, dp(ctx, 10), 0, 0)
        }
        reviewContainer.addView(errorView)

        val payButton = TextView(ctx).apply {
            textSize = 16f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            isClickable = true
            isFocusable = true
            minimumHeight = dp(ctx, 54)
            setOnClickListener { if (isEnabled) callbacks.onPay() }
        }
        reviewContainer.addView(
            payButton,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(ctx, 54)).apply {
                topMargin = dp(ctx, 18)
            }
        )
        checkoutSheet.addView(reviewContainer)

        // --- Stage 1b: Choose payment method sub-view ---
        val cardPickerContainer = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }
        val pickerHeader = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val pickerBackBtn = FrameLayout(ctx).apply {
            isClickable = true
            isFocusable = true
            background = StateListDrawable().apply {
                addState(
                    intArrayOf(android.R.attr.state_pressed),
                    roundedDrawable(ctx, Color.parseColor("#263044"), "#00000000", 20)
                )
                addState(intArrayOf(), roundedDrawable(ctx, Color.TRANSPARENT, "#00000000", 20))
            }
            addView(
                SimpleIconView(ctx, SimpleIconType.ARROW_BACK, Color.parseColor(COLOR_WHITE)),
                FrameLayout.LayoutParams(dp(ctx, 20), dp(ctx, 20), Gravity.CENTER)
            )
            setOnClickListener {
                showingCardPicker = false
                cardPickerContainer.visibility = View.GONE
                reviewContainer.visibility = View.VISIBLE
            }
        }
        pickerHeader.addView(pickerBackBtn, LinearLayout.LayoutParams(dp(ctx, 40), dp(ctx, 40)))
        pickerHeader.addView(TextView(ctx).apply {
            text = "Choose payment method"
            textSize = 16f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor(COLOR_WHITE))
            setPadding(dp(ctx, 6), 0, 0, 0)
        })
        cardPickerContainer.addView(pickerHeader)
        val cardPickerList = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(ctx, 10), 0, dp(ctx, 4))
        }
        cardPickerContainer.addView(cardPickerList)
        checkoutSheet.addView(cardPickerContainer)

        // --- Stage 2: Authenticating ---
        val authContainer = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            visibility = View.GONE
            setPadding(0, dp(ctx, 22), 0, dp(ctx, 14))
        }
        val authIconCircle = FrameLayout(ctx).apply {
            background = roundedDrawable(ctx, Color.parseColor("#263B82F6"), "#00000000", 99)
            addView(
                SimpleIconView(ctx, SimpleIconType.LOCK, Color.parseColor(COLOR_BLUE)),
                FrameLayout.LayoutParams(dp(ctx, 28), dp(ctx, 28), Gravity.CENTER)
            )
        }
        authContainer.addView(authIconCircle, LinearLayout.LayoutParams(dp(ctx, 64), dp(ctx, 64)))
        authContainer.addView(TextView(ctx).apply {
            text = "Waiting for Biometrics..."
            textSize = 16f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor(COLOR_WHITE))
            setPadding(0, dp(ctx, 16), 0, 0)
        })
        val authSummary = TextView(ctx).apply {
            textSize = 13f
            setTextColor(Color.parseColor(COLOR_MUTED))
            gravity = Gravity.CENTER
            setPadding(0, dp(ctx, 6), 0, 0)
        }
        authContainer.addView(authSummary)
        val cancelAuthBtn = TextView(ctx).apply {
            text = "Cancel"
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            isClickable = true
            isFocusable = true
            setPadding(dp(ctx, 26), dp(ctx, 10), dp(ctx, 26), dp(ctx, 10))
            stylePillButton(ctx, this, COLOR_ELEVATED, "#252E42", COLOR_WHITE, COLOR_BORDER, 22)
            setOnClickListener { callbacks.onCancelAuth() }
        }
        authContainer.addView(
            cancelAuthBtn,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(ctx, 42)).apply {
                topMargin = dp(ctx, 18)
            }
        )
        checkoutSheet.addView(authContainer)

        // --- Stage 3/4: Processing → Approved ---
        val statusContainer = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            visibility = View.GONE
            setPadding(0, dp(ctx, 32), 0, dp(ctx, 28))
        }
        val statusSpinner = ProgressBar(ctx).apply {
            isIndeterminate = true
            indeterminateTintList = ColorStateList.valueOf(Color.parseColor(COLOR_BLUE))
        }
        statusContainer.addView(statusSpinner, LinearLayout.LayoutParams(dp(ctx, 54), dp(ctx, 54)))
        val statusCheckCircle = FrameLayout(ctx).apply {
            visibility = View.GONE
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(Color.parseColor(COLOR_EMERALD), Color.parseColor(COLOR_BLUE))
            ).apply { shape = GradientDrawable.OVAL }
            addView(
                SimpleIconView(ctx, SimpleIconType.CHECK, Color.WHITE),
                FrameLayout.LayoutParams(dp(ctx, 34), dp(ctx, 34), Gravity.CENTER)
            )
        }
        statusContainer.addView(statusCheckCircle, LinearLayout.LayoutParams(dp(ctx, 72), dp(ctx, 72)))
        val statusTitle = TextView(ctx).apply {
            text = "Authorizing transaction..."
            textSize = 18f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor(COLOR_WHITE))
            setPadding(0, dp(ctx, 16), 0, 0)
        }
        statusContainer.addView(statusTitle)
        val statusSubtitle = TextView(ctx).apply {
            textSize = 13f
            setTextColor(Color.parseColor(COLOR_MUTED))
            gravity = Gravity.CENTER
            visibility = View.GONE
            setPadding(0, dp(ctx, 6), 0, 0)
        }
        statusContainer.addView(statusSubtitle)
        checkoutSheet.addView(statusContainer)

        checkoutBackdrop.addView(
            checkoutSheet,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM
            )
        )
        root.addView(
            checkoutBackdrop,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )

        // ---------------- Fullscreen Closing State Layer ----------------
        val closingOverlay = FrameLayout(ctx).apply {
            visibility = View.GONE
            setBackgroundColor(Color.parseColor(COLOR_BG))
            setPadding(dp(ctx, 24), statusFallback + dp(ctx, 16), dp(ctx, 24), navFallback + dp(ctx, 24))
        }
        val closingDismiss = closeButton(ctx) {
            val cb = callbacks.onDismissOverlay
            dismiss()
            cb()
        }
        closingOverlay.addView(
            closingDismiss,
            FrameLayout.LayoutParams(dp(ctx, 40), dp(ctx, 40), Gravity.TOP or Gravity.END)
        )
        val closingCard = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            background = roundedDrawable(ctx, Color.parseColor(COLOR_CARD), COLOR_BORDER, 24)
            setPadding(dp(ctx, 28), dp(ctx, 32), dp(ctx, 28), dp(ctx, 32))
            addView(
                ProgressBar(ctx).apply {
                    isIndeterminate = true
                    indeterminateTintList = ColorStateList.valueOf(Color.parseColor(COLOR_EMERALD))
                },
                LinearLayout.LayoutParams(dp(ctx, 44), dp(ctx, 44))
            )
        }
        val closingTitle = TextView(ctx).apply {
            text = "Closing $appLabel..."
            textSize = 18f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor(COLOR_WHITE))
            gravity = Gravity.CENTER
            setPadding(0, dp(ctx, 18), 0, 0)
        }
        val closingSubtitle = TextView(ctx).apply {
            text = "Closing safely and returning you back."
            textSize = 13f
            setTextColor(Color.parseColor(COLOR_MUTED))
            gravity = Gravity.CENTER
            setPadding(0, dp(ctx, 6), 0, 0)
        }
        closingCard.addView(closingTitle)
        closingCard.addView(closingSubtitle)
        closingOverlay.addView(
            closingCard,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER
            )
        )
        root.addView(
            closingOverlay,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )

        // Apply real WindowInsets once attached
        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            val top = maxOf(bars.top, statusFallback)
            val bottom = maxOf(bars.bottom, navFallback)
            mainContent.setPadding(dp(ctx, 24), top + dp(ctx, 20), dp(ctx, 24), bottom + dp(ctx, 22))
            checkoutSheet.setPadding(dp(ctx, 20), dp(ctx, 18), dp(ctx, 20), bottom + dp(ctx, 20))
            closingOverlay.setPadding(dp(ctx, 24), top + dp(ctx, 16), dp(ctx, 24), bottom + dp(ctx, 24))
            insets
        }

        return FullscreenPaywallViews(
            root = root,
            mainContent = mainContent,
            balanceValue = balanceValue,
            heroIconContainer = heroIconContainer,
            heroAppName = heroAppName,
            heroRate = heroRate,
            checkoutBackdrop = checkoutBackdrop,
            checkoutSheet = checkoutSheet,
            reviewContainer = reviewContainer,
            chipViews = chipViews,
            cardRow = cardRow,
            miniCardArt = miniCardArt,
            cardTitle = cardTitle,
            cardBalance = cardBalance,
            orderIconContainer = orderIconContainer,
            orderTitle = orderTitle,
            orderRate = orderRate,
            orderTotal = orderTotal,
            errorView = errorView,
            payButton = payButton,
            cardPickerContainer = cardPickerContainer,
            cardPickerList = cardPickerList,
            authContainer = authContainer,
            authSummary = authSummary,
            statusContainer = statusContainer,
            statusSpinner = statusSpinner,
            statusCheckCircle = statusCheckCircle,
            statusTitle = statusTitle,
            statusSubtitle = statusSubtitle,
            closingOverlay = closingOverlay,
            closingTitle = closingTitle,
            closingSubtitle = closingSubtitle
        )
    }

    private fun bindCardPicker(
        ctx: Context,
        views: FullscreenPaywallViews,
        cards: List<OverlayCardInfo>,
        selectedCardId: Int,
        availableCredits: Double,
        callbacks: PaywallCallbacks
    ) {
        val signature = "$selectedCardId|${EconomyCalculator.formatCredits(availableCredits)}|" +
            cards.joinToString(",") { "${it.id}:${it.cardName}:${it.last4}:${it.rateMultiplier}:${it.themeStyle}" }
        if (signature == lastCardSignature && views.cardPickerList.childCount == cards.size) return
        lastCardSignature = signature
        views.cardPickerList.removeAllViews()

        cards.forEach { card ->
            val selected = card.id == selectedCardId
            val row = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                isClickable = true
                isFocusable = true
                setPadding(dp(ctx, 14), dp(ctx, 14), dp(ctx, 14), dp(ctx, 14))
                background = roundedDrawable(
                    ctx = ctx,
                    fillColor = Color.parseColor(if (selected) "#243B82F6" else COLOR_ELEVATED),
                    strokeColorHex = if (selected) COLOR_BLUE else COLOR_BORDER,
                    radiusDp = 14
                )
                setOnClickListener {
                    showingCardPicker = false
                    views.cardPickerContainer.visibility = View.GONE
                    views.reviewContainer.visibility = View.VISIBLE
                    callbacks.onSelectCard(card.id)
                }
            }
            val art = FrameLayout(ctx)
            bindMiniCardArt(ctx, art, card.themeStyle)
            row.addView(art, LinearLayout.LayoutParams(dp(ctx, 44), dp(ctx, 28)))

            val col = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(ctx, 12), 0, dp(ctx, 8), 0)
            }
            col.addView(TextView(ctx).apply {
                text = "${card.cardName} •••• ${card.last4}"
                textSize = 15f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(Color.parseColor(COLOR_WHITE))
            })
            col.addView(TextView(ctx).apply {
                text = "${card.rateMultiplier}x Rate • ${EconomyCalculator.formatCredits(availableCredits)} available"
                textSize = 12f
                setTextColor(Color.parseColor(COLOR_MUTED))
            })
            row.addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

            if (selected) {
                val checkBadge = FrameLayout(ctx).apply {
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(Color.parseColor(COLOR_BLUE))
                    }
                    addView(
                        SimpleIconView(ctx, SimpleIconType.CHECK, Color.WHITE),
                        FrameLayout.LayoutParams(dp(ctx, 14), dp(ctx, 14), Gravity.CENTER)
                    )
                }
                row.addView(checkBadge, LinearLayout.LayoutParams(dp(ctx, 22), dp(ctx, 22)))
            }
            views.cardPickerList.addView(
                row,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = dp(ctx, 6)
                    bottomMargin = dp(ctx, 4)
                }
            )
        }
    }

    private fun bindAppIcon(
        ctx: Context,
        container: FrameLayout,
        packageName: String,
        appLabel: String,
        sizeDp: Int,
        radiusDp: Int
    ) {
        if (container.tag == packageName && container.childCount > 0) return
        container.tag = packageName
        container.removeAllViews()
        val drawable: Drawable? = if (packageName.isNotBlank()) {
            try {
                ctx.packageManager.getApplicationIcon(packageName)
            } catch (_: Throwable) {
                null
            }
        } else {
            null
        }
        container.background = roundedDrawable(ctx, Color.parseColor(COLOR_ELEVATED), COLOR_BORDER, radiusDp)
        container.clipToOutline = true
        if (drawable != null) {
            val image = ImageView(ctx).apply {
                setImageDrawable(drawable)
                scaleType = ImageView.ScaleType.FIT_CENTER
                val p = dp(ctx, if (sizeDp >= 60) 6 else 4)
                setPadding(p, p, p, p)
            }
            container.addView(
                image,
                FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            )
        } else {
            container.addView(
                TextView(ctx).apply {
                    text = appLabel.trim().firstOrNull()?.uppercase() ?: "A"
                    textSize = if (sizeDp >= 60) 26f else 16f
                    typeface = Typeface.DEFAULT_BOLD
                    setTextColor(Color.parseColor(COLOR_WHITE))
                    gravity = Gravity.CENTER
                },
                FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            )
        }
    }

    private fun bindMiniCardArt(ctx: Context, container: FrameLayout, themeStyle: String) {
        if (container.tag == themeStyle && container.childCount > 0) return
        container.tag = themeStyle
        container.removeAllViews()
        val colors = if (themeStyle == "GOLD") {
            intArrayOf(Color.parseColor("#F59E0B"), Color.parseColor("#92400E"))
        } else {
            intArrayOf(Color.parseColor("#28354D"), Color.parseColor("#0E1420"))
        }
        container.background = GradientDrawable(GradientDrawable.Orientation.TL_BR, colors).apply {
            cornerRadius = dp(ctx, 6).toFloat()
            setStroke(1, Color.parseColor("#33FFFFFF"))
        }
        container.addView(
            SimpleIconView(ctx, SimpleIconType.CARD, Color.parseColor("#D9FFFFFF")),
            FrameLayout.LayoutParams(dp(ctx, 16), dp(ctx, 16), Gravity.CENTER)
        )
    }

    private fun attachFullscreen(view: View, focusable: Boolean): Boolean {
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
                    val type = WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
                    serviceWm.addView(view, fullscreenLayoutParams(type, focusable))
                    overlayView = view
                    attachedWindowManager = serviceWm
                    overlayType = type
                    isFullscreenAttached = true
                    isCurrentlyFocusable = focusable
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
            val type = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            appWm.addView(view, fullscreenLayoutParams(type, focusable))
            overlayView = view
            attachedWindowManager = appWm
            overlayType = type
            isFullscreenAttached = true
            isCurrentlyFocusable = focusable
            true
        } catch (_: Throwable) {
            false
        }
    }

    private fun attachBottomCard(view: View): Boolean {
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
                    val type = WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
                    serviceWm.addView(view, bottomCardLayoutParams(type))
                    overlayView = view
                    attachedWindowManager = serviceWm
                    overlayType = type
                    isFullscreenAttached = false
                    isCurrentlyFocusable = false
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
            val type = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            appWm.addView(view, bottomCardLayoutParams(type))
            overlayView = view
            attachedWindowManager = appWm
            overlayType = type
            isFullscreenAttached = false
            isCurrentlyFocusable = false
            true
        } catch (_: Throwable) {
            false
        }
    }

    private fun fullscreenLayoutParams(type: Int, focusable: Boolean): WindowManager.LayoutParams {
        val baseFlags = WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS
        val flags = if (focusable) {
            baseFlags
        } else {
            baseFlags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        }
        return WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            type,
            flags,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.FILL
            x = 0
            y = 0
        }
    }

    private fun bottomCardLayoutParams(type: Int): WindowManager.LayoutParams {
        return WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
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

    private fun clearSequenceRunnables() {
        approvedSequenceRunnable?.let { handler.removeCallbacks(it) }
        finishSequenceRunnable?.let { handler.removeCallbacks(it) }
        approvedSequenceRunnable = null
        finishSequenceRunnable = null
    }

    private fun dismissInternal() {
        countdownRunnable?.let { handler.removeCallbacks(it) }
        countdownRunnable = null
        clearSequenceRunnables()
        val view = overlayView
        val wm = attachedWindowManager
        overlayView = null
        attachedWindowManager = null
        isFullscreenAttached = false
        isCurrentlyFocusable = false
        paywallViews = null
        paywallCallbacks = null
        showingCheckout = false
        showingCardPicker = false
        showingClosing = false
        showingApprovedFlow = false
        lastCardSignature = ""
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

    private fun iconPillButton(
        ctx: Context,
        label: String,
        iconType: SimpleIconType,
        fillHex: String,
        pressedHex: String,
        textHex: String,
        strokeHex: String?,
        heightDp: Int,
        onClick: () -> Unit
    ): LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER
        isClickable = true
        isFocusable = true
        minimumHeight = dp(ctx, heightDp)
        val radius = dp(ctx, heightDp / 2).toFloat()
        val normal = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radius
            setColor(Color.parseColor(fillHex))
            if (strokeHex != null) setStroke(dp(ctx, 1).coerceAtLeast(1), Color.parseColor(strokeHex))
        }
        val pressed = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radius
            setColor(Color.parseColor(pressedHex))
            if (strokeHex != null) setStroke(dp(ctx, 1).coerceAtLeast(1), Color.parseColor(strokeHex))
        }
        background = StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_pressed), pressed)
            addState(intArrayOf(), normal)
        }
        addView(
            SimpleIconView(ctx, iconType, Color.parseColor(textHex)),
            LinearLayout.LayoutParams(dp(ctx, 20), dp(ctx, 20)).apply { rightMargin = dp(ctx, 8) }
        )
        addView(TextView(ctx).apply {
            text = label
            textSize = 16f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor(textHex))
            isClickable = false
        })
        setOnClickListener { onClick() }
    }

    private fun stylePillButton(
        ctx: Context,
        view: TextView,
        fillHex: String,
        pressedHex: String,
        textHex: String,
        strokeHex: String?,
        radiusDp: Int
    ) {
        view.setTextColor(Color.parseColor(textHex))
        val normal = roundedDrawable(ctx, Color.parseColor(fillHex), strokeHex ?: "#00000000", radiusDp)
        val pressed = roundedDrawable(ctx, Color.parseColor(pressedHex), strokeHex ?: "#00000000", radiusDp)
        view.background = StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_pressed), pressed)
            addState(intArrayOf(), normal)
        }
    }

    private fun styleDurationChip(ctx: Context, view: TextView, selected: Boolean) {
        view.setTextColor(Color.parseColor(if (selected) COLOR_WHITE else COLOR_MUTED))
        view.typeface = if (selected) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        val normal = roundedDrawable(
            ctx,
            Color.parseColor(if (selected) COLOR_BLUE else COLOR_ELEVATED),
            if (selected) COLOR_BLUE else COLOR_BORDER,
            10
        )
        val pressed = roundedDrawable(
            ctx,
            Color.parseColor(if (selected) "#2563EB" else "#252E42"),
            if (selected) COLOR_BLUE else "#3B4A66",
            10
        )
        view.background = StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_pressed), pressed)
            addState(intArrayOf(), normal)
        }
    }

    private fun closeButton(ctx: Context, onClick: () -> Unit): TextView = TextView(ctx).apply {
        text = "×"
        textSize = 22f
        gravity = Gravity.CENTER
        isClickable = true
        isFocusable = true
        contentDescription = "Close"
        setTextColor(Color.parseColor(COLOR_MUTED))
        background = StateListDrawable().apply {
            addState(
                intArrayOf(android.R.attr.state_pressed),
                roundedDrawable(ctx, Color.parseColor("#263044"), "#00000000", 20)
            )
            addState(intArrayOf(), roundedDrawable(ctx, Color.TRANSPARENT, "#00000000", 20))
        }
        layoutParams = LinearLayout.LayoutParams(dp(ctx, 40), dp(ctx, 40))
        setPadding(0, 0, 0, 0)
        setOnClickListener { onClick() }
    }

    private fun divider(ctx: Context, topMarginDp: Int, bottomMarginDp: Int): View = View(ctx).apply {
        setBackgroundColor(Color.parseColor(COLOR_BORDER))
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            dp(ctx, 1).coerceAtLeast(1)
        ).apply {
            topMargin = dp(ctx, topMarginDp)
            bottomMargin = dp(ctx, bottomMarginDp)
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
        if (strokeColorHex != "#00000000") {
            setStroke(dp(ctx, 1).coerceAtLeast(1), Color.parseColor(strokeColorHex))
        }
    }

    private fun topRoundedSheetDrawable(
        ctx: Context,
        fillColor: Int,
        strokeColorHex: String,
        radiusDp: Int
    ): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        val r = dp(ctx, radiusDp).toFloat()
        cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
        setColor(fillColor)
        setStroke(dp(ctx, 1).coerceAtLeast(1), Color.parseColor(strokeColorHex))
    }

    private fun getDimenPx(ctx: Context, name: String, fallback: Int): Int {
        val id = ctx.resources.getIdentifier(name, "dimen", "android")
        return if (id > 0) ctx.resources.getDimensionPixelSize(id) else fallback
    }

    private fun dp(ctx: Context, value: Int): Int =
        (value * ctx.resources.displayMetrics.density).toInt()

    private enum class SimpleIconType { LOCK, CARD, BOLT, CHECK, ARROW_BACK }

    private class LockOrAlertDotView(context: Context, private val dotColor: Int) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = dotColor
            style = Paint.Style.FILL
        }

        override fun onDraw(canvas: Canvas) {
            val cx = width / 2f
            val cy = height / 2f
            canvas.drawCircle(cx, cy, minOf(cx, cy), paint)
        }
    }

    private class SimpleIconView(
        context: Context,
        private val type: SimpleIconType,
        private val tintColor: Int
    ) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = tintColor
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = tintColor
            style = Paint.Style.FILL
        }
        private val path = Path()

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return
            when (type) {
                SimpleIconType.LOCK -> {
                    paint.strokeWidth = w * 0.11f
                    val shackle = RectF(w * 0.28f, h * 0.12f, w * 0.72f, h * 0.54f)
                    canvas.drawArc(shackle, 180f, 180f, false, paint)
                    canvas.drawLine(w * 0.28f, h * 0.33f, w * 0.28f, h * 0.48f, paint)
                    canvas.drawLine(w * 0.72f, h * 0.33f, w * 0.72f, h * 0.48f, paint)
                    val body = RectF(w * 0.18f, h * 0.45f, w * 0.82f, h * 0.88f)
                    canvas.drawRoundRect(body, w * 0.12f, w * 0.12f, fillPaint)
                }
                SimpleIconType.CARD -> {
                    paint.strokeWidth = w * 0.09f
                    val rect = RectF(w * 0.08f, h * 0.2f, w * 0.92f, h * 0.8f)
                    canvas.drawRoundRect(rect, w * 0.1f, w * 0.1f, paint)
                    canvas.drawLine(w * 0.1f, h * 0.4f, w * 0.9f, h * 0.4f, paint)
                    canvas.drawLine(w * 0.22f, h * 0.62f, w * 0.48f, h * 0.62f, paint)
                }
                SimpleIconType.BOLT -> {
                    path.reset()
                    path.moveTo(w * 0.56f, h * 0.08f)
                    path.lineTo(w * 0.2f, h * 0.56f)
                    path.lineTo(w * 0.48f, h * 0.56f)
                    path.lineTo(w * 0.42f, h * 0.92f)
                    path.lineTo(w * 0.8f, h * 0.44f)
                    path.lineTo(w * 0.52f, h * 0.44f)
                    path.close()
                    canvas.drawPath(path, fillPaint)
                }
                SimpleIconType.CHECK -> {
                    paint.strokeWidth = w * 0.13f
                    path.reset()
                    path.moveTo(w * 0.16f, h * 0.54f)
                    path.lineTo(w * 0.4f, h * 0.78f)
                    path.lineTo(w * 0.84f, h * 0.26f)
                    canvas.drawPath(path, paint)
                }
                SimpleIconType.ARROW_BACK -> {
                    paint.strokeWidth = w * 0.11f
                    path.reset()
                    path.moveTo(w * 0.62f, h * 0.2f)
                    path.lineTo(w * 0.28f, h * 0.5f)
                    path.lineTo(w * 0.62f, h * 0.8f)
                    canvas.drawPath(path, paint)
                    canvas.drawLine(w * 0.3f, h * 0.5f, w * 0.8f, h * 0.5f, paint)
                }
            }
        }
    }

    private companion object {
        val DURATION_CHIPS = listOf(1, 5, 15, 30, 60)

        const val COLOR_BG = "#0B1117"
        const val COLOR_CARD = "#111A24"
        const val COLOR_SHEET = "#121722"
        const val COLOR_ELEVATED = "#1A2130"
        const val COLOR_BORDER = "#263044"
        const val COLOR_MUTED = "#8B95A9"
        const val COLOR_WHITE = "#F4F7FB"
        const val COLOR_EMERALD = "#10B981"
        const val COLOR_BLUE = "#3B82F6"
        const val COLOR_AMBER = "#F59E0B"
        const val COLOR_CRIMSON = "#EF4444"
    }
}
