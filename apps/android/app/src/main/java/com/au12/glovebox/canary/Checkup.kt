package com.au12.glovebox.canary

/** What someone can tap to put a check right. */
enum class Fix { NONE, PERMISSION, BLUETOOTH, PAIR, CODE, CONNECT, SET_UP, ENABLE, SIGN_IN, CHOOSE_CAR, ADD_CAR, TAKE, BATTERY, UPDATE, RETRY, AUTOMATE }

enum class Verdict { GOOD, BUSY, WARN, BAD, UNKNOWN }

/** One step of a drive's way from the car to Glovebox: whether it works, in plain words, and what to do when it doesn't. */
data class Check(val title: String, val verdict: Verdict, val text: String, val fix: Fix = Fix.NONE)

/** How an OBD dongle stands, for a car that has one instead of a CANary device. */
data class DongleFacts(
    val name: String,
    /** off, connecting, connected or error */
    val state: String = "off",
    val said: String = "",
    val driving: Boolean = false,
    /** Seconds since it last read the car. */
    val seenAgoS: Long? = null,
    /** What one request takes, once measured. */
    val ms: Int? = null,
    /** CANary's checks run through it on this phone. */
    val checks: Boolean = false,
    /** Drives on the phone that aren't in Glovebox yet, and what stopped the last one. */
    val waiting: Int = 0,
    val sendError: String = "",
    val odometerError: String = "",
    /** The phone starts by itself in the car: null when that isn't up to an automation (Android). */
    val automated: Boolean? = null,
)

/** Everything the checks look at. Gathered by the app; null is "not known". */
data class Facts(
    val permission: Boolean = true,
    val bluetooth: Boolean = true,
    val paired: Boolean = true,
    /** Android still lets the app start in the background for this CANary (its companion link). */
    val companion: Boolean = true,
    val link: LinkState = LinkState.Off,
    /** Why the last connection ended. */
    val ended: String = "",
    /** How often CANary has restarted in a row, just now (0: it stays up). */
    val restarts: Int = 0,
    /** Seconds since the phone last talked to CANary. */
    val seenAgoS: Long? = null,
    val firmware: String = "",
    val car: String = "",
    val awake: String = "",
    /** CANary's clock against the phone's, in seconds. */
    val clockOffS: Long? = null,
    val storage: Boolean? = null,
    val storageFreePct: Int? = null,
    /** CANary's own last failed upload, when it sends by itself. */
    val canaryError: String = "",
    val onCanary: Int = 0,
    val packing: Int = 0,
    val copying: Collecting? = null,
    val onPhone: Int = 0,
    val phoneFreeMb: Long = 1000,
    val delivery: Delivery = Delivery(),
    val lastDeliveredAgoS: Long? = null,
    val online: Boolean = true,
    val signedIn: Boolean = true,
    /** Null: not asked, or no answer. */
    val serverMs: Long? = null,
    val serverError: String = "",
    val serverVersion: String = "",
    val canaryOn: Boolean? = null,
    val canEnable: Boolean = false,
    val carName: String = "",
    /** The server works out the car from the VIN (0.14), and what it said last: "vin", "new", "unsure", "not_mine", "not_yours"… */
    val byVin: Boolean = false,
    val carHow: String = "",
    /** It is in a car that isn't in the garage yet: what Glovebox makes of its VIN. Null: it isn't. */
    val newCar: String? = null,
    /** CANary was unplugged and hasn't read a VIN since. */
    val unsure: Boolean = false,
    /** Its last check-in reached the server. */
    val heard: Boolean = true,
    /** Who has CANary for this drive when it is another phone: "Sarah", or "Another phone (iPhone)". */
    val elsewhere: String = "",
    val inGlovebox: Int? = null,
    val heardAgoS: Long? = null,
    val battery: Boolean = true,
    /** The car's OBD dongle; looked at when no CANary device is paired. */
    val dongle: DongleFacts? = null,
)

/**
 * "Why isn't it working?", answered step by step along the way a drive takes: the phone, CANary, the copy on the
 * phone, the server. The screen shows it with a button beside what can be fixed; a debug report starts with it.
 *
 * Plain Kotlin. The same in the iPhone app (`Checkup.swift`); change both together.
 */
object Checkup {
    /** The firmware that restarts whenever its settings are asked for (fixed in 0.8.1). */
    const val RESTARTS = "0.8.0"

