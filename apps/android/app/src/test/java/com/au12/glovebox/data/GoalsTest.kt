package com.au12.glovebox.data

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Service goals (0.9): the same cases as the server's tools/goal-regression, so the phone and the web agree. */
class GoalsTest {
    private fun item(id: Int, name: String, urgency: Urgency, est: Int?, days: Int = 0, dist: Int = 0, date: String? = "2027-01-01", odo: Int? = 50000,
                     goal: String? = null, parent: Int? = null, kind: String = "service") =
        GDue(id, name, urgency, date, odo, days, dist, "", DueStatus.of(urgency), est, recurring = true, goalId = goal, goalKind = kind, goalParentId = parent)

    private fun sorted(vararg items: GDue) = items.sortedWith(compareBy({ it.sortKey }, { it.description }))

    @Test fun linesFoldIntoTheirJobUnlessTheyComeUpSooner() {
        val rows = Goals.nest(sorted(
            item(1, "Oil change", Urgency.Urgent, 10, goal = "g1"),
            item(2, "Oil filter", Urgency.Urgent, 10, goal = "g1", parent = 1),
            item(3, "Tire rotation", Urgency.PastDue, -5, goal = "g1", parent = 1),
            item(4, "Engine air filter", Urgency.NotUrgent, 400, goal = "g1", parent = 1),
            item(5, "Cabin filter", Urgency.NotUrgent, 35, goal = "g1", parent = 1),
            item(6, "Wipers", Urgency.NotUrgent, 20),
        ))
        assertEquals(listOf(3, 1, 6), rows.map { it.id })
        val job = rows.first { it.id == 1 }
        assertEquals(listOf(2, 5, 4), job.nestedLines.map { it.id })
        assertEquals(setOf(2, 3, 4, 5), job.goalLines.map { it.due.id }.toSet())
        val with = job.goalLines.associate { it.due.id to it.dueWith }
        assertTrue(with[2]!! && with[3]!! && with[5]!!)
        assertFalse(with[4]!!)
        val rotation = rows.first { it.id == 3 }
        assertTrue(rotation.isGoalLine)
        assertEquals("Oil change", rotation.goalName)
    }

    @Test fun aGoalWithoutItsJobDoesNothing() {
        val rows = Goals.nest(sorted(item(2, "Oil filter", Urgency.Urgent, 10, goal = "g1", parent = 1), item(3, "Tires", Urgency.Urgent, 10, goal = "g1", parent = 1)))
        assertEquals(listOf(2, 3), rows.map { it.id })
    }

    @Test fun nestingTwiceGivesTheSameRows() {
        val once = Goals.nest(sorted(item(1, "Oil change", Urgency.Urgent, 10, goal = "g1"), item(2, "Oil filter", Urgency.Urgent, 10, goal = "g1", parent = 1)))
        assertEquals(once.map { it.id }, Goals.nest(once).map { it.id })
    }

    @Test fun dueTogetherByDistanceOrDateAlone() {
        val job = item(1, "Inspection", Urgency.NotUrgent, null, dist = 3000, date = null)
        assertTrue(Goals.together(job, item(2, "Belts", Urgency.NotUrgent, null, dist = 3900, date = null)))
        assertFalse(Goals.together(job, item(3, "Plugs", Urgency.NotUrgent, null, dist = 4100, date = null)))
        val dateJob = item(4, "Inspection", Urgency.NotUrgent, null, days = 100, odo = null)
        assertFalse(Goals.together(dateJob, item(5, "Horn", Urgency.NotUrgent, null, days = 131, odo = null)))
    }

    @Test fun notesSayWhatWasDone() {
        assertEquals("Done: Oil filter\nNot done (still due): Cabin filter", Goals.note("service", listOf("Oil filter"), listOf("Cabin filter")))
        assertEquals("Passed: Lights\nFailed (still due): Horn", Goals.note("inspection", listOf("Lights"), listOf("Horn")))
        assertEquals("", Goals.note("service", emptyList(), emptyList()))
        assertEquals("Synthetic\n\nDone: Oil filter", Goals.withNote(" Synthetic ", "Done: Oil filter"))
        assertEquals("Done: Oil filter", Goals.withNote("", "Done: Oil filter"))
    }

    @Test fun suggestionsPutTheCarsOwnFirstThenMatchesThatStartWithTheText() {
        val recent = listOf("oil change", "Bumper")
        val catalog = listOf("Oil change", "Oil filter", "Engine air filter", "Tire rotation")
        assertEquals(listOf("oil change", "Bumper", "Oil filter"), Goals.suggestions(recent, catalog, "", 3))
        assertEquals(listOf("Oil filter", "Engine air filter"), Goals.suggestions(recent, catalog, "filter"))
        assertEquals(listOf("Oil filter"), Goals.suggestions(recent, catalog, "oil f"))
        assertEquals(listOf("oil change", "Oil filter"), Goals.suggestions(recent, catalog, "oil"))
        assertEquals(emptyList<String>(), Goals.suggestions(recent, catalog, "Oil change"))
    }

    @Test fun theSyncCarriesGoalsNamesAndRecentDescriptions() {
        val text = """{"version":"x","server":{},"account":{"name":"a"},"serviceNames":["Oil change"," Spark plugs ","oil change",""],
            "vehicles":[{"id":1,"recentDescriptions":["Oil change"],"due":[
              {"id":10,"description":"Oil change","urgency":"Urgent","status":"soon","goalId":"g1","goalKind":"service"},
              {"id":11,"description":"Oil filter","urgency":"Urgent","status":"soon","goalId":"g1","goalKind":"service","goalParentId":10},
              {"id":12,"description":"Wipers","urgency":"NotUrgent","status":"ok","goalId":null,"goalParentId":null}]}]}"""
        val g = GarageParser.parse(text)
        assertEquals(listOf("Oil change", "Spark plugs"), g.serviceNames)
        val v = g.vehicles.single()
        assertEquals(listOf("Oil change"), v.recentDescriptions)
        assertTrue(v.due.first { it.id == 10 }.isGoalParent)
        assertEquals(10, v.due.first { it.id == 11 }.goalParentId)
        assertFalse(v.due.first { it.id == 12 }.isGoalLine || v.due.first { it.id == 12 }.isGoalParent)
        assertEquals(listOf(10, 12), v.rows.map { it.id })
    }

    @Test fun theOutboxKeepsTheLinesToMoveOn() {
        val item = Outbox.Item(5, "service", 1, JSONObject().put("description", "Oil change"), null, emptyList(), 10, listOf(11, 12))
        val back = Outbox.parse(Outbox.write(listOf(item))).single()
        assertEquals(10, back.reminderId)
        assertEquals(listOf(11, 12), back.alsoDone)
        // an outbox written by 0.8 has none
        val old = Outbox.parse("""[{"v":2,"id":1,"kind":"service","vehicleId":1,"body":{},"error":"","attachments":[],"reminderId":3}]""").single()
        assertEquals(emptyList<Int>(), old.alsoDone)
    }
}
