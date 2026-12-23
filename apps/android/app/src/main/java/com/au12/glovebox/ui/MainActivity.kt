package com.au12.glovebox.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.compose.BackHandler
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.DirectionsCar
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.MonitorHeart
import androidx.compose.runtime.LaunchedEffect
import com.au12.glovebox.canary.Carrier
import com.au12.glovebox.data.Garage
import com.au12.glovebox.service.CanaryLinkService
import com.au12.glovebox.sync.SyncWorker
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.Speed
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.au12.glovebox.data.EventLog
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.background
import androidx.compose.animation.togetherWith
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import com.au12.glovebox.data.LiveStatus
import com.au12.glovebox.data.Settings
import com.au12.glovebox.service.CarBtState
import com.au12.glovebox.canary.PhoneCanary
import com.au12.glovebox.service.TripService

class MainActivity : ComponentActivity() {

    lateinit var pairing: DonglePairing
    lateinit var canaryPairing: CanaryPairing
        private set

    val permissionsGranted = mutableStateOf(false)

    /** A glovebox://link code the app was opened with (from the web page's "Link a phone"). */
    val pendingLink = mutableStateOf<String?>(null)

    /** The QR scanner for the "Link a phone" code; its result lands in [pendingLink]. */
    val scanLink = registerForActivityResult(com.journeyapps.barcodescanner.ScanContract()) { r ->
        r.contents?.takeIf { it.startsWith("glovebox://link") }?.let { pendingLink.value = it }
            ?: r.contents?.let { android.widget.Toast.makeText(this, "That code isn't a Glovebox link code", android.widget.Toast.LENGTH_LONG).show() }
    }

    fun startScan() {
        scanLink.launch(com.journeyapps.barcodescanner.ScanOptions()
            .setDesiredBarcodeFormats(com.journeyapps.barcodescanner.ScanOptions.QR_CODE)
            .setPrompt("Scan the code from Link a phone")
            .setBeepEnabled(false)
            .setOrientationLocked(false))
    }

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            refreshPermissions()
            if (permissionsGranted.value) { maybeStartService("app opened"); CanaryLinkService.appVisible(this, true) }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        pairing = DonglePairing(this)
        canaryPairing = CanaryPairing(this)
        pendingLink.value = intent?.dataString?.takeIf { it.startsWith("glovebox://link") }
        refreshPermissions()
        setContent { GloveboxTheme { Root(this) } }
        if (!permissionsGranted.value) requestPermissions() else maybeStartService("app opened")
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        intent.dataString?.takeIf { it.startsWith("glovebox://link") }?.let { pendingLink.value = it }
    }

    override fun onResume() {
        super.onResume()
        refreshPermissions()
    }

    /** While the app is open it connects to a CANary that is awake nearby, wherever the car's Bluetooth stands. */
    override fun onStart() {
        super.onStart()
        CanaryLinkService.appVisible(this, true)
        Carrier.arrived(this)
    }

    override fun onStop() {
        CanaryLinkService.appVisible(this, false)
        super.onStop()
    }

    fun requiredPermissions(): Array<String> = buildList {
        add(Manifest.permission.BLUETOOTH_CONNECT)
        add(Manifest.permission.BLUETOOTH_SCAN)
        if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
    }.toTypedArray()

    fun requestPermissions() = permissionLauncher.launch(requiredPermissions())

    /** Pairs with the CANary Glovebox knows by [device]: the one in a car of the garage. Glovebox has its code. */
    fun connectCanary(device: String) {
        if (permissionsGranted.value) canaryPairing.start(null, device = device) else requestPermissions()
    }

    private fun refreshPermissions() {
        permissionsGranted.value = requiredPermissions()
            .filter { it != Manifest.permission.POST_NOTIFICATIONS }
            .all { ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED }
    }

    /** Opening the app only joins in if you're already in the car; it never connects at home. */
    fun maybeStartService(reason: String) {
        if (Settings.get(this).current.dongleMac != null && !LiveStatus.current.serviceRunning &&
            CarBtState.anyConnected()) {
            TripService.start(this, reason)
        }
    }
}