    private fun ago(s: Long) = when {
        s < 90 -> "just now"
        s < 5400 -> "${(s + 30) / 60} min ago"
        s < 129_600 -> "${(s + 1800) / 3600} h ago"
        else -> "${(s + 43_200) / 86_400} days ago"
    }
    private fun n(count: Int, one: String, many: String = one + "s") = "$count ${if (count == 1) one else many}"
    private fun older(version: String, than: String): Boolean {
        val a = version.split('.').map { it.takeWhile(Char::isDigit).toIntOrNull() ?: 0 }
        val b = than.split('.').map { it.toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(a.size, b.size)) { val d = a.getOrElse(i) { 0 } - b.getOrElse(i) { 0 }; if (d != 0) return d < 0 }
        return false
    }

    fun run(f: Facts): List<Check> = if (!f.paired && f.dongle != null) throughDongle(f, f.dongle) else listOfNotNull(phone(f), canary(f), firmware(f), clock(f), storage(f), copying(f), car(f), server(f), delivered(f), background(f))

    /** The first thing in the way, or null when nothing is. */
    fun problem(f: Facts): Check? = run(f).let { all -> all.firstOrNull { it.verdict == Verdict.BAD } ?: all.firstOrNull { it.verdict == Verdict.WARN } }

    /** The one line on top when nothing is in the way. */
    fun allWell(f: Facts): String = run(f).filter { it.verdict == Verdict.BUSY || it.verdict == Verdict.UNKNOWN }.let { open ->
        when {
            !f.paired && f.dongle != null -> if (open.any { it.verdict == Verdict.BUSY }) "All is well. Something is on its way right now." else "All is well, from the dongle to Glovebox."
            f.paired && f.link is LinkState.Elsewhere -> "All is well. ${f.elsewhere} has CANary for this drive."
            f.paired && f.link !is LinkState.Ready && f.ended != "asleep" && f.onCanary > 0 -> "Nothing wrong on this phone or the server. ${n(f.onCanary, "drive")} still to copy once CANary is back."
            open.any { it.title == "CANary" } -> "Nothing wrong on this phone or the server. It's looking for CANary."
            open.any { it.verdict == Verdict.BUSY } -> "All is well. Something is on its way right now."
            else -> "All is well, from the car to Glovebox."
        }
    }

    /** Three times in a row is no accident. After five CANary waits a while with only its own Wi-Fi on. */
    private const val MANY = 3

    private fun phone(f: Facts) = when {
        !f.permission -> Check("This phone", Verdict.BAD, "Glovebox isn't allowed to use Bluetooth. Allow Nearby devices.", Fix.PERMISSION)
        !f.bluetooth -> Check("This phone", Verdict.BAD, "Bluetooth is off.", Fix.BLUETOOTH)
        else -> Check("This phone", Verdict.GOOD, "Bluetooth is on and Glovebox may use it.")
    }

    private fun canary(f: Facts): Check {
        val t = "CANary"
        val link = f.link
        val seen = f.seenAgoS?.let { "Last connected ${ago(it)}." }.orEmpty()
        return when {
            !f.paired -> Check("The car's device", Verdict.BAD, "Nothing in the car yet. Add a CANary device or an OBD dongle.", Fix.PAIR)
            link is LinkState.Ready && f.restarts >= MANY -> Check(t, Verdict.WARN, "Connected, but it has just restarted ${f.restarts} times in a row. What was copied is kept and it goes on from there. Is its firmware the newest?", Fix.UPDATE)
            link is LinkState.Ready -> Check(t, Verdict.GOOD, "Connected" + when (f.car) { "running" -> ", the engine is running."; "ignition_on" -> ", the ignition is on."; "" -> "."; else -> ". The car is off" + (if (f.awake.isBlank()) " and CANary is about to sleep." else ".") })
            link is LinkState.Elsewhere -> Check(t, Verdict.GOOD, "${f.elsewhere} has it for this drive and brings its drives to Glovebox. CANary talks to one phone at a time.", Fix.TAKE)
            link is LinkState.Refused -> Check(t, Verdict.BAD, "${link.reason}.", Fix.CODE)
            link is LinkState.Failed && link.stuck -> Check(t, Verdict.BAD, link.reason, if (link.reason == "Bluetooth is off") Fix.BLUETOOTH else Fix.CONNECT)
            f.restarts >= MANY -> Check(t, Verdict.BAD, "It restarted ${f.restarts} times in a row, which cut the connection each time. After five it keeps only its own Wi-Fi on for up to 15 minutes, and no phone can connect. To go on now, unplug it for ten seconds and plug it back in. Then update its firmware.", Fix.CONNECT)
            f.ended == "asleep" -> Check(t, Verdict.GOOD, "Asleep, as it should be with the car off. It connects by itself on the next drive. $seen".trim())
            link == LinkState.Pairing || link == LinkState.Connecting && (f.seenAgoS == null || f.seenAgoS < 15 * 60) -> Check(t, Verdict.BUSY, "Looking for it. It's awake while the car is on and a few minutes after. $seen".trim())
            f.seenAgoS == null -> Check(t, Verdict.WARN, "The phone hasn't connected to it yet. Switch the ignition on and stay near the car.", Fix.CONNECT)
            f.seenAgoS > 14 * 86_400 -> Check(t, Verdict.WARN, "Not seen for a while. $seen Is it still plugged in?", Fix.CONNECT)
            else -> Check(t, Verdict.UNKNOWN, "Not in range, or asleep with the car off. It connects by itself on the next drive. $seen".trim(), Fix.CONNECT)
        }
    }

