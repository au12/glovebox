package com.au12.glovebox.sync

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.au12.glovebox.api.GloveboxClient
import com.au12.glovebox.data.EventLog
import com.au12.glovebox.data.Garage
import com.au12.glovebox.data.GarageData
import com.au12.glovebox.data.LiveStatus
import com.au12.glovebox.data.Outbox
import com.au12.glovebox.data.Settings
import com.au12.glovebox.data.TripPhase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Keeps the garage, what's due, notes, documents and the CANary guide on the phone. Runs when the app
 * opens, after something is added, and every six hours; never while a drive is in progress, so it
 * stays off the network while Android Auto is in use.
 */
class SyncWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val settings = Settings.get(applicationContext).current
        if (!settings.signedIn) return@withContext Result.success()
        if (LiveStatus.current.phase == TripPhase.ACTIVE) return@withContext Result.success()
        val garage = Garage.get(applicationContext)
        val client = GloveboxClient(settings)
        try {
            Outbox.get(applicationContext).flush(client)
            val text = client.sync(garage.current.version.ifBlank { null })
            if (text != null) garage.store(text) else garage.touched()
            if (garage.current.canaryOnServer) refreshGuide(applicationContext, client)
            if (settings.offlineDocs) fetchDocuments(applicationContext, client, garage.current)
            // Drives CANary recorded on the phone that haven't gone up yet.
            com.au12.glovebox.canary.PhoneCanary.start(applicationContext)
            Result.success()
        } catch (e: GloveboxClient.HttpError) {
            garage.lastError.value = e.message
            EventLog.log("Sync failed: ${e.message}")
            if (e.code == 401 || e.code == 403) Result.success() else Result.retry()
        } catch (e: Exception) {
            garage.lastError.value = e.message ?: e.javaClass.simpleName
            if (runAttemptCount < 3) Result.retry() else Result.success()
        }
    }

    companion object {
        private const val ONCE = "sync-now"
        private const val PERIODIC = "sync-periodic"

        fun now(context: Context) {
            val req = OneTimeWorkRequestBuilder<SyncWorker>()
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(ONCE, ExistingWorkPolicy.REPLACE, req)
        }

        fun schedulePeriodic(context: Context) {
            val req = PeriodicWorkRequestBuilder<SyncWorker>(6, TimeUnit.HOURS)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.KEEP, req)
        }

        fun cancel(context: Context) {
            WorkManager.getInstance(context).cancelUniqueWork(ONCE)
            WorkManager.getInstance(context).cancelUniqueWork(PERIODIC)
        }

        fun documentsDir(context: Context) = File(context.filesDir, "documents")
        fun guideFile(context: Context) = File(context.filesDir, "guide.json")

        private fun refreshGuide(context: Context, client: GloveboxClient) {
            runCatching {
                val text = client.guide()
                val f = guideFile(context)
                if (!f.exists() || f.readText() != text) f.writeText(text)
            }
        }

        /** Downloads attachments not yet on the phone, and deletes copies the server no longer lists. */
        private fun fetchDocuments(context: Context, client: GloveboxClient, data: GarageData) {
            val dir = documentsDir(context)
            val wanted = data.vehicles.flatMap { v -> v.documents.flatMap { it.files } + v.notes.flatMap { it.files } }
            val names = wanted.map { it.cacheName() }.toSet()
            dir.listFiles()?.filter { it.name !in names && !it.name.endsWith(".part") }?.forEach { it.delete() }
            for (f in wanted) {
                if (LiveStatus.current.phase == TripPhase.ACTIVE) return
                val target = File(dir, f.cacheName())
                if (target.exists() && target.length() > 0) continue
                runCatching { client.download(f.url, target) }.onFailure { EventLog.log("Document ${f.name} not downloaded: ${it.message}") }
            }
        }
    }
}
