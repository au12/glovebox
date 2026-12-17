package com.au12.glovebox.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.widget.Toast
import com.au12.glovebox.canary.PhoneCanary
import com.au12.glovebox.data.EventLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * "Mark this moment" from the drive notification: a marker in the drive CANary is recording (over
 * Bluetooth, or the engine on the phone), so the moment is easy to find on the drive's charts.
 */
class MarkReceiver : BroadcastReceiver() {
    companion object {
        const val ACTION = "com.au12.glovebox.MARK"
    }

    override fun onReceive(context: Context, intent: Intent) {
        val pending = goAsync()
        val app = context.applicationContext
        CoroutineScope(Dispatchers.IO).launch {
            val body = "{}"
            val reply = CanaryLinkService.api("POST", "/api/mark", null, body)
            val (status, text) = reply?.let { it.status to String(it.body) } ?: PhoneCanary.api("POST", "/api/mark", null, body)
            val said = if (status == 200) "Moment marked" else
                runCatching { org.json.JSONObject(text).optString("error") }.getOrNull().orEmpty().ifBlank { "Couldn't mark it" }
            EventLog.log("CANary: $said")
            withContext(Dispatchers.Main) { Toast.makeText(app, said, Toast.LENGTH_SHORT).show() }
            pending.finish()
        }
    }
}
