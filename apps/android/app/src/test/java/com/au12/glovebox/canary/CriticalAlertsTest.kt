package com.au12.glovebox.canary

import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Test

class CriticalAlertsTest {
    @Test fun picksTheCriticalFindingsOfTheDrive() {
        val findings = """{"trip_active":true,"trip":"T9","worst":"critical","monitors":[
            {"id":"coolant_hot","title":"Coolant temperature","headline":"Engine running hot","status":"critical","text":"118 °C, limit 112 °C"},
            {"id":"fuel_trim","title":"Fuel trim","headline":"","status":"warning","text":"+14 %"}]}"""
        val a = JSONArray(CriticalAlerts.fromFindings(findings))
        assertEquals(1, a.length())
        assertEquals("T9", a.getJSONObject(0).getString("trip"))
        assertEquals("coolant_hot", a.getJSONObject(0).getString("id"))
    }

    @Test fun nothingWhenNoDriveIsOn() {
        assertEquals("[]", CriticalAlerts.fromFindings("""{"trip_active":false,"monitors":[{"id":"x","status":"critical"}]}"""))
        assertEquals("[]", CriticalAlerts.fromFindings("not json"))
    }
}
