package com.au12.glovebox.canary

import android.content.Context

/** CANary's list of OBD dongles (dongles/known.json there), and its rules for recognising one. */
object KnownDongles {
    @Volatile private var kept: String? = null
    fun text(context: Context): String = kept ?: runCatching { context.assets.open("canary/dongles.json").bufferedReader().use { it.readText() } }.getOrDefault("{}").also { kept = it }

    /** 3: a known one, 2: named like one, 1: has a service they use, 0: something else. And what to call it. */
    fun likely(context: Context, name: String?, services: String?): Pair<Int, String> {
        if (!CanaryNative.loaded) return (if (name?.contains("obd", true) == true || name?.contains("veepeak", true) == true) 2 else 0) to (name ?: "Unnamed device")
        val (score, label) = String(CanaryNative.dongleLikely(text(context), name, services), Charsets.UTF_8).split('\n', limit = 2)
        return score.toInt() to label
    }
}
