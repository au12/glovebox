package com.au12.glovebox.data

import com.au12.glovebox.ui.dueWords
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The sync reply as Glovebox's AppController writes it (made-up data). */
class GarageParserTest {
    private val sample = """
    {"version":"3f2a9c01aa77b0de","server":{"glovebox":"0.5.0","lubelogger":"1.5.4","canary":true,"auth":true,"locale":"en-US","currency":"$"},
     "vehicles":[{"id":1,"year":2016,"make":"BMW","model":"435i xDrive Gran Coupe","plate":"ABC123","image":null,"odometer":103017,
       "odometerUnit":"mi","usesHours":false,"electric":false,"canEdit":true,"canary":true,"canaryDevice":{"id":"wican-1a2b","name":"BMW 435i","linkCode":"482913","firmware":"0.3.0"},
       "due":[{"id":4,"description":"Oil service (counted by the car)","urgency":"Urgent","metric":"Odometer","dueDate":null,"dueOdometer":105005,
               "dueDays":0,"dueDistance":1988,"notes":"","tags":["canary"]},
              {"id":2,"description":"Registration","urgency":"PastDue","metric":"Date","dueDate":"2026-12-01","dueOdometer":null,
               "dueDays":-16,"dueDistance":0,"notes":"Online at the DMV","tags":[]}],
       "notes":[{"id":7,"title":"Tire sizes","text":"Front 225/40R19","pinned":true,"tags":[],"files":[{"name":"tires.jpg","url":"/documents/abc_tires.jpg"}]}],
       "documents":[{"kind":"service","recordId":12,"date":"2026-11-03","odometer":102400,"description":"Brake pads","files":[{"name":"invoice.pdf","url":"/documents/9f_invoice.pdf"}]}]},
      {"id":2,"year":2018,"make":"Volkswagen","model":"Tiguan","plate":"","image":"/images/tig.jpg","odometer":0,"odometerUnit":"km",
       "usesHours":false,"electric":false,"canEdit":false,"canary":false,"due":[],"notes":[],"documents":[]}]}
    """.trimIndent()

    @Test fun parsesTheGarage() {
        val g = GarageParser.parse(sample)
        assertEquals("3f2a9c01aa77b0de", g.version)
        assertTrue(g.canaryOnServer)
        assertEquals("0.5.0", g.serverVersion)
        assertEquals(2, g.vehicles.size)
        val bmw = g.vehicle(1)!!
        assertEquals("2016 BMW 435i xDrive Gran Coupe", bmw.name)
        assertNull(bmw.image)
        assertEquals(2, bmw.pressing.size)
        assertEquals(Urgency.PastDue, bmw.due[1].urgency)
        assertNull(bmw.due[0].dueDate)
        assertEquals(105005, bmw.due[0].dueOdometer)
        assertNull(bmw.due[1].dueOdometer)
        assertEquals("abc_tires.jpg", bmw.notes[0].files[0].cacheName())
        assertEquals("invoice.pdf", bmw.documents[0].files[0].name)
        val tig = g.vehicle(2)!!
        assertEquals("/images/tig.jpg", tig.image)
        assertEquals("km", tig.odometerUnit)
    }

    @Test fun readsTheCarsCanaryDevice() {
        val g = GarageParser.parse(sample)
        assertEquals("482913", g.vehicles[0].canaryDevice?.linkCode)
        assertEquals("wican-1a2b", g.vehicles[0].canaryDevice?.id)
        assertEquals(null, g.vehicles[1].canaryDevice)
    }

    @Test fun describesWhenThingsAreDue() {
        val bmw = GarageParser.parse(sample).vehicle(1)!!
        assertEquals("in 1,988 mi", dueWords(bmw.due[0], bmw))
        assertEquals("16 days ago", dueWords(bmw.due[1], bmw))
    }

    @Test fun ignoresFilesThatArentOnTheServer() {
        val g = GarageParser.parse(sample.replace("/documents/9f_invoice.pdf", "https://elsewhere.example/x.pdf"))
        assertTrue(g.vehicle(1)!!.documents[0].files.isEmpty())
    }
}
