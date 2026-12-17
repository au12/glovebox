package com.au12.glovebox.canary

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.au12.glovebox.R
import com.au12.glovebox.data.EventLog
import com.au12.glovebox.ui.MainActivity
import org.json.JSONArray

/**
 * "Critical findings alert once, with sound." The only sound the app ever makes in the car. Each
 * finding alerts once per drive; everything below critical waits for the end-of-drive summary.
 * Fed by CANary over Bluetooth (its 'N' message) or by the engine running on the phone.
 */
object CriticalAlerts {
    const val CHANNEL = "critical"
    private val seen = mutableSetOf<String>()

    fun createChannel(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Critical car problems", NotificationManager.IMPORTANCE_HIGH).apply {
            description = "A CANary check found something that needs attention now. Once per problem per drive, with sound."
            setShowBadge(true)
        })
    }

    /** Alerts for each finding in [json] (an array of {trip, id, title, headline, text}) not alerted yet this drive. */
    @Synchronized
    fun post(context: Context, json: String) {
        val a = runCatching { JSONArray(json) }.getOrNull() ?: return
        for (i in 0 until a.length()) {
            val f = a.optJSONObject(i) ?: continue
            val key = f.optString("trip") + "/" + f.optString("id")
            if (!seen.add(key)) continue
            val title = f.optString("headline").ifBlank { f.optString("title") }.ifBlank { "Critical problem" }
            val text = f.optString("text")
            EventLog.log("CANary: critical: $title")
            if (Build.VERSION.SDK_INT >= 33 &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) continue
            val open = PendingIntent.getActivity(context, 2, Intent(context, MainActivity::class.java),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            val n = NotificationCompat.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setCategory(NotificationCompat.CATEGORY_ALARM)
                .setOnlyAlertOnce(true)
                .setAutoCancel(true)
                .setContentIntent(open)
                .build()
            context.getSystemService(NotificationManager::class.java).notify(key.hashCode(), n)
        }
    }

    /** The phone engine's findings (GET /api/findings): the critical ones, shaped like CANary's 'N' message. */
    fun fromFindings(findings: String): String {
        val o = runCatching { org.json.JSONObject(findings) }.getOrNull() ?: return "[]"
        if (!o.optBoolean("trip_active")) return "[]"
        val out = JSONArray()
        val list = o.optJSONArray("monitors") ?: JSONArray()
        for (i in 0 until list.length()) {
            val m = list.optJSONObject(i) ?: continue
            if (m.optString("status") != "critical") continue
            out.put(org.json.JSONObject().put("trip", o.optString("trip")).put("id", m.optString("id"))
                .put("title", m.optString("title")).put("headline", m.optString("headline")).put("text", m.optString("text")))
        }
        return out.toString()
    }
}
