# Phone apps

The Glovebox apps for Android and iPhone, from 0.5.0, are built in this repository (`apps/android`,
`apps/ios`) and come with every release: the APK is attached to it, the iPhone app goes to TestFlight.
From 0.7.0 they look like the web pages (the same instrument-cluster colours, the Barlow type, the car's
photo and the drum odometer) and cover the same records:

- **Garage:** every car with its photo, plate and odometer, the two things due soonest, and a
  **Needs attention** list across all cars, soonest first. What's due is worked out for today on the
  phone, so it stays right offline. The car you're in says **You're in it**. **Add a car** takes its VIN, typed or
  scanned, and fills in the rest ([The VIN of every car](vin.md)).
- **A car's page:** the photo with the odometer rolling up, **View VIN** with the label to copy it from, Log fuel-up, Odometer and + for any other
  record, **Coming up** with each reminder's gauge and a **Log it** button (it adds the service and moves
  a repeating reminder on, like **Done** on the web), recent history, the figures at a glance, pinned
  notes, and a tile for every kind of record.
- **Every kind of record:** service, repairs, upgrades, fuel, odometer, taxes, notes, reminders,
  planner, supplies, equipment and inspections (read-only), with tag filters, each record in full,
  and adding and changing them with the server's own fields, your extra fields, tags and attachments
  (photos, the camera, files). A new record is saved straight away, or kept on the phone and sent
  later when the server can't be reached; changing one needs a connection.
- **Notes** always show as rich text (headings, lists, checkboxes, tables, links). You write them in
  markdown, with a Preview and buttons for the common marks.
- **Documents** open in the app: PDFs page by page, photos you can zoom, text and markdown. Share hands
  the file on under its real name; Save keeps a copy (Downloads on Android, Files on iPhone). Every
  car's documents are on one page, and the ones already on the phone say so.
- **The car itself:** through a CANary device or an ordinary OBD dongle, over Bluetooth, the CANary report, and any other page of the web app, signed in.

The apps work with an older server too, with what it sends: a 0.6 server gives no photos, history or
figures, and a note at the top of the garage says so.

Nothing here changes a server that no phone uses.

## The car's device

What's in the car's OBD port reads the odometer, records drives and watches for problems. Two kinds work, and both are under
**Settings > Car device** on both phones (from 0.13):

| | A CANary device (WiCAN Pro) | An OBD dongle (a Bluetooth adapter like the Veepeak) |
| --- | --- | --- |
| Works | by itself, any phone or none | while this phone is in the car |
| Reads | as fast as the car answers | a few to a few dozen readings a second |
| Cars | since about 2008 | those, and with a dongle older ones too (standard readings) |
| iPhone | yes | Bluetooth LE dongles only |

**Add a device** looks for both and lists what it finds, the likeliest first; tap yours. One car needs one device: with both
in a car, the CANary device does the work and the dongle is left alone.

**The device belongs to the car, the phone to you.** A phone isn't tied to a car: it goes along in whichever one you drive or
ride in, and connects to what is in that one. **Your cars' devices** lists the devices of every car you share. A car whose CANary
this phone doesn't know yet has **Connect** beside it: once, in that car with the ignition on. Glovebox knows the CANary's code, so
there is nothing to type.

