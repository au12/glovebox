package com.au12.glovebox.data

import java.text.NumberFormat
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/** How a due item looks: the same five states, colours and order as the web pages. */
enum class DueStatus(val rank: Int, val label: String) {
    OVERDUE(0, "Overdue"), URGENT(1, "Urgent"), SOON(2, "Due soon"), INFO(3, "Heads-up"), OK(4, "Upcoming");

    companion object {
        fun parse(s: String): DueStatus? = when (s.lowercase(Locale.ROOT)) {
            "overdue" -> OVERDUE; "urgent" -> URGENT; "soon" -> SOON; "info" -> INFO; "ok" -> OK
            else -> null
        }
        fun of(u: Urgency): DueStatus = when (u) {
            Urgency.PastDue -> OVERDUE; Urgency.VeryUrgent -> URGENT; Urgency.Urgent -> SOON; Urgency.NotUrgent -> OK
        }
    }
}

/**
 * When things are due, in words. A port of the web's GloveboxFormat (Helper/GloveboxFormat.cs), so the
 * phone and the web page say the same thing about the same reminder.
 */
object Due {
    fun parseDate(s: String?): LocalDate? = s?.takeIf { it.length >= 10 }?.let { runCatching { LocalDate.parse(it.substring(0, 10)) }.getOrNull() }

    /**
     * The item as it stands today. The phone may have synced days ago: the days left are counted from
     * the due date, the distance from the car's odometer, and an item whose day or distance has come is overdue.
     */
    fun live(d: GDue, odometer: Int, today: LocalDate = LocalDate.now()): GDue {
        val date = parseDate(d.dueDate)
        val days = if (date != null) ChronoUnit.DAYS.between(today, date).coerceIn(-100_000, 100_000).toInt() else d.dueDays
        val distance = if (d.dueOdometer != null && odometer > 0) (d.dueOdometer.toLong() - odometer).coerceIn(-10_000_000, 10_000_000).toInt() else d.dueDistance
        // The server calls a reminder overdue from the morning of its day, and once the odometer has passed its mark.
        val passed = (d.hasDate && if (date != null) days <= 0 else days < 0) || (d.hasOdometer && distance < 0)
        val drift = if (d.hasDate) d.dueDays - days else 0
        return d.copy(
            dueDays = days,
            dueDistance = distance,
            estimatedDays = d.estimatedDays?.let { it - drift },
            urgency = if (passed) Urgency.PastDue else d.urgency,
            status = if (passed) DueStatus.OVERDUE else d.status,
        )
    }

    fun distance(value: Int, unit: String): String = "${NumberFormat.getIntegerInstance().format(value)} $unit"

    /** "in 12 days", "in 3 weeks", "tomorrow", "today". */
    fun inDays(days: Int): String = when {
        days <= 0 -> "today"
        days == 1 -> "tomorrow"
        days < 14 -> "in $days days"
        days < 60 -> "in ${(days / 7.0).roundToInt()} weeks"
        days < 730 -> (days / 30.4375).roundToInt().let { if (it <= 1) "in 1 month" else "in $it months" }
        else -> "in ${years(days)} years"
    }

    /** "3 days", "2 weeks", "4 months" (for overdue phrasing). */
    fun span(days: Int): String {
        val n = abs(days.toLong()).coerceAtMost(1_000_000).toInt()
        return when {
            n == 1 -> "1 day"
            n < 14 -> "$n days"
            n < 60 -> "${(n / 7.0).roundToInt()} weeks"
            n < 730 -> (n / 30.4375).roundToInt().let { if (it <= 1) "1 month" else "$it months" }
            else -> "${years(n)} years"
        }
    }

    private fun years(days: Int): String {
        val y = Math.round(days / 365.25 * 10) / 10.0
        return if (y == Math.floor(y)) y.toLong().toString() else y.toString()
    }

