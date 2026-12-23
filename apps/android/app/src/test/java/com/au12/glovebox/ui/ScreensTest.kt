package com.au12.glovebox.ui

import com.au12.glovebox.dongle.Nearby
import com.au12.glovebox.dongle.DongleTester
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.Composable
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Arrangement
import androidx.activity.compose.setContent
import android.Manifest
import android.app.Application
import android.bluetooth.BluetoothManager
import android.companion.CompanionDeviceManager
import android.graphics.Bitmap
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.graphics.Canvas
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.onAllNodesWithText
import androidx.test.core.app.ActivityScenario
import com.au12.glovebox.canary.Carrier
import com.au12.glovebox.canary.Listed
import com.au12.glovebox.canary.Outbox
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
import org.robolectric.shadows.ShadowNetworkCapabilities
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
    @Volatile private var sync = SYNC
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
                        path.startsWith("/api/app/sync") -> sync
                        path.startsWith("/api/app/vin/") -> """{"vin":"$NEW_VIN","whole":true,"checkDigit":true,"year":2022,"make":"Ford","model":"F-150","fuelType":"Gasoline","details":"SuperCrew, 3.5L V6","source":"nhtsa","vehicle":null}"""
                        path.startsWith("/api/app/canary/status") -> STATUS
                        path.startsWith("/api/app/canary") -> CANARY
                        path.startsWith("/api/canary") -> """{"ok":true,"have_profile":true,"received":0}"""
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
        shadowOf(adapter).setEnabled(true)
        val cm = app.getSystemService(ConnectivityManager::class.java)
        shadowOf(cm).setNetworkCapabilities(cm.activeNetwork, ShadowNetworkCapabilities.newInstance().also { shadowOf(it).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) })
        Settings.get(app).current.canaries.forEach { Settings.get(app).dropCanary(it.mac) }
        val car = adapter.getRemoteDevice("00:1A:7D:DA:71:13").also { shadowOf(it).setName("BMW 41733") }
        val aa = adapter.getRemoteDevice("54:2B:57:0C:44:10").also { shadowOf(it).setName("MMI-BOX AA") }
        val buds = adapter.getRemoteDevice("F4:7B:09:31:9C:02").also { shadowOf(it).setName("Pixel Buds Pro") }
        shadowOf(adapter).setBondedDevices(setOf(car, aa, buds))

        app.getSystemService(CompanionDeviceManager::class.java)
            .let { shadowOf(it).addAssociation("8C:DE:52:A1:07:3F") }
        Settings.get(app).update {
            remove("debugUntil")
            putString("baseUrl", "http://127.0.0.1:${server.localPort}")
            putString("apiKey", "3f757919f42548cebec90a692815e048")
            putInt("vehicleId", 1)
            putString("vehicleName", "2016 BMW 435i xDrive Gran Coupe")
            putString("dongleMac", "8C:DE:52:A1:07:3F")
            putString("dongleName", "VEEPEAK")
            putString("odoSource", "KOMBI")
            putStringSet("carBtMacs", setOf("54:2B:57:0C:44:10"))
        }
        sync = SYNC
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
            "Sending queued (trip end)",
            "Sent odometer 61207 mi to Glovebox (Odometer Record Added)",
            "Not sent: HTTP 401 (check the API key / credentials and that the key has Editor rights)",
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

    @Test fun vehicleVin() = shoot("vehicle-vin", open = CAR, then = "View VIN", waitFor = "Hide VIN")

    @Test @Config(qualifiers = "+night") fun vehicleVinDark() = shoot("vehicle-vin-dark", open = CAR, then = "View VIN", waitFor = "Hide VIN")

    /** CANary read a VIN that nobody in the garage has. */
    private fun newCar() {
        sync = SYNC.replace("\"newCars\":[]", "\"newCars\":[$NEW_CAR]")
        Garage.get(app).store(sync)
    }

    @Test fun newCarFound() { newCar(); shoot("new-car", waitFor = "Add it to the garage") }

    @Test @Config(qualifiers = "+night") fun newCarFoundDark() { newCar(); shoot("new-car-dark", waitFor = "Add it to the garage") }

    @Test fun addCar() { newCar(); shoot("add-car", then = "Add it to the garage", waitFor = "Add to the garage") }

    @Test fun addACarByHand() { shoot("add-a-car", listTo = "Add a car", then = "Add a car", waitFor = "Add to the garage") }

    @Test fun service() = shoot("service", open = CAR, tile = "Service", waitFor = "Brake pads and rotors")

    @Test fun serviceRecord() = shoot("service-record", open = CAR, tile = "Service", then = "Brake pads and rotors", waitFor = "Wear sensors replaced too")

    @Test fun notes() = shoot("notes", open = CAR, tile = "Notes", waitFor = "Tire sizes")

    @Test fun documents() = shoot("documents", open = CAR, tile = "Documents", waitFor = "invoice.pdf")

    @Test fun addFuel() = shoot("add-fuel", open = CAR, then = "Log fuel-up", waitFor = "Filled to full")

    @Test fun canary() = shoot("canary", open = CAR, tile = "CANary", waitFor = "Worth a look")

    @Test fun dashboardLight() = shoot("dashboard-light", tab = "Drive")

    @Test @Config(qualifiers = "+night") fun dashboardDark() = shoot("dashboard-dark", tab = "Drive")

    @Test fun activity() = shoot("activity", tab = "Activity")

    /** A CANary that slept off with one drive on the phone (no internet yet) and one half copied. */
    private fun canaryPaired(vin: String = "WBA4B3C57GG000001") {
        sync = SYNC.replace("\"electric\":false,\"tags\":[],", "\"electric\":false,\"tags\":[],\"canaryDevice\":{\"id\":\"canary-demo01\",\"name\":\"CANary\",\"linkCode\":\"482913\",\"firmware\":\"0.10.0\",\"seenAt\":${System.currentTimeMillis() / 1000 - 1800},\"vin\":\"WBA4B3C57GG000001\",\"odometer\":61236,\"odometerAt\":${System.currentTimeMillis() / 1000 - 1900},\"recordsOdometer\":true},")
        Garage.get(app).store(sync)
        Settings.get(app).update { remove("dongleMac"); remove("dongleName") }
        LiveStatus.update { Status() }
        Settings.get(app).sawCanary("34:85:18:00:00:01", "CANary", "canary-demo01")
        app.getSystemService(CompanionDeviceManager::class.java).let { shadowOf(it).addAssociation("34:85:18:00:00:01") }
        val store = Carrier.store(app)
        store.forget("canary-demo01")
        val now = System.currentTimeMillis() / 1000
        fun listed(hoursAgo: Double, km: Double, minutes: Int, size: Int) = (now - (hoursAgo * 3600).toLong()).let { at ->
            val body = ByteArray(size) { (it * 31 + size).toByte() }
            Listed("2026d${at % 100000}-demo", at, minutes * 60L, km, size * 6L, "ready", "cnz", size.toLong(), true,
                "%08x".format(java.util.zip.CRC32().apply { update(body) }.value), "00000000", "", 0, false, 100) to body
        }
        val drives = listOf(listed(1.2, 18.4, 24, 40_000), listed(9.5, 18.1, 26, 60_000), listed(27.0, 6.2, 11, 9_000), listed(33.0, 7.0, 13, 9_100), listed(50.0, 112.6, 81, 200_000))
        store.listed(Outbox("canary-demo01", "0.10.0", now, 5, vin, "off", false, true, "", false, "", false, true, drives.map { it.first }))
        store.placed("canary-demo01", 1, "2016 BMW 435i xDrive Gran Coupe", "vin")
        store.append("canary-demo01", drives[0].first.id, 0, drives[0].second.copyOf(26_000))
        store.append("canary-demo01", drives[1].first.id, 0, drives[1].second)
        check(store.finish("canary-demo01", drives[1].first.id))
        store.failed("canary-demo01", drives[1].first.id, "", 3_600_000)
        drives.drop(2).forEach { store.delivered("canary-demo01", it.first.id) }
        store.checkin("canary-demo01", "{}", now - 1800)
        store.checkinDelivered("canary-demo01", now - 1800, true)
    }

    @Test fun canaryConnection() { canaryPaired(); shoot("canary-connection", tab = "Settings", then = "Car device", waitFor = "The car it's in") }

    @Test fun canaryHistory() = show("canary-history", { Heading("Where it has been") }) { StaysList(Garage.get(app).current.canary("canary-demo01")!!) }

    @Test fun canaryDetails() { canaryPaired(); shoot("canary-details", tab = "Settings", then = "Car device", scrollTo3 = "Driver with this phone", waitFor = "Where it has been") }

    /** His phone in her car, while hers has CANary. */
    @Test fun canaryElsewhere() {
        canaryPaired()
        val f = com.au12.glovebox.canary.Facts(link = com.au12.glovebox.canary.LinkState.Elsewhere("canary-demo01", "CANary", "iPhone 3c4"), elsewhere = "Sarah", firmware = "0.10.0", seenAgoS = 600, onCanary = 1, onPhone = 1,
            carName = "2016 BMW 435i xDrive Gran Coupe", byVin = true, carHow = "vin", serverMs = 40, canaryOn = true, inGlovebox = 47, heardAgoS = 60)
        show("canary-elsewhere", { Heading("Car device") }) { CanaryBody(f, "CANary", Carrier.store(app).get("canary-demo01"), Garage.get(app).current, {}, {}, {}, {}, {}) }
    }

    /** What the link says, for a screen that asks it (there is no radio here). */
    @Suppress("UNCHECKED_CAST")
    private fun link(state: com.au12.glovebox.canary.LinkState) {
        val f = com.au12.glovebox.service.CanaryLinkService::class.java.getDeclaredField("_state").apply { isAccessible = true }
        (f.get(null) as kotlinx.coroutines.flow.MutableStateFlow<com.au12.glovebox.canary.LinkState>).value = state
    }

    /** Set up in a car nobody has added yet: Glovebox says what car it is, and there is nothing to choose, only to add. */
    @Test fun setUpInANewCar() {
        canaryPaired(vin = NEW_VIN)
        sync = SYNC.replace("\"newCars\":[]", "\"newCars\":[${NEW_CAR.replace("canary-demo02", "canary-demo01")}]")
            .replace("\"vehicleId\":1,\"newCar\":0,\"vin\":\"WBA4B3C57GG000001\"", "\"vehicleId\":0,\"newCar\":3,\"vin\":\"$NEW_VIN\"")
        Garage.get(app).store(sync)
        Carrier.store(app).placed("canary-demo01", 0, "", "new", 3, "2022 Ford F-150")
        link(com.au12.glovebox.canary.LinkState.Ready("canary-demo01", "CANary-mo01", "0.10.0", true))
        try {
            var added = 0
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { act ->
                    act.setContent {
                        GloveboxTheme {
                            androidx.compose.material3.Surface(androidx.compose.ui.Modifier.fillMaxSize()) {
                                Column(androidx.compose.ui.Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) { CanarySetupFlow(act, {}, {}, { added = it }) }
                            }
                        }
                    }
                }
                compose.waitForIdle()
                compose.onNodeWithText("2022 Ford F-150, not in your garage yet").assertExists()
                draw(scenario, "canary-setup-new-car")
                compose.onNodeWithText("Add the car").performClick()
                compose.waitForIdle()
                check(added == 3) { "the new car's number goes along" }
            }
        } finally { link(com.au12.glovebox.canary.LinkState.Off) }
    }

    @Test fun drivingWithCanary() { canaryPaired(); shoot("drive-canary", tab = "Drive", waitFor = "ODOMETER") }

    @Test fun carDevice() = shoot("car-device", tab = "Settings", then = "Car device", waitFor = "Test this dongle")

    @Test @Config(qualifiers = "+night") fun carDeviceDark() = shoot("car-device-dark", tab = "Settings", then = "Car device", waitFor = "Test this dongle")

    @Test fun addDevice() {
        show("add-device", { Heading("Add a device") }) { com.au12.glovebox.ui.AddDeviceBody(NEARBY, true, {}) {} }
    }

    @Test fun dongleTest() {
        show("dongle-test", { Heading("Test an OBD dongle") }) { DongleTestBody(DongleTester.State.Idle, NEARBY, true, {}, true, {}, {}) }
    }

    @Test fun dongleTestDone() {
        show("dongle-test-done", { Heading("Test an OBD dongle") }) {
            DongleTestBody(DongleTester.State.Done("Vgate iCar Pro", "full", "It answers as ELM327 v2.3. It knows every command CANary uses, BMW's addressing included. The connection takes 38 ms for one command. " +
                "The car is on CAN 500 kbit/s, 11-bit. One reading takes 46 ms, and six fit into one request.", File("glovebox-dongle-ios-vlink-20261222-1012.json"), true), NEARBY, true, {}, true, {}, {})
        }
    }

    @Test fun dongleFromSignIn() {
        Settings.get(app).update { remove("baseUrl"); remove("apiKey") }
        shoot("sign-in", then = "Test an OBD dongle (no account needed)", waitFor = "Test it with the car")
    }

    @Test fun checkDongle() = shoot("check-dongle", tab = "Settings", scrollTo = "Help and support", then = "Help and support", then2 = "Check everything", waitFor = "Health checks")

    @Test fun check() { canaryPaired(); shoot("check", tab = "Settings", scrollTo = "Help and support", then = "Help and support", then2 = "Check everything", waitFor = "In the background") }

    @Test fun help() {
        Settings.get(app).update { putLong("debugUntil", System.currentTimeMillis() / 1000 + 7 * 86_400) }
        shoot("help", tab = "Settings", scrollTo = "Help and support", then = "Help and support", waitFor = "Mark this moment")
    }

    @Test fun settings() = shoot("settings", tab = "Settings", waitFor = "The dongle's car")

    @Test @Config(qualifiers = "+night")
    fun settingsDark() = shoot("settings-dark", tab = "Settings", waitFor = "The dongle's car")

    @Composable private fun Heading(text: String) = androidx.compose.material3.Text(text, style = androidx.compose.material3.MaterialTheme.typography.titleLarge)

    /** One page on its own, with made-up neighbours: what a scan finds can't be played here. */
    private fun show(name: String, top: @Composable () -> Unit, body: @Composable () -> Unit) {
        ActivityScenario.launch(androidx.activity.ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { act ->
                act.setContent {
                    GloveboxTheme {
                        androidx.compose.material3.Surface(androidx.compose.ui.Modifier.fillMaxSize()) {
                            Column(androidx.compose.ui.Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) { top(); body() }
                        }
                    }
                }
            }
            compose.mainClock.autoAdvance = false // the search's spinner never comes to rest
            compose.mainClock.advanceTimeBy(500)
            compose.onRoot().assertExists()
            draw(scenario, name)
        }
    }

    private fun shoot(name: String, tab: String? = null, waitFor: String? = null, open: String? = null, tile: String? = null, then: String? = null, scrollTo: String? = null, then2: String? = null, scrollTo3: String? = null, listTo: String? = null) {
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
            if (tab != null) {
                compose.onAllNodesWithText(tab)[0].performClick()
                compose.waitForIdle()
            }
            if (scrollTo != null) compose.onAllNodesWithText(scrollTo)[0].performScrollTo()
            if (listTo != null) compose.onAllNodes(hasScrollToNodeAction())[0].performScrollToNode(hasText(listTo))
            for (tap in listOfNotNull(then, then2)) {
                compose.waitUntil(10_000) { compose.onAllNodes(hasText(tap)).fetchSemanticsNodes().isNotEmpty() }
                compose.onAllNodesWithText(tap)[0].performClick()
                compose.waitForIdle()
            }
            if (waitFor != null) compose.waitUntil(10_000) {
                compose.onAllNodes(hasText(waitFor)).fetchSemanticsNodes().isNotEmpty()
            }
            if (scrollTo3 != null) compose.onAllNodesWithText(scrollTo3)[0].performScrollTo()
            compose.waitForIdle()
            compose.onRoot().assertExists()
            draw(scenario, name)
        }
    }

    private fun draw(scenario: ActivityScenario<out android.app.Activity>, name: String) {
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

    companion object {
        const val CAR = "BMW 435i xDrive Gran Coupe"

        val NEARBY = listOf(
            Nearby(Nearby.Kind.CANARY, "34:85:18:00:00:01", "CANary", "CANary", 4, -52),
            Nearby(Nearby.Kind.BLE, "8C:DE:52:A1:07:3F", "VEEPEAK", "Veepeak OBDCheck BLE", 3, -58),
            Nearby(Nearby.Kind.CLASSIC, "00:1D:A5:68:98:8A", "OBDII", "OBDII", 2, -71, bonded = false),
            Nearby(Nearby.Kind.BLE, "11:22:33:44:55:66", "", "Unnamed", 0, -88),
        )

        /** Glovebox 0.12's /api/app/canary/status. */
        val STATUS = """{"ok":true,"enabled":true,"canEnable":true,"serverTime":1797800000,"device":{"id":"canary-demo01","name":"CANary","drives":47,"seenAt":${System.currentTimeMillis() / 1000 - 1800},"driveIds":[]}}"""

        const val NEW_VIN = "1FTFW1E51NFA00001"
        val NEW_CAR = """{"id":3,"vin":"$NEW_VIN","name":"2022 Ford F-150","year":2022,"make":"Ford","model":"F-150","fuelType":"Gasoline","details":"SuperCrew, 3.5L V6","device":"canary-demo02","deviceName":"CANary","since":1766246400,"seenAt":1766250000,"drives":2,"near":null}"""

        /** Made-up data in the shape Glovebox 0.14's /api/app/sync returns. */
        val SYNC = """{"version":"3f2a9c01aa77b0de","server":{"glovebox":"0.14.0","canary":true,"canaryByVin":true,"locale":"en-US","currency":"$"},
          "newCars":[],"canaryPhones":[{"phone":"${Settings.get(RuntimeEnvironment.getApplication()).phoneName}","driver":"Adam"},{"phone":"iPhone 3c4","driver":"Sarah"}],
          "canaries":[{"device":"canary-demo01","name":"CANary","firmware":"0.10.0","vehicleId":1,"newCar":0,"vin":"WBA4B3C57GG000001","seenAt":1797800000,"unsure":false,
            "stays":[{"vehicleId":1,"car":"2016 BMW 435i xDrive Gran Coupe","vin":"WBA4B3C57GG000001","from":1797500000,"to":0,"how":"vin","by":""},{"vehicleId":2,"car":"2018 Volkswagen Tiguan","vin":"3VV2B7AX5JM012345","from":1792000000,"to":1797500000,"how":"setup","by":"adam"}]}],
          "account":{"name":"adam","permissions":["View","Edit"],"sections":[],"hideCosts":false},"vehicles":[
          {"id":1,"vin":"WBA4B3C57GG000001","year":2016,"make":"BMW","model":"435i xDrive Gran Coupe","plate":"","identifier":"GBX 435","image":null,"odometer":61207,"odometerUnit":"mi",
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
          {"id":2,"vin":"3VV2B7AX5JM012345","year":2018,"make":"Volkswagen","model":"Tiguan","plate":"","canaryDevice":{"id":"canary-demo07","name":"CANary","linkCode":"482913","firmware":"0.10.0","seenAt":1797800000,"odometer":48120,"odometerAt":1797800000,"recordsOdometer":true},"identifier":"","image":null,"odometer":48120,"odometerUnit":"mi",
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
