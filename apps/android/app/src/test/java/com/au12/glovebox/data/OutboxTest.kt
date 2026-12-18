package com.au12.glovebox.data

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OutboxTest {
    @Test fun roundTrips() {
        val items = listOf(
            Outbox.Item(1, "fuel", 3, JSONObject().put("date", "2026-12-01").put("odometer", 61200).put("fuelConsumed", 12.4), null),
            Outbox.Item(2, "service", 3, JSONObject().put("description", "Oil"), "Refused", listOf(Outbox.Attachment("Receipt.jpg", "/x/receipt.jpg")), 9),
        )
        val back = Outbox.parse(Outbox.write(items))
        assertEquals(2, back.size)
        assertEquals(12.4, back[0].body.getDouble("fuelConsumed"), 0.0)
        assertEquals("Refused", back[1].error)
        assertEquals("Receipt.jpg", back[1].attachments.single().name)
        assertEquals(9, back[1].reminderId)
    }

    /** What Glovebox 0.5 and 0.6 left on the phone still goes to the server after the update. */
    @Test fun readsAnOlderOutbox() {
        val old = """[{"id":5,"kind":"fuel","vehicleId":2,"fields":{"date":"2026-12-02","odometer":"61207","fuel":"11.5","cost":"41.07","full":"true","notes":"x"},"error":""},
                      {"id":6,"kind":"note","vehicleId":2,"fields":{"description":"Trouble codes cleared","text":"P0300","tags":"canary"},"error":""},
                      {"id":7,"kind":"","vehicleId":2,"fields":{}}]"""
        val items = Outbox.parse(old)
        assertEquals(2, items.size)
        val fuel = items[0].body
        assertEquals(61207L, fuel.getLong("odometer"))
        assertEquals(11.5, fuel.getDouble("fuelConsumed"), 0.0)
        assertEquals(41.07, fuel.getDouble("cost"), 0.0)
        assertTrue(fuel.getBoolean("isFillToFull"))
        val note = items[1].body
        assertEquals("P0300", note.getString("noteText"))
        assertEquals("canary", note.getJSONArray("tags").getString(0))
    }
}
