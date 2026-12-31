package com.focusvault.wallet.ui.focus

import android.app.Application
import android.content.Context
import android.os.SystemClock
import android.provider.Settings
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.focusvault.wallet.FocusVaultApp
import com.focusvault.wallet.data.local.entity.WalletEntity
import com.focusvault.wallet.data.repository.InstalledAppInfo
import com.focusvault.wallet.domain.DeepFocusAllowlist
import com.focusvault.wallet.domain.PermissionChecker
import com.focusvault.wallet.domain.SettingsLockPolicy
import com.focusvault.wallet.service.FocusForegroundService
import com.focusvault.wallet.service.FocusSessionCoordinator
import com.focusvault.wallet.service.FocusSessionState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class FocusViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as FocusVaultApp
    private val repository = app.walletRepository

    val sessionState: StateFlow<FocusSessionState> = FocusSessionCoordinator.state

    val walletState: StateFlow<WalletEntity> = repository.walletFlow.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000L),
        initialValue = WalletEntity()
    )

    private val _selectedMinutes = MutableStateFlow(25)
    val selectedMinutes: StateFlow<Int> = _selectedMinutes.asStateFlow()

    private val _strictAppLock = MutableStateFlow(true)
    val strictAppLock: StateFlow<Boolean> = _strictAppLock.asStateFlow()

    private val _motionDetection = MutableStateFlow(false)
    val motionDetection: StateFlow<Boolean> = _motionDetection.asStateFlow()

    private val _allowedApps = MutableStateFlow<Set<String>>(DeepFocusAllowlist.getAllowedApps(app))
    val allowedApps: StateFlow<Set<String>> = _allowedApps.asStateFlow()

    private val _installedApps = MutableStateFlow<List<InstalledAppInfo>>(emptyList())
    val installedApps: StateFlow<List<InstalledAppInfo>> = _installedApps.asStateFlow()

    val blockedPackages: StateFlow<Set<String>> = repository.blockedAppsFlow
        .map { list -> list.map { it.packageName }.toSet() }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000L), emptySet())

    val settingsLockActive: StateFlow<Boolean> = repository.settingsLockFlow
        .map { state ->
            val bootCount = try {
                Settings.Global.getInt(app.contentResolver, Settings.Global.BOOT_COUNT, 0)
            } catch (_: Throwable) {
                0
            }
            SettingsLockPolicy.isLockActive(
                state,
                System.currentTimeMillis(),
                SystemClock.elapsedRealtime(),
                bootCount
            )
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000L), false)

    private val _accessibilityEnabled = MutableStateFlow(PermissionChecker.isAccessibilityEnabled(app))
    val accessibilityEnabled: StateFlow<Boolean> = _accessibilityEnabled.asStateFlow()

    init {
        viewModelScope.launch {
            _installedApps.value = app.installedAppsRepository.getLaunchableApps()
        }
    }

    fun refreshAllowlistState() {
        _allowedApps.value = DeepFocusAllowlist.getAllowedApps(app)
        _accessibilityEnabled.value = PermissionChecker.isAccessibilityEnabled(app)
        viewModelScope.launch {
            _installedApps.value = app.installedAppsRepository.getLaunchableApps()
        }
    }

    fun addAllowedApp(packageName: String): Boolean {
        if (sessionState.value is FocusSessionState.Running) return false
        if (settingsLockActive.value) return false
        if (packageName in blockedPackages.value) return false
        val added = DeepFocusAllowlist.addAllowedApp(app, packageName)
        if (added) _allowedApps.value = DeepFocusAllowlist.getAllowedApps(app)
        return added
    }

    fun removeAllowedApp(packageName: String) {
        if (sessionState.value is FocusSessionState.Running) return
        DeepFocusAllowlist.removeAllowedApp(app, packageName)
        _allowedApps.value = DeepFocusAllowlist.getAllowedApps(app)
    }

    fun selectMinutes(minutes: Int) {
        _selectedMinutes.value = minutes.coerceIn(5, 120)
    }

    fun setStrictAppLock(enabled: Boolean) {
        _strictAppLock.value = enabled
    }

    fun setMotionDetection(enabled: Boolean) {
        _motionDetection.value = enabled
    }

    fun startSession(context: Context) {
        app.feedbackManager.triggerLightTapHaptic()
        FocusForegroundService.start(
            context = context,
            durationMinutes = _selectedMinutes.value,
            strictAppLock = _strictAppLock.value,
            motionDetection = _motionDetection.value,
            creditsPerMinute = walletState.value.creditsPerFocusMinute
        )
    }

    fun cancelSession(context: Context) {
        FocusForegroundService.cancel(context)
    }

    fun revealAndClaimCoupon() {
        val current = sessionState.value
        if (current !is FocusSessionState.ClaimableCoupon || current.revealed) return
        FocusSessionCoordinator.markCouponRevealed()
        app.feedbackManager.triggerCouponRevealHaptic()
        viewModelScope.launch {
            val cards = repository.cardsFlow.firstOrNull().orEmpty()
            val selectedLast4 = cards.firstOrNull { it.isSelected }?.last4 ?: "4092"
            repository.recordFocusCompletion(
                durationMinutes = current.durationMinutes,
                baseCredits = current.baseCredits,
                bonusCredits = current.bonusCredits,
                cardLast4 = selectedLast4
            )
        }
    }

    fun resetSessionToIdle() {
        FocusSessionCoordinator.resetToIdle()
    }
}
