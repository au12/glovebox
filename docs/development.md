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

Run both before pushing. Ordinary pushes don't start any workflow, so nothing else will catch a mistake before the next release.

```
dotnet run --project tools/CanarySelfTest
dotnet run --project tools/odometer-regression/OdometerRegression.csproj -c Release
dotnet publish -c Release -o out && python3 tools/smoke/smoke.py out
```

- **`tools/CanarySelfTest`** checks the CANary analysis against the device firmware it was ported from: the expression test vectors both share, a recorded drive whose verdicts the device computed itself, and the rule that merging one drive changes nothing.
- **`tools/odometer-regression`** checks that an odometer reading inserted automatically (from a service, repair or fuel record) takes its starting point from the reading before it in date order, and splits the interval it lands in, without touching a hand-adjusted starting point.
- **`tools/calendar-date-regression`** runs against the real LiteDB engine: a date written while the server ran in one time zone must read as the same day in another, real timestamps must not move, and what Glovebox writes must be exactly what LubeLogger writes (it reads Glovebox's records back with LubeLogger's own mapping).
- **`tools/smoke/smoke.py`** starts the built app on an empty data folder and checks what a release must never break: CANary is off and invisible on a new server, the switch turns it on, a device can check in and upload a drive that is analysed into a report, switching it off keeps the files, backups carry CANary's data and restore it, a server that already has CANary data starts with the switch on, and the apps' API works for every record kind, including on a server whose language writes decimals with a comma. It needs Python 3.9 or newer and nothing else.
- **`tools/CanaryFuzz`** throws damaged logs, profiles and expressions at the CANary readers for a number of seconds: `dotnet run -c Release --project tools/CanaryFuzz -- 120`. Run it after changing how anything from a device is read.
- **The phone apps' fuzz tests** throw mutated sync replies, markdown, file names and addresses, typed numbers, outboxes, record lists and saved screens at the apps' parsers and check that nothing crashes and every answer still makes sense (safe links only, sorted due lists, no unbounded work). Android: `FuzzTest` in `apps/android`, for 8 seconds a target by default; `FUZZ_SECONDS=600 tools/plain-tests.sh` runs it longer without Robolectric, and `-PfuzzSeconds` / `-PfuzzSeed` set it under Gradle. iPhone: `FuzzTests` in `apps/ios/GloveboxTests`, run by CI on a simulator. Both sides have the same markdown reader and date rules (`Markdown.kt`/`Markdown.swift`, `Due.kt`/`Due.swift`); change them together.

## Screenshots

`tools/screens/screens.py` fills an empty Glovebox with made-up vehicles and records, turns CANary on, uploads the recorded test drive and takes the screenshots at desktop and phone sizes:

```
pip install playwright && playwright install chromium
cd out && ./CarCareTracker &            # an empty data folder
python3 tools/screens/screens.py http://127.0.0.1:8080 docs/screenshots
```

Retake them after any change people can see.

## Releases

A release is one commit on `main` that:

1. changes `VERSION`,
2. adds a `## vX.Y.Z — YYYY-MM-DD` section at the top of `CHANGELOG.md`,
3. updates the docs, and `<Date>` and `<Changes>` in `unraid/glovebox.xml` (then copy that file over `templates/glovebox.xml`).

Nobody pushes a tag. The workflow below sees a version that has no tag yet and does the rest.

## Continuous integration

There is one workflow, [`.github/workflows/build.yml`](../.github/workflows/build.yml). It runs for releases and when started by hand, and for nothing else: not for pull requests, not for ordinary pushes.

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
| `wwwroot/css/glovebox.css`, `wwwroot/js/glovebox.js` | Glovebox's redesign on top of LubeLogger's pages |
| `unraid/glovebox.xml`, `icon.png` | The Unraid template and its icon |
| `templates/glovebox.xml`, `glovebox-icon.png` | The same two files at their old addresses, which installed Unraid templates still point at. Keep them identical; the smoke test checks. |
| `tools/brand/` | Scripts that draw the logo and icons from `wwwroot/defaults/glovebox_icon.svg` and `glovebox_mark.svg` |