    /** "Due in 480 mi", "Overdue by 3 days", "Due in 480 mi or 3 weeks". */
    fun headline(d: GDue, unit: String): String {
        if (d.status == DueStatus.OVERDUE || d.urgency == Urgency.PastDue) {
            // by its date when the day has come, otherwise by distance
            return when {
                d.hasDate && d.dueDays <= 0 -> if (d.dueDays == 0) "Due today" else "Overdue by ${span(d.dueDays)}"
                d.hasOdometer -> if (d.dueDistance == 0) "Due now" else "Overdue by ${distance(abs(d.dueDistance.toLong()).coerceAtMost(Int.MAX_VALUE.toLong()).toInt(), unit)}"
                else -> "Overdue"
            }
        }
        val parts = ArrayList<String>(2)
        if (d.hasOdometer) parts += if (d.dueDistance <= 0) "now" else distance(d.dueDistance, unit)
        if (d.hasDate) parts += inDays(d.dueDays).removePrefix("in ")
        if (parts.isEmpty()) return "Due"
        val joined = parts.joinToString(" or ")
        return if (joined == "today" || joined == "tomorrow" || joined == "now") "Due $joined" else "Due in $joined"
    }

    /** Compact phrase for tight spaces: "in 2,353 mi", "today", "overdue by 3 days". */
    fun short(d: GDue, unit: String): String {
        val h = headline(d, unit)
        return when {
            h.startsWith("Due in ") -> h.substring(4)
            h.startsWith("Due ") -> h.substring(4)
            else -> h.replaceFirstChar { it.lowercase() }
        }
    }

    /** "at 49,000 mi or on 3/12/2027". */
    fun target(d: GDue, unit: String): String {
        val parts = ArrayList<String>(2)
        d.dueOdometer?.let { parts += "at ${distance(it, unit)}" }
        parseDate(d.dueDate)?.let { parts += "on ${shortDate(it)}" }
        return parts.joinToString(" or ")
    }

    /** "about 4 months at your pace", for an item due by distance only. */
    fun pace(d: GDue): String? {
        val est = d.estimatedDays ?: return null
        if (!d.hasOdometer || d.hasDate || d.status == DueStatus.OVERDUE || est <= 0) return null
        return "about ${inDays(est).removePrefix("in ")} at your pace"
    }

    /** "Heads-up 1,000 mi early", shown while an item is still far off. */
    fun headsUp(d: GDue, unit: String): String? {
        if (d.status != DueStatus.INFO && d.status != DueStatus.OK) return null
        val parts = ArrayList<String>(2)
        if (d.hasOdometer && d.headsUpDistance > 0) parts += distance(d.headsUpDistance, unit)
        if (d.hasDate && d.headsUpDays > 0) parts += "${d.headsUpDays} days"
        return if (parts.isEmpty()) null else "Heads-up ${parts.joinToString(" / ")} early"
    }

    fun shortDate(date: LocalDate): String = runCatching { date.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.SHORT)) }.getOrDefault(date.toString())

    /** A yyyy-MM-dd from the server the way this phone writes dates; anything else comes back as it was. */
    fun shortDate(iso: String?): String = parseDate(iso)?.let(::shortDate) ?: iso.orEmpty()

    /** "Nov 3" and "2026", for the date column of a list. */
    fun monthDay(iso: String?): Pair<String, String> {
        val d = parseDate(iso) ?: return (iso.orEmpty() to "")
        return runCatching { d.format(DateTimeFormatter.ofPattern("MMM d")) }.getOrDefault(iso.orEmpty()) to d.year.toString()
    }
}

/** The car with what's due as it stands today, soonest first. */
fun GVehicle.today(day: LocalDate = LocalDate.now()): GVehicle =
    copy(due = due.map { Due.live(it, odometer, day) }.sortedWith(compareBy({ it.sortKey }, { it.description })))

fun GarageData.today(day: LocalDate = LocalDate.now()): GarageData = copy(vehicles = vehicles.map { it.today(day) })