private enum class Tab(val label: String, val icon: ImageVector) {
    GARAGE("Garage", Icons.Outlined.DirectionsCar),
    CAR("Drive", Icons.Outlined.Speed),
    ACTIVITY("Activity", Icons.Outlined.History),
    SETTINGS("Settings", Icons.Outlined.Settings),
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Root(activity: MainActivity) {
    val ctx = LocalContext.current
    val settings by Settings.get(ctx).flow.collectAsStateWithLifecycle()
    if (!settings.signedIn) {
        Scaffold(containerColor = MaterialTheme.colorScheme.background) { pad ->
            Box(Modifier.fillMaxSize().padding(pad)) {
                // Testing a dongle needs no account: the people who can help with theirs often have none
                var testing by rememberSaveable { mutableStateOf(false) }
                BackHandler(enabled = testing) { testing = false }
                if (testing) {
                    val perms by activity.permissionsGranted
                    Column(Modifier.fillMaxSize()) {
                        GbTopBar("Test an OBD dongle", onBack = { testing = false })
                        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                            DongleTestPage(perms) { activity.requestPermissions() }
                        }
                    }
                } else SignInScreen(scannedLink = activity.pendingLink.value, onScan = { activity.startScan() }, onTestDongle = { testing = true })
            }
        }
        return
    }
    LaunchedEffect(Unit) { SyncWorker.now(ctx); SyncWorker.schedulePeriodic(ctx) }
    var tab by rememberSaveable { mutableStateOf(Tab.GARAGE) }
    /** CANary's pages: null closed, true the engine on this phone (an OBD dongle), false the CANary device in the car. */
    var canaryOpen by rememberSaveable { mutableStateOf<Boolean?>(null) }
    val stack = rememberSaveable(saver = ScreenStackSaver) { androidx.compose.runtime.mutableStateListOf<Screen>() }
    val nav = androidx.compose.runtime.remember(stack) { Navigator(stack) }
    val garage by Garage.get(ctx).flow.collectAsStateWithLifecycle()
    val top = nav.top
    BackHandler(enabled = tab == Tab.GARAGE && top != null && top !is Screen.Web) { nav.pop() }
    BackHandler(enabled = canaryOpen == null && tab != Tab.GARAGE) { tab = Tab.GARAGE }
    // screens that take the whole window: no tab bar while they are open
    val full = tab == Tab.GARAGE && (top is Screen.Edit || top is Screen.Viewer || top is Screen.Web || top is Screen.AddCar)
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            // Settings draws its own bar, with a back arrow on its inner pages
            if (tab != Tab.GARAGE && tab != Tab.SETTINGS) TopAppBar(
                navigationIcon = {
                    if (canaryOpen != null && tab == Tab.CAR) IconButton(onClick = { canaryOpen = null }) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Back") }
                },
                title = {
                    when {
                        canaryOpen != null && tab == Tab.CAR -> Text(if (canaryOpen == false) settings.canaryName ?: "CANary" else settings.dongleName ?: "OBD dongle")
                        tab == Tab.CAR -> Column {
                            Text("Drive", style = MaterialTheme.typography.titleLarge)
                            val car = rememberCarNow().name
                            if (car.isNotBlank()) Text(car, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        else -> Text(tab.label, style = MaterialTheme.typography.titleLarge)
                    }
                },
                actions = {
                    if (tab == Tab.ACTIVITY) {
                        IconButton(onClick = { shareLog(ctx) }) { Icon(Icons.Outlined.Share, "Share log") }
                        IconButton(onClick = { EventLog.clear() }) { Icon(Icons.Outlined.DeleteSweep, "Clear log") }
                    }
                    if (tab == Tab.CAR && canaryOpen == null && (settings.canaryMac != null || PhoneCanary.enabled(ctx))) {
                        IconButton(onClick = { canaryOpen = PhoneCanary.pagesHere(ctx) }) { Icon(Icons.Outlined.MonitorHeart, "CANary") }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
            )
        },
        bottomBar = {
            if (!full && !(canaryOpen != null && tab == Tab.CAR)) NavigationBar(containerColor = gb.surface, tonalElevation = 0.dp) {
                Tab.entries.forEach { t ->
                    NavigationBarItem(
                        selected = tab == t, onClick = { if (tab == t && t == Tab.GARAGE) nav.home(); tab = t },
                        icon = { Icon(t.icon, null) }, label = { Text(t.label) },
                        colors = androidx.compose.material3.NavigationBarItemDefaults.colors(indicatorColor = gb.sunken, selectedIconColor = gb.text, selectedTextColor = gb.text,
                            unselectedIconColor = gb.text3, unselectedTextColor = gb.text3),
                    )
                }
            }
        },
    ) { pad ->
        // the garage's own screens draw under the status bar (the car photo reaches the top); the rest sit below it
        val insets = if (tab == Tab.GARAGE) Modifier.padding(bottom = pad.calculateBottomPadding()) else Modifier.padding(pad)
        Box(Modifier.fillMaxSize().then(insets)) {
            when (tab) {
                Tab.GARAGE -> GarageStack(activity, nav, garage)
                Tab.CAR -> canaryOpen?.let { here -> CanaryDeviceScreen(here) { canaryOpen = null } } ?: DashboardScreen(activity, onOpenSettings = { tab = Tab.SETTINGS }, onOpenCanary = { canaryOpen = PhoneCanary.pagesHere(ctx) },
                    onAddCar = { id -> nav.home(); nav.push(Screen.AddCar(id)); tab = Tab.GARAGE })
                Tab.ACTIVITY -> ActivityScreen()
                Tab.SETTINGS -> SettingsScreen(activity, onOpenDevice = { canaryOpen = false; tab = Tab.CAR }, onOpenPhone = { canaryOpen = true; tab = Tab.CAR },
                    onAddCar = { id -> nav.home(); nav.push(Screen.AddCar(id)); tab = Tab.GARAGE })
            }
        }
    }
}

/** The garage and everything under it, sliding in from the right as you go deeper and back out as you return. */
@Composable
private fun GarageStack(activity: MainActivity, nav: Navigator, garage: com.au12.glovebox.data.GarageData) {
    val depth = nav.stack.size
    androidx.compose.animation.AnimatedContent(
        targetState = depth to nav.top,
        transitionSpec = {
            val forward = targetState.first >= initialState.first
            val enter = androidx.compose.animation.slideInHorizontally(androidx.compose.animation.core.tween(280)) { w -> if (forward) w / 4 else -w / 4 } +
                androidx.compose.animation.fadeIn(androidx.compose.animation.core.tween(220))
            val exit = androidx.compose.animation.slideOutHorizontally(androidx.compose.animation.core.tween(280)) { w -> if (forward) -w / 6 else w / 4 } +
                androidx.compose.animation.fadeOut(androidx.compose.animation.core.tween(180))
            enter togetherWith exit
        },
        contentKey = { it.second?.encode()?.toString() ?: "garage" },
        label = "garage",
    ) { (_, screen) ->
        Box(Modifier.fillMaxSize().background(gb.bg)) {
            when (screen) {
                null -> Box(Modifier.statusBarsPadding()) { GarageScreen(nav) }
                is Screen.Vehicle -> VehicleScreen(screen.id, nav, onConnect = { device -> activity.connectCanary(device) })
                is Screen.Records -> Column(Modifier.statusBarsPadding()) {
                    GbTopBar(Kinds.of(screen.kind).many, onBack = { nav.pop() }) {
                        IconButton(onClick = { nav.push(Screen.Web("/Vehicle/Index?vehicleId=${screen.vehicleId}&tab=${webTab(screen.kind)}")) }) {
                            Icon(Icons.Outlined.Language, "Open on the web")
                        }
                    }
                    RecordsScreen(screen.vehicleId, screen.kind, nav)
                }
                is Screen.Record -> Column(Modifier.statusBarsPadding()) {
                    GbTopBar(Kinds.of(screen.kind).one, garage.vehicle(screen.vehicleId)?.name, onBack = { nav.pop() })
                    RecordScreen(screen.vehicleId, screen.kind, screen.id, nav)
                }
                is Screen.Edit -> Box(Modifier.statusBarsPadding().navigationBarsPadding()) { EditScreen(screen, nav) }
                is Screen.Documents -> Column(Modifier.statusBarsPadding()) {
                    GbTopBar("Documents", onBack = { nav.pop() })
                    DocumentsScreen(screen.vehicleId, nav)
                }
                is Screen.Viewer -> Box(Modifier.statusBarsPadding().navigationBarsPadding()) { ViewerScreen(screen, nav) }
                is Screen.Canary -> Column(Modifier.statusBarsPadding()) {
                    val v = garage.vehicle(screen.vehicleId)
                    GbTopBar("CANary", v?.name, onBack = { nav.pop() })
                    if (v != null) CanaryPanel(v) else EmptyState("This vehicle is no longer in your garage", "")
                }
                is Screen.AddCar -> Box(Modifier.statusBarsPadding().navigationBarsPadding()) { AddCarScreen(screen.newCar, nav) }
                is Screen.Web -> Column(Modifier.statusBarsPadding().navigationBarsPadding()) {
                    GbTopBar("Glovebox", onBack = { nav.pop() })
                    WebScreen(screen.page) { nav.pop() }
                }
            }
        }
    }
}
