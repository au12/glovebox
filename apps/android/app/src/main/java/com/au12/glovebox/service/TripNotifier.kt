package com.au12.glovebox.service

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.au12.glovebox.GloveboxApp
import com.au12.glovebox.R
import com.au12.glovebox.data.Settings
import com.au12.glovebox.data.SettingsSnapshot
import com.au12.glovebox.data.TripStore
import com.au12.glovebox.data.TripSummary
import com.au12.glovebox.data.UploadOutcome
import com.au12.glovebox.data.UploadUnit
import com.au12.glovebox.ui.MainActivity
import java.text.NumberFormat
import java.util.Locale

/**
 * The dismissable "Trip complete" notification. Posted when a trip ends, then updated in place
 * by the upload worker with the LubeLogger result - unless you've already swiped it away.
 */
object TripNotifier {
    const val ID = 43

    /** Post (or refresh) the summary of the last trip. [onlyIfShowing]: don't resurrect a dismissed one. */
    @SuppressLint("MissingPermission")
    fun show(context: Context, onlyIfShowing: Boolean = false) {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED) return
        val sum = TripStore.get(context).current.summary ?: return
        val nm = context.getSystemService(NotificationManager::class.java)
        if (onlyIfShowing && nm.activeNotifications.none { it.id == ID }) return

        val s = Settings.get(context).current
        val open = PendingIntent.getActivity(context, 1, Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val title = "Drive complete · +${distance(sum.distanceKm, s.uploadUnit)}"
        val stats = stats(sum, s)
        val upload = uploadLine(sum, s)
        val n = NotificationCompat.Builder(context, GloveboxApp.CHANNEL_TRIPS)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(upload)
            .setStyle(NotificationCompat.BigTextStyle().bigText("$stats\n$upload"))
            .setSubText(if (sum.upload in failed) "Not sent to Glovebox" else null)
            .setContentIntent(open)
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setWhen(sum.endAt)
            .setShowWhen(true)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .build()
        NotificationManagerCompat.from(context).notify(ID, n)
    }

    private val failed = setOf(UploadOutcome.FAILED, UploadOutcome.RETRYING, UploadOutcome.NOT_CONFIGURED)

    fun distance(km: Long, unit: UploadUnit): String = when (unit) {
        UploadUnit.MILES -> String.format(Locale.getDefault(), "%.1f mi", km * SettingsSnapshot.KM_TO_MI)
        UploadUnit.KILOMETERS -> "$km km"
    }

    private fun stats(sum: TripSummary, s: SettingsSnapshot): String {
        val mins = ((sum.endAt - sum.startAt) / 60_000).coerceAtLeast(0)
        val duration = if (mins >= 60) "${mins / 60} h ${mins % 60} min" else "$mins min"
        val odo = NumberFormat.getIntegerInstance().format(s.toUploadValue(sum.endKm)) + " " + s.uploadUnit.label
        val parts = mutableListOf(duration)
        if (mins >= 2 && sum.distanceKm > 0) {
            val kmh = sum.distanceKm * 60.0 / mins
            parts += if (s.uploadUnit == UploadUnit.MILES) "avg %.0f mph".format(kmh * SettingsSnapshot.KM_TO_MI)
            else "avg %.0f km/h".format(kmh)
        }
        if (sum.hasOdometer) parts += "odometer $odo"
        return parts.joinToString(" · ")
    }

    private fun uploadLine(sum: TripSummary, s: SettingsSnapshot): String {
        val value = NumberFormat.getIntegerInstance().format(s.toUploadValue(sum.endKm)) + " " + s.uploadUnit.label
        return when (sum.upload) {
            UploadOutcome.QUEUED -> "Sending to Glovebox…"
            UploadOutcome.WAITING_WIFI -> "Goes to Glovebox on Wi-Fi"
            UploadOutcome.UPLOADED -> "✓ Sent $value to Glovebox"
            UploadOutcome.ALREADY_THERE -> "✓ Glovebox already has it"
            UploadOutcome.BELOW_MIN -> "Not sent: shorter than the smallest change in Settings › Odometer records"
            UploadOutcome.NO_ODOMETER -> "Recorded for CANary. This car doesn't give its odometer"
            UploadOutcome.OTHER_CAR -> "Odometer not sent: this doesn't look like the ${s.vehicleName.ifBlank { "car this dongle belongs to" }}"
            UploadOutcome.NOT_CONFIGURED -> "Not sent: choose this phone's car in Settings"
            UploadOutcome.RETRYING -> "Not sent yet, will try again: ${sum.uploadMessage}".trimEnd(':', ' ')
            UploadOutcome.FAILED -> "Not sent: ${sum.uploadMessage}".trimEnd(':', ' ')
        }
    }
}
