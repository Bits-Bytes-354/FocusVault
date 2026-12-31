# --- Room: database, entities, DAOs, converters, generated implementations ---
-keepattributes Signature, InnerClasses, EnclosingMethod, RuntimeVisibleAnnotations, AnnotationDefault
-keep class * extends androidx.room.RoomDatabase { *; }
-keep class com.focusvault.wallet.data.local.FocusVaultDatabase { *; }
-keep class com.focusvault.wallet.data.local.FocusVaultDatabase_Impl { *; }
-keep class com.focusvault.wallet.data.local.dao.** { *; }
-keep class com.focusvault.wallet.data.local.dao.*_Impl { *; }
-keep class com.focusvault.wallet.data.local.entity.** { *; }
-keep class com.focusvault.wallet.data.local.Converters { *; }
-keepclassmembers enum com.focusvault.wallet.data.local.entity.TransactionType {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}

# --- Jetpack Compose & Navigation ---
-keepclasseswithmembers class * {
    @androidx.compose.runtime.Composable <methods>;
}
-keep class com.focusvault.wallet.ui.** { *; }

# --- Manifest-declared components & application class ---
# AccessibilityService, NotificationListenerService, DeviceAdminReceiver,
# TileService, FocusForegroundService, LockActivity, MainActivity
-keep class com.focusvault.wallet.FocusVaultApp { *; }
-keep class com.focusvault.wallet.MainActivity { *; }
-keep class com.focusvault.wallet.ui.lock.LockActivity { *; }
-keep class com.focusvault.wallet.service.** { *; }
