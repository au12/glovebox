# Roadmap

Where Glovebox is headed. Nothing here has a date. The device side has its own roadmap in the [CANary repository](https://github.com/au12/CANary/blob/main/ROADMAP.md).

## Shipped

- **0.4.0** "What does this mean?" for every finding, reading and code; the car's own self-tests, freeze frames and battery health; service reminders that follow the car's own countdown; a tuned engine judged as one. With CANary 0.2.0: the BMW N55 and the Tiguan's full readings.
- **0.3.0** CANary diagnostics in the main release behind a server-wide switch that is off by default; CANary's data in backups; `latest` moves only with a release.
- **0.2.1** Security fixes from LubeLogger 1.7.5.
- **0.2.0** The rebuilt maintenance report.
- **0.1.0** The redesign: a garage that shows what needs attention, a vehicle overview built around upcoming work, a phone-first layout, rendered notes, the attachment viewer, ntfy notifications with an early heads-up, hiding cost tracking.

## Built, not released yet

On `main`, waiting for the release that carries the signed apps (see [docs/apps.md](docs/apps.md)):

- **Android app** replacing OdoSync: garage, what's due, notes and documents offline, quick add with an outbox, the CANary report, CANary's engine on the phone with a Bluetooth OBD dongle.
- **iPhone app** with the same native core.
- **CANary over Bluetooth** (CANary 0.3.0): pages in the apps, drives carried home through the phone, the SD card optional, critical findings alerting once with sound.
- **Extras:** clearing trouble codes from the apps (engine off, confirmed, noted in the car's history); **Check a car** before buying it; **mileage log** with a purpose per drive and CSV; **mark this moment**; **fill-up detection** with a prefilled fuel record; **safety recalls** (NHTSA, monthly); **a page for the mechanic**; another car's drives kept out of your records.

## Next

- A used-car report to share (the Check a car page as a document), and the mileage stored in different control units compared, where a car exposes them.
- Start and end places in the mileage log, from the phone.
- Screenshots of the apps and the new pages in the README.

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
