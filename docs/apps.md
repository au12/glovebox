# Phone apps

The Glovebox apps for Android and iPhone are being built in this repository (`apps/android`,
`apps/ios`). They keep your garage, what's due, notes and documents on the phone for offline use,
add fuel, odometer and service records in a few taps, show the CANary report, and carry the
CANary device's drives and odometer to the server. Everything else opens the web pages inside the
app, already signed in. The Android app replaces OdoSync.

Nothing here changes a server that no phone uses.

## The Android app so far

`apps/android` started as a copy of OdoSync (its `main` branch, 0.1.2), renamed to `com.au12.glovebox`,
so everything OdoSync does carries over unchanged: the dash odometer over Bluetooth LE from a Veepeak
or other ELM327 dongle, connecting only once the phone joins the car's Bluetooth, letting go of the
dongle when you leave, no Wi-Fi or sound in the car, the trip notifications and the activity log.
On top of that it has a **Garage** tab (every car, what's due, notes, documents kept offline, quick
add for fuel, odometer and service, the CANary report) and opens any other page of the web app,
signed in. Records added offline wait on the phone and go at the next sync.

**CANary on the phone.** With **Run CANary's checks on the phone** switched on (Settings, under
This phone's car; shown when CANary is on in Glovebox), the app runs CANary's own engine, the same C
code as the WiCAN Pro firmware, with the Bluetooth OBD dongle doing the talking. During a drive the
dongle reads the engine between the odometer reads; the drive is recorded on the phone and sent to
Glovebox afterwards like a WiCAN Pro's. It only reads from the car: the engine's read-only check runs
before any request reaches the dongle. An ELM327 over Bluetooth is far slower than a WiCAN Pro, so it
covers fewer readings, less often, and 29-bit addressed cars aren't supported this way.

The engine is copied in from au12/CANary by `apps/android/tools/sync-canary.sh` (sources in
`app/src/main/cpp/canary_core`, profiles and device pages in `app/src/main/assets/canary`). CANary is
GPL-3.0, so an APK that contains it is GPL-3.0 as a whole.

Not in it yet: the CANary dongle's own Bluetooth link (phase 4). Nothing here has been tried on a
phone in a car; it has been built and tested in CI and on a computer only.

Tests: `./gradlew :app:testDebugUnitTest :app:lintDebug` in `apps/android`. The screen tests use
Robolectric, which downloads an Android runtime on first use.

<table>
  <tr>
    <td width="33%"><img src="screenshots/android-garage-light.png" alt="Garage"></td>
    <td width="33%"><img src="screenshots/android-canary.png" alt="A car's CANary report"></td>
    <td width="33%"><img src="screenshots/android-dashboard-dark.png" alt="Drive, dark mode"></td>
  </tr>
</table>

The screenshots are taken by the app's screen tests against made-up data (`-PrecordScreenshots`; CI
keeps them in the Android artifact).

## Signing a phone in

- **With a user name and password:** enter the server's address and your sign-in in the app. On a
  server without sign-in, the address is enough.
- **With OpenID, or without typing a password:** in the web app open your account, **API Keys**,
  **Link a phone**, name the phone, and scan the code with the app. The code is shown once.

Each phone gets a token of its own, listed with your API keys as `Glovebox app · <phone>`. Delete it
there to sign out a lost phone. Signing out in the app deletes it too. Tokens are ordinary
LubeLogger API keys with view and edit rights, stored in the same table, so they survive a switch
between Glovebox and LubeLogger images (LubeLogger simply doesn't use the app routes below).

Five wrong passwords from one address lock app sign-in from it for five minutes.

## What the apps call

All routes take the token in the `x-api-key` header.

| Route | What it does |
| --- | --- |
| `POST /api/app/signin` | `{"username", "password", "device"}` → `{"ok", "token", "user", "server"}`. No token needed. |
| `POST /api/app/signout` | Deletes the token it was called with. |
| `GET /api/app/sync?version=` | Everything kept offline, in one reply: the vehicles you can see (not sold), each with its odometer, what's due (urgency, due date and odometer), notes, and the documents attached to service, repair, upgrade and tax records. `version` changes whenever any of it does; pass the last one and an unchanged reply is just `{"version", "unchanged": true}`. |
| `GET /api/app/canary?vehicleId=&week=` | A vehicle's CANary week as data: findings with their sentence, causes and what to check first; trouble codes with their meaning and stored conditions; the car's own tests; the device's last check-in, battery and service counters. 404 while CANary is off. |
| `GET /api/app/guide` | The "What does this mean?" guide, with an ETag so an unchanged copy isn't downloaded again. |
| `GET /api/app/web?to=/path` | Opens a page of the web app inside the app: sets the normal sign-in cookie for the token's user and redirects to the page. Only app tokens, only pages of this server. |

Records are added with the upstream API that already exists (`/api/vehicle/gasrecords/add`,
`/api/vehicle/odometerrecords/add`, `/api/vehicle/servicerecords/add` and so on), and documents are
downloaded from their `/documents/...` address with the same token. CANary drives and check-ins go
through the device API described in [canary.md](canary.md).
