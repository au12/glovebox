# Glovebox: notes for agents

**Goal:** a redesigned LubeLogger that puts what's due next first, for a family's cars and for strangers who self-host it. It grows into one platform: the server, an optional CANary section fed from the car, and iPhone and Android apps (from 0.5.0). It must stay a drop-in replacement for LubeLogger: the same data, so anyone can switch images either way without migrating.

The plan for the phone apps and everything around them, with every decision Adam made on 2026-12-16, is in the Claude project doc `claude/glovebox-platform-plan.md`. [ROADMAP.md](ROADMAP.md) is the public version.

## Settled

- **Same data as LubeLogger.** Glovebox reads and writes what upstream does. Anything Glovebox adds is an extra field LubeLogger ignores, or a file outside the database. `StaticHelper.VersionNumber` names the upstream version this is based on. Upstream security fixes are merged as their own release.
- **Deliberate differences from the playbook's container rules,** all so that an existing LubeLogger install keeps working when only the image name changes: the container runs as root like upstream, listens on 8080, has two volumes (`/App/data` and the sign-in keys) and keeps upstream's `LUBELOGGER_*` variables. Don't "fix" these.
- **Old addresses stay.** `glovebox-icon.png` and `templates/glovebox.xml` are copies of `icon.png` and `unraid/glovebox.xml`, kept because installed Unraid templates point at them. Edit the `unraid/` file and copy it over; the smoke test fails if they differ.
- **Settings save on their own.** No Save button. Use `gbShowSaved()` after a setting is stored.
- **No search.** It was removed on purpose; tag filters remain.
- **Text goes through the translator:** `translator.Translate(userLanguage, "...")`.
- **CANary is off until an admin switches it on** (Settings > Server). The switch is `CanaryStore.Enabled`, stored in `data/canary/server.json`. Off means no trace: no tab, no scripts or styles, 404 from `/api/canary` and `/Canary`, nothing written under `data/canary`, an idle worker. It is checked in `CanaryController.OnActionExecuting`, `CanaryLogic.HousekeepingAsync` and three views (`Shared/_Layout`, `Vehicle/Index`, `Home/_Settings`). Anything new that belongs to CANary must check it too. A server that already holds CANary data starts with it on, once.
- **CANary's data is files under `data/canary`,** not the database, so it works the same with LiteDB and PostgreSQL. It is part of the built-in backup and restore.
- **`Logic/Canary` is a port of the firmware's analysis** (`canary_core` in au12/CANary). A change to check evaluation, the log format or expressions has to be made on both sides, and the fixtures in `tools/CanarySelfTest` refreshed. Unit conversion and the limit gauge also exist twice (the device's `app.js`, `CanaryFormat.cs` here).
- **Anything that saves a drive starts from the full summary on disk,** never the trimmed copy held in memory.
- **CANary only reads from the car.** One exception, built in CANary 0.3.0: clearing trouble codes (OBD service 04), from the phone app only, engine off, after a confirmation, noted in the car's history. Nothing else may ever write.
- **Contributions add no workflows of their own.** CI runs only for releases, so a contributor's test harness becomes a step in `build.yml`'s Build and test job instead (as with `tools/odometer-regression`, from #10).
- **LiteDB dates are written the way upstream writes them, and read as the day that was entered.** LiteDB keeps a record's `Date` as an instant (local midnight), so a server time zone change shows older dates a day off. `Helper/CalendarDateMapper.cs` fixes the reading side only: a stored `Date` that isn't midnight in today's zone is checked against the zones the database was written in before (kept in the database, collection `gloveboxmeta`, plus `GLOVEBOX_PREVIOUS_TIMEZONES`) and against UTC. Never change how dates are written (a custom serializer, UTC midnight): upstream would read new records a day early on servers west of UTC, which is why #11 was reworked before it went in. `tools/calendar-date-regression` holds both halves to that. Known gap: records imported from LiteDB into PostgreSQL carry a zone offset in their JSON and can still shift.
- **A database failure is an error, never an empty answer.** The PostgreSQL classes throw `DataStoreException` from failed reads and writes (`PostgresShared.WriteFailed` lets constraint violations through as upstream's `false`); `Middleware/DataStoreGuard` answers 503 with `X-Glovebox-Error: database`. Don't catch it to return an empty list or a success. All PostgreSQL access goes through `PostgresShared.DataSource` (one pool).
- **Indexes are the only storage change.** `StorageTuning` (LiteDB, at every open) and `StorageStartup` (PostgreSQL) index `vehicleId`. The stored records stay what LubeLogger writes.
- **`/api/app` is typed and writes through upstream.** `Controllers/AppApiController.cs` (records, vehicles, summary, files, meta) answers and accepts real dates, numbers, booleans and lists whatever the server's culture, and `{ok, error}` everywhere (`Filter/AppApiAnswers`). It never stores anything itself: adds, changes and deletes call upstream's `APIController` actions in-process (`Upstream(...)`), converting numbers to the server's culture on the way in, so side effects and permission checks stay one code path. A new field means one `Field` in the kind's table; a new kind needs upstream API actions to delegate to. Both apps add records through it and fall back to `/api/vehicle/.../add` on a 404 (a server older than 0.6).
- **`Controllers/VehicleController.cs` is upstream's file with five lines changed. Don't split or reorganise it** (or the other upstream controllers and views) for tidiness: every upstream merge would conflict. New behaviour goes in Glovebox's own controllers, views, CSS and JS.
- **A phone's token is View + Edit.** Deleting from the apps answers 403 by design; widening it is Adam's call.
- **Server-sent alerts use ntfy.** The phone apps will add their own notifications for what they see; there is no push relay.
- **Android app (`apps/android`)** began as OdoSync `main` 0.1.2, package renamed. Its Bluetooth, trip and upload code is OdoSync's and must keep OdoSync's behaviour (see the parity list in the plan). versionCode comes from `VERSION` (major·1,000,000 + minor·1,000 + patch). It embeds CANary's engine (`app/src/main/cpp`, copied by `tools/sync-canary.sh` from au12/CANary; never edit the copy, change CANary and sync). Signing secrets: `ANDROID_KEYSTORE_BASE64`, `ANDROID_KEYSTORE_PASSWORD`, `ANDROID_KEY_ALIAS`, `ANDROID_KEY_PASSWORD`.
- **iPhone app (`apps/ios`):** SwiftUI, iOS 17+, XcodeGen `project.yml` (the generated `.xcodeproj` is not committed). CANary's pages are not copied: the project uses `apps/android/app/src/main/assets/canary/web` as a folder resource, so `tools/sync-canary.sh` updates both apps. `LinkCodec.swift` mirrors the Android `LinkCodec.kt`; change both together. No ELM327 side on the iPhone. CI job `ios` (tests on a simulator, unsigned IPA required on the release) and `testflight` (skips without `APPLE_*` secrets, never blocks a release). Both run on `macos-26-intel`: the Apple-silicon pool dropped every job after 15 minutes on 2026-12-18 ("not acquired by Runner of type hosted"). Intel images retire with macOS 15's in fall 2027; move back to `macos-26` before then.
- **Phone apps:** `apps/ios` and `apps/android`, ID `com.au12.glovebox`, the repo's one version, packages attached to the one release. Native (from 0.7): garage, a car's overview, every record kind listed, opened, added and changed, notes, documents viewed in the app, CANary, the dongle link; the rest (reports, vehicle settings, adding a vehicle) opens the web page inside the app. They replace OdoSync and must cover everything it does.
- **The apps look like the web.** Their colours, type and shapes come from `wwwroot/css/glovebox.css` (`ui/Theme.kt`, `ui/Widgets.kt`, `ui/Odometer.kt`; `Theme.swift`). Change a token on the web, change it there too. Animation stays quiet: eases and rolls, no bounces, and none with Reduce Motion on (iPhone).
- **What's due is in the web garage's order.** The server sends it sorted by `GloveboxHelper.GetDueItems` (status, then estimated days with distance at the car's pace); the apps recompute it for today (`Due.live`) and sort by `sortKey`, so it stays right offline. Never sort by urgency alone (the bug 0.7 fixed).
- **Mirrored on both phones, change together:** `Garage`, `Due`, `Markdown`, `Records`/`Documents`/`Outbox` (Kotlin in `apps/android/.../data`, Swift in `apps/ios/Glovebox/Sources`). The markdown readers are bounded (input, nesting, work) and only pass http, https, mailto, tel and server paths as links; the fuzz tests (`FuzzTest.kt`, `FuzzTests` in `GloveboxTests.swift`) hold them to that. `apps/android/tools/plain-tests.sh` runs the Android logic and fuzz tests without Robolectric.
- **Record files:** a web link stays a link, a stored file is a server path; `/api/app` changes keep the `::` links to other records (`Helper/AppFiles.cs`). A download is kept only if it is complete and not an HTML page (`DocumentNames.plausible`).

## Releases

The version is the `VERSION` file; the build turns it into `StaticHelper.GloveboxVersion`.
A release is one commit on `main` titled `vX.Y.Z: summary` that changes `VERSION`, adds a `## vX.Y.Z — YYYY-MM-DD` section to `CHANGELOG.md`, updates the docs and the Unraid template's `<Date>` and `<Changes>` (both copies).
`build.yml` sees the untagged version, runs the tests, publishes `ghcr.io/au12/glovebox` as `latest`, `X.Y.Z` and `X.Y`, then creates the tag and the GitHub release with the changelog section as notes. A chat can't push tags, so never plan a release around one.
CI runs only for releases: no workflow runs on pull requests or ordinary pushes, and `latest` moves only with a release. To check or build in between, start `build.yml` by hand (it tests, and publishes only a `sha-` tag).

## Dev

Before every push:

```
dotnet run --project tools/CanarySelfTest
dotnet run --project tools/odometer-regression/OdometerRegression.csproj -c Release
dotnet run --project tools/calendar-date-regression/CalendarDateRegression.csproj -c Release
dotnet run --project tools/goal-regression/GoalRegression.csproj -c Release
dotnet publish -c Release -o out && python3 tools/smoke/smoke.py out
```

`python3 tools/screens/screens.py <address> docs/screenshots` retakes the screenshots against made-up data (see [docs/development.md](docs/development.md)). For CANary work, the simulator in au12/CANary uploads realistic weeks of driving: `canary-sim --scenario worn --days 14 --wear 2.5 --profiles profiles --web firmware/web --glovebox http://localhost:8080 --vehicle 1`.

## Open, and Adam's call

- Whether a phone's token should also be allowed to delete (today View + Edit, so the apps can't delete records).
- The public store name for the apps. "Glovebox Reminder" is an existing vehicle-records app on both stores, which is fine for TestFlight and an APK but needs settling before a public or paid listing.
- Whether a vehicle can hide its CANary section once the server switch is on.