    private fun firmware(f: Facts): Check? = when {
        f.firmware.isBlank() -> null
        older(f.firmware, "0.8.0") -> Check("CANary's firmware", Verdict.WARN,
            "${f.firmware} sends its drives through the phone, which only works while both are connected and online. From 0.8.0 the phone collects them and delivers them whenever it can. Update it from its page: Settings, Update CANary.", Fix.UPDATE)
        f.firmware == RESTARTS -> Check("CANary's firmware", Verdict.WARN,
            "$RESTARTS can run out of memory while a phone is connected and restart again and again. The next one doesn't. Update it from its page: Settings, Update CANary.", Fix.UPDATE)
        else -> Check("CANary's firmware", Verdict.GOOD, f.firmware)
    }

    private fun clock(f: Facts): Check? = when {
        f.clockOffS == null -> null
        kotlin.math.abs(f.clockOffS) > 120 -> Check("CANary's clock", Verdict.WARN, "It is ${kotlin.math.abs(f.clockOffS) / 60} minutes off. The phone sets it whenever they connect.", Fix.RETRY)
        else -> Check("CANary's clock", Verdict.GOOD, "Right.")
    }

    private fun storage(f: Facts): Check? = when {
        f.storage == null -> null
        f.storage == false -> Check("CANary's storage", Verdict.BAD, "It has no SD card it can use, so drives are checked but not recorded.")
        (f.storageFreePct ?: 100) < 5 -> Check("CANary's storage", Verdict.WARN, "Nearly full (${f.storageFreePct}% free). It makes room as drives reach Glovebox.")
        else -> Check("CANary's storage", Verdict.GOOD, "Recording" + (f.storageFreePct?.let { ", $it% free." } ?: "."))
    }

    private fun copying(f: Facts): Check? {
        val t = "Drives, from CANary to the phone"
        val c = f.copying
        return when {
            !f.paired -> null
            c?.shares == false -> Check(t, Verdict.WARN, "CANary keeps its drives to itself: \"Upload recorded drives\" is off on its Glovebox page.", Fix.UPDATE)
            f.link is LinkState.Ready && !f.link.collects && f.canaryError.isNotBlank() -> Check(t, Verdict.WARN, f.canaryError, Fix.SET_UP)
            f.link is LinkState.Elsewhere -> Check(t, Verdict.GOOD, "${f.elsewhere} collects them this time.")
            f.phoneFreeMb < 200 -> Check(t, Verdict.BAD, "This phone is nearly full (${f.phoneFreeMb} MB free), so nothing is copied. Make some room.")
            c != null && c.drive.isNotEmpty() && c.have < c.size && !c.recording -> Check(t, Verdict.BUSY, "Copying one now, ${100 * c.have / c.size.coerceAtLeast(1)}%" + (if (f.onCanary > 1) ", ${f.onCanary - 1} more to go." else "."))
            c != null && c.driving -> Check(t, Verdict.GOOD, "This drive is copied as you go." + if (f.onCanary > 0) " ${n(f.onCanary, "earlier drive")} still to copy." else "")
            f.link is LinkState.Ready && f.packing > 0 -> Check(t, Verdict.BUSY, "CANary is getting ${n(f.packing, "drive")} ready to copy.")
            f.onCanary > 0 && f.link is LinkState.Ready && !f.link.collects -> Check(t, Verdict.BUSY, "${n(f.onCanary, "drive")} on CANary. This firmware sends them itself, one at a time; keep the phone near.")
            f.onCanary > 0 -> Check(t, if (f.link is LinkState.Ready) Verdict.BUSY else Verdict.UNKNOWN, "${n(f.onCanary, "drive")} still on CANary. ${if (f.link is LinkState.Ready) "Copying them now." else "Copied the next time they connect."}")
            f.seenAgoS == null -> null
            else -> Check(t, Verdict.GOOD, "The phone has every drive.")
        }
    }

