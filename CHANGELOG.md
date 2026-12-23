# Changelog

## v0.14.0 — 2026-12-23

A CANary belongs to its car, the phone to whoever is along. Glovebox now goes by the VIN: every drive lands on the car it was made
in, a car it doesn't know is offered to your garage, and two phones in one car no longer compete. And every car has its VIN, one
tap away. With CANary 0.10. Update the server, the apps and CANary in any order.

### Added
- **View VIN,** under every car's name, on the web and in both apps. It opens the label from the car's door frame: a barcode a
  scanner at the parts counter can read, and the number to select or copy with a tap on the clipboard. Every car has a VIN
  now, the ones you added by hand too.
- **A new car is offered to the garage.** When CANary is in a car Glovebox doesn't know, its drives are kept and the garage asks: add
  it (year, make, model and fuel are filled in from the VIN), it's one of mine, or not my car.
- **Fill in a car from its VIN,** when you add one on the web or in the apps, where **Add a car** is new. The lookup asks NHTSA and only
  sends the first eleven characters, which say what kind of car it is, not whose.
- **Scan the VIN** with the phone's camera: the sticker in the driver's door frame or the registration.
- **A CANary that is moved needs no new setup.** It reads the VIN at every start, its drives and odometer go to that car from the
  first drive on, drives still waiting from the car before go to the right one, and you get a notice.
- **Where it has been:** every car a CANary was in, since when, and how Glovebox knows. **It's in another car** corrects it.
- **One phone per drive.** The first phone to connect has CANary, the other one says who has it and keeps off. When the first has
  been gone for a minute the other steps in, and **Use this phone instead** takes over at once. Needs CANary 0.10.
- **Who drove,** in the mileage log and on each drive: the owner of the phone that was along. Phones that share a sign-in can each
  get a name, and any drive can be changed.
- **Your cars' devices** in the apps, for every car you share. One this phone doesn't know yet has **Connect**; Glovebox has its code.

### Changed
- **Phones are no longer tied to a car.** They go with whichever one you're in: the garage says **You're in it**, and Android's Drive tab
  shows that car. "This phone's car" is only asked for with an OBD dongle, or by a server before 0.14.
- **A dongle follows its VIN too.** Plugged into another of your cars it becomes that car's, and an odometer read in one car never
  goes to another.
- **Two can't send the same drive at the same time.** The server lets one through and tells the other to wait, whether that is a
  second phone or CANary over its own Wi-Fi.
- On the web and in the apps, setting up a CANary no longer asks for the car when the VIN says it.
- iPhone: a critical finding also shows while the app is open.

### Fixed
- **Drives made in a car that wasn't in the garage were thrown away.** They are kept now until you say what the car is.
- A CANary moved from one of your cars to another put a week of drives nowhere before Glovebox accepted that it had moved.
- iPhone: the year and the name of a car without a photo were white on nearly white, and so was CANary's mark in the garage.
- A library Glovebox is built on had a known security hole (GHSA-jhxf-6qff-p2jg); the fixed version is in.

### Not tried on a real car yet
Two phones in one car, and moving a CANary. Both were tested with both apps' own code, CANary's engine and this server, over a
simulated radio, and each of them against the release before of the others.

## v0.13.0 — 2026-12-22

Any car, with whatever is in its OBD port. The apps now read a car through an ordinary Bluetooth OBD dongle with the same checks and
reports a CANary device gives, on Android and for the first time on iPhone. And if your dongle isn't supported yet, the app makes
the file that changes that. With CANary 0.9.

### Added
- **Car device,** one page in both apps for what's in the car, be it a CANary device or an OBD dongle: how it stands, what it does,
  which car it's in. **Add a device** finds both kinds.
- **Test an OBD dongle,** under Help and support and on the sign-in page (no account needed). It looks for dongles nearby, finds out how
  one connects, which commands it knows and how quick it is, says so in plain words, and makes one file to share or attach to a
  GitHub form. One that can't be talked to gives a file too. Android tests Bluetooth LE, classic Bluetooth and Wi-Fi dongles,
  the iPhone Bluetooth LE ones.
