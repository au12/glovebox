package com.au12.glovebox

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import androidx.work.Configuration
import com.au12.glovebox.data.EventLog
import com.au12.glovebox.data.Garage
import com.au12.glovebox.data.Settings
import com.au12.glovebox.ui.DonglePairing
import com.au12.glovebox.upload.UploadWorker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class GloveboxApp : Application(), Configuration.Provider {

    // On-demand WorkManager init (the default initializer is removed in the manifest).
    override val workManagerConfiguration: Configuration get() = Configuration.Builder().build()

    override fun onCreate() {
        super.onCreate()
        EventLog.init(this)
        com.au12.glovebox.debug.DebugMode.start(this)
        val nm = getSystemService(NotificationManager::class.java)
        // MIN importance: no sound, no heads-up, no status-bar icon, never mirrored to Android Auto.
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_SERVICE, "While driving", NotificationManager.IMPORTANCE_MIN).apply {
                description = "Shown while Glovebox is talking to the OBD dongle"
                setShowBadge(false)
                setSound(null, null)
                enableVibration(false)
            }
        )
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ALERTS, "Problems", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Problems sending to Glovebox or reaching the car that need attention"
                setShowBadge(false)
                setSound(null, null)
                enableVibration(false)
            }
        )
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_TRIPS, "Drive summaries", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Distance, time and the odometer sent to Glovebox after each drive"
                setShowBadge(false)
                setSound(null, null)
                enableVibration(false)
            }
        )
        com.au12.glovebox.canary.CriticalAlerts.createChannel(this)
        com.au12.glovebox.canary.CarAlerts.createChannel(this)
        UploadWorker.schedulePeriodic(this)
        if (Settings.get(this).current.signedIn) com.au12.glovebox.sync.SyncWorker.schedulePeriodic(this)
        // One-time: older versions observed dongle presence (background BLE scanning). Stop it.
        val prefs = getSharedPreferences("migrations", MODE_PRIVATE)
        if (!prefs.getBoolean("presenceOff", false)) {
            Settings.get(this).current.dongleMac?.let { DonglePairing.stopObservingPresence(this, it) }
            prefs.edit().putBoolean("presenceOff", true).apply()
        }
        com.au12.glovebox.service.PresenceService.watch(this)
        // a car added on the web, or a CANary put in another one there, shows on the phone with the next sync
        CoroutineScope(Dispatchers.IO).launch { Garage.get(this@GloveboxApp).flow.collect { com.au12.glovebox.canary.Carrier.settleAll(this@GloveboxApp) } }
        // drives that reached the phone but not Glovebox yet
        if (com.au12.glovebox.canary.Carrier.store(this).all().isNotEmpty()) com.au12.glovebox.canary.Carrier.arrived(this)
    }

    companion object {
        const val CHANNEL_SERVICE = "trip"
        const val CHANNEL_ALERTS = "alerts"
        const val CHANNEL_TRIPS = "trips"
    }
}
