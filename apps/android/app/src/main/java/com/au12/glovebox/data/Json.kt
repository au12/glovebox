package com.au12.glovebox.data

import org.json.JSONArray
import org.json.JSONObject

// Reading what a server sent without ever throwing: a missing or wrong-typed value reads as empty, 0 or false.
// Android's own org.json reads a JSON null as the text "null"; these don't.

fun JSONObject.str(key: String): String {
    if (isNull(key)) return ""
    return when (val v = opt(key)) {
        is String -> v
        is JSONObject, is JSONArray -> ""
        null -> ""
        else -> v.toString()
    }
}

fun JSONObject.int(key: String): Int = intOrNull(key) ?: 0

fun JSONObject.intOrNull(key: String): Int? {
    if (isNull(key)) return null
    return when (val v = opt(key)) {
        is Number -> v.toDouble().takeIf { it.isFinite() }?.coerceIn(Int.MIN_VALUE.toDouble(), Int.MAX_VALUE.toDouble())?.let { Math.round(it).toInt() }
        is String -> v.trim().toDoubleOrNull()?.takeIf { it.isFinite() }?.coerceIn(Int.MIN_VALUE.toDouble(), Int.MAX_VALUE.toDouble())?.let { Math.round(it).toInt() }
        else -> null
    }
}

fun JSONObject.dbl(key: String): Double = dblOrNull(key) ?: 0.0

fun JSONObject.dblOrNull(key: String): Double? {
    if (isNull(key)) return null
    return when (val v = opt(key)) {
        is Number -> v.toDouble().takeIf { it.isFinite() }
        is String -> v.trim().toDoubleOrNull()?.takeIf { it.isFinite() }
        else -> null
    }
}

fun JSONObject.bool(key: String): Boolean = when (val v = opt(key)) {
    is Boolean -> v
    is String -> v.equals("true", ignoreCase = true)
    else -> false
}

fun JSONObject.obj(key: String): JSONObject = optJSONObject(key) ?: JSONObject()

fun JSONObject.objects(key: String): List<JSONObject> {
    val a = optJSONArray(key) ?: return emptyList()
    return (0 until a.length()).mapNotNull { a.optJSONObject(it) }
}

fun JSONObject.strings(key: String): List<String> {
    val a = optJSONArray(key) ?: return emptyList()
    return (0 until a.length()).mapNotNull { i -> if (a.isNull(i)) null else (a.opt(i) as? String) }.filter { it.isNotBlank() }
}
