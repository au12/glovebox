# Roadmap

Where Glovebox is headed. Nothing here has a date. The device side has its own roadmap in the [CANary repository](https://github.com/au12/CANary/blob/main/ROADMAP.md).

## Shipped

- **0.14.0** With CANary 0.10: every car has its VIN, shown as the label from its door frame, with a barcode and a copy button, and scanned or typed to fill in a new car; drives go to the car whose VIN they were recorded with, wherever the CANary is moved; a car that isn't in the garage is offered to it, its drives kept; one phone per drive, with the next one stepping in; who drove, in the mileage log; where each device has been.
- **0.13.0** With CANary 0.9: any car through an ordinary OBD dongle, on Android and iPhone; one **Car device** page for a CANary device or a dongle; "Test an OBD dongle" with a file to send in, without an account; drives on Android start on any make; dongle drives actually reach Glovebox.
- **0.12.1** With CANary 0.8.1: the apps notice a CANary that keeps restarting and say what helps, "All is well" only when it is, and debug mode no longer sets off 0.8.0's restarts.
- **0.12.0** With CANary 0.8: the phone collects a CANary's drives over Bluetooth and delivers them itself, whatever drops in between, and the car's profile no longer stops them; setup in one tap with the car found by VIN; "Check everything"; one-file reports, debug mode (off by default) and crash reports across both apps, CANary and the server.
- **0.11.1** The Android dongle engine's "Ask a control unit" fixed (CANary 0.7.0 as released).
- **0.11.0** With CANary 0.7: its new Settings in both apps; CANary updates downloaded by the phone and sent over Bluetooth; support files, drive recordings and the vehicle report saved on the phone; the Android dongle engine's recordings and reports no longer empty.
- **0.10.0** With CANary 0.6: the oil service reset on the dash noticed and offered as a service record in both apps; packed drive uploads (about a sixth of the bytes); watched figures with their trends (misfires per cylinder, fuel in the oil, battery resistance, oil wear); checks on oil level, battery charge and fuel pump effort.
- **0.9.1** With CANary 0.5.0, from its first real drives (a 2018 Tiguan): checks don't judge a reading that never changes ("Not judged" names it); filler codes (U3FFF) and impossible start dates (2110) from older firmware are ignored, the start sent with the upload used instead; self-test limits judged by the result's scaling, worded "at most" / "at least" / "no limit set"; fill-ups offered with the amount the engine counted since the fill-up before; the pre-ignition check's guide; the Android app's engine brought up to date.
- **0.9.0** Service goals: reminders grouped into one repeating job with starters (oil change, brake check, state inspection, major service), lines folded into their job's row and its ntfy notification, a checklist when it's logged, failed inspection points left due, the same on both phones and offline. Service types: description fields that suggest what the car had done lately and a shared list of names, managed in Settings. From @dambry's pull request #14.
- **0.8.1** The apps show the odometer CANary writes to the car, and say a car with CANary needs no OBD dongle; the Android Drive tab works for a CANary car; plainer wording throughout both apps.
- **0.8.0** An admin page that does it all: people added with a password and their cars, or invited by link; phones linked with a QR code, for yourself or someone else; every phone, CANary device and key with when it was last used; CANary devices with when they last checked in; sign-in, who can join, and the server address phones use; a list of anything that needs doing. CANary setup on the phone that switches CANary on for the owner, picks the car by VIN, and only finishes once Glovebox has heard from the device; CANary keys that replace themselves cleanly. The owner account can set CANary up from the phone (0.7.1 refused it).
- **0.7.1** Settings on both phones as one short list with a page behind each row; CANary set up in a few guided steps from the phone (no code for the first phone with CANary 0.4.0, the server address, car and key handed over by the app, home Wi-Fi from the phone).
- **0.7.0** The phone apps redone: the web's look with car photos and the drum odometer, every kind of record listed, opened, added and changed, notes as rich text written in markdown, documents viewed in the app with Share and Save, what's due soonest really first (server and apps), Log it for repeating reminders, fuzz tests for both apps.
- **0.6.0** A sturdier base: a database that can't be reached is reported as that, never as an empty garage or a record "added" that wasn't; one PostgreSQL pool; an index so opening a car doesn't read every car's records; dates that stay on the day you entered after a time zone change. The full typed API under `/api/app`, which the apps now add records through (costs typed in the app were stored a hundredfold on servers that write decimals with a comma). A setting for the + button on a phone, a quicker fuel form, a pointer to the section switches on a new server.
- **0.5.0** The Android app (replacing OdoSync) and the iPhone app; CANary over Bluetooth with CANary 0.3.0: its pages on the phone, drives carried home without Wi-Fi, critical alerts, clearing codes from the app; Check a car, a mileage log, safety recalls, a page for the mechanic, marked moments and noticed fill-ups.
- **0.4.0** "What does this mean?" for every finding, reading and code; the car's own self-tests, freeze frames and battery health; service reminders that follow the car's own countdown; a tuned engine judged as one. With CANary 0.2.0: the BMW N55 and the Tiguan's full readings.
- **0.3.0** CANary diagnostics in the main release behind a server-wide switch that is off by default; CANary's data in backups; `latest` moves only with a release.
- **0.2.1** Security fixes from LubeLogger 1.7.5.
- **0.2.0** The rebuilt maintenance report.
- **0.1.0** The redesign: a garage that shows what needs attention, a vehicle overview built around upcoming work, a phone-first layout, rendered notes, the attachment viewer, ntfy notifications with an early heads-up, hiding cost tracking.

## Next

- A used-car report to share (the Check a car page as a document), and the mileage stored in different control units compared, where a car exposes them.
- Start and end places in the mileage log, from the phone.
- Screenshots of the apps and the new pages in the README.
- Whole drives through real OBD dongles on both phones, and more dongles in the list from the reports people send.
- Trying the 0.12 apps with a CANary in a real car, and the fixes that brings.
- Native screens in the apps for what still opens a web page: reports, the vehicle's own settings, inspections' forms.
- Writing inspections through the API, and deleting from the apps (a phone's token can view and edit only).
- Dates in records imported from LubeLogger's file database into PostgreSQL carry a time zone offset and can still shift when the server's zone changes.

## Ideas

Not planned yet. [Say so in an issue](https://github.com/au12/glovebox/issues) if one matters to you.

- **Home Assistant:** odometer, verdict, findings and fuel level as sensors, with alerts.
- **Widgets** for the home screen (next due, car health) and a live view of a drive on the lock screen.
- **The car's screen:** CarPlay and Android Auto.
- **A push relay,** so the apps get notifications without ntfy.
- **An "Ask AI" button** that sends a drive's findings to a service the admin sets up with their own key.
- **Notes on the timeline:** mark a repair so trend lines show what it changed.
- **From finding to task:** turn a finding into a reminder or a planned repair in one click.
- **Export** a drive or a reading as CSV.
- **Hide CANary for one vehicle** while it is on for the server.
- **Glovebox without Docker:** installers for Windows, macOS and Linux that run it from the tray or menu bar, find the device without typing addresses and back up on a schedule. The outline is in [CANary's roadmap](https://github.com/au12/CANary/blob/main/ROADMAP.md).

## Deferred

- **Running as a chosen user (`PUID`/`PGID`) and a single data volume.** Glovebox keeps LubeLogger's container layout so an existing install works when only the image name changes. Revisit if Glovebox ever stops being a drop-in replacement.
- **Search.** Removed in 0.1.0 in favour of tag filters. Revisit if people with large garages ask for it.

## Not planned

- **A cloud service.** Your cars' data stays on your server.
- **Writing to the car beyond clearing codes.** No coding, adaptations or actuator tests.