/**
 * Service goals (0.9): a port of the server's Logic/Goals/GoalNesting.cs, so the phone folds and ticks the same
 * lines as the web page, counted for today even offline. Change it, Due.swift and GoalNesting.cs together.
 *
 * - A line folds into its job's row when it isn't due any sooner than the job; one that comes up sooner keeps
 *   its own row, so nothing that needs doing first is hidden.
 * - A line is due with the job (ticked when the job is logged) when it is already due, or comes up within
 *   [TOGETHER_DAYS] days (or [TOGETHER_DISTANCE] of the car's unit) of it.
 */
object Goals {
    const val TOGETHER_DAYS = 30
    const val TOGETHER_DISTANCE = 1000

    fun together(job: GDue, line: GDue): Boolean = when {
        line.urgency != Urgency.NotUrgent -> true
        job.estimatedDays != null && line.estimatedDays != null -> line.estimatedDays - job.estimatedDays <= TOGETHER_DAYS
        job.hasOdometer && line.hasOdometer -> line.dueDistance - job.dueDistance <= TOGETHER_DISTANCE
        job.hasDate && line.hasDate -> line.dueDays - job.dueDays <= TOGETHER_DAYS
        else -> false
    }

    /** [items] soonest first, as the sync sends them (every reminder on its own row). Returns the rows to show. */
    fun nest(items: List<GDue>): List<GDue> {
        if (items.none { it.isGoalParent }) return items
        val jobs = items.filter { it.isGoalParent }.associateBy { it.id }
        val linesOf = items.filter { it.isGoalLine && it.goalParentId in jobs && it.goalId == jobs[it.goalParentId]?.goalId }.groupBy { it.goalParentId!! }
        val folded = HashSet<Int>()
        val jobRows = HashMap<Int, GDue>()
        for ((id, job) in jobs) {
            val lines = (linesOf[id] ?: emptyList())
                .sortedWith(compareBy({ it.sortKey }, { it.description }))
                .map { GoalLine(it, together(job, it), it.sortKey >= job.sortKey) }
            lines.filter { it.nested }.forEach { folded += it.due.id }
            jobRows[id] = job.copy(goalLines = lines)
        }
        return items.filter { it.id !in folded }.map { d ->
            jobRows[d.id] ?: if (d.isGoalLine) d.copy(goalName = jobs[d.goalParentId]?.description.orEmpty()) else d
        }
    }

    /** What a logged job's notes say about its lines. [notDone] holds only lines that were due with the job. */
    fun note(kind: String, done: List<String>, notDone: List<String>): String {
        val inspection = kind == "inspection"
        return listOfNotNull(
            done.takeIf { it.isNotEmpty() }?.let { (if (inspection) "Passed: " else "Done: ") + it.joinToString(", ") },
            notDone.takeIf { it.isNotEmpty() }?.let { (if (inspection) "Failed (still due): " else "Not done (still due): ") + it.joinToString(", ") },
        ).joinToString("\n")
    }

    /** Notes the person wrote, then the checklist, a blank line apart. */
    fun withNote(notes: String, checklist: String): String = listOf(notes.trim(), checklist).filter { it.isNotEmpty() }.joinToString("\n\n")

    /**
     * What a description field suggests for [typed]: names that contain it (those that start with it first), from
     * what the car had done lately and then the shared list, without repeats or the name already typed.
     */
    fun suggestions(recent: List<String>, catalog: List<String>, typed: String, limit: Int = 6): List<String> {
        val seen = HashSet<String>()
        val all = (recent + catalog).filter { it.isNotBlank() && seen.add(it.lowercase()) }
        val t = typed.trim().lowercase()
        if (t.isEmpty()) return all.take(limit)
        return all.filter { it.lowercase().contains(t) && it.lowercase() != t }
            .sortedBy { if (it.lowercase().startsWith(t)) 0 else 1 }
            .take(limit)
    }
}
