package com.au12.glovebox.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate

class DueTest {
    private val today = LocalDate.of(2026, 12, 18)

    private fun item(description: String, status: DueStatus, date: String? = null, odo: Int? = null, days: Int = 0, dist: Int = 0, est: Int? = null) =
        GDue(1, description, when (status) { DueStatus.OVERDUE -> Urgency.PastDue; DueStatus.URGENT -> Urgency.VeryUrgent; DueStatus.SOON -> Urgency.Urgent; else -> Urgency.NotUrgent },
            date, odo, days, dist, "", status, est)

    private fun car(vararg due: GDue) = GVehicle(1, 2016, "BMW", "435i", "", null, 51500, "mi", false, true, false, null, due.toList(), emptyList(), emptyList())

    /** The bug that started this: an item due by distance sorted as if it were due today, ahead of everything else. */
    @Test fun soonestFirstWhateverItIsDueBy() {
        val v = car(
            item("Tires", DueStatus.OK, odo = 55000, dist = 3500, est = 140),
            item("Wipers", DueStatus.OK, date = "2027-02-01", days = 45, est = 45),
            item("Oil", DueStatus.INFO, odo = 52300, dist = 800, est = 32),
            item("Inspection", DueStatus.OVERDUE, date = "2026-12-15", days = -3, est = -3),
            item("Coolant", DueStatus.SOON, odo = 51560, dist = 60, est = 2),
        ).today(today)
        assertEquals(listOf("Inspection", "Coolant", "Oil", "Wipers", "Tires"), v.due.map { it.description })
    }

    @Test fun aPhoneThatSyncedDaysAgoStillCountsFromToday() {
        // synced on Dec 10: due in 5 days then, overdue by 3 now
        val d = Due.live(item("Wipers", DueStatus.SOON, date = "2026-12-15", days = 5, est = 5), 51500, today)
        assertEquals(-3, d.dueDays)
        assertEquals(DueStatus.OVERDUE, d.status)
        assertEquals("Overdue by 3 days", Due.headline(d, "mi"))
        val ahead = Due.live(item("Oil", DueStatus.OK, odo = 52300, dist = 1200, est = 48), 51500, today)
        assertEquals(800, ahead.dueDistance)
        assertEquals("Due in 800 mi", Due.headline(ahead, "mi"))
        assertEquals("about 7 weeks at your pace", Due.pace(ahead))
    }

    @Test fun dueTodayIsOverdueFromTheMorning() {
        val d = Due.live(item("Plates", DueStatus.SOON, date = "2026-12-18", days = 1), 0, today)
        assertEquals(DueStatus.OVERDUE, d.status)
        assertEquals("Due today", Due.headline(d, "mi"))
    }

    @Test fun wordsForEveryDistance() {
        assertEquals("tomorrow", Due.inDays(1))
        assertEquals("in 9 days", Due.inDays(9))
        assertEquals("in 3 weeks", Due.inDays(21))
        assertEquals("in 6 months", Due.inDays(183))
        assertEquals("in 2.5 years", Due.inDays(913))
        assertEquals("Due in 480 mi or 3 weeks", Due.headline(item("Both", DueStatus.OK, "2027-01-08", 51980, 21, 480), "mi"))
        assertEquals("at 51,980 mi", Due.target(item("x", DueStatus.OK, null, 51980), "mi"))
        assertNull(Due.parseDate("12/01/2026"))
    }

    @Test fun neverThrowsOnExtremes() {
        Due.headline(item("x", DueStatus.OVERDUE, odo = Int.MIN_VALUE, dist = Int.MIN_VALUE), "mi")
        Due.span(Int.MIN_VALUE)
        Due.inDays(Int.MAX_VALUE)
        Due.live(item("x", DueStatus.OK, "9999-12-31", Int.MAX_VALUE, Int.MAX_VALUE, Int.MAX_VALUE, Int.MAX_VALUE), Int.MAX_VALUE, today)
    }
}
