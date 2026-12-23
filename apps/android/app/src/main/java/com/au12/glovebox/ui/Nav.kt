package com.au12.glovebox.ui

import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.runtime.toMutableStateList
import org.json.JSONArray
import org.json.JSONObject

/** Where the Garage tab can be, beyond the garage itself. Each is small enough to be saved with the activity. */
sealed interface Screen {
    data class Vehicle(val id: Int) : Screen
    data class Records(val vehicleId: Int, val kind: String) : Screen
    data class Record(val vehicleId: Int, val kind: String, val id: Int) : Screen
    /** Adding ([id] 0) or changing a record. [prefill] is a JSON object of starting values; [reminderId] a reminder to move on when it is saved. */
    data class Edit(val vehicleId: Int, val kind: String, val id: Int = 0, val prefill: String = "", val reminderId: Int = 0) : Screen
    data class Documents(val vehicleId: Int) : Screen
    data class Viewer(val name: String, val url: String, val kind: String = "") : Screen
    data class Canary(val vehicleId: Int) : Screen
    /** Adding a car; [newCar] is one CANary found, 0 for any other. */
    data class AddCar(val newCar: Int = 0) : Screen
    data class Web(val page: String) : Screen

    fun encode(): JSONObject = when (this) {
        is Vehicle -> JSONObject().put("t", "vehicle").put("v", id)
        is Records -> JSONObject().put("t", "records").put("v", vehicleId).put("k", kind)
        is Record -> JSONObject().put("t", "record").put("v", vehicleId).put("k", kind).put("id", id)
        is Edit -> JSONObject().put("t", "edit").put("v", vehicleId).put("k", kind).put("id", id).put("p", prefill).put("r", reminderId)
        is Documents -> JSONObject().put("t", "documents").put("v", vehicleId)
        is Viewer -> JSONObject().put("t", "viewer").put("n", name).put("u", url).put("k", kind)
        is Canary -> JSONObject().put("t", "canary").put("v", vehicleId)
        is AddCar -> JSONObject().put("t", "addcar").put("n", newCar)
        is Web -> JSONObject().put("t", "web").put("u", page)
    }

    companion object {
        fun decode(o: JSONObject): Screen? = when (o.optString("t")) {
            "vehicle" -> Vehicle(o.optInt("v"))
            "records" -> Records(o.optInt("v"), o.optString("k"))
            "record" -> Record(o.optInt("v"), o.optString("k"), o.optInt("id"))
            "edit" -> Edit(o.optInt("v"), o.optString("k"), o.optInt("id"), o.optString("p"), o.optInt("r"))
            "documents" -> Documents(o.optInt("v"))
            "viewer" -> Viewer(o.optString("n"), o.optString("u"), o.optString("k"))
            "canary" -> Canary(o.optInt("v"))
            "addcar" -> AddCar(o.optInt("n"))
            "web" -> Web(o.optString("u"))
            else -> null
        }
    }
}

/** Keeps the stack across rotation and the app being put away. */
val ScreenStackSaver: Saver<SnapshotStateList<Screen>, String> = Saver(
    save = { list -> JSONArray().also { a -> list.forEach { a.put(it.encode()) } }.toString() },
    restore = { text ->
        runCatching { JSONArray(text) }.getOrNull()?.let { a ->
            (0 until a.length()).mapNotNull { i -> a.optJSONObject(i)?.let(Screen::decode) }.toMutableStateList()
        }
    },
)

/** The Garage tab's screens, newest last. */
class Navigator(val stack: SnapshotStateList<Screen>) {
    val top: Screen? get() = stack.lastOrNull()
    fun push(screen: Screen) { if (stack.lastOrNull() != screen) stack.add(screen) }
    fun pop(): Boolean = if (stack.isEmpty()) false else { stack.removeAt(stack.lastIndex); true }
    fun replace(screen: Screen) { if (stack.isNotEmpty()) stack[stack.lastIndex] = screen else stack.add(screen) }
    fun home() = stack.clear()
}