A device that is moved to another car is noticed by the VIN, a CANary and a dongle alike, and its drives go to the car they were
made in ([Which car a CANary is in](canary.md#which-car-a-canary-is-in)).

<table>
  <tr>
    <td width="33%"><img src="screenshots/android-car-device.png" alt="A dongle on the Car device page"></td>
    <td width="33%"><img src="screenshots/android-add-device.png" alt="Adding a device"></td>
    <td width="33%"><img src="screenshots/android-dongle-test-done.png" alt="A dongle tested"></td>
  </tr>
</table>

### With an OBD dongle

The app runs CANary's own engine (the same code as the device's firmware) and lets it talk to the car through the dongle. Each
drive is recorded on the phone, checked while you drive, and sent to Glovebox afterwards; the weekly report is the same one. It
only reads: the engine's read-only check runs before any request reaches the dongle. **Live data** opens CANary's pages for it.
**Health checks and drive reports** needs CANary switched on in Glovebox (**Admin > CANary**; the owner account can do it from this
page). Without it an Android phone still keeps the odometer.

**One request takes** on the page is the dongle's speed. Under 90 ms is quick; above 220 ms short changes are missed. What a dongle
can't do, and how the engine makes the most of a slow one, is in CANary's
[docs/dongles.md](https://github.com/au12/CANary/blob/main/docs/dongles.md).

**Knowing you're in the car.** A dongle has power day and night, so being near it says nothing.

- **Android** knows when the phone joins the car's Bluetooth or Android Auto starts, connects then, and lets go when you leave.
- **The iPhone** doesn't tell apps that. Three things start it: CarPlay while the app runs, an automation in Apple's Shortcuts
  ("I got in the car", **Start it from Shortcuts** has the steps), and **Look for the car by itself**: every few minutes while the
  dongle is near, the app asks it for the battery voltage, which doesn't wake the car, and starts when the battery is being
  charged. The last needs no setup and can miss the first minutes of a drive, up to ten where the phone is always near the
  parked car.

**Test an OBD dongle** (**Settings > Help and support**, and on the sign-in page, so it needs no account) finds dongles nearby, says
in plain words what one can do, and makes one file to share or to
[send in](https://github.com/au12/CANary/issues/new?template=dongle.yml). That file is what's needed to support a dongle nobody here
has. On Android it tests Bluetooth LE, classic Bluetooth and Wi-Fi dongles; for a Wi-Fi one join its network first. It leaves out
Bluetooth addresses and the end of the VIN.

Not tried on a real car yet: whole drives through a dongle on either phone. They are tested with both apps' own code against a
simulated dongle, slow, with the habits of cheap clones, and dropping out in the middle.

## CANary and the phone

With a WiCAN Pro running CANary, a phone that rides along brings everything it records to Glovebox. The two only have
to be near each other for the copying and the phone only has to be online for the delivery; it doesn't matter when.

**Setting it up**, in the car with the ignition on: **Settings > Car device > Add a device**, and tap the one it finds.
The rest happens by itself, and a step only asks when it can't know:

1. **Connect.** The first phone needs no code. A later one does; Glovebox hands it to the app once CANary has checked
   in, and it can be typed (on the web under **Admin > CANary**, or on the first phone on CANary's own page).
2. **Glovebox knows the car.** The phone brings CANary's first check-in, and Glovebox tells the car from the VIN in it. If that
   car isn't in your garage yet, the app offers to add it, year, make and model filled in. It only asks which car it is when the
   car gives no VIN and there are several it could be. If CANary is switched off on the server and you're the owner, **Switch
   CANary on** does it from the phone.

![A CANary on the Car device page](screenshots/android-canary-connection.png)

**From then on** the phone connects by itself in the car, with the app closed and the phone in a pocket, and lets go when
CANary goes to sleep. A connection that drops is made again at once, and copying goes on where it was.

- **Drives** are copied while they are recorded, so most of one is on the phone when the engine stops. They go to
  Glovebox with the phone's own token whenever it is online. **Settings > Car device** shows where they are: how many
  are still on CANary, on the phone and in Glovebox, and the one that is moving.
- **CANary's own pages**: live readings, checks, codes, the car's tests, settings. They stay up when the connection
  drops for a moment. Files they offer are saved on the phone, and **Update CANary** works without internet in the
  car: the phone downloads the release and sends it over Bluetooth, going on where it was after a drop.
- **Mark this moment** puts a marker in the drive; it shows on the drive's charts in Glovebox.
- **Critical findings:** when a check turns critical during a drive, the phone alerts once, with sound. Everything else
  waits for the drive's summary.
- **Fill-ups and oil services** CANary noticed are offered as records, date and odometer filled in.
- **Clearing trouble codes,** on the Codes page, with the ignition on and the engine off, after a second confirmation.
  Nothing else the app or CANary does ever changes the car. A note with the codes goes into the car's history.

### Two phones in one car

Each phone can be paired with the CANary of every car, and any phone may ride along. **One has CANary at a time** (CANary 0.10):

- **The first to connect has it for the drive.** It collects the drives; the other phone says who has it, keeps off CANary and
  needs nothing done.
- **When that phone is gone for a minute** (its owner got out, its battery died), the other one steps in by itself. A shorter gap,
  such as a dropped connection, keeps the place.
- **Use this phone instead** takes CANary over at once, for live data on the other phone or because you want it that way. What had
  been copied stays good.

Two phones never send the same drive at the same time either: the server lets one through and tells the other to wait
([Several phones](canary.md#several-phones)). With a CANary from before 0.10, two connected phones share the drives out as they
used to.

**Whose drive it was.** A drive notes the phone that was along, and the mileage log names its owner. **Driver with this phone**
(**Settings > Car device**) is that name: by default the account's, worth setting when two phones share one sign-in.

<table>
  <tr>
    <td width="33%"><img src="screenshots/android-canary-elsewhere.png" alt="Another phone has CANary for this drive"></td>
    <td width="33%"><img src="screenshots/android-new-car.png" alt="A car that isn't in the garage yet"></td>
    <td width="33%"><img src="screenshots/android-canary-details.png" alt="Which car it is in, where it has been, and the driver"></td>
  </tr>
</table>

**CANary's own Wi-Fi is optional.** Add your home network on the same page and drives also reach Glovebox with no phone
around. The app then gives CANary this server's address, the car and a key of its own
(`POST /api/app/canary/setup`).

**A CANary from before 0.8** sends its drives itself, through the phone, which only works while both are connected and
online. The app sets it up for that by itself, and says that an update would help. App, CANary and server can be
updated in any order.

**When something doesn't work,** **Check everything** goes through each step and has a button for what can be put right.
See [Help, debug mode and reports](debug.md).

The messages between phone and CANary are described in au12/CANary `docs/phone-link.md`. The whole way is tested with
both apps' own code, CANary's own engine and this server, over a simulated radio that is slow, stalls and drops
([development.md](development.md#the-whole-way-of-a-drive)). Phones differ in how they treat Bluetooth in the
background, and that no simulation shows; a [report](debug.md) from a real one is welcome.

## The Android app

`apps/android` started as a copy of OdoSync (its `main` branch, 0.1.2), renamed to `com.au12.glovebox`,
so everything OdoSync does carries over: the dash odometer over Bluetooth from a Veepeak
or other ELM327 dongle, on any make since 0.13, connecting only once the phone joins the car's Bluetooth, letting go of the
dongle when you leave, no Wi-Fi or sound in the car, the trip notifications and the activity log.
On top of that it has the **Garage** tab described above, and opens any other page of the web app,
signed in. Records added offline wait on the phone, with their attachments, and go at the next sync.

**Settings** is one short list: the account (tap for sync, sign-out and anything waiting to send),
**Car device** (and **The dongle's car**, with a dongle), keeping documents on the phone, **Permissions** and **Help and support**. Each row says where it stands and opens a
page with the details. Anything that needs doing (a missing permission, records the server refused)
shows at the top.

**The odometer comes from one device, never two.** A car with CANary needs no OBD dongle: CANary
reads the dash odometer and Glovebox writes one odometer record a day from its check-ins. The
**Drive** tab is about the car you're in: its CANary's last reading with when it was written, or the dongle's reading and what was
sent to Glovebox. A dongle that is plugged into another of your cars is that car's from then on, by the VIN, and a reading taken in
one car never goes to another.

**The engine and the odometer** share the dongle. Until a drive begins the app asks for the dash odometer the way OdoSync did
(BMW, Volkswagen, then the standard reading); during a drive CANary's engine has the dongle to itself and hands the odometer over.
Without CANary on the server only the odometer is read, about once a minute.

The engine is copied in from au12/CANary by `apps/android/tools/sync-canary.sh` (sources in
`app/src/main/cpp/canary_core`, profiles and device pages in `app/src/main/assets/canary`). CANary is
GPL-3.0, so an APK that contains it is GPL-3.0 as a whole.

**CANary in the car over Bluetooth.** See [CANary and the phone](#canary-and-the-phone); the rest is the same on
both phones.

Tests: `./gradlew :app:testDebugUnitTest :app:lintDebug` in `apps/android`. The screen tests use
Robolectric, which downloads an Android runtime on first use. Where that download isn't possible,
`tools/plain-tests.sh` runs the tests that need no Android (parsers, what's due, markdown, numbers, file
names, the outbox, the link codec, and the fuzz tests) straight on the JVM.

<table>
  <tr>
    <td width="33%"><img src="screenshots/android-garage-light.png" alt="Garage"></td>
    <td width="33%"><img src="screenshots/android-canary.png" alt="A car's CANary report"></td>
    <td width="33%"><img src="screenshots/android-dashboard-dark.png" alt="Drive, dark mode"></td>
  </tr>
</table>

The screenshots are taken by the app's screen tests against made-up data (`-PrecordScreenshots`; CI
keeps them in the Android artifact).

## The iPhone app

`apps/ios` is a native SwiftUI app (iOS 17 and later, iPhone and iPad), `com.au12.glovebox`, built from
an XcodeGen `project.yml`. It has the same native core as the Android app:

- **The garage, a car's page, every kind of record, notes and documents** as described at the top.
  Documents open with Quick Look; Save puts a copy in Files.
- Records go through an outbox, so nothing is lost offline, and are sent at the next sync. Syncs on
  opening the app and in the background when iOS allows.
- **Sign-in** with a password, the QR code from **Link a phone** (camera), a tapped `glovebox://link`
  code, or an API key. The token is kept in the Keychain.
- **CANary in the car over Bluetooth**, the same as on Android ([CANary and the phone](#canary-and-the-phone)), with its
  pages in the **CANary** tab. iOS keeps a pending connection to the paired CANary and makes it when CANary starts
  advertising, which it only does while the car is on or just after, so the phone connects in the car without scanning,
  also with the app closed (Bluetooth state restoration). Drives copied while the phone was offline go when it is back
  online, or when iOS next gives the app time in the background. One thing iOS doesn't allow: after the app has been
  swiped away in the app switcher, it has to be opened once before it connects by itself again.
- **Help and support**, with the same checks, report and debug mode.
- **A notice when a CANary has moved** or is in a car that isn't in your garage, without a sound: it may come while driving.

- **An OBD dongle** in place of a CANary device ([The car's device](#the-cars-device)), with CANary's engine built from the
  same copy as the Android app's (`phone_engine.c`). While it talks to the dongle, iOS keeps the app running with the phone locked.

<table>
  <tr>
    <td width="33%"><img src="screenshots/iphone-garage.jpg" alt="The garage, with a car CANary found"></td>
    <td width="33%"><img src="screenshots/iphone-vehicle.jpg" alt="A car's page"></td>
    <td width="33%"><img src="screenshots/iphone-add-car.jpg" alt="Adding a car, filled in from its VIN"></td>
  </tr>
</table>

CI builds it on every release and every run started by hand: the unit tests run on a simulator, an
unsigned `Glovebox-X.Y.Z-unsigned.ipa` goes on the release, and a signed build goes to TestFlight when
the `APPLE_*` secrets are set (the same as Tidepool's). On a computer without a Mac,
`apps/ios/tools/plain-tests.sh` runs the tests that need no iPhone, and `apps/ios/tools/check-app.sh` compiles everything
but the screens against stand-ins for Apple's frameworks and makes a program of it for the link rig. Neither the
link to CANary nor a dongle has been tried on a real iPhone yet, and two phones in one car on no real phones at all.

## Signing a phone in

- **With a user name and password:** enter the server's address and your sign-in in the app. On a
  server without sign-in, the address is enough.
- **With OpenID, or without typing a password:** on the web, open **Admin > Phones & keys > Link a
  phone** (or **Phones & keys** in your account menu if you aren't an admin), name the phone, and scan
  the code with the app. The code is shown once. On the phone itself, **Open in the Glovebox app** does
  the same without the camera.
- **For someone else:** an admin opens them under **Admin > People** and taps **Link a phone**: their
  app signs in as them with a token of their own, no password needed. Adding a person offers it straight
  away.

Each phone gets a token of its own, `Glovebox app · <phone>`, listed under **Admin > Phones & keys**
with when it was last used. Remove it there to sign out a lost phone. Signing out in the app deletes it
too. Tokens are ordinary
LubeLogger API keys with view and edit rights, stored in the same table, so they survive a switch
between Glovebox and LubeLogger images (LubeLogger simply doesn't use the app routes below).

Five wrong passwords from one address lock app sign-in from it for five minutes.

## What the apps call

All routes take the token in the `x-api-key` header.

| Route | What it does |
| --- | --- |
| `POST /api/app/signin` | `{"username", "password", "device"}` → `{"ok", "token", "user", "server"}`. No token needed. |
| `POST /api/app/signout` | Deletes the token it was called with. |
| `GET /api/app/sync?version=` | Everything kept offline, in one reply: who is signed in and what the token may do (`account`), the server's language and currency, and the vehicles you can see (not sold), each with its photo, plate, odometer and the day of that reading, its usual pace, what's due in the web garage's order (soonest first, with the same status, gauge and heads-up as the web), notes, the documents on every kind of record, recent history, how many records of each kind, and the figures at a glance (fuel economy, costs). `version` changes whenever any of it does; pass the last one and an unchanged reply is just `{"version", "unchanged": true}`. |
| `GET /api/app/canary?vehicleId=&week=` | A vehicle's CANary week as data: findings with their sentence, causes and what to check first; trouble codes with their meaning and stored conditions; the car's own tests; the device's last check-in, battery and service counters. 404 while CANary is off. |
| `POST /api/app/canary/setup?vehicleId=` | What a CANary device needs to send this car's check-ins and drives here: `{"ok", "vehicleId", "vehicleName", "odometerUnit", "apiKey", "serverTime", "serverUrl"}`. `apiKey` is a new key (View + Edit, named "CANary · the car", owned by whoever sets it up, the owner account included) on a server with a login, `null` without one; the device's older keys are deleted once it checks in with this one. The app passes it to CANary over Bluetooth. Needs Edit on the car. While CANary is off: 409 `{"code": "canary_off", "canEnable"}`. From 0.7.1; 0.7.1 refused the owner account and answered 404 while off. |
| `GET /api/app/canary/status?vehicleId=` | The server's side of a car's CANary: `enabled`, `canEnable` (the owner account may switch it on), `auth`, `serverTime`, `serverUrl`, the device (`seenAt` in unix seconds, `checkins`, `drives`, `pendingTrips`, `firmware`, `vin`, `linkCode` for editors, `odometer` and `odometerAt` for the last odometer CANary wrote to the car, `recordsOdometer`, and from 0.12 `driveIds`, the drives it has), the key it uses (`name`, `owner`, `via`, `inUse`) and `keyless` (it checks in without a key). From 0.8. |
| `POST /api/app/canary/enable` | Switches CANary on for the server. The owner account only (403 otherwise). From 0.8. |
| `GET /api/app/canary/vehicle?vin=` | Which of your cars a VIN belongs to: the one that has it, or whose CANary reported it. `{"vehicleId", "vehicleName"}`, or `vehicleId: null`. From 0.8. |
| `GET /api/app/debug`, `POST /api/app/debug`, `GET /api/app/debug/server`, `POST /api/app/debug/report` | Debug mode and reports: [debug.md](debug.md#for-whoever-reads-one). From 0.12. |
| `GET /api/app/guide` | The "What does this mean?" guide, with an ETag so an unchanged copy isn't downloaded again. |
| `GET /api/app/web?to=/path` | Opens a page of the web app inside the app: sets the normal sign-in cookie for the token's user and redirects to the page. Only app tokens, only pages of this server. |

Documents are downloaded from their `/documents/...` address with the same token. CANary drives and
check-ins go through the device API described in [canary.md](canary.md).

### Cars, VINs and CANarys

From 0.14. The rules behind them are in [canary.md](canary.md#which-car-a-canary-is-in) and [vin.md](vin.md).

| Route | What it does |
| --- | --- |
| `GET /api/app/vin/{vin}` | What a VIN says: `vin` (tidied), `whole`, `checkDigit` (`null` where it proves nothing), `year`, `make`, `model`, `fuelType`, `details`, `source` (`nhtsa` or `vin`), and `vehicle` (`{"id", "name"}`) when a car of yours has it. |
| `PUT /api/app/vehicles/{id}/vin` | `{"vin": "…"}`, or empty to take it out. 409 when another car has it. |
| `POST /api/app/vehicles` | Adds a vehicle: `year`, `make`, `model`, and `vin` or `licensePlate`; optional `fuelType`, and `newCar` with the number of a car CANary found, whose drives then join it. 201 with `id`, `name` and `drives`. |
| `POST /api/app/canary/cars/{id}/claim` | `{"vehicleId": 3}`: that new car is this one of yours. Its drives join it and it gets the VIN. |
| `POST /api/app/canary/cars/{id}/dismiss` | Not my car: what was kept of it goes, and nothing more is kept. |
| `POST /api/app/canary/cars/mine` | `{"key": "…"}`: takes that back. Admins. |
| `POST /api/app/canary/devices/{device}/car` | `{"vehicleId": 3}`: this CANary is in that car, whatever Glovebox thinks. The drives recorded with its VIN move along. |
| `POST /api/app/canary/phones` | `{"phone": "Pixel 9 3f2", "driver": "Sam"}`: whose drives those with this phone are. Answers with the name that counts now. |
| `PUT /api/app/vehicles/{id}/drives/{tripId}/driver` | `{"driver": "Sam"}`: who drove this one. |

The sync carries what the phones need for it: each vehicle's `vin`; `newCars` (`id`, `vin`, `name`, `year`, `make`, `model`,
`fuelType`, `details`, `device`, `drives`, `near` with the car of yours it may be, mistyped); `canaries`, each with its `device`,
`linkCode`, `vehicleId` or `newCar`, `vin`, `unsure` (unplugged since) and `stays`; `canaryPhones`; and `server.canaryByVin`.

## The full API: records, vehicles, files

From Glovebox 0.6. Everything the web pages keep about a car can be read and written under
`/api/app`, by the apps or by anything else with a token or an API key.

It differs from LubeLogger's `/api/vehicle` routes (which are all still there) in one way that
matters: **it is typed and the same on every server.** `/api/vehicle` answers and accepts text in
the server's language, so a cost is `"89.50"` on one server and `"89,50"` on another, and a date is
`"12/01/2026"` or `"01.12.2026"`. Under `/api/app`:

- a date is `"2026-12-01"`,
- a number is a number (`89.5`; a string holding one written with a decimal point is also taken),
- a flag is `true` or `false`,
- tags are a list (`["oil", "diy"]`),
- every answer is `{"ok": true, ...}` or `{"ok": false, "error": "..."}` with a matching status code.

Writes are handed to the same code the web pages and `/api/vehicle` run, so everything that goes with
a write is identical: the automatic odometer entry, supplies returned when a record is deleted,
webhooks, and who may do what.

| Route | What it does |
| --- | --- |
| `GET /api/app/meta` | The record kinds with their fields (name, type, required, read-only), your custom fields per kind, which sections are switched on, the units in use, and what this token may do (`View`, `Edit`, `Delete`). |
| `GET /api/app/vehicles` | Every vehicle you can see, sold ones included, with its odometer and whether you may edit or delete in it. |
| `GET /api/app/vehicles/{id}/summary` | A car at a glance: odometer, how many records of each kind, what each kind has cost and the total (left out when costs are hidden), fuel volume and average economy, first and last record dates. |
| `GET /api/app/vehicles/{id}/records/{kind}` | That car's records of one kind, newest first: `{"total", "records"}`. Optional `from`, `to` (dates), `tag`, `limit`, `offset`. |
| `GET /api/app/vehicles/{id}/records/{kind}/{recordId}` | One record. |
| `POST /api/app/vehicles/{id}/records/{kind}` | Adds a record; answers 201 with the stored record. |
| `PUT /api/app/vehicles/{id}/records/{kind}/{recordId}` | Changes a record. Send only the fields that change; the rest keep their values. |
| `DELETE /api/app/vehicles/{id}/records/{kind}/{recordId}` | Deletes a record. Needs the `Delete` permission. |
| `POST /api/app/vehicles/{id}/reminders/{reminderId}/done` | From 0.7. Moves a repeating reminder on to its next due date, like **Done** on the web; optional `{"date", "odometer"}` of the work. 409 for a reminder that doesn't repeat. |
| `POST /api/app/files` | Stores files (multipart form, field `documents`) and answers with `{"files": [{"name", "url"}]}` to put in a record's `files`. Same allowed extensions as the web page. |

The kinds are `service`, `repair`, `upgrade`, `fuel`, `odometer`, `tax`, `note`, `reminder`, `plan`,
`supply`, `equipment` and `inspection`. Inspections can only be read for now (upstream has no way to
write one through an API either). `/api/app/meta` is the reference for each kind's fields; for example:

```
POST /api/app/vehicles/1/records/fuel
{"date": "2026-12-05", "odometer": 61200, "fuelConsumed": 12.345, "cost": 41.07,
 "isFillToFull": true, "missedFuelUp": false}

201 {"ok": true, "kind": "fuel", "record": {"id": 14, "vehicleId": 1, "date": "2026-12-05",
     "odometer": 61200, "fuelConsumed": 12.345, "cost": 41.07, "isFillToFull": true,
     "missedFuelUp": false, "fuelEconomy": 31.2, "unitCost": 3.327, "distance": 385, ...}}
```

Fuel records also carry `fuelEconomy`, `unitCost` and `distance`, and reminders `urgency`, `status`,
`dueDays`, `dueDistance`, `estimatedDays`, `progress` and `headsUpMark`; those are worked out by the
server and can't be written. A record's `files` keep web links as links (`https://…`) and stored files
as server paths (`/documents/…`); a change that sends `files` keeps the links to other records that the
web page adds.

**A phone's token can view and edit, not delete.** That is how app tokens have been issued since 0.5,
and it is unchanged: deleting from the app answers 403. A normal API key with the Delete permission,
or a signed-in browser, can delete through these routes.

A record can only be reached through the car it belongs to: another car's address answers 404.

From 0.6 the apps add records through these routes. Before that they used `/api/vehicle/.../add`, and
on a server whose language writes decimals with a comma (German, French and many others) a cost of
41.07 typed in the app was stored as 4107. The apps still fall back to the old routes on a server
older than 0.6.

## Service goals and service types

From 0.9 (what they are: [goals.md](goals.md)). Same rules as above: typed, `{ok, error}`, a goal only
through its own car.

| Route | What it does |
| --- | --- |
| `GET /api/app/vehicles/{id}/goals/starters` | The built-in starters (`oil`, `brakes`, `inspection`, `major`, `custom`) with their schedules in the car's unit (`unit`: `mi`, `km` or `h`), names in your language and suggested lines. |
| `GET /api/app/vehicles/{id}/goals` | The car's goals. Each: `id`, `kind` (`service` or `inspection`), `starter`, `name` (the job's reminder), `parentReminderId`, `every` (`{"distance", "months"}`), `due` (status, dates, `sortKey`), `broken` (its job's reminder was deleted) and `lines`, each with `reminderId`, `name`, `every`, `due`, `dueWithParent` (ticked when the job is logged) and `nested` (shown inside the job's row). |
| `GET /api/app/vehicles/{id}/goals/{goalId}` | One goal. |
| `POST /api/app/vehicles/{id}/goals` | Makes a goal. `{"starter": "oil"}` alone takes the starter's name, schedule and suggested lines. Or `{"name", "every": {"distance": 5000, "months": 6}, "kind", "lines": [...]}`, or `{"parentReminderId": 12, "lines": [...]}` to start from a repeating reminder you already have. A line is `{"reminderId": 7}` (an existing reminder) or `{"name": "Oil filter", "every": {...}}` (`every` left out: the job's schedule). Optional `"firstDue": {"date", "odometer"}` for a new job. 201 with the goal; 409 when a reminder is already in a goal. |
| `PUT /api/app/vehicles/{id}/goals/{goalId}` | `{"kind", "lines": [reminder ids], "add": [new lines]}`, each optional. `lines` is the full list of existing reminders that stay; one left out stays as an ordinary reminder. |
| `DELETE /api/app/vehicles/{id}/goals/{goalId}?reminders=keep` | Deletes the goal and keeps its reminders. `reminders=delete` deletes them too and needs the Delete permission (403 for a phone's token). |
| `POST /api/app/vehicles/{id}/goals/{goalId}/done` | Logs the job: one service record named after the goal, through the same path as `POST /records/service`, with which lines were done in its notes; then the job and the lines done move on, counted from the record's date and odometer. `{"lines": [ids done]}` (left out: the lines due with the job), plus any service field (`date`, `odometer`, `cost`, `notes`, `tags`, `files`, `extraFields`; default today, the car's latest odometer and 0). Answers 201 with `record`, `moved`, `notMoved` and the goal. |
| `GET /api/app/catalog/services` | The shared list of service names: `items` with `name` (to show), `key` (to remove it by), `builtIn`, `hidden` (admins see built-ins taken off the list) and `canRemove`; `canManageBuiltIns`. |
| `POST /api/app/catalog/services` | `{"name"}` adds a name (needs Edit; 409 if it's there). An admin sending a hidden built-in's name brings it back. |
| `DELETE /api/app/catalog/services?name=` | Removes a name you added (an admin: anyone's), or takes a built-in off the list (admins). |
| `GET /api/app/vehicles/{id}/suggestions` | What the car's description fields suggest: `recent` (what was logged on it lately) and `names` (those, then the list, without repeats). |

The sync carries them for offline use: each item in a car's `due` has `goalId`, `goalKind` and, for a
line, `goalParentId` (every reminder keeps its own row there; the apps fold lines into their job, the
same rules as the web: `Due.kt`, `Due.swift`, `Logic/Goals/GoalNesting.cs`). Each car has
`recentDescriptions`, and the reply has `serviceNames`. Reminders under `/records/reminder` carry
`goalId` and `goalParentId` too. The apps log a goal by adding the service record and moving the job and
the ticked lines on with `/reminders/{id}/done`, so it also works from the outbox.
