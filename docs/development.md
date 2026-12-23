# Development

How to build Glovebox, test it, and how a release reaches people.

## Build and run

Glovebox is an ASP.NET Core application (.NET 10).

```
dotnet publish -c Release -o out
cd out && ./CarCareTracker
```

It listens on port 8080 and keeps everything in a `data` folder beside the program. `docker build -t glovebox .` builds the same thing as an image.

The version is the one line in the [`VERSION`](../VERSION) file. The build turns it into `StaticHelper.GloveboxVersion`, so the app, the image tags and the release always agree. `StaticHelper.VersionNumber` is separate: it names the LubeLogger version Glovebox is based on.

## Tests

Run them before pushing. Ordinary pushes don't start any workflow, so nothing else will catch a mistake before the next release.

```
dotnet run --project tools/CanarySelfTest
dotnet run --project tools/cars-regression
dotnet run --project tools/odometer-regression/OdometerRegression.csproj -c Release
dotnet run --project tools/calendar-date-regression/CalendarDateRegression.csproj -c Release
dotnet run --project tools/goal-regression/GoalRegression.csproj -c Release
dotnet publish -c Release -o out && python3 tools/smoke/smoke.py out
```

- **`tools/CanarySelfTest`** checks the CANary analysis against the device firmware it was ported from: the expression test vectors both share, a recorded drive whose verdicts the device computed itself, and the rule that merging one drive changes nothing.
- **`tools/cars-regression`** plays a garage: CANarys that move from car to car, new cars, cars alike without VINs, a car that gives none, a mistyped VIN, someone else's car, two senders of one drive, who drove, and what the VIN rules and the lookup's answers make of real ones. All VINs in it are made up.
- **`tools/odometer-regression`** checks that an odometer reading inserted automatically (from a service, repair or fuel record) takes its starting point from the reading before it in date order, and splits the interval it lands in, without touching a hand-adjusted starting point.
- **`tools/calendar-date-regression`** runs against the real LiteDB engine: a date written while the server ran in one time zone must read as the same day in another, real timestamps must not move, and what Glovebox writes must be exactly what LubeLogger writes (it reads Glovebox's records back with LubeLogger's own mapping).
- **`tools/smoke/smoke.py`** starts the built app on an empty data folder and checks what a release must never break: CANary is off and invisible on a new server, the switch turns it on, a device can check in and upload a drive that is analysed into a report, switching it off keeps the files, backups carry CANary's data and restore it, a server that already has CANary data starts with the switch on, and the apps' API works for every record kind, including on a server whose language writes decimals with a comma. It needs Python 3.9 or newer and nothing else.
- **`tools/goal-regression`** holds the web's rules for service goals and the apps' copies of them to the same answers.
- **`tools/CanaryFuzz`** throws damaged logs, profiles and expressions at the CANary readers for a number of seconds: `dotnet run -c Release --project tools/CanaryFuzz -- 120`. Run it after changing how anything from a device is read.
- **The phone apps' fuzz tests** throw mutated sync replies, markdown, file names and addresses, typed numbers, outboxes, record lists and saved screens at the apps' parsers and check that nothing crashes and every answer still makes sense (safe links only, sorted due lists, no unbounded work). Android: `FuzzTest` in `apps/android`, for 8 seconds a target by default; `FUZZ_SECONDS=600 tools/plain-tests.sh` runs it longer without Robolectric, and `-PfuzzSeconds` / `-PfuzzSeed` set it under Gradle. iPhone: `FuzzTests` in `apps/ios/GloveboxTests`, run by CI on a simulator. Both sides have the same markdown reader and date rules (`Markdown.kt`/`Markdown.swift`, `Due.kt`/`Due.swift`); change them together.

## The whole way of a drive

