# RemoteMonitor Viewer (:viewerApp) R8 / ProGuard keep rules

# Preserve line numbers for actionable crash diagnostics
-keepattributes SourceFile,LineNumberTable,Signature,InnerClasses,EnclosingMethod

# SQLCipher for Android (JNI callbacks and native bridge classes)
-keep class net.zetetic.** { *; }
-keep class net.sqlcipher.** { *; }
-dontwarn net.zetetic.**

# ONNX Runtime Android (JNI entrypoints for Silero VAD & speaker embeddings)
-keep class ai.onnxruntime.** { *; }
-dontwarn ai.onnxruntime.**

# Google Tink (Android Keystore + AEAD keyset proto reflection)
-keep class com.google.crypto.tink.** { *; }
-dontwarn com.google.crypto.tink.**

# SQLDelight generated database & adapters
-keep class com.shamim.remotemonitor.family.db.** { *; }
-keep class app.cash.sqldelight.** { *; }

# Kotlinx Serialization (@Serializable navigation routes & wire payloads)
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** { *** Companion; }
-keepclasseswithmembers class kotlinx.serialization.json.** { kotlinx.serialization.KSerializer serializer(...); }
-keep,includedescriptorclasses class com.shamim.remotemonitor.**$$serializer { *; }
-keepclassmembers class com.shamim.remotemonitor.** { *** Companion; }
-keepclasseswithmembers class com.shamim.remotemonitor.** { kotlinx.serialization.KSerializer serializer(...); }

# Keep Android service/activity entrypoints referenced from manifest
-keep class com.shamim.remotemonitor.viewer.ViewerApplication { *; }
-keep class com.shamim.remotemonitor.viewer.ViewerMainActivity { *; }
-keep class com.shamim.remotemonitor.viewer.ViewerWatchdogService { *; }
-keep class com.shamim.remotemonitor.viewer.widget.KonnectedStatusWidgetReceiver { *; }
-keep class * implements androidx.glance.appwidget.action.ActionCallback { public <init>(); }
