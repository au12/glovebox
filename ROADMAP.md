# Roadmap

Where Glovebox is headed. Nothing here has a date. The device side has its own roadmap in the [CANary repository](https://github.com/au12/CANary/blob/main/ROADMAP.md).

## Shipped

- **0.3.0** CANary diagnostics in the main release behind a server-wide switch that is off by default; CANary's data in backups; `latest` moves only with a release.
- **0.2.1** Security fixes from LubeLogger 1.7.5.
- **0.2.0** The rebuilt maintenance report.
- **0.1.0** The redesign: a garage that shows what needs attention, a vehicle overview built around upcoming work, a phone-first layout, rendered notes, the attachment viewer, ntfy notifications with an early heads-up, hiding cost tracking.

## Planned, in this order

### 1. More readings, and "What does this mean?"

- **More cars and more of each car.** A BMW F-series profile starting with the N55, and many more readings for the Volkswagen EA888 cars: transmission, brakes, battery management.
- **A built-in guide** for every reading, check and trouble code: what it measures, what is normal, what a high or low value points to, the likely causes in order, and what to check first. It reacts to the actual value and how the car was being driven, works offline and gives the same answer every time.
- **The car's own service counters** (oil, brake pads, inspection) feeding Glovebox reminders.
- **Confirmed or not.** Every reading says which cars it has been confirmed on.
- **A "tuned" option per vehicle,** so checks judge a tuned engine against its tune's targets.

### 2. An Android app

Glovebox on the phone: the garage, what's due, reminders, quick add for fuel, odometer and service, notes and documents kept on the phone for when there is no signal, and the CANary section. It talks to a Bluetooth OBD-II dongle in the car and carries odometer readings and drive logs to the server. It replaces [OdoSync](https://github.com/au12/OdoSync) and keeps its manners: it stays out of the way of Android Auto, and holds no connection to the dongle when you are not in the car.

### 3. An iPhone app, and Bluetooth in the CANary firmware

The same app for iPhone, and a Bluetooth link in the CANary firmware so a phone can carry a WiCAN Pro's drives home. Wi-Fi at home stays as the fallback, and the SD card becomes optional.

### 4. Extras

- **Clear trouble codes** from the phone app: engine off, after a confirmation that says what is erased, and written into the vehicle's history. The one thing that will ever write to the car.
- **Used-car check:** plug into a car you are looking at and get a report to share: codes from every control unit, self-test readiness, recently cleared codes, and the mileage stored in different places compared.
- **Trip and mileage log:** every drive with its start and end place and distance, tagged business or personal, exportable.
- **Mark this moment:** a button to bookmark an intermittent problem as it happens, so the log keeps the seconds around it at full rate.
- **Fill-up detection:** a refuel noticed from the fuel level becomes a fuel record to complete.
- **Recalls:** open safety recalls for each vehicle.
- **Mechanic handoff:** one tap turns a finding into a page to hand over: what was measured, the graphs, the conditions when a code was stored, and the likely causes.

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