`tools/link-rig` runs a drive's way from the car to Glovebox for real, without a car or a phone: CANary's engine
(`canary-sim` from au12/CANary, playing a car that has been driven), the apps' own link, courier and deliverer, and this
server. The Bluetooth in between is a socket that can be slow, stall and drop. Run it after any change to how the apps,
CANary and the server work together; it finds what tests of one side can't. (The drives that never arrived with the
0.11 apps were a vehicle profile of 146 KB meeting a limit of 64 KB, which no test of either side alone had shown.)

```
cmake -S ../CANary/host -B ../CANary/build-host -G Ninja && cmake --build ../CANary/build-host
dotnet publish -c Release -o out
export RIG_PROFILES=../CANary/profiles RIG_WEB=../CANary/firmware/web
(cd apps/android && ./gradlew :app:compileDebugUnitTestKotlin)
tools/link-rig/run.sh ../CANary/build-host/canary-sim out                  # the Android app's code
apps/ios/tools/check-app.sh /tmp/ios-app                                   # the iPhone app, all but its screens
RIG_APP=/tmp/ios-app tools/link-rig/run.sh ../CANary/build-host/canary-sim out
```

The scenarios: `clean`, `slow`, `drops` (every few seconds), `stalls`, `offline` (the phone has no internet at first),
`restart` (CANary is killed halfway), `bluetooth` (switched off and on, iPhone only), `two-phones` (the second steps in when the
first is gone), `take` (the second takes over in the middle of a copy), `new-car` (one that isn't in the garage, then added),
`moved` (unplugged and put in another car, with drives of both waiting) and `no-vin` (its person says which car it is). Name one
to run only that. Each ends with every drive on the server, on the right car, and CANary told so, or it fails; with two phones it
also fails when CANary ever had both.

**Against the release before,** one side at a time, since people update in any order: `RIG_CLASSES` takes the Android app's compiled
classes from another checkout, `RIG_APP` an iPhone program built from one, and `canary-sim` and the server are arguments anyway.
A server before 0.14 also wants `RIG_OLD_SERVER=1`, a simulator before 0.10 `RIG_VIN=3VV2B7AX5JM012345`.

`apps/ios/tools/check-app.sh` needs a Swift toolchain ([swift.org](https://www.swift.org/install/)) and stands in for
CoreBluetooth and the few other Apple frameworks the app uses outside its screens (`apps/ios/tools/stand-ins`). It
also catches most compile errors before CI does; the screens themselves are only compiled there, and
photographed by the workflow **iPhone screens** ([Screenshots](#screenshots)).

**The apps' tests without an emulator or a Mac:** `apps/android/tools/plain-tests.sh` and `apps/ios/tools/plain-tests.sh`.

**With an OBD dongle** in place of a CANary device, against CANary's simulated one (`canary-elm`):

```
apps/android/tools/dongle-rig.sh ../CANary                                 # the Android app's pipe, native bridge and engine
tools/link-rig/dongle.sh /tmp/ios-app ../CANary out                        # the iPhone app, from finding it to the drive on this server
```

They found that no drive recorded through a dongle had ever left a phone: the engine was never told the server's address.

## Screenshots

`tools/screens/screens.py` fills an empty Glovebox with made-up vehicles and records, turns CANary on, uploads the recorded test drive and takes the screenshots at desktop and phone sizes:

```
pip install playwright && playwright install chromium
cd out && LANG=en_US.UTF-8 ./CarCareTracker &            # an empty data folder
python3 tools/screens/screens.py http://127.0.0.1:8080 docs/screenshots
```

Retake them after any change people can see.

The apps have theirs from tests that show each screen with made-up data:

- **Android**, on any computer: `apps/android $ ./gradlew :app:testDebugUnitTest --tests '*ScreensTest*' -PrecordScreenshots`
  writes `docs/screenshots/android-*.png`.
- **iPhone**, on a Mac in CI: start **iPhone screens** by hand (`.github/workflows/screens.yml`) and look at the run's artifact
  `ios-screens`. The test is `apps/ios/GloveboxScreens`, the made-up server it asks is `apps/ios/tools/screens-server.py`.
  Look at them before a release that changes the iPhone app: compiling says nothing about how a screen looks.

## Releases

A release is one commit on `main` that:

1. changes `VERSION`,
2. adds a `## vX.Y.Z — YYYY-MM-DD` section at the top of `CHANGELOG.md`,
3. updates the docs, and `<Date>` and `<Changes>` in `unraid/glovebox.xml` (then copy that file over `templates/glovebox.xml`).

Nobody pushes a tag. The workflow below sees a version that has no tag yet and does the rest.

## Continuous integration

One workflow does it, [`.github/workflows/build.yml`](../.github/workflows/build.yml). It runs for releases and when started by hand, and for nothing else: not for pull requests, not for ordinary pushes. (`screens.yml` only takes pictures of the iPhone app, by hand.)

- It starts on a push to `main` that changes `VERSION` or `CHANGELOG.md`, and from **Actions > Build and publish > Run workflow**.
- **Version** reads `VERSION`. On `main`, a version with no `vX.Y.Z` tag yet is a release. It fails straight away if `CHANGELOG.md` has no section for that version.
- **Build and test** runs the CANary self-test, builds, and runs the smoke test.
- **Docker image** builds for `linux/amd64` and `linux/arm64` and publishes to `ghcr.io/au12/glovebox`, with provenance, a software bill of materials and a build attestation. A release publishes `latest`, `X.Y.Z` and `X.Y` (and `X` from 1.0 on). A run started by hand on a version that already has its tag publishes only a `sha-` tag, so `latest` is always the newest release.
- **GitHub release** creates the tag and the release, with that version's changelog section as the notes.
- **iPhone app** and **TestFlight** run on Intel Macs (`macos-26-intel`). GitHub's Apple-silicon Macs are short of capacity, and a job left waiting for one is dropped after 15 minutes with "The job was not acquired by Runner of type hosted even after multiple attempts". That is a capacity problem, not a build problem; retrying the same label doesn't help. A run started by hand uploads the current version to TestFlight with a new build number.

If a release fails part-way, fix the cause and start the workflow by hand on `main`: the version still has no tag, so it is released again.

## Where things are

| Path | What |
| --- | --- |
| `Controllers/CanaryController.cs`, `Logic/CanaryLogic.cs`, `Logic/Canary/`, `Views/Canary/`, `wwwroot/js/canary.js`, `wwwroot/css/canary.css` | The CANary section. See [canary.md](canary.md). |
| `Logic/Diagnostics/`, `Middleware/RequestTrace.cs`, `Controllers/DiagnosticsController.cs`, `Views/ServerAdmin/_Diagnostics.cshtml`, `wwwroot/js/debug.js` | Debug mode and reports. See [debug.md](debug.md). |
| `Logic/CanaryRouter.cs`, `Logic/Canary/CanaryCars.cs`, `Helper/Vin.cs`, `Logic/VinDecoder.cs`, `Controllers/AppApiController.Cars.cs`, `Views/Shared/_NewCars.cshtml`, `_VinLabel.cshtml`, `_CanaryStays.cshtml` | Which car a CANary is in, new cars, VINs. See [canary.md](canary.md#which-car-a-canary-is-in) and [vin.md](vin.md). |
| `apps/android/.../canary/`, `apps/ios/Glovebox/Sources/` (`LinkSession`, `CourierStore`, `Courier`, `Deliverer`, `Checkup`, `VinGuess`, `Vin`, `CarNow`) | The phone as a courier for CANary; the same code twice, in Kotlin and Swift |
| `wwwroot/css/glovebox.css`, `wwwroot/js/glovebox.js` | Glovebox's redesign on top of LubeLogger's pages |
| `unraid/glovebox.xml`, `icon.png` | The Unraid template and its icon |
| `templates/glovebox.xml`, `glovebox-icon.png` | The same two files at their old addresses, which installed Unraid templates still point at. Keep them identical; the smoke test checks. |
| `tools/brand/` | Scripts that draw the logo and icons from `wwwroot/defaults/glovebox_icon.svg` and `glovebox_mark.svg` |
