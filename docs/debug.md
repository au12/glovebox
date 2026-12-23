# Help, debug mode and reports

For when something doesn't work and it isn't clear why. Everything here is on your own devices and your own
server: nothing is sent to anyone unless you send it.

There are three steps, each only for when the one before wasn't enough:

1. **Check everything**, in the apps.
2. **Send a report**, one file.
3. **Debug mode**: switch it on, let it go wrong again, then send a report.

## Check everything

In either app: **Settings > Help and support > Check everything** (or from the CANary page). It goes through
the way a drive takes, from the car to Glovebox, and says for each step whether it works, in plain words, with
a button beside what can be put right:

this phone (Bluetooth, permission) → CANary (connected, asleep, wants its code) → its firmware, clock and
storage → copying to the phone → which car it is in → the server (reachable, signed in, CANary switched on) →
delivered → working in the background.

![Check everything](screenshots/android-check.png)

## A report

One zip file that starts with a summary saying where things get stuck.

- **From a phone** (**Settings > Help and support > Send a report**): the phone's side; CANary's, when it is
  connected; and the server's, if you're an admin. **Share it** the usual way, or send it **To my Glovebox**,
  where it waits under **Admin > Help and diagnostics**. **Copy the summary** gives the first part as text.
- **From the server** (**Admin > Help and diagnostics > Download**): the server's side, every CANary, and the
  reports phones have sent there.
- **From CANary itself** (its page, **Settings > Help and support > Support bundle**): its side only.

A report works with debug mode off too; it then has the current state and the newest warnings, and less about
how it came to that.

| In a phone's report | What it is |
| --- | --- |
| `summary.md` | The steps above with their verdicts, what the phone carries, how often the connection dropped and why, and the newest lines that look like trouble |
| `timeline.log` | The phone's record, CANary's and the server's in one order, a line per event: UTC time, whose line it is, a category, what happened |
| `checks.json` | The steps as data |
| `phone/` | State of the app and the phone, the activity list, the system's own log of the app, how the app ended lately, and the last crash and the last time it hung |
| `dongle/` | With an OBD dongle: the support bundle of CANary's engine on the phone. With debug mode on, every command to the dongle and its answer is in the timeline (`canary` lines), without the VIN |
| `canary/` | What CANary had to hand over, its connections, its support bundle with its last two crashes |
| `server/` | The server's own report |

## Debug mode

One switch, **off unless you switch it on**: in the apps under **Settings > Help and support**, on the web under
**Admin > Help and diagnostics**, on CANary's page under **Settings > Help and support**. The one in the app
covers all three: the phone, the CANary it is connected to, and the server if you're an admin. It switches itself
off after a week. While it is off it writes nothing and costs nothing you could notice.

**Mark this moment**, there while it is on, puts a line in the record. Tap it the moment something goes wrong.

What it records:

| Where | Categories |
| --- | --- |
| Phone | `ble` the radio: connections, signal, how often the two talk, why each ended · `link` every request to CANary, its size and time · `courier` drives copied · `deliver`, `http` what goes to the server and what it answers · `app` starts, Bluetooth, online or not · `mark`, `crash` |
| CANary | `link`, `ble` its side of the same · `outbox` packing and what phones hold · `http`, `net` its own uploads and Wi-Fi · `car` the engine and ignition · `pwr` why it stays awake · `sys` memory and the longest step |
| Server | `http` every request with its status, size and time (`id=` is the number in the phone's line) · `canary` what check-ins and drives brought and what became of them · `log`, `warn`, `error` the application's own log · `web` errors and slow pages in the browser |

What it keeps: on the server up to 96 MB in `data/glovebox/debug`, on a phone up to 48 MB, on CANary up to 4 MB;
nothing older than two weeks. **Delete** beside "Recorded so far" removes it at once.

## What is never recorded

Passwords, keys and tokens, pairing codes, Wi-Fi names, the server's address, email addresses, people's names (drivers'
too), full Bluetooth addresses, and the last six characters of a VIN. They are taken out as each line is written, not when
the report is made. Records' contents (costs, notes, documents) aren't in it either. A report still says a fair amount about
when a car was driven and how far, so send it to people you'd tell that.

## For whoever reads one

Start with `summary.md`. For a drive that didn't arrive, look for its id in `timeline.log`: `courier` lines say when it
was copied, `deliver` lines what the server said, and the server's `canary` lines what it did with it. A request can
be followed across all three by its `id=`.

A server older than 0.12 or a CANary older than 0.8 keeps no such record; the phone's side is there all the same.

### A crash

It is recorded whether debug mode was on or not, and the summary says so at the top.

- **The Android app** (`phone/crash.txt`): classes and functions are named as they are. The line numbers are the
  release's own; for the real ones build the same tag (`./gradlew :app:assembleRelease`) and run Android's
  `retrace app/build/outputs/mapping/release/mapping.txt crash.txt`. The trace names the map it needs
  (`r8-map-id-…`). A crash in CANary's engine is in `phone/native-crash.txt`, a hang in `phone/hung.txt`.
- **The iPhone app** (`phone/crash-stack.txt`): iOS hands the crash over at the next start, and the app writes the
  functions' names to it. They are in Swift's long form; `swift demangle < crash-stack.txt` reads them.
  `phone/crash.json` is what iOS said.
- **CANary** (`crash` in `canary/bundle.json`): what went wrong and in which task. The addresses become functions and
  lines with `tools/crash_lines.py` in au12/CANary, which has its own page on it.
- **The server**: the exception with its stack is among the `error` lines.

The routes the apps use:

| Route | What it does |
| --- | --- |
| `GET /api/app/debug` | `{"on", "since", "until", "canChange", "serverTime"}` |
| `POST /api/app/debug` | `{"on": true}` or `false`. Admins only. |
| `GET /api/app/debug/server?since=` | The server's report as `{"files": [{"name", "text"}]}`. Admins only. |
| `POST /api/app/debug/report` | Takes a phone's report, a zip file up to 48 MB. The twenty newest are kept. |