    private fun car(f: Facts): Check? {
        val t = "The car"
        return when {
            f.seenAgoS == null -> null
            f.newCar != null -> Check(t, Verdict.WARN, "It's in a car that isn't in your garage${if (f.newCar.isBlank()) "" else ": ${f.newCar}"}. Its drives are kept until you add it.", Fix.ADD_CAR)
            f.carHow == "not_yours" -> Check(t, Verdict.WARN, "It's in a car of someone else on this server, so its drives don't go to your garage. To see them, ask for access to that car.")
            f.carHow == "not_mine" -> Check(t, Verdict.WARN, "It's in a car that was marked as not yours, so nothing of it is kept. That can be undone on the web, under Admin, CANary.")
            f.carName.isBlank() && f.byVin && !f.heard -> Check(t, Verdict.BUSY, "Glovebox works out which car it is from the VIN, as soon as it has heard from CANary.")
            f.carName.isBlank() -> Check(t, Verdict.BAD, if (f.byVin) "Which car is this CANary in? The car doesn't say its VIN." else "Which car is this CANary in? Glovebox can't tell from its VIN.", Fix.CHOOSE_CAR)
            f.unsure || f.carHow == "unsure" -> Check(t, Verdict.WARN, "CANary was unplugged, and this car hasn't said its VIN. Is it still in the ${f.carName}?", Fix.CHOOSE_CAR)
            else -> Check(t, Verdict.GOOD, f.carName)
        }
    }

    private fun server(f: Facts): Check {
        val t = "Glovebox"
        return when {
            !f.signedIn || f.delivery.blocked == Blocked.SIGNED_OUT -> Check(t, Verdict.BAD, "This phone is signed out of Glovebox. Sign in again.", Fix.SIGN_IN)
            !f.online -> Check(t, Verdict.WARN, "This phone is offline. Drives wait on it and go as soon as it's back.")
            f.serverMs == null && f.serverError.isNotBlank() -> Check(t, Verdict.BAD, "The server doesn't answer: ${f.serverError}. Drives wait on the phone meanwhile.", Fix.RETRY)
            f.canaryOn == false -> Check(t, Verdict.BAD, if (f.canEnable) "CANary is switched off on your server. You can switch it on from here." else "CANary is switched off on this server. Ask whoever runs it to switch it on (Admin, CANary).", if (f.canEnable) Fix.ENABLE else Fix.NONE)
            f.delivery.blocked == Blocked.NOT_ALLOWED -> Check(t, Verdict.BAD, "Your account can see ${f.carName.ifBlank { "this car" }} but not add to it. Ask for the Editor role.")
            f.serverMs == null -> Check(t, Verdict.UNKNOWN, "Not checked yet.")
            else -> Check(t, Verdict.GOOD, "Answers in ${f.serverMs} ms" + (if (f.serverVersion.isBlank()) "." else ", version ${f.serverVersion}."))
        }
    }

    private fun delivered(f: Facts): Check? {
        val t = "Drives, from the phone to Glovebox"
        val d = f.delivery
        val there = f.inGlovebox?.let { "${n(it, "drive")} in Glovebox" }
        return when {
            d.busy -> Check(t, Verdict.BUSY, "Sending one now" + (if (d.size > 0) ", ${100 * d.sent / d.size}%." else "."))
            f.onPhone > 0 && d.blocked == Blocked.NOTHING -> Check(t, Verdict.BUSY, "${n(f.onPhone, "drive")} on the phone, about to go.", Fix.RETRY)
            f.onPhone > 0 -> Check(t, Verdict.WARN, "${n(f.onPhone, "drive")} on the phone, waiting" + when (d.blocked) {
                Blocked.OFFLINE -> " for the server" + (if (d.detail.isBlank()) "." else " (${d.detail}).")
                Blocked.NO_CAR -> " to know which car."
                else -> "."
            }, if (d.blocked == Blocked.NO_CAR) Fix.CHOOSE_CAR else Fix.RETRY)
            there == null && f.heardAgoS == null -> null
            else -> Check(t, Verdict.GOOD, listOfNotNull(there, (f.lastDeliveredAgoS ?: f.heardAgoS)?.let { "last heard from CANary ${ago(it)}" }).joinToString(", ").replaceFirstChar { it.uppercase() } + ".")
        }
    }

    private fun background(f: Facts): Check? = when {
        !f.paired -> null
        !f.companion -> Check("In the background", Verdict.WARN, "Android has lost the link between the app and CANary, so it only connects while the app is open. Pair it again.", Fix.PAIR)
        !f.battery -> Check("In the background", Verdict.WARN, "Android may stop Glovebox to save power, and then it doesn't connect by itself in the car. Allow it to run.", Fix.BATTERY)
        else -> Check("In the background", Verdict.GOOD, "Connects by itself in the car, with the app closed.")
    }