- **iPhone: cars with an OBD dongle** (Bluetooth LE). Drives, checks, live data and the odometer, with the phone locked. A dongle
  always has power, so the app looks every few minutes whether the battery is being charged; an automation in Shortcuts ("I got in
  the car") or CarPlay starts it at once.
- **Android: classic Bluetooth dongles,** the kind that asks for a code.
- **Cars from before 2008** through a dongle, with the standard readings.
- **Check everything** goes through a dongle's way as well, its speed included, and a report holds the engine's side.

### Changed
- **Through a dongle the engine reads far more.** What a check needs goes first, up to six readings share one request, and readings that
  are compared are taken together. Boost, engine speed and other quick readings were hardly read at all this way before.
- Health checks through a dongle are on from the start where CANary is on in Glovebox. They were a switch you had to find.
- Admin > CANary shows a dongle read by a phone as that, with its speed. It no longer offers to remove the phone's sign-in as if it were
  a device's key.

### Fixed
- **Drives recorded through a dongle never reached Glovebox.** The engine on the phone was not told where the server is. Drives
  that are still on the phone go up now.
- **Android: a drive with a dongle only began on a BMW,** because the app gave up when BMW's own odometer didn't answer.
- A short Bluetooth dropout ended the drive. It has two minutes to come back now.
- A phone with a dongle made its car look as if it had a CANary device, which then switched the dongle's checks off.

### Not tried on a real car yet
Whole drives through a dongle, on either phone, and everything on a real iPhone. It was tested with simulated dongles, slow and
clone-like ones included, down to the drive arriving on a server.

## v0.12.1 — 2026-12-22

For CANary 0.8.1, which stops 0.8.0 from restarting again and again while a phone is connected. The apps now notice
a CANary in that state and say so.

### Fixed
- **"All is well" while nothing arrived.** With drives waiting on a CANary that isn't there, **Check everything** says
  how many are still to copy instead.
- **A CANary that keeps restarting looked like one that was out of range.** From three restarts in a row the apps say
  that it restarts, why the phone can't connect for a while and what helps. An ending that was a restart is called
  that, not "went to sleep" or "connection lost".
- **Debug mode set off the restarts in CANary 0.8.0:** switching its record on asks for its settings, on every
  connection. The apps leave 0.8.0 alone, and don't ask again where the record is on already.
- iPhone: a slash or another character a file's name can't have got through in a document's name when certain
  scripts' marks stood next to it.

### Changed
- CANary 0.8.0 is marked for an update in **Check everything**.
- The Android app's own engine is CANary 0.8.1's.

## v0.12.0 — 2026-12-21

CANary's drives arrive by themselves: the phone collects them in the car and delivers them whenever it's online.
And when something doesn't work, the apps and the server can say why. Update the app first: it already gets the
drives out of a CANary on 0.7. With CANary 0.8 it is much faster and no longer needs the phone online in the car.

### Added
- **The phone is a courier** (CANary 0.8). It copies the drives over Bluetooth while they're recorded, keeps them,
  and brings them to the server with its own sign-in as soon as there is internet, with or without the car near and
  with the app closed. Nothing has to be set on CANary. Every step goes on where it was after a drop.
- **The CANary page shows where your drives are:** how many are on CANary, on the phone and in Glovebox, the one
  that's moving, and the latest ones with where each is.
- **Setup in one tap.** Look for CANary, tap it, done: the app works out the car from the VIN and asks only when it
  isn't certain. It ends with "It works" once the server has CANary's check-in.
- **Check everything** (Settings > Help and support): each step from the car to the server, whether it works, and a
  button for what can be put right.
- **Reports and debug mode,** in both apps and under Admin > Help and diagnostics. One file with a summary that says
  where things get stuck and, with debug mode on, the phone's, CANary's and the server's records in one timeline.
  Debug mode is off unless you switch it on and ends by itself after a week. Passwords, keys, addresses, Wi-Fi names,
  people's names and the VIN's last six characters are never recorded. See docs/debug.md.
- **A crash says where it was,** in either app and in CANary, at the top of the next report, whether debug mode was on
  or not.
- **More than one CANary per phone,** and more than one phone per CANary.
- **An activity list on the iPhone,** as Android has had.

### Changed
- **CANary's pages stay open when the connection drops** for a moment. Before, the page closed, and an update being
  sent or a form being filled in went with it.
- **Which car a CANary is in** goes by its VIN and not by "this phone's car", so a phone that rides in both cars
  never puts a drive on the wrong one.
- **Android keeps the link** through the whole drive and connects again right after a drop.
- **CANary's own Wi-Fi is optional** and says so.

### Fixed
- **Drives never arrived through the phone on some cars,** while the server did hear from CANary. The app dropped
  any message over 64 KB without a word, the Tiguan's vehicle profile is 146 KB, and CANary sent no drive before it.
- **"Not this Glovebox yet" on a CANary that was set up right,** when the server's address has nothing after its name.
- **iPhone: requests from CANary's pages could hang,** and the page stayed blank after iOS had closed it to save memory.
- **A hotel's or a guest network's sign-in page** answering in the server's place is told apart from being signed out.

## v0.11.1 — 2026-12-21

A fix for the Android app's own CANary engine, the one that runs with an OBD dongle.

### Fixed
- **Ask a control unit could answer "Choose a control unit"** when one was chosen, in the Android
  app with an OBD dongle: CANary's engine read the unit's name after it had been freed. The app now
  carries CANary 0.7.0 as released, with the fix.

## v0.11.0 — 2026-12-21

For CANary 0.7: its new Settings in both apps, CANary updates carried by the phone, and the files
CANary offers saved on the phone.

### Added
- **CANary updates through the phone.** CANary's **Update CANary** page, opened in the app, has the
  phone download the new release from GitHub and send it to CANary over Bluetooth, for a car with no
  Wi-Fi. The apps download nothing but CANary-style release files from GitHub.
- **Files from CANary's pages save on the phone:** the support bundle, drive recordings and the
  vehicle report from **Test this car for a profile**. Android puts them in Downloads; the iPhone
  opens the share sheet, with Save to Files. Links on CANary's pages open in the phone's browser.

### Changed
- **CANary's pages are CANary 0.7's:** Settings laid out like the app's own, with one-tap updates,
  Help and support, and testing a car for a profile. The tools for profile makers work over
  Bluetooth now (answers over 64 KB used to time out).
- **The Android app's own CANary engine** (with an OBD dongle) is CANary 0.7's. Its pages hide the
  settings that only a device has (Wi-Fi, power, storage, updates).

### Fixed
- **Drive recordings and the vehicle report** from the Android app's own engine downloaded empty.
  They come whole now, with the VIN's last six characters masked.

## v0.10.0 — 2026-12-21

More from the Tiguan's drives, for CANary 0.6: the oil change it had on Dec 19 is now something
Glovebox notices, long drives arrive packed, and figures worth following get a list of their own.

### Added
- **The oil service reset on the dash is noticed.** Volkswagen's instrument cluster counts the oil's
  wear since the oil service and goes back to 0 when the service is reset. A drive that shows the
  drop gets a note on its page ("Oil service reset on the dash before this drive"), and both phone
  apps offer to add the oil change as a service record, date and odometer filled in, until there is
  a service record within ten days that mentions oil. It works on drives already recorded: the
  Tiguan's counter went from 374 to 0 on Dec 19.
- **Packed drive uploads.** The check-in reply tells CANary 0.6 it may send drives packed (each
  reading's time as the step from the one before, deflated): about a sixth of the bytes, so a 22 MB
  road trip arrives as under 4 MB, which matters most over the phone's Bluetooth link. Glovebox keeps
  a packed drive only if it unpacks to the recording's exact size and CRC; otherwise it answers 422
  and the device sends drives unpacked.
- **Watched figures.** Figures followed without a verdict, each with its week-by-week trend, in a
  list of their own on the report, the drive page and both apps: misfires counted per cylinder (the
  week adds up), fuel in the oil, battery internal resistance, oil wear since the oil service, oil
  pressure above 3000 rpm where the car reports it. They are not counted among the checks.
- **New checks from CANary 0.6's profiles:** oil level against the engine's own minimum (the
  Tiguan's sat about 15 mm below it before the Dec 19 oil change), battery charge at the start of a
  drive from the car's battery monitor, and fuel pump effort. Their guide entries are in "What does
  this mean?".
- `known(x, fallback)` in profile expressions, the same as on the device.

### Changed
- The Android app's built-in CANary engine, profiles and device pages are CANary 0.6.0's, which
  also packs the phone's own dongle drives for a Glovebox that takes them.
- Drives are analysed again (analysis version 3) so the watched figures and the oil service
  counter are there for drives already on the server.

## v0.9.1 — 2026-12-21

What a real car's first thirteen drives (a 2018 Tiguan on CANary 0.3 and 0.4) showed, fixed on the
server and in the apps. Pairs with CANary 0.5.0, which fixes the device side.

### Fixed
- **A reading that never changes no longer gives a verdict.** A reading the vehicle profile marks
  `"moves"` (a temperature, a pressure, boost) must change at least once during a drive before a check
  measuring it counts, the same rule CANary 0.5 applies on the device. The Tiguan's low-side fuel
  pressure read 0 kPa for every second of every drive (a dead identifier), which made every drive
  "critical". The report now lists such a check as "Not judged" and names the reading.
- **Drives dated 2110 are not believed.** CANary before 0.5 trusted a clock chip that had lost its
  power. A drive whose own start time no clock could have given (before 2020, or days ahead) takes the
  start the device sent with the upload (CANary 0.5 dates such drives once it learns the time), or
  stays undated, instead of landing in the year 2110.
- **Filler is not a trouble code.** "U3FFF" (FFFF in a control unit's list, on every drive of the
  Tiguan, with the check engine light off) and "P0000" are left out, also from older drives.
- **Self-tests "close to the limit" mean it.** Only real limits count: a limit at the end of what the
  result can hold limits nothing, and one figure checked against an upper and a lower limit in two
  results is judged against the window the two make. The Tiguan's 25 of 39 "close" results become 3. Results read "at
  most 500 ms", "at least 100 %" or "no limit set" instead of "allowed 0 to 500" (report, mechanic
  page, Android app).
- Drives are analysed again with these rules (the analysis version goes to 2).

### Added
- **Fill-ups come with an amount.** When CANary counted the fuel used on every drive since the
  fill-up before (CANary 0.5 reads the engine computer's own fuel rate), the apps offer the fill-up
  with that amount filled in, in your volume unit, and say so in the note.
- **Pre-ignition** in "What does this mean?": what to check first for CANary 0.5's new check, and
  what the per-cylinder counters are.
- The Android app's built-in CANary engine, profiles and device pages are CANary 0.5's: standard
  readings from the engine, readings that never change not judged, fuel used per drive, the
  Tiguan's corrected identifiers.

## v0.9.0 — 2026-12-21

Service goals and service types, from an idea by @dambry ([#14](https://github.com/au12/glovebox/pull/14)). Thank you!

### Added
- **Service goals.** Group reminders into one repeating job: the job (an oil change every 5,000 mi or 6 months) and its lines (oil filter, tire rotation, an engine air filter on its own 15,000 mi schedule). See [docs/goals.md](docs/goals.md).
  - **Add a goal** on a vehicle's overview, from a starter (Oil change, Brake check, State inspection, Major service, in the car's miles, kilometres or hours), your own, or a repeating reminder you already have. Lines can be new or reminders the car already has. A new reminder's first due date counts from the last time the same job was logged on the car.
  - **One row per job.** A line not due any sooner than its job shows inside the job's row on the overview, garage and report ("With it: Oil filter, Tire rotation"); a line due sooner keeps its own row, labelled with its job, so nothing that needs doing first is hidden. The Reminders tab still lists every reminder, marked.
  - **Log it with a checklist.** The lines due with the job are ticked; ticked lines move on with it, unticked ones stay due, and the service record's notes say what was done and what wasn't. A **State inspection** goal notes points that failed, and they stay due until fixed.
  - **One notification per job.** ntfy sends a job's lines with it ("With it: …") instead of one each; a muted job folds nothing.
  - **Both phone apps** fold and tick the same lines, worked out on the phone for today, and log a goal offline (the record and the ticked lines wait in the outbox together). **Add a goal** and **Edit** open the web dialog inside the app.
  - Goals live in `data/goals`, are part of the backup, and are ignored by LubeLogger: switching back keeps every reminder and record.
- **Service types.** Description fields (service, repair, upgrade, reminder, plan, on the web and in both apps) suggest what was logged on the car lately, then a shared list of about 30 service names. **Settings > Records > Service types** adds your own; whoever added a name (or an admin) removes it, and admins can take built-in names off the list.
- API: `/api/app/vehicles/{id}/goals` (list, make, change, delete, `starters`, `{goalId}/done`), `/api/app/catalog/services` and `/api/app/vehicles/{id}/suggestions`; the sync carries each reminder's goal, `serviceNames` and each car's `recentDescriptions`. See [docs/apps.md](docs/apps.md#service-goals-and-service-types).
- `tools/goal-regression` holds the rules to account in every release build.

## v0.8.1 — 2026-12-20

The phone apps make it obvious that CANary already records the odometer, and read more plainly throughout.

### Changed
- **CANary's odometer is shown in the apps.** A car with CANary needs no OBD dongle: CANary reads the dash odometer and Glovebox writes it to the car each time it checks in. The apps now say so. The Android Drive tab shows CANary's last reading and when it was written, Settings > OBD dongle reads "Not needed: CANary reads the odometer", and the CANary page on both phones has an Odometer row (or says odometer records are switched off for the car on the web).
- **The Android Drive tab works for a CANary car.** It shows CANary's status with an Open CANary button, its setup list asks for CANary or an OBD dongle (never both, and no longer for the car's Bluetooth, which is found by itself), and the dongle's readings and "Sent to Glovebox" appear only when there is a dongle.
- **Plainer words everywhere.** What CANary is, in a sentence, at the start of setup; where a sign-in code comes from on the web; drives rather than trips; "Glovebox" rather than "LubeLogger" in the drive notifications, the activity log and the Drive tab; "In the car" for how the phone knows you're driving.

## v0.8.0 — 2026-12-20

A real admin page, and CANary that connects from the phone to the server without a dead end.

### Fixed
- **Setting CANary up from the phone failed for the owner account** with "Sign in to make a key for
  CANary", although the phone was signed in: the server refused to make a key for the account made when
  sign-in was turned on. It makes one now, for the owner account like anyone else.
- **The account menu's Profile, Household and Log out did nothing** on the admin page and the advanced
  server settings page (their code only loaded with the garage). They work on every page now.

### Added
- **Admin page** (the account menu, or Settings > Server), replacing LubeLogger's admin panel. See
  [docs/admin.md](docs/admin.md).
  - **Overview:** how the server is set up, and anything that needs doing, each with a button to the
    fix: sign-in off, a CANary device without a key or not heard from in two weeks, a server address
    that only works at home, someone who can't see any cars, invites waiting with no email set up.
  - **People:** add a person straight away, with a password (or one made up for you), admin or not, and
    the cars they see; then link their phone with a QR code so they type nothing. Or invite by link, so
    they choose their own name and password; waiting invites can be copied, emailed again or cancelled.
    Tap a person to change their name and email, admin, cars, password, phones and household, or delete
    them.
  - **Phones & keys:** every phone signed in to the app, every CANary device's key and every other key,
    with whose it is and when it was last used (or that it hasn't been yet); remove one to sign it out. **Link a phone** and **Make a
    key** for an integration. People who aren't admins find their own under **Phones & keys** in the
    account menu.
  - **CANary:** the switch, how to set a device up, and every device: when Glovebox last heard from it,
    drives on file and waiting, space used, its pairing code, VIN and key, with **Remove its key**.
  - **Sign-in** (owner account): require sign-in, change the owner account, who can join (people you
    add or invite, anyone who asks by email, only people you add), single sign-on and session length.
  - **Server** (owner account): the address phones and CANary use, with a warning when it only works at
    home; backups, email, extra fields, translations, custom widgets, advanced server settings, and the
    versions, database and time zone.
- **CANary setup on the phone does it all and proves it worked** (both apps):
  - The steps are find, connect, the car, Glovebox. The car is picked by CANary's VIN when Glovebox
    knows it, or when there's only one; if CANary is in another car than the phone's, the app asks.
  - If CANary is switched off on the server, the owner account switches it on from the phone; anyone
    else is told whom to ask.
  - The last step goes green only once Glovebox has heard from CANary. If it hasn't, the app says why in
    plain words, from CANary's own last error (a refused key, an address that needs https, no
    connection), with **Try again**.
  - **Settings > CANary** shows both ends afterwards: where CANary sends, when Glovebox last heard from
    it, drives waiting, any problem, with **Fix it** or **Check the connection**.
- **CANary keys look after themselves.** A device's key is named after the car, kept per car with
  where it came from, and replaced cleanly: setting a device up again keeps the old key until the device
  checks in with the new one, then deletes the old one, so repeated setups don't pile up keys and a setup
  that didn't reach the device can't strand it.
- App routes `GET /api/app/canary/status`, `POST /api/app/canary/enable` and
  `GET /api/app/canary/vehicle`; the sync tells the apps whether they're signed in as the owner or an
  admin, and when the car's CANary last checked in. `POST /api/app/canary/setup` answers 409 with
  `code: "canary_off"` and `canEnable` while CANary is off. See [docs/apps.md](docs/apps.md).
- The car's CANary settings on the web lead with setting the device up from the app, show when Glovebox
  last heard from it and which key it uses, and keep CANary's own page as the alternative.

## v0.7.1 — 2026-12-19

Settings on both phones is easier to find your way around, and setting CANary up is a few guided
steps in the car instead of a trip through its own web page.

```
ghcr.io/au12/glovebox:0.7.1
```

The Android app is `Glovebox-0.7.1.apk` below; the iPhone app is in TestFlight. For code-free
pairing, update the WiCAN Pro to [CANary 0.4.0](https://github.com/au12/CANary/releases) first. The
apps were built and tested in CI, not tried on a phone or in a car.

### Changed
- **Settings, redone on both phones.** One short list: the account, this phone's car, CANary, the OBD
  dongle, trip detection, odometer records, documents, permissions and advanced. Each row says where it
  stands (connected, not paired, needs attention) and opens a page with the details. Anything that
  needs doing, like a missing permission or records the server refused, shows at the top.

### Added
- **Guided CANary setup** (Settings > CANary): choose the car, find CANary, connect, send drives to
  Glovebox. Each step goes green when it's done.
  - With CANary 0.4.0 the first phone connects without a code, within 15 minutes of CANary starting.
    Otherwise the code comes from Glovebox, or the app says exactly where to find it.
  - Once connected, the app gives CANary this server's address, the car and a key of its own, sets its
    clock and asks it to check in. Nothing has to be typed into CANary's own page. Server side:
    `POST /api/app/canary/setup`.
  - CANary's home Wi-Fi can be added from the phone, on the CANary page.
- The sync tells the apps whether the server asks for a login (`server.auth`).

### Fixed
- Both apps: the CANary section stayed hidden until the WiCAN had checked in to Glovebox over Wi-Fi at
  least once, so a device set up for Bluetooth first could never be paired.

## v0.7.0 — 2026-12-18

The phone apps grow up. They now look like Glovebox on the web, with your car's photo and the rolling drum odometer, and cover the same records: every kind can be listed, opened, added and changed, notes read as rich text, and documents open right in the app. What's due soonest now really comes first, on the phone and on the server.

```
ghcr.io/au12/glovebox:0.7.0
```

The Android app is `Glovebox-0.7.0.apk` below; the iPhone app is in TestFlight. Update the server with the apps: photos, history, figures and **Log it** need 0.7 on the server (the apps still work with 0.6, with less on the page). The apps were built and tested in CI and fuzz-tested on a computer, not tried on a phone.

### Added
- **The web's look in both apps.** The instrument-cluster colours in light and dark, the Barlow type, status pills and lamps, the reminder gauge with its heads-up mark, the licence plate, and the drum odometer, which rolls up to the car's reading when you open it. Lists ease in; nothing bounces.
- **Car photos** on the garage cards and as the header of a car's page, kept on the phone for offline use.
- **A car's page like the web overview:** Log fuel-up, Odometer and + for any other record; **Coming up** with each reminder's gauge and a **Log it** button that adds the service and moves a repeating reminder on; recent history; the figures at a glance (fuel economy, this year's and all-time cost, cost per mile); pinned notes; recalls and noticed fill-ups; and a tile for every kind of record with its count.
- **Every kind of record in the apps.** Service, repairs, upgrades, fuel, odometer, taxes, notes, reminders, planner, supplies, equipment and inspections (read-only): lists with tag filters, each record in full, and forms for adding and changing them that use the server's own fields, your extra fields, tags, and attachments from photos, the camera or files. A record added offline keeps its attachments and goes with them later.
- **Documents open in the app.** Tap one to see it: PDFs page by page, photos you can zoom, text and markdown. Share it under its real name, or save a copy to Downloads (Android) or Files (iPhone). A car's documents from every kind of record are on one page, marked when they are already on the phone.
- **Notes as rich text everywhere in the apps:** headings, bold and italic, lists, checkboxes, quotes, code and tables. You write them in markdown, with a Preview and buttons for the common marks.
- **`POST /api/app/vehicles/{id}/reminders/{id}/done`** moves a repeating reminder on, the same as **Done** on the web. The sync reply also carries the signed-in account, photos, plates, the usual pace, history, counts and figures. See [docs/apps.md](docs/apps.md).
- **Fuzz tests for the apps.** Mutated sync replies, markdown, file names, numbers, outboxes and saved screens; a ten-minute run on Android made 73 million attempts without a failure.

### Fixed
- **The item due soonest wasn't always first in the garage.** The apps sorted by urgency alone (and the iPhone showed the most urgent rather than the soonest), so a reminder due by distance could sit behind one due months later. The server now sends what's due in the web garage's order, distance counted at the car's own pace, and the apps work it out again for today so it stays right offline.
- **Documents not saved properly.** Web links attached to records were turned into broken addresses; changing a record through the API dropped its links to other records; a download that failed halfway or returned a sign-in page was kept as the document; and a file attached under a new name lost its file type. All four are fixed, and a damaged copy on the phone is fetched again.
- **Notes showed their markdown** (`**`, `- [ ]`) instead of the formatting in the apps.
- **Documents on every kind of record** reach the apps, not only service, repair, upgrade and tax.
- **Two ways the iPhone app could stop:** money in a language tag the phone doesn't know, and a record holding a number JSON can't carry. Both were found by the fuzz tests.

## v0.6.0 — 2026-12-18

A sturdier base under the same records, and the whole of Glovebox available as an API. Nothing about how records are stored changes: LubeLogger still reads and writes the same data.

```
ghcr.io/au12/glovebox:0.6.0
```

The Android app is `Glovebox-0.6.0.apk` below; the iPhone app is in TestFlight. Update the apps with the server: they add records through the new API (and still work with a 0.5 server). The database changes were tried against LiteDB and a real PostgreSQL 16, including stopping it under the running app; the apps' changes were built and tested in CI only, not on a phone. Back up before upgrading, as with any release that touches the database layer.

### Added
- **The full API under `/api/app`.** Every record kind (service, repair, upgrade, fuel, odometer, tax, note, reminder, plan, supply, equipment; inspections read-only), your vehicles, a per-car summary and file uploads. Unlike `/api/vehicle`, it is typed and the same on every server: dates are `2026-12-01`, numbers are numbers, flags are `true` or `false`, tags are a list, whatever language the server runs in. A change sends only the fields that change. Writes run the same code as the web pages, so the automatic odometer entry, webhooks and permissions behave identically. See [docs/apps.md](docs/apps.md).
- **A setting for the + button on a phone** (Settings > Vehicles): ask what to add, as before, or go straight to the record you add most, such as a fill-up. The full list stays under More. From #13.
- **A pointer on a new server.** A new install shows only the overview until you switch sections on; the vehicle page now says so and takes you to the switches.

### Changed
- **A quicker fuel form on phones.** The fields that matter come first, the rest opens with a tap, and a new fill-up shows "Today" with a way to change the date. From #13 (thanks, vegasit). Every record form on a phone gets the same larger fields.
- **Fuel cards on phones** lead with the date and the fuel economy instead of an unlabelled cost.
- **What's due in the garage** wraps to two lines on a phone instead of being cut off.
- **Uploaded images are kept by the browser for a day**, so moving between pages doesn't download them again. From #12 (thanks, vegasit).
- **Opening a car no longer reads every car's records.** Both databases get an index on the vehicle. With a few cars you won't notice; with hundreds, one car's records load in milliseconds instead of most of a second.
- **One PostgreSQL connection pool** instead of one per record type (23).

### Fixed
- **A database that can't be reached no longer looks like an empty garage.** With PostgreSQL down or restarting, Glovebox showed no vehicles and no records, sent you back to the login page, and answered "added" through the API for records it never stored (the phone apps then dropped them from their outbox). It now says the database can't be reached, on the page and with a `503` from the API, and the apps keep what they were sending.
- **Dates a day off after changing the server's time zone.** Moving a server from UTC to, say, America/Chicago showed every older date a day early. Dates now read as the day that was entered, for records written in UTC or in any zone the database has been in since this version; `GLOVEBOX_PREVIOUS_TIMEZONES` covers a zone from before. Records are still stored exactly as LubeLogger stores them. From #11 (thanks, vegasit).
- **Costs typed in the phone apps were stored a hundredfold on some servers.** On a server whose language writes decimals with a comma (German, French and many others), 41.07 entered in the app became 4107. The apps now add records through the new API, where a number is a number.

## v0.5.0 — 2026-12-17

Glovebox comes to the phone. An Android app replaces OdoSync, an iPhone app arrives through TestFlight, and both talk to CANary in the car over Bluetooth: CANary's pages on the phone, drives carried home without Wi-Fi, an alert with sound when something turns critical, and trouble codes cleared from the app with the engine off. Around them: a page to hand the mechanic, a mileage log, safety recalls, marked moments on a drive and noticed fill-ups. Pair it with CANary 0.3.0 on the device. Nothing changes for servers with CANary off, apart from signing a phone in.

```
ghcr.io/au12/glovebox:0.5.0
```

The Android app is `Glovebox-0.5.0.apk` below; the iPhone app is in TestFlight (the unsigned `.ipa` below is for building your own). See [docs/apps.md](docs/apps.md). Nothing here has been tried in a car yet.

### Added
- **Ground work for the phone apps.** A phone signs in with its own token (listed with your API keys, so a lost phone is signed out there), or is linked from **API Keys > Link a phone** with a QR code, which works with OpenID too. New routes give the apps everything to keep offline in one call, the CANary report as data, the guide, and a way to open the web pages already signed in. See [docs/apps.md](docs/apps.md).
- **Android: CANary in the car over Bluetooth.** Pair a WiCAN Pro running CANary 0.3.0 from Settings; the app shows CANary's pages in the car, carries its drives to Glovebox when it has no Wi-Fi (only to the server the phone is signed in to), and can clear trouble codes with the engine off after a confirmation, noting it in the car's history. See [docs/apps.md](docs/apps.md).
- **iPhone app.** Garage, what's due, notes and documents offline, quick add with an outbox, the CANary report, and CANary in the car over Bluetooth like on Android. Built and tested in CI; an unsigned IPA goes on the release and a signed build to TestFlight once the Apple secrets are set. See [docs/apps.md](docs/apps.md).
- **Check a car before buying it.** CANary's pages in both apps have a **Check a car** page: plug a WiCAN Pro (or, on Android, the OBD dongle) into a car you're looking at and see the codes, codes cleared recently, failed self-tests and what's worth asking the seller.
- **Another car stays out of your records.** When CANary reports a different VIN from its own car's, Glovebox records no odometer or service counters from it and doesn't keep its drives; after a week of only the new car, that car becomes CANary's home.
- **Mileage log.** **Mileage log** on the CANary report lists every recorded drive in a date range with its start and end odometer and distance; give each a purpose (business, personal, commute, medical, charity), see totals per purpose, print it, or download it as CSV.
- **Safety recalls.** Cars with CANary get a monthly recall check with NHTSA (United States): listed on the CANary report with a **Check now** button, in both apps' Due lists, and announced with ntfy when a new one appears. Only the first 11 characters of the VIN are sent (maker, model, year, plant; not the serial number).
- **A page for the mechanic.** **For the mechanic** on a car's CANary report (and in both apps) opens one printable page: the car and its VIN, trouble codes with what they mean, the conditions when they were stored and common causes, what the checks found over four weeks, failed self-tests, the moments you marked, and recent service and repairs.
- **Mark this moment.** A button in both apps (and on CANary's Live page) puts a marker in the drive being recorded; the drive's charts show it as a dashed line and the drive page lists each moment with its note.
- **Fill-ups noticed.** When CANary sees the tank fuller than at the end of the last drive, the drive page says so, and the apps offer to add the fuel record with the date and odometer filled in, until one exists.
- **Critical findings alert once, with sound** on both phones, pushed by CANary over Bluetooth (CANary 0.3.0) or found by the engine on the phone.
- **Phones pair with CANary on their own.** CANary 0.3.0 sends its Bluetooth pairing code with every check-in; Glovebox keeps it and hands it to the phones of people who can edit that vehicle, so the app finds and pairs with the car's device without anyone typing a code.

## v0.4.0 — 2026-12-17

The CANary section explains itself and shows what the car says about itself: what every finding and reading means and what to check first, the car's own self-test results, the conditions saved with a fault, battery health, and on cars that count down to their next service, a reminder that follows the car. Two community fixes land too. Pair it with CANary 0.2.0 on the device; nothing changes if CANary is off.

```
ghcr.io/au12/glovebox:0.4.0
```

### Added
- **"What does this mean?" in the CANary section.** Every finding now ends with what to check first and how soon, every trouble code the guide knows gets its likely causes and first steps, and a **?** beside each chart in a drive explains that reading against the drive: what it measures, what is normal, how this drive compares, the likely causes with the most common first, and what to check first. Figures follow your units. It comes from CANary's guide, works offline and gives the same answer every time.
- **The car's own tests.** The report lists the results of the tests the engine computer runs on its catalytic converter, oxygen sensors and more, each against its limits, and marks a result that passes but sits close to a limit: often the first sign of wear, well before a warning light.
- **The conditions when a fault was stored.** A stored engine code shows the engine speed, road speed, temperatures and fuel trims saved with it.
- **Battery health.** Two new CANary checks watch the battery around each start: the dip while starting, and the resting voltage after the car has stood. Both are explained like every other reading.
- **Service reminders that follow the car.** For cars that count down to their own next service (a BMW's oil and spark plug service), a vehicle's CANary settings can keep one reminder per counter, tagged `canary`, due where the car says. Off until you switch it on; your own edits to the reminder stay, and one you delete is not made again.
- **A tuned engine is judged as one.** When "The engine has a tune" is ticked on the device, its drives are judged with the wider limits and the report says so.

### Changed
- **The hundreds of imported readings** sit in one group at the end of a drive's "Add a reading" list.

### Fixed
- **Attachment exports no longer double the file extension** (`receipt.pdf.pdf`). Thanks to @vegasit (#9).
- **Backdated service, repair and fuel records add the right odometer reading.** An automatically added reading used to start from the highest mileage ever recorded, so a record entered after a later one showed negative distance and the next interval was counted twice. It now starts from the reading before it in date order and splits the interval it lands in, leaving hand-adjusted starting points alone. Thanks to @vegasit (#10).

## v0.3.0 — 2026-12-16

CANary joins the main release. It is an optional section, off until you switch it on, that turns the data from a [CANary](https://github.com/au12/CANary) device in the car into engine-health findings and a weekly report. If you don't use one, nothing changes for you. The device has shown live readings and trouble codes in a real car but has not yet uploaded a recorded drive from one, so treat the report as new.

```
ghcr.io/au12/glovebox:0.3.0
```

### Added
- **CANary diagnostics, behind one switch.** **Settings > Server > CANary diagnostics** turns it on for the whole server. While it is off (the default) there is no CANary section, no extra scripts load, `/api/canary` answers 404 and nothing is written to the data folder. A server that already holds CANary data from the `canary` image starts with it on.
- **Odometer records from the car.** Each check-in records the reading: one record a day, tagged `canary`, only ever upward. Readings that can't be right are refused.
- **A weekly report** built by Glovebox from the raw data the device uploads: a plain-language verdict, findings ordered by severity with limit gauges, week-over-week trends and explanations, trouble codes with their meaning, and what changed since the week before. It prints as a report, explanations included.
- **Drives and raw data.** Every drive listed by day; open one to chart any logged reading or download its log.
- **ntfy notifications** when a warning, a critical finding or a stored code first appears, and a short weekly summary.
- **Settings per vehicle:** odometer unit and correction, first day of the week, how long raw data is kept, notifications, muting a check, analysing history again.
- **CANary's data in backups.** **Download backup** now includes `data/canary` (the switch, settings, analyses and raw drive logs) and **Restore** puts it back. Raw logs can make a backup large; **Keep raw data** in a vehicle's CANary settings limits how much is kept.
- **A time zone setting in the Unraid template** (`TZ`), used for reminder dates, quiet hours and the days of a CANary report.

### Changed
- **`latest` moves only with a release.** Before, every push to `main` republished `latest`. Now it is always the newest released version, so an update never lands half-finished work.
- **`ghcr.io/au12/glovebox:canary` is no longer updated.** Switch a container that uses it to `latest`. Your CANary data is picked up and the switch is already on.
- **A device pointed at a server with CANary off** is treated as plain LubeLogger would treat it: it keeps the odometer up to date through the standard API and uploads no drives.
- **The Unraid template and the icon have new addresses** (`unraid/glovebox.xml`, `icon.png`). The old ones stay in place, so installed templates keep working.

### Fixed
- **The Backups row in Settings on a phone.** Its description was squeezed into a column one word wide beside the two buttons.

## v0.2.1 — 2026-11-25

Security fixes. Now based on LubeLogger 1.7.5, which reads and writes the same data, so updating needs no migration.

```
ghcr.io/au12/glovebox:0.2.1
```

- **Access checks from LubeLogger 1.7.5:**
  - Editing a record now checks that you can edit the vehicle it belongs to, not just the vehicle named in the request. This covers every record type, plans and plan templates.
  - Calendar reminders only open for vehicles you can view.
  - Bulk odometer adjustments only touch records of the vehicle being adjusted.
  - Uploading documents through the API needs edit permission.
- **Attachment types are enforced on upload.** Files outside the allowed list (`LUBELOGGER_ALLOWED_FILE_EXTENSIONS`, by default images, PDF, Excel and Word) are refused, in the app and through the API. Glovebox's check is stricter than upstream's: it matches the whole extension and refuses files with no extension, and it ignores letter case so photos named `.JPG` still upload.
- **Only the admin chooses the ntfy server.** Other users send their reminder notifications through the admin's ntfy server and set only their own topic and credentials. Before, any signed-in user could make Glovebox send requests to an address of their choosing.
- **The API's server info lists the allowed attachment types.**
- **Updated dependencies,** including MailKit 5.

## v0.2.0 — 2026-11-15

A rebuilt maintenance report.

```
ghcr.io/au12/glovebox:0.2.0
```

- **Printing the maintenance report works again.** Since the redesign, printing it also printed the vehicle page around it. Now only the report prints, on white paper even in dark mode. Record stickers print cleanly too.
- **A summary page up front:** the vehicle and its photo, the odometer, distance logged, fuel economy and cost per mile, what's coming up, where the money went by record type and by year, total cost of ownership, and when routine items were last done.
- **A service history built for paper:** records grouped by year with counts and totals, a separate column for parts and notes that wraps instead of cutting off, color-coded record types, column headings repeated on every page, and page numbers in the footer.
- **Hide cost tracking applies to the report.** With it on, every amount, total and cost column is left out.
- Column choices, extra fields, tag filters, date ranges and individual record printing still work as before.

## v0.1.0 — 2026-11-15

The first Glovebox release: a redesigned [LubeLogger](https://github.com/hargata/lubelog) that puts what's due next front and center. It reads and writes the same data as LubeLogger 1.7.4, so an existing install can switch images (and back) without migrating anything.

## Image

```
ghcr.io/au12/glovebox:0.1.0
```

Built for `linux/amd64` and `linux/arm64`. `latest` follows `main`.

**Switching from LubeLogger on Unraid:** edit the container, change Repository to `ghcr.io/au12/glovebox:0.1.0` (or `:latest`), leave every path, port and variable as it is, and apply. A template for new installs is in `templates/glovebox.xml`.

## Highlights

- **Garage** with a status summary, a "Needs attention" list across all vehicles, and cards showing each vehicle's odometer, status and next two due items.
- **Vehicle overview** built around what's coming up: progress through each interval, an estimate of when it'll be due at your driving pace, and one-tap **Log it**, which prefills a service record and rolls recurring reminders forward. Recent history, key stats and pinned notes sit alongside. Charts moved to their own page.
- **Phone-first layout**: bottom navigation, quick add for every record type, bottom-sheet forms and card lists.
- **Notes** open as rendered markdown with their attachments.
- **Attachment viewer** for images, PDFs, video, audio, text, CSV and markdown, right in the app.
- **ntfy push notifications** for reminders: heads-up, due soon, urgent and overdue, each sent once per due cycle, with quiet hours and optional overdue repeats.
- **Heads-up before it's due**: a default early warning in distance and days, adjustable or switchable off per reminder.
- **Hide cost tracking** with one switch. Stored amounts are kept.
- **Reorganized settings** that save as you go.
- **Search removed**; tag filters remain.

## Fixes

- Custom urgency thresholds on one reminder no longer leak into the reminders after it.
- Forms opened from links could reopen or clear themselves when two page loads overlapped.
- Attachment names with apostrophes or ampersands no longer break previews or renames.
- Numbers with several thousands separators sort correctly.
- The reminder chart shows overdue in red.

## Known limitations

- Text added by Glovebox is English only.
- The kiosk and error pages keep the LubeLogger look.

Glovebox is MIT licensed, like LubeLogger by Hargata Softworks.
