# RemoteMonitor Host (:androidApp) R8 / ProGuard keep rules

# Preserve line numbers for actionable crash diagnostics
-keepattributes SourceFile,LineNumberTable,Signature,InnerClasses,EnclosingMethod

# SQLCipher for Android (JNI callbacks and native bridge classes)
-keep class net.zetetic.** { *; }
-keep class net.sqlcipher.** { *; }
-dontwarn net.zetetic.**

# ONNX Runtime Android (JNI entrypoints)
-keep class ai.onnxruntime.** { *; }
-dontwarn ai.onnxruntime.**

# Google Tink (Android Keystore + AEAD keyset proto reflection)
-keep class com.google.crypto.tink.** { *; }
-dontwarn com.google.crypto.tink.**

# Google ML Kit (vision detectors & Play Services bridges)
-keep class com.google.mlkit.** { *; }
-keep class com.google.android.gms.vision.** { *; }
-dontwarn com.google.mlkit.**

# SQLDelight generated database & adapters
-keep class com.shamim.remotemonitor.family.db.** { *; }
-keep class app.cash.sqldelight.** { *; }

# Keep Android service/activity entrypoints referenced from manifest
-keep class com.shamim.remotemonitor.App { *; }
-keep class com.shamim.remotemonitor.MainActivity { *; }
-keep class com.shamim.remotemonitor.host.HostMonitorService { *; }
-keep class com.shamim.remotemonitor.host.KonnectedKeepAliveAccessibilityService { *; }
-keep class com.shamim.remotemonitor.host.KonnectedDeviceAdminReceiver { *; }
-keep class com.shamim.remotemonitor.host.BootCompletedReceiver { *; }
-keep class com.shamim.remotemonitor.host.PowerBroadcastReceiver { *; }