    // ───────── a car with an OBD dongle ─────────

    private fun throughDongle(f: Facts, d: DongleFacts): List<Check> = listOfNotNull(phone(f), dongle(d), pace(d), dongleCar(f), checks(f, d), server(f), sent(d), startsItself(f, d))

    private fun dongle(d: DongleFacts): Check {
        val seen = d.seenAgoS?.let { "Last read the car ${ago(it)}." }.orEmpty()
        return when {
            d.state == "error" -> Check(d.name, Verdict.BAD, d.said.ifBlank { "It connects but doesn't answer as an OBD dongle." }, Fix.CONNECT)
            d.state == "connected" && d.driving -> Check(d.name, Verdict.GOOD, "Connected and reading the car.")
            d.state == "connected" -> Check(d.name, Verdict.GOOD, "Connected. The car doesn't answer, as it should with the ignition off.")
            d.state == "connecting" -> Check(d.name, Verdict.BUSY, "Looking for it. $seen".trim())
            d.seenAgoS == null -> Check(d.name, Verdict.WARN, "It hasn't read the car yet. Sit in the car, switch the ignition on and connect.", Fix.CONNECT)
            d.seenAgoS > 14 * 86_400 -> Check(d.name, Verdict.WARN, "Not used for a while. $seen Is it still plugged in?", Fix.CONNECT)
            else -> Check(d.name, Verdict.GOOD, "Not connected, as it should be when you aren't driving. $seen".trim())
        }
    }

    private fun pace(d: DongleFacts): Check? = when {
        d.ms == null -> null
        d.ms < 90 -> Check("Its speed", Verdict.GOOD, "${d.ms} ms for one request, quick for a dongle.")
        d.ms < 220 -> Check("Its speed", Verdict.GOOD, "${d.ms} ms for one request, usual for a dongle.")
        else -> Check("Its speed", Verdict.WARN, "${d.ms} ms for one request, which is slow: short changes can be missed. Another app on the same dongle, or a phone far from it, makes it slower.")
    }

    private fun dongleCar(f: Facts) = if (f.carName.isBlank()) Check("The car", Verdict.BAD, "Which car is this dongle in? Until you choose, nothing is recorded.", Fix.CHOOSE_CAR) else Check("The car", Verdict.GOOD, f.carName)

    private fun checks(f: Facts, d: DongleFacts): Check? = when {
        d.checks -> Check("Health checks", Verdict.GOOD, "On. Every drive is recorded and checked.")
        f.canaryOn == false -> null // the server's own line says it
        else -> Check("Health checks", Verdict.UNKNOWN, if (d.automated == null) "Off for this dongle: only the odometer is read." else "Off for this dongle: it isn't used.")
    }

    private fun sent(d: DongleFacts): Check? = when {
        d.odometerError.isNotBlank() -> Check("From the phone to Glovebox", Verdict.WARN, "The odometer reading isn't there yet: ${d.odometerError}", Fix.RETRY)
        d.waiting > 0 && d.sendError.isNotBlank() -> Check("From the phone to Glovebox", Verdict.WARN, "${n(d.waiting, "drive")} on the phone. ${d.sendError}", Fix.RETRY)
        d.waiting > 0 -> Check("From the phone to Glovebox", Verdict.BUSY, "${n(d.waiting, "drive")} on the phone, about to go.", Fix.RETRY)
        d.seenAgoS == null -> null
        else -> Check("From the phone to Glovebox", Verdict.GOOD, "Everything read is in Glovebox.")
    }

    private fun startsItself(f: Facts, d: DongleFacts): Check = when {
        d.automated == false -> Check("In the background", Verdict.UNKNOWN, "It looks for the car by itself, which can take a few minutes after you get in. An automation in Shortcuts starts it at once.", Fix.AUTOMATE)
        d.automated == true -> Check("In the background", Verdict.GOOD, "Your automation starts it when you get in the car.")
        !f.companion -> Check("In the background", Verdict.WARN, "Android has lost the link between the app and the dongle, so it only connects while the app is open. Add it again.", Fix.PAIR)
        !f.battery -> Check("In the background", Verdict.WARN, "Android may stop Glovebox to save power, and then it doesn't connect by itself in the car. Allow it to run.", Fix.BATTERY)
        else -> Check("In the background", Verdict.GOOD, "Connects by itself in the car, with the app closed.")
    }
}
