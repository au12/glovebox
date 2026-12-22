# Manifest-referenced components (services/receivers/workers) are kept automatically.
# WorkManager instantiates workers reflectively by class name.
-keep class com.au12.glovebox.upload.** extends androidx.work.ListenableWorker { <init>(...); }
-keep class com.au12.glovebox.sync.** extends androidx.work.ListenableWorker { <init>(...); }
-keep class com.au12.glovebox.canary.** extends androidx.work.ListenableWorker { <init>(...); }

# CANary's engine (native) looks these up by name: the transport's methods, HttpResult's fields and
# CanaryNative's native methods.
-keep class com.au12.glovebox.canary.CanaryTransport { *; }
-keep class * extends com.au12.glovebox.canary.CanaryTransport { *; }
-keep class com.au12.glovebox.canary.HttpResult { *; }
-keepclasseswithmembernames class com.au12.glovebox.canary.CanaryNative { native <methods>; }

# The code is public, so hiding names gains nothing, and a crash in someone's report has to say where it was.
-dontobfuscate
-keepattributes SourceFile,LineNumberTable
