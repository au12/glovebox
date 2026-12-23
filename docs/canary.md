# CANary in Glovebox

How the CANary section works behind the page: what a device sends, what Glovebox keeps, and how a
week of drives becomes a report. The device side is documented in the
[CANary repository](https://github.com/au12/CANary).

## Switching it on

CANary is off on every server until the owner account turns it on under **Admin > CANary** (or from
the phone, while setting a device up: the app offers **Switch CANary on** to the owner account). Every
vehicle then has a **CANary** section under **Diagnostics**.

![Admin, CANary: the switch and every device](screenshots/desktop-admin-canary.jpg)

## Setting a device up

With the Glovebox app, in the car with the ignition on: **Settings > Car device > Add a device**, then tap
it. The app works out which car it is in, brings CANary's first check-in to Glovebox and says "It works" once
that has arrived. See [Phone apps](apps.md). From CANary 0.8 that is all: the phone collects the drives and
delivers them with its own sign-in, so the device needs no address, key or car of its own.

**An OBD dongle instead.** The apps can also read a car through an ordinary Bluetooth OBD dongle, with CANary's engine running on the
phone ([The car's device](apps.md#the-cars-device)). It checks in and uploads as a device does, with the phone's own token, an id that
begins with `phone-` and the dongle's name; **Admin > CANary** says so and shows the dongle's speed. In a car that has a CANary device
its odometer still counts, but it doesn't take the device's place. Recordings from a dongle carry a `#hold` line, and are judged by it.

**CANary's own way to Glovebox**, over Wi-Fi, does need them. The app sets it up by itself when you add a Wi-Fi
network to CANary from the phone, and for a CANary from before 0.8, which always sends its drives itself. Without
the app, the car's CANary settings on the web list the three values to enter on CANary's own page (**Settings >
Glovebox**) and make the key.

The device then gets a key of its own, View + Edit, named "CANary · the car" and listed under
**Admin > Phones & keys**. Setting it up again makes a new key and keeps the old one until the device
checks in with the new one; then the old one is deleted, so a setup that didn't reach the device never
leaves it without a working key. Which key each device uses, and where it came from, is kept in
`data/canary/v<vehicle>/keys.json`; **Admin > CANary** shows it with when Glovebox last heard from the
device, and warns about a device that checks in without a key once sign-in is on (it was set up while
sign-in was off; set it up again from the app).

The address the phone is signed in with is the one drives go to. Use one that works away from home, so they
can come in on the road; with one that only works at home they wait on the phone until it is back.

While it is off:

- there is no CANary section, and its scripts and styles are not loaded
- every address under `/api/canary` and `/Canary` answers 404
- nothing is read from or written to `data/canary`, and the hourly housekeeping does nothing
- a CANary device pointed at the server treats it as a plain LubeLogger: it keeps the odometer up to date through the standard API and uploads no drives

Switching it off again hides everything and keeps every file. The choice is stored in `data/canary/server.json`. One exception to "off by default": a server that already holds CANary data from the earlier `canary` image starts with the switch on, so updating changes nothing for it.

## Which car a CANary is in

The car says it itself. From CANary 0.10 and Glovebox 0.14 every check-in and every drive goes by the **VIN** CANary
read in that car, not by what someone chose on a phone or what the device was set up for. A CANary stays in its
car; the phones are the ones that change, with whoever drives.

**Moved to another car,** it needs no new setup. CANary reads the VIN at every start, and Glovebox puts each drive on
the car it was made in: drives still waiting from the car before go to that one, new ones to the new car. The
device moves along, its odometer counts for the new car, and you get a notice (on the phone, and through ntfy if that
is on). One CANary can go through a whole fleet this way, a day in each van.

**In a car that isn't in your garage,** Glovebox keeps the drives and asks, on the garage page and in the apps:

- **Add it to the garage.** Year, make, model and fuel are filled in from the VIN; the drives join it.
- **It's one of mine.** For a car that is there without its VIN. It gets the VIN and the drives.
- **Not my car.** What was kept of it goes, and nothing more is kept while CANary is in that car. Undo it under
  **Admin > CANary**.

![A car that isn't in the garage yet](screenshots/desktop-new-car.jpg)

How it decides, in order:

1. The car with that VIN, or the one somebody said it is.
2. The car the device was in or set up for, when that one has no VIN yet and its make, year and odometer don't say
   otherwise. It gets the VIN.
3. The only car it can be, by maker, model year and model. It gets the VIN.
4. A new car.

It never picks one of two. A VIN that is a character or two away from one of your cars' is probably that car's, mistyped:
the question then offers to put it right. A car someone else on the same server keeps, and hasn't shared with you, is
refused rather than offered as new.

**A car that gives no VIN** (many from before 2008) stays the one its CANary was last in. If the device was unplugged in
between, the odometer has to fit; if it doesn't, Glovebox asks. The first time, with several cars in the garage, it asks too.

**Where it has been** lists every car a CANary was in, since when and how that is known: on the car's CANary settings,
under **Admin > CANary** and in the apps (**Settings > Car device**). **It's in another car** beside it corrects
Glovebox when it is wrong, and takes the drives recorded with that VIN along.

![Where a CANary has been](screenshots/desktop-canary-history.jpg)

### Several phones

One phone has CANary at a time: the first that connects keeps it for the drive. Another paired phone is told who has it
and keeps off. When the first has been gone for a minute the next one can step in, and **Use this phone instead** takes it
over at once. See [Phone apps](apps.md#two-phones-in-one-car).

The server has a lock of its own, for a drive that two phones hold copies of, or that a phone and CANary's own Wi-Fi would
send at the same moment: one sends it, the other is told who does and when to ask again (409, `"code": "busy"`). A drive that
arrives twice is kept once.

### Who drove

From CANary 0.10 a drive carries the phone that was along the longest. The page of the drive and the mileage log then
name its owner. A phone goes by the name of its account; where two phones share a sign-in, give each a name
(**Driver with this phone** in the app, or **Admin > CANary > Who drove**). Any one drive can be changed in the
[mileage log](#mileage-log).

## How drives arrive

**Through a phone** (CANary 0.8 and Glovebox 0.12). In the car the phone copies the check-in and the drives
over Bluetooth, the current drive as it is being recorded. Whenever it is online, with or without the car, it
brings them here with its own token: the check-in (`&via=phone&at=<when it was made>&phone=<which>`), the vehicle
profile if the reply asks for it, then the drives, each with the VIN it was recorded with and each going on from where the
server says it stopped. A
check-in that is older than the one already here doesn't replace it, but its odometer still counts for its day.

**On its own,** when the car is in range of a Wi-Fi network CANary knows:

1. The device joins Wi-Fi and asks `GET /api/canary/hello`. A reply that contains `canary_api`
   tells it this server takes drives as well as odometer readings. (Against a plain LubeLogger
   server the device falls back to adding odometer records through the standard API.)
2. It checks in: who it is, the odometer, the battery, what it found on the last drive. Glovebox
   records the odometer and answers with the time and whether it already holds the vehicle
   profile the device is using.
3. If the profile is new, the device uploads it once. One that can't be stored holds nothing back: the drives
   come anyway, and are analysed again once it is there.
4. Each drive not yet on the server is uploaded in 64 KB pieces. An upload that is cut off
   resumes where it stopped the next time. Glovebox's check-in reply says `packed_uploads`, so
   CANary 0.6 sends a drive over 32 KB packed: each reading's time written as the step from the one
   before, then deflated, about a sixth of the bytes (a 22 MB road trip becomes under 4 MB, which
   matters over the phone's Bluetooth link). Glovebox unpacks it and keeps it only if it gives back
   the recording's exact size and CRC; otherwise it answers 422 and the device sends drives unpacked.
5. When the last piece of a drive arrives, Glovebox compresses the log, analyses it, and sends a
   notification if something new turned up.

A week after a drive is safely on the server, the device deletes its own copy.

## Device API

All requests carry the API key in an `x-api-key` header when the server has a login. A key needs
the Editor permission; **CANary > Create a key for the device** makes one. Without a login no key
is needed. A missing or wrong key is answered the way Glovebox answers every API call: with a
redirect to the login page.

| Request | Purpose | Reply |
| --- | --- | --- |
| `GET /api/canary/hello` | Is this a CANary-aware server? | `{"canary_api":1,"server":"Glovebox","version":"0.14.0","routes_by_vin":1}` |
| `POST /api/canary/checkin?vehicleId=N` | Check in; JSON body below | `{"ok":true,"have_profile":true,"time":1795412906,"how":"vin","vehicle_id":3,"vehicle":"2018 Volkswagen Tiguan","odometer":{"recorded":true,"value":103002,"unit":"mi"}}` |
| `PUT /api/canary/profile?hash=H` | Store the resolved vehicle profile (JSON body, at most 1 MB). `H` is the FNV-1a 32-bit hash of the body in hex | `{"ok":true}` |
| `GET /api/canary/trips/{id}/status?vehicleId=N&vin=V&device=D` | How much of this drive is on the server | `{"ok":true,"received":65536,"complete":false}` |
| `POST /api/canary/trips/{id}/chunk?vehicleId=N&vin=V&offset=O&total=T&crc=C&device=D&start=S` | One piece of the raw log as the request body | `{"ok":true,"received":131072,"complete":false}` |

Errors come back as `{"ok":false,"error":"..."}` with status 400, 403, 404 (no such vehicle), 409, 413 (piece
too large) or 500.

**Which car.** `vehicleId` is what the sender believes and may be left out or 0; the VIN decides (from 0.14, which says
`routes_by_vin`). For a drive, `vin` is the one it was recorded with, `-` for a car that gives none and `?` when CANary had
been unplugged and can't tell. Without `vin` the drive goes by what its recording says, else by `vehicleId`, as before. The
answers say where it went:

| In the reply | Meaning |
| --- | --- |
| `how` | How the car is known: `vin`, `person` (someone said so), `setup`, `guess`, `only`, `stayed` (no VIN: where it was all along), `unsure`, `new`, `unknown`, `not_mine` |
| `vehicle_id`, `vehicle` | The car, when it is in the garage |
| `new_car` | `{"id", "vin", "name"}`: a car that isn't in the garage yet |
| `moved_from` | `{"vehicle_id", "vehicle"}`: this check-in moved the device here from another car |
| `ignored` | `true`: someone said this isn't their car, so nothing was kept. The sender may let go of it |

`403` with `"code": "not_yours"` and `vehicle`: it is someone else's car on this server. `409` with `"code": "busy"`,
`by` and `retry_s`: somebody else is sending this drive right now.

**Check-in body.** Every field is optional; a server reads what it understands and ignores the rest:

```json
{
  "device": "canary-51m0a7", "name": "", "fw": "0.1.0", "board": "wican-pro",
  "vin": "3VV2B7AX5JM012345",
  "profile": { "id": "vw-tiguan-mk2", "name": "Volkswagen Tiguan (2018+, 2.0 TSI)", "hash": "01d70daf" },
  "odometer_km": 165766.4, "odometer_time": 1795409950,
  "battery_v": 12.6, "state": "parked", "time": 1795412906, "tz_offset_min": -300, "pending_trips": 1,
  "storage": { "total": 31914983424, "free": 31902400512 },
  "worst": "warning", "mil": false,
  "findings": [ { "id": "boost_under_target", "status": "warning", "value": 33.1, "unit": "kPa" } ],
  "dtcs": [ { "code": "P0299", "kind": "pending", "module": "Engine (OBD-II)" } ]
}
```

**Uploading a drive.** `offset` must equal the number of bytes the server already holds; if it
does not, the reply's `received` says where to continue. `crc` is the CRC-32 of the piece (the
usual zlib polynomial) in hex, `total` the size of the whole log, `start` the drive's start time
in Unix seconds when the device knows it. The device sends 64 KB pieces; the server accepts
pieces up to 8 MB and drives up to 256 MB. Trip ids are 6 to 48 letters, digits and hyphens.

## What is kept

Everything lives under `data/canary` in the data folder (`/App/data/canary` in the container). The
database is not touched, so it makes no difference whether Glovebox runs on LiteDB or PostgreSQL.

```
data/canary/
  devices.json                  which car each CANary is in and has been in, whose phone is which, cars said not to be yours
  profiles/<hash>.json          vehicle profiles, shared by every vehicle that uses them
  new/<number>/                 a car that isn't in the garage yet: its drives, as below, until it is added
  v<vehicle>/
    device.json                 the last check-in
    settings.json               this vehicle's CANary settings
    alerts.json                 which notifications have gone out
    trips/<id>.cnl.part         an upload in progress
    trips/<id>.cnl.gz           the raw log of a drive, compressed
    trips/<id>.json             the analysis of that drive
```

A drive's raw log runs from a few hundred kilobytes to a couple of megabytes compressed. **Keep raw
data** in the settings removes logs older than the chosen number of months; the analysis files
stay, so reports and trends are unaffected, but those drives can no longer be charted or analysed
again. Deleting a vehicle removes its folder at the next hourly housekeeping run.

The built-in **Download backup** includes `data/canary` (the switch, settings, analyses and raw logs; uploads still in progress are left out and the device sends them again), and **Restore** puts it back. Raw logs make up nearly all of it, so **Keep raw data** also decides how large a backup gets.

## From drives to a weekly report

**Each drive** is replayed through the health checks of the vehicle profile it was recorded with:
the same expression language, the same statistics and the same limits the firmware uses. The
replay runs on an even half-second grid and honours each reading's shelf life, exactly as the
device does while driving. The result is stored next to the log, together with the internal state
of every check (how long its conditions held, the running statistics).

**A week** is not the worst of its drives. The stored states of all the week's drives are merged
as if they were one long drive, and the limits are applied to that. A check that needs ninety
seconds of hard acceleration is judged from the week's total even when no single commute had
enough. Checks that only make sense per drive (time to warm up, counted events, a change over the
drive) report the worst drive instead.

Under each finding the report says how many drives it showed up on, and compares the week's figure
with up to eight weeks before it. Findings are marked **New**, **Worse** or **Cleared** against
the most recent earlier week that had a verdict for that check.

The headline counts the findings, plus one if any trouble codes were seen. Its colour is that of
the most serious item: stored and permanent codes count as warnings, pending codes as advisories.

**Weeks and time.** A week runs Monday to Sunday, or Sunday to Saturday if set. Days are taken in
the server's time zone (the `TZ` variable of the container). If the server runs in UTC, the offset
the device was set to is used instead. A drive recorded before the device ever learned the time
is filed under the day it was uploaded.

## "What does this mean?"

The explanations come from CANary's guide (`knowledge/` in the CANary repository), copied here as
`wwwroot/defaults/canary_guide.json` and read by `Logic/Canary/CanaryGuide.cs`, a port of the
guide's `guide.js`. It covers about a hundred readings, every check and the common trouble codes:

- **Findings** end with what to check first and how soon (now, in the next few weeks, or just watch).
- **Trouble codes** the guide knows show their likely causes, most common first, and what to check.
- **Readings in a drive** have a **?** beside their chart. The explanation compares the drive's
  highest, lowest or average figure, whichever the guide says matters, with the usual range, and
  does not judge a range that only applies to a warm engine when the engine never got warm.

When the guide changes in CANary, copy `knowledge/guide.json` over `canary_guide.json`.

## What the car says about itself

With CANary 0.2.0 or later on the device:

- **The car's own tests.** The engine computer tests its catalytic converter, oxygen sensors, EGR
  and more while the car is driven. The device reads the results once a drive; the report lists the
  newest of the week against their limits and marks a result that passes but sits near a limit,
  which is often the first sign of wear. Only real limits count: a limit at the end of what the
  result can hold (a count "allowed 0 to 65535") limits nothing, so such a result reads "no limit
  set", and one with a single real limit reads "at most 500 ms" or "at least 100 %". Near means
  within a tenth of the span between two real limits, or of the only one; one figure checked against
  an upper and a lower limit in two results is judged against the window the two make. CANary 0.5
  sends its own judgement; for results from older firmware Glovebox works it out the same way.
- **Readings that never change.** A reading the profile marks `"moves"` (a temperature, a pressure,
  boost) cannot sit on one exact figure for a whole drive. A check measuring it waits until it has
  changed; if it never does, the report says "Not judged" and names the reading instead of giving a
  verdict, because a dead sensor or an identifier that answers a constant is not evidence. A 2018
  Tiguan's low-side fuel pressure read 0 on every drive and would otherwise be "critical" every time.
- **Watched figures.** Some figures are worth following without a fair threshold to judge them by:
  how many misfires each cylinder's counter added, the engine's estimate of fuel in the oil, the
  battery's internal resistance, the oil wear since the oil service. A profile marks them `"watch"`;
  the report lists them under **Watched**, each with its week-by-week trend, and they never count
  among the checks. A watched count adds up over the week.
- **Conditions when a fault was stored.** A stored engine code in the report has the freeze frame
  saved with it: engine speed, road speed, load, temperatures and fuel trims.
- **Battery.** Two checks: the dip while starting, and the resting voltage after the car has stood
  four hours or more. They appear with the other findings.
- **A tuned engine.** When "The engine has a tune" is ticked on the device, the profile it sends
  carries the tune's wider limits, Glovebox analyses the drives with them, and the report says so.

![The car's own tests in the weekly report](screenshots/desktop-canary-own-tests.jpg)

## Marked moments, fill-ups and the mechanic's page

- **Mark this moment.** A tap in the phone app (or on CANary's Live page) puts a marker in the drive
  being recorded, with an optional note. The drive page lists the moments and its charts show each
  one as a dashed line.
- **Fill-ups.** When a drive starts with the tank 15 points or more fuller than the last one ended,
  the drive page says so, and the phone apps offer to add the fuel record (date and odometer filled
  in) until there is one within a day of it.
- **The oil service reset on the dash.** Volkswagen's instrument cluster counts the oil's wear since
  the oil service; resetting the service on the dash puts it back to 0. When a drive shows that
  (between two drives, or during one with the ignition on at the workshop), the drive page says so,
  and the phone apps offer to add the oil change as a service record (date and odometer filled in)
  until there is a service record within ten days whose description mentions oil.
- **For the mechanic.** A printable page per car (**For the mechanic** on the report): the VIN, trouble
  codes with what they mean, the conditions when they were stored and common causes, four weeks of
  findings, failed self-tests, the moments you marked, and the recent service and repairs.

## Another car

Looking a car over before you buy it (**Check a car** on CANary's pages), or lending CANary to a friend? Nothing from
that car lands on one of yours: it shows up as [a car that isn't in your garage](#which-car-a-canary-is-in). Say **Not my
car** and nothing of it is kept; back in your own car, CANary goes on as before.

## Mileage log

**Mileage log** on the report lists the drives CANary recorded between two dates: date, start time,
minutes, the car's odometer at the start and end (when CANary read it), the distance, [who
drove](#who-drove), and a purpose you pick per drive (business, personal, commute, medical, charity), with totals per
purpose. Print it or download it as CSV for taxes or reimbursements. Purposes, and drivers you changed, are kept in
`data/canary` (`purposes.json`, `drivers.json`).

## Safety recalls

Once a month, for each car with CANary, Glovebox asks NHTSA's public recall service (United States)
for recalls on the car's model and year, also from the report's **Check now**. The model comes from
the first 11 characters of the VIN CANary read (maker, model, year and plant; the serial number is not
sent), or from the vehicle's year, make and model. Recalls show on the report and in the phone apps,
and a new one is announced with ntfy when notifications are on. A recall already repaired on this car
still shows: NHTSA's list is per model, a dealer can tell from the VIN. Kept in `data/canary/recalls`.

## Service reminders from the car

Some cars count down to their next service themselves; on the BMW N55 the device reads the oil and
spark plug counters. The report lists them under **Service, as the car counts it**.

**Keep a reminder in step with the car's own service counters** (a vehicle's CANary settings, off by
default) makes one reminder per counter, named for it and tagged `canary`, due at today's odometer
plus the distance the car reports (and on the date, for a counter in days). When the car's figure
moves by 100 or more, or 3 days, the due point follows. Your changes to the reminder's wording,
notes and alerts stay. Delete it and it is not made again; switching the setting off and on brings
it back. Which reminder belongs to which counter is kept in the vehicle's CANary settings file, so
the reminder itself is an ordinary LubeLogger reminder.

## Odometer

Every check-in carries the odometer in kilometres. Glovebox converts it to the unit the vehicle's
records are kept in (miles when fuel economy is shown in MPG, kilometres otherwise; fixed at the
first check-in and changeable in the settings), adds the correction if one is set, and writes one
record a day tagged `canary`. Later readings on the same day move that record forward. A reading
lower than the latest record is never written.

## Notifications

Sent through ntfy to everyone who has notifications turned on in their Glovebox settings and can
see the vehicle.

- A message when a warning or critical finding, or a stored trouble code, first appears on a
  drive. The same finding is not repeated for fourteen days unless it gets more serious.
- Drives that are already more than three days old when they arrive do not trigger messages.
- Muted checks never notify.
- A short summary of the finished week, sent after 8 in the morning on the first day of the next.

## Keeping in step with the firmware

`Logic/Canary` is a port of the firmware's analysis. `tools/CanarySelfTest` checks it three ways:
the expression test vectors shared with the firmware, a recorded drive whose verdicts the device
computed itself, and the rule that merging one drive changes nothing. It runs before every release is
built:

```
dotnet run --project tools/CanarySelfTest
```

To refresh the fixtures after a firmware change, record a drive with the simulator in the CANary
repository and copy the log, its summary and the resolved profile into
`tools/CanarySelfTest/fixtures`.
