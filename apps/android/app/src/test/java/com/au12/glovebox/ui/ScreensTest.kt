package com.au12.glovebox.ui

import android.Manifest
import android.app.Application
import android.bluetooth.BluetoothManager
import android.companion.CompanionDeviceManager
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.onAllNodesWithText
import androidx.test.core.app.ActivityScenario
import com.au12.glovebox.data.DongleState
import com.au12.glovebox.data.EventLog
import com.au12.glovebox.data.Garage
import com.au12.glovebox.data.LiveStatus
import com.au12.glovebox.data.Settings
import com.au12.glovebox.data.Status
import com.au12.glovebox.data.TripPhase
import com.au12.glovebox.data.TripStore
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread

/**
 * Renders every screen with realistic data. Fails if a screen crashes while composing; with
 * -PrecordScreenshots it also refreshes the PNGs in docs/screenshots used by the README.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w400dp-h860dp-xxhdpi")
@OptIn(ExperimentalTestApi::class)
class ScreensTest {

    @get:Rule val compose = createEmptyComposeRule()

    private lateinit var server: ServerSocket
    private val app: Application get() = RuntimeEnvironment.getApplication()

    @Before
    fun seed() {
        // A fake LubeLogger so Settings shows a successful connection.
        server = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
        thread(isDaemon = true) {
            while (!server.isClosed) {
                val sock = runCatching { server.accept() }.getOrNull() ?: break
                sock.use { c ->
                    val path = c.getInputStream().bufferedReader().readLine().orEmpty().split(" ").getOrElse(1) { "/" }
                    val body = when {
                        path.startsWith("/api/vehicles") ->
                            """[{"id":1,"year":2016,"make":"BMW","model":"435i xDrive Gran Coupe","licensePlate":""},""" +
                                """{"id":2,"year":2018,"make":"Volkswagen","model":"Tiguan","licensePlate":""}]"""
                        path.startsWith("/api/vehicle/odometerrecords/latest") -> "61207"
                        path.startsWith("/api/app/sync") -> SYNC
                        path.startsWith("/api/app/canary") -> CANARY
                        path.startsWith("/api/app/vehicles/1/records/service") -> SERVICE
                        path.startsWith("/api/app/vehicles/1/records/note") -> NOTES
                        path.startsWith("/api/app/vehicles/") -> "{\"ok\":true,\"records\":[]}"
                        else -> "[]"
                    }.toByteArray()
                    c.getOutputStream().apply {
                        write("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n".toByteArray())
                        write(body)
                        flush()
                    }
                }
            }
        }

        shadowOf(app).grantPermissions(
            Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN,
            Manifest.permission.POST_NOTIFICATIONS,
        )
        val adapter = app.getSystemService(BluetoothManager::class.java).adapter
        val car = adapter.getRemoteDevice("00:1A:7D:DA:71:13").also { shadowOf(it).setName("BMW 41733") }
        val aa = adapter.getRemoteDevice("54:2B:57:0C:44:10").also { shadowOf(it).setName("MMI-BOX AA") }
        val buds = adapter.getRemoteDevice("F4:7B:09:31:9C:02").also { shadowOf(it).setName("Pixel Buds Pro") }
        shadowOf(adapter).setBondedDevices(setOf(car, aa, buds))

        app.getSystemService(CompanionDeviceManager::class.java)
            .let { shadowOf(it).addAssociation("8C:DE:52:A1:07:3F") }
        Settings.get(app).update {
            putString("baseUrl", "http://127.0.0.1:${server.localPort}")
            putString("apiKey", "3f757919f42548cebec90a692815e048")
            putInt("vehicleId", 1)
            putString("vehicleName", "2016 BMW 435i xDrive Gran Coupe")
            putString("dongleMac", "8C:DE:52:A1:07:3F")
            putString("dongleName", "VEEPEAK")
            putString("odoSource", "KOMBI")
            putStringSet("carBtMacs", setOf("54:2B:57:0C:44:10"))
        }
        Garage.get(app).store(SYNC)
        val trips = TripStore.get(app)
        trips.recordReading(98_502, "KOMBI")
        trips.markUploaded(98_502, Settings.get(app).current.toUploadValue(98_502))
        trips.recordReading(98_550, "KOMBI")

        val now = System.currentTimeMillis()
        LiveStatus.update {
            Status(serviceRunning = true, dongle = DongleState.CONNECTED, elmVersion = "ELM327 v2.2",
                androidAuto = true, carBluetooth = true, voltage = 14.2f, phase = TripPhase.ACTIVE,
                tripSince = now - 23 * 60_000, tripStartKm = 98_531, engineRpm = 1850, lastPollAt = now)
        }

        EventLog.init(app)
        EventLog.clear()
        listOf(
            "Car Bluetooth connected (54:2B:57:0C:44:10)",
            "Service woken: car Bluetooth",
            "BLE: serial on FFF0 notify=FFF1 write=FFF2",
            "ELM: ready (ELM327 v2.2)",
            "Android Auto connected",
            "Trip started (Android Auto) at 98531 km = 61225 mi",
            "Trip ended (car Bluetooth/Android Auto disconnected): 98502 km = 61207 mi, +18 km",
            "Upload queued (trip end)",
            "Uploaded odometer 61207 mi to LubeLogger (Odometer Record Added)",
            "Upload failed: HTTP 401 (check the API key / credentials and that the key has Editor rights)",
        ).forEach(EventLog::log)
    }

    @After
    fun stop() {
        server.close()
    }

    @Test fun garageLight() = shoot("garage-light", waitFor = "Oil service (counted by the car)")

    @Test @Config(qualifiers = "+night") fun garageDark() = shoot("garage-dark", waitFor = "Registration")

    @Test fun vehicle() = shoot("vehicle", open = CAR, waitFor = "Coming up")

    @Test @Config(qualifiers = "+night") fun vehicleDark() = shoot("vehicle-dark", open = CAR, waitFor = "Coming up")

    @Test fun service() = shoot("service", open = CAR, tile = "Service", waitFor = "Brake pads and rotors")

    @Test fun serviceRecord() = shoot("service-record", open = CAR, tile = "Service", then = "Brake pads and rotors", waitFor = "Wear sensors replaced too")

    @Test fun notes() = shoot("notes", open = CAR, tile = "Notes", waitFor = "Tire sizes")

    @Test fun documents() = shoot("documents", open = CAR, tile = "Documents", waitFor = "invoice.pdf")

    @Test fun addFuel() = shoot("add-fuel", open = CAR, then = "Log fuel-up", waitFor = "Filled to full")

    @Test fun canary() = shoot("canary", open = CAR, tile = "CANary", waitFor = "Worth a look")

    @Test fun dashboardLight() = shoot("dashboard-light", tab = "Drive")

    @Test @Config(qualifiers = "+night") fun dashboardDark() = shoot("dashboard-dark", tab = "Drive")

    @Test fun activity() = shoot("activity", tab = "Activity")

    @Test fun settings() = shoot("settings", tab = "Settings", waitFor = "This phone's car")

    @Test @Config(qualifiers = "+night")
    fun settingsDark() = shoot("settings-dark", tab = "Settings", waitFor = "This phone's car")

    private fun shoot(name: String, tab: String? = null, waitFor: String? = null, open: String? = null, tile: String? = null, then: String? = null) {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            compose.waitForIdle()
            if (open != null) {
                compose.waitUntil(10_000) { compose.onAllNodes(hasText(open)).fetchSemanticsNodes().isNotEmpty() }
                compose.onAllNodesWithText(open)[0].performClick()
                compose.waitForIdle()
            }
            if (tile != null) {
                // the record tiles sit at the foot of the car's page
                compose.onAllNodes(hasScrollToNodeAction())[0].performScrollToNode(hasText(tile))
                compose.onAllNodesWithText(tile)[0].performClick()
                compose.waitForIdle()
            }
            if (then != null) {
                compose.waitUntil(10_000) { compose.onAllNodes(hasText(then)).fetchSemanticsNodes().isNotEmpty() }
                compose.onAllNodesWithText(then)[0].performClick()
                compose.waitForIdle()
            }
            if (tab != null) compose.onAllNodesWithText(tab)[0].performClick()
            if (waitFor != null) compose.waitUntil(10_000) {
                compose.onAllNodes(hasText(waitFor)).fetchSemanticsNodes().isNotEmpty()
            }
            compose.waitForIdle()
            compose.onRoot().assertExists()
            // Software-draw the window (PixelCopy-based captureToImage isn't available under Robolectric).
            lateinit var bitmap: Bitmap
            scenario.onActivity { act ->
                val v = act.window.decorView
                bitmap = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
                v.draw(Canvas(bitmap))
            }
            if (System.getProperty("screenshots.record") == "true") {
                val dir = File(System.getProperty("screenshots.dir") ?: "build/screenshots").apply { mkdirs() }
                File(dir, "android-$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            }
        }
    }

    companion object {
        const val CAR = "BMW 435i xDrive Gran Coupe"

        /** Made-up data in the shape Glovebox 0.7's /api/app/sync returns. */
        val SYNC = """{"version":"3f2a9c01aa77b0de","server":{"glovebox":"0.7.0","canary":true,"locale":"en-US","currency":"$"},
          "account":{"name":"adam","permissions":["View","Edit"],"sections":[],"hideCosts":false},"vehicles":[
          {"id":1,"year":2016,"make":"BMW","model":"435i xDrive Gran Coupe","plate":"","identifier":"GBX 435","image":null,"odometer":61207,"odometerUnit":"mi",
           "odometerDate":"2026-12-16","dailyDistance":31.5,"usesHours":false,"canEdit":true,"canDelete":false,"canary":true,"electric":false,"tags":[],
           "due":[{"id":2,"description":"Registration","urgency":"PastDue","status":"overdue","dueDate":"2026-12-01","dueOdometer":null,"dueDays":-16,"dueDistance":0,"estimatedDays":-16,"notes":"","recurring":true,"progress":1.0},
                  {"id":4,"description":"Oil service (counted by the car)","urgency":"Urgent","status":"soon","dueDate":null,"dueOdometer":63195,"dueDays":0,"dueDistance":1988,"estimatedDays":63,"notes":"","recurring":true,"progress":0.8,"headsUpMark":0.7,"headsUpDistance":1500},
                  {"id":5,"description":"Brake fluid","urgency":"NotUrgent","status":"ok","dueDate":"2027-06-01","dueOdometer":null,"dueDays":166,"dueDistance":0,"estimatedDays":166,"notes":"","recurring":true,"progress":0.55,"headsUpMark":0.92,"headsUpDays":30}],
           "notes":[{"id":7,"title":"Tire sizes","text":"Front **225/40R19**, rear **255/35R19**\n\n- [x] Winter set in the garage\n- [ ] Rotate in spring","pinned":true,"files":[],"tags":["tires"]}],
           "documents":[{"kind":"service","recordId":12,"date":"2026-11-03","odometer":60900,"description":"Brake pads and rotors","files":[{"name":"invoice.pdf","url":"/documents/9f_invoice.pdf","kind":"pdf"},{"name":"Old pads","url":"/documents/2c_pads.jpg","kind":"image"}]}],
           "history":[{"kind":"service","recordId":12,"date":"2026-11-03","odometer":60900,"description":"Brake pads and rotors","cost":612.40,"files":2},
                      {"kind":"service","recordId":11,"date":"2026-08-21","odometer":57110,"description":"Oil service","cost":148.00,"files":0},
                      {"kind":"upgrade","recordId":3,"date":"2026-06-02","odometer":54300,"description":"Stage 1 tune","cost":595.00,"files":1}],
           "counts":{"reminder":3,"service":2,"repair":0,"upgrade":1,"fuel":24,"odometer":40,"tax":1,"note":1,"plan":2,"supply":3,"equipment":1,"inspection":0},
           "stats":{"fuelEconomy":"24.1","fuelEconomyUnit":"mpg","lastFuelDate":"2026-12-12","openPlans":2,"costThisYear":2314.85,"costTotal":6120.10,"costPerDistance":0.11},
           "fillUps":[],"recalls":[]},
          {"id":2,"year":2018,"make":"Volkswagen","model":"Tiguan","plate":"","identifier":"","image":null,"odometer":48120,"odometerUnit":"mi",
           "usesHours":false,"canEdit":true,"canary":false,"dailyDistance":22.0,
           "due":[{"id":9,"description":"Tire rotation","urgency":"NotUrgent","status":"info","dueDate":null,"dueOdometer":50000,"dueDays":0,"dueDistance":1880,"estimatedDays":85,"notes":"","recurring":true,"progress":0.75,"headsUpMark":0.7}],
           "notes":[],"documents":[],"history":[],"counts":{},"stats":{}}]}"""

        val SERVICE = """{"ok":true,"records":[
          {"id":12,"date":"2026-11-03","odometer":60900,"description":"Brake pads and rotors","cost":612.40,"notes":"Front and rear. **Pagid** pads, Zimmermann rotors.\n\n- Wear sensors replaced too","tags":["brakes"],
           "files":[{"name":"invoice.pdf","url":"/documents/9f_invoice.pdf"},{"name":"Old pads","url":"/documents/2c_pads.jpg"}],"extraFields":[]},
          {"id":11,"date":"2026-08-21","odometer":57110,"description":"Oil service","cost":148.00,"notes":"","tags":["oil"],"files":[],"extraFields":[]}]}"""

        val NOTES = """{"ok":true,"records":[{"id":7,"description":"Tire sizes","noteText":"Front **225/40R19**, rear **255/35R19**\n\n- [x] Winter set in the garage\n- [ ] Rotate in spring","pinned":true,"tags":["tires"],"files":[]}]}"""

        val CANARY = """{"ok":true,"week":"2026-12-14","worst":"advisory","stats":{"drives":9,"distance":"212 mi","duration":"5 h 40 min","economy":"24.1 mpg"},
          "tuned":false,"findings":[{"id":"timing_one_cylinder","title":"Ignition timing","headline":"One cylinder pulls timing","severity":"advisory",
          "value":"4.5°","sentence":"Cylinder 4 pulled up to 4.5° more timing than the others under load.","change":"new","drives":9,"drivesFlagged":2,
          "detail":"","causes":["A worn spark plug or coil","Carbon build-up"],"first":["Swap the coil with a neighbouring cylinder"],"urgency":"soon","urgencyText":"Within a few weeks."}],
          "passed":[{"id":"misfires","title":"Misfires","sentence":"None."}],"waiting":[],"codes":[],
          "selfTests":[{"name":"Catalytic converter, bank 1","value":0.71,"min":0,"max":0.75,"unit":"","passed":true,"close":true}],
          "device":{"name":"CANary","seen":"2026-12-17T07:40:00","service":[{"item":"oil","name":"Oil service","distance":"1,988 mi","km":3200,"days":null}]}}"""
    }
}
