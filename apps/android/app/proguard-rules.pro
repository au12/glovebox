# Manifest-referenced components (services/receivers/workers) are kept automatically.
# WorkManager instantiates workers reflectively by class name.
-keep class com.au12.glovebox.upload.** extends androidx.work.ListenableWorker { <init>(...); }
