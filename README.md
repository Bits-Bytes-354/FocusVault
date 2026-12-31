# FocusVault — Screen Time Wallet (`v1.1.0`)

**FocusVault** is a 100% offline-first Android screen-time wallet and app blocker built with **Kotlin** and **Jetpack Compose (Material 3)**. Instead of relying on willpower or cloud accounts, FocusVault turns distracting apps into pay-per-minute luxuries backed by credits you earn through distraction-free focus sessions.

> **Privacy & Philosophy:** Zero cloud sync, zero analytics, zero accounts, zero leaderboards, and **no `INTERNET` permission**. Every credit balance, transaction, focus timer, and app-blocking check runs strictly on-device.

**Download the signed release:** [Latest GitHub Release](https://github.com/Bits-Bytes-354/FocusVault/releases/latest) · `FocusVault-v1.1.0.apk` (with `.apk.sha256` checksum)

---

## What's New in v1.1.0

- **4-tab layout:** **Wallet / Focus / Blocker / Settings** — no nested tabs, dedicated Settings screen for permissions & troubleshooting.
- **Block Lock:** global, tightening-only lock (up to 10 days) with optional paid early unlock (min `25.00 CR`, no upper fee cap); anti-clock-cheat via monotonic elapsed time and boot count.
- **Targeted Media Blocking:** read-free Notification Access pauses **only** the blocked app's media; optional force-pause fallback when no media session is found.
- **Floating / PiP Window Shield:** fullscreen shield over OnePlus Flexible Window, Samsung Pop-up View, Xiaomi floating windows, and PiP, with `Close Window` / `Pay to Unlock` and automatic anti-stuck watchdog.
- **Deep Focus Allowed Apps:** up to 5 study apps (launchers excluded), plus a 5-second grace warning on leaving for any non-allowed app.
- **Tamper Protection:** optional always-on guard for FocusVault's Android settings/admin pages; locked ON during Block Lock or Deep Focus.
- **Smooth cached app icons:** process-wide `LruCache` + off-main-thread decoding removes icon flicker and list lag.

---

## Core Features

- **Virtual Credit Card Ledger:** Interactive 3D-flippable virtual cards (*Focus Debit •••• 4092* and *Emergency Reserve •••• 8814*) showing **Earned | Spent | Available**, date-grouped transactions with tap-to-open receipts, and a `15.00 CR` welcome bonus.
- **Asymmetric Per-App Rates:** Set each blocked app's unlock cost individually (`0.50 CR` to `10.00 CR/min`); adding apps to the Blocker is free, removing one costs `25.00 CR`.
- **Biometric Checkout Sheet:** Multi-stage Material 3 sheet inspired by Google Pay — duration selector, card switcher, native `BiometricPrompt`, animated confirmation with haptics and a synthesized chime, and instant unlock.
- **Early Re-Lock Refunds:** Re-lock an unlocked app early from the Wallet banner for a pro-rata credit refund.
- **Monotonic Focus Timer + Anti-Cheat:** Foreground service (`FOREGROUND_SERVICE_SPECIAL_USE`) backed by `SystemClock.elapsedRealtime()` so system clock changes cannot cheat the timer; optional **Strict App Lock** and **Motion Detection** (5-second warning before forfeiture).
- **Post-Session Reward Coupons:** Tap/swipe-to-reveal foil coupon awarding `+10%` to `+30%` bonus (minimum `+2.00 CR`; max 2 coupons/day).
- **Instant Accessibility Blocker:** Intercepts window events to present `LockActivity` when a blocked app opens, schedules exact expiration re-locks, and pauses blocked-app media/PiP.
- **Quick Settings Tile:** Glance at your credit balance and jump straight into **Quick Withdraw**.

---

## Setup Guide (Android 10 / API 26 – latest)

1. Install `FocusVault-v1.1.0.apk` from [GitHub Releases](https://github.com/Bits-Bytes-354/FocusVault/releases/latest) and allow installation from unknown sources if prompted.
2. Open **FocusVault → Settings** and enable:
   - **Accessibility Service** *(required for blocking)* — `"FocusVault App Blocker"`.
   - **Display Over Other Apps** *(required for the lock screen / shield)*.
   - **Battery Optimization Exemption** *(keeps blocker and focus timer alive)*.
   - **Notification Access** *(optional; targeted media pausing — without it, audio fallback pauses all audio)*.
   - **Uninstall Lock / Device Admin** *(optional)* and **Timer Notifications** *(optional)*.
3. If you use **Block Lock**, tap **Blocker → Lock** to configure duration, early-unlock buyout, and tightening-only rules.

### Android 13+ Restricted Settings (sideloaded APKs)
1. Try turning on Accessibility / Notification Access.
2. Open **Android Settings → Apps → See all apps → FocusVault → ⋮ (three dots) → Allow restricted settings** (confirm with PIN/biometrics).
3. Return to **FocusVault → Settings** and toggle the services **On**.

### Battery & background tips by brand
- **OnePlus / OPPO / realme:** Allow background activity, Allow auto-launch, Lock in Recents, and disable *"Pause app activity if unused"*.
- **Xiaomi / Redmi / POCO:** Enable Autostart and set Battery saver to *"No restrictions"*.
- **Samsung:** Set Battery to *"Unrestricted"* and add FocusVault to *"Never sleeping apps"*.
- **Pixel / others:** Set Battery to *"Unrestricted"*.

The **Settings → Troubleshooting & Battery Guide** shows steps tailored to your device's manufacturer.

---

## Privacy & Offline Transparency

FocusVault declares **exactly these 8 permissions** in `AndroidManifest.xml`; **`android.permission.INTERNET` is NOT declared**:

| Permission | Why it is used |
| --- | --- |
| `FOREGROUND_SERVICE` | Runs the monotonic Deep Focus timer. |
| `FOREGROUND_SERVICE_SPECIAL_USE` | Declares the `specialUse` foreground service subtype for focus anti-cheat tracking. |
| `POST_NOTIFICATIONS` | Live focus countdown and ongoing session notification. |
| `SYSTEM_ALERT_WINDOW` | Fallback `TYPE_APPLICATION_OVERLAY` for the lock/shield UI. |
| `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` | Battery exemption prompt so blocking stays reliable. |
| `VIBRATE` | Haptic feedback for checkout, coupons, and warnings. |
| `USE_BIOMETRIC` | `BiometricPrompt` checkout authentication. |
| `QUERY_ALL_PACKAGES` | Lists installed apps and resolves launchers/dialers/settings packages for the Blocker and Allowed Apps picker. |

**Accessibility & Notification Access details:**
- `canRetrieveWindowContent="true"` is required to read the foreground package name and to locate a close/dismiss button on a blocked app's floating window. FocusVault does not export or transmit window contents.
- `canPerformGestures="true"` enables a best-effort single tap/swipe to close OEM floating windows or dismiss PiP.
- `TYPE_ACCESSIBILITY_OVERLAY` is used by `BlockerOverlayController` so the fullscreen paywall shield and grace warning sit above OnePlus/Samsung/Xiaomi floating windows and work even without `SYSTEM_ALERT_WINDOW` (obtained from the `AccessibilityService` instance itself, never `applicationContext`).
- `FocusMediaNotificationListener` is a **read-free** `NotificationListenerService`: it never reads, stores, or logs notification text, titles, or contents. It exists solely to unlock `MediaSessionManager.getActiveSessions` so `MediaStopper` can pause **only** the blocked app's media sessions.

Room database (**version 2**, explicit `MIGRATION_1_2`, `exportSchema = true`) and all preferences stay on-device. `android:allowBackup="false"`.

---

## Known Limitations

- **Non-root bypasses:** Android **Clear Data**, **Safe Mode**, and **ADB** can bypass Block Lock, Device Admin, and Tamper Protection on non-rooted phones. Tamper Protection is a friction layer, not a hardware lockdown.
- **Android 17 Advanced Protection Mode** restricts Accessibility services that are not screen readers. FocusVault **never spoofs `isAccessibilityTool`**; if Advanced Protection Mode blocks it, blocking features will not work until Accessibility is permitted.
- **Google's 2027 Android Developer Verification** rollout will require verified developer identity for sideloaded apps on certified devices. A free **Limited Distribution** developer account covers up to **50 devices**, or you can install via **ADB / the Advanced Flow**. This project does not bypass verification requirements.

---

## Building From Source

### Prerequisites
- **JDK 17+** (tested with JDK 17 and 21)
- **Android SDK** with **Platform 35** and **Build-Tools 35.0.0**

```bash
git clone https://github.com/Bits-Bytes-354/FocusVault.git
cd FocusVault
./gradlew testDebugUnitTest assembleDebug
```
Debug APK: `app/build/outputs/apk/debug/app-debug.apk`.

### Side-by-Side QA Build
`assembleQa` builds a separate `io.github.bitsbytes354.focusvault.qa` app with an **amber QA launcher icon**, `"FocusVault QA"` label, `QA_MODE = true`, `1000.0 CR` starting balance, a **`+500 CR (QA)`** top-up button, and a **QA Diagnostics** log viewer:

```bash
./gradlew assembleQa
```
QA APK: `app/build/outputs/apk/qa/app-qa.apk`. Can be installed alongside release/debug builds.

### Signed Release Build
If `keystore.properties` is absent, `assembleRelease` falls back to **debug signing** so contributors can still test minified R8 release builds. To sign with your own key, create a gitignored `keystore.properties` in the project root:

```properties
storeFile=focusvault-release.jks
storePassword=your-store-password
keyAlias=focusvault
keyPassword=your-key-password
```
Then run `./gradlew assembleRelease` (output: `app/build/outputs/apk/release/app-release.apk`). Tagged `v*` releases are built and signed by `.github/workflows/release.yml` using repository secrets and publish the APK plus a `.sha256` checksum; `.github/workflows/android-ci.yml` runs unit tests plus debug, QA, and release builds on every push/PR to `main`.

### Tech Stack
MVVM + Clean Architecture (`data`, `domain`, `service`, `ui`) using Kotlin, Jetpack Compose Material 3, Navigation Compose, Room with KSP, `BiometricPrompt`, `AccessibilityService`, `NotificationListenerService`, `ForegroundService`, `DeviceAdminReceiver`, `TileService`, and `SensorManager`.

---

## Credits & License

This is a fork of [`voidfrz/FocusVault`](https://github.com/voidfrz/FocusVault), originally licensed under the [MIT License](LICENSE). All credit for the original architecture and core implementation goes to the upstream author.

Licensed under the [MIT License](LICENSE).
