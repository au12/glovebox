<p align="center">
  <img src="icon.png" width="112" alt="Glovebox icon">
</p>

<h1 align="center">Glovebox</h1>

<p align="center">A redesigned <a href="https://github.com/hargata/lubelog">LubeLogger</a> that puts what's due next front and center.<br>Self-hosted vehicle maintenance, reminders with ntfy push notifications, notes and records.</p>

![Garage, dark mode](docs/screenshots/desktop-garage-dark.png)

<table>
  <tr>
    <td width="25%"><img src="docs/screenshots/mobile-garage-dark.png" alt="Garage on a phone"></td>
    <td width="25%"><img src="docs/screenshots/mobile-overview-dark.png" alt="Vehicle overview on a phone"></td>
    <td width="25%"><img src="docs/screenshots/mobile-note-light.png" alt="Note with attachments on a phone"></td>
    <td width="25%"><img src="docs/screenshots/mobile-add-light.png" alt="Quick add on a phone"></td>
  </tr>
</table>

![Vehicle overview, light mode](docs/screenshots/desktop-overview-light.png)

<table>
  <tr>
    <td width="50%"><img src="docs/screenshots/report-summary.png" alt="Maintenance report, summary page"></td>
    <td width="50%"><img src="docs/screenshots/report-history.png" alt="Maintenance report, service history page"></td>
  </tr>
</table>

<table>
  <tr>
    <td width="33%"><img src="docs/screenshots/android-vehicle-vin.png" alt="Android app: a car with its VIN label open"></td>
    <td width="33%"><img src="docs/screenshots/iphone-garage.jpg" alt="iPhone app: the garage, with a car CANary found"></td>
    <td width="33%"><img src="docs/screenshots/iphone-add-car.jpg" alt="iPhone app: adding a car, filled in from its VIN"></td>
  </tr>
</table>

## What's different from LubeLogger

Glovebox runs on the same code base and reads and writes exactly the same data, so an existing LubeLogger install can switch to it (and back) without migrating anything.

- **A garage that tells you what needs attention.** Each vehicle card shows its odometer, its status and the next two things due. Overdue, urgent and due-soon items across every vehicle are pulled to the top.
- **A vehicle overview built around upcoming work.** The old dashboard of charts is replaced with what's coming up (with progress through each interval and an estimate of when it'll be due at your driving pace), recent history and the numbers that matter. Charts are still one tap away.
- **Phone-first.** Bottom navigation, one-tap quick add for every record type, bottom-sheet forms and lists that turn into cards on small screens.
- **Notes that read like notes.** Clicking a note shows the rendered markdown and its attachments. Editing is a button away instead of the default.
- **The VIN one tap away.** **View VIN** under a car's name opens the label from its door frame: a barcode a parts counter can scan, and the number to copy. Adding a car takes its VIN, typed or scanned with the phone, and fills in the rest. See [The VIN of every car](docs/vin.md).
- **Attachments open in the app.** Images, PDFs (rendered in the page, with zoom), video, audio, text, CSV and markdown open in a full-screen viewer with swipe and arrow-key navigation. Downloading is still there.
- **Push notifications with ntfy.** Get a notification when a reminder is coming up, due soon, urgent or overdue, with quiet hours and optional repeats for overdue items.
- **Service goals.** Group reminders into one repeating job: an oil change with its filter and tire rotation, a state inspection and its points, a major service. Lines due with the job show inside its row and ride along in its notification; one due sooner keeps its own row. **Log it** ticks off the lines done (the rest stay due) in one service record. Starters for oil, brakes, inspection and the big interval, in miles, kilometres or hours. See [Service goals](docs/goals.md).
- **Description fields that suggest.** What was logged on the car lately, then a shared, editable list of service names (Settings > Records > Service types), on the web and in both apps.
- **Heads-up before it's due.** Set a default early warning (for example 500 miles or 14 days) and override it per reminder, so you have time to order parts before the due date arrives.
- **A maintenance report worth handing over.** A summary page with what's coming up, where the money went and when routine items were last done, followed by the full service history grouped by year. It prints cleanly on Letter paper, in light or dark mode.
- **Hide cost tracking.** One switch in Settings hides every cost field, column, total and chart. Amounts you've already entered are kept.
- **Settings that make sense.** Grouped into Appearance, Vehicles, Notifications, Units, Costs, Records, Automation and About, and every change saves on its own.
- **An admin page that does what it says.** Add your family with a password and the cars they see, or invite them by link; set a new password when someone forgets theirs; link someone's phone with a QR code; see every phone, CANary device and key with when it was last used, and sign one out; set the address phones use; back up. Anything that needs doing is listed at the top. See [Admin](docs/admin.md).
- **No search.** The global search, garage search and per-table search are gone. Tag filters remain.
- **Android and iPhone apps.** Your garage, what's due, notes and documents offline, quick add that works without signal, and CANary in the car over Bluetooth: the phone collects the drives by itself and brings them home. The Android app is attached to every release; the iPhone app is in TestFlight. See [Phone apps](docs/apps.md).
- **An API that is the same on every server.** Everything Glovebox keeps about a car can be read and written under `/api/app` with real dates, numbers and flags, whatever language the server runs in; LubeLogger's `/api/vehicle` routes are all still there. See [Phone apps](docs/apps.md#the-full-api-records-vehicles-files).
- **It tells you when the database is down** instead of showing an empty garage, and dates stay on the day you entered when the server's time zone changes.
- **Help that helps.** "Check everything" in the apps goes through each step from the car to the server and has a button for what can be put right. When that isn't enough, one report file says where things get stuck, and a debug mode (off unless you switch it on) records the phone, the CANary and the server in one timeline, with everything personal left out. See [Help, debug mode and reports](docs/debug.md).
- **Engine health straight from the car** (optional, off until you switch it on). A [CANary](https://github.com/au12/CANary) device in the diagnostic port keeps the odometer current and uploads every drive; Glovebox turns them into a weekly report. See [CANary diagnostics](#canary-diagnostics).

Smaller fixes along the way:

- Custom urgency thresholds on one reminder no longer leak into the reminders listed after it.
- Attachment names containing apostrophes or ampersands no longer break previews, renames or links.
- Markdown in notes is sanitized before it's rendered.
- Sorting by columns that contain numbers over 999,999 works.
- Odometer readings are shown with thousands separators.
- The reminder status chart uses the right colors (overdue is red, not grey).

## Install

The image is published to GitHub Container Registry for `linux/amd64` and `linux/arm64`:

```
ghcr.io/au12/glovebox:latest
```

`latest` is always the newest release; it never moves in between. To stay on one release, use its version instead, for example `ghcr.io/au12/glovebox:0.3.0`. Releases are listed on the [releases page](https://github.com/au12/glovebox/releases).

### Switching an existing LubeLogger container on Unraid

1. On the Docker tab, click the LubeLogger icon and choose **Edit**.
2. Change **Repository** from `ghcr.io/hargata/lubelogger:latest` to `ghcr.io/au12/glovebox:latest`.
3. Leave every path, port and variable exactly as it is, then click **Apply**.

Your database, photos, documents, translations and settings live in the mapped `/App/data` folder, and sign-in keys live in `/root/.aspnet/DataProtection-Keys`, so they carry over untouched. To go back, set the repository to `ghcr.io/hargata/lubelogger:latest` again. Notification settings and per-reminder heads-up values are extra fields that LubeLogger simply ignores.

If you want a safety net, make a backup from LubeLogger's Settings page before you switch (in Glovebox it's **Admin > Server > Download backup**).

### New install on Unraid

Once Glovebox is listed in Community Apps, search for it on the **Apps** tab and click **Install**. Until then, save [`unraid/glovebox.xml`](unraid/glovebox.xml) to `/boot/config/plugins/dockerMan/templates-user/my-Glovebox.xml` on your flash drive, then pick **Glovebox** from the template list under **Docker > Add Container**:

```
wget -O /boot/config/plugins/dockerMan/templates-user/my-Glovebox.xml https://raw.githubusercontent.com/au12/glovebox/main/unraid/glovebox.xml
```

New installs keep their data in `/mnt/user/appdata/glovebox`. Set **Disable account registration** to `true` (under Show more settings) if the server is reachable from the internet and you don't want a Create account page at all.

### Docker Compose

```yaml
services:
  app:
    image: ghcr.io/au12/glovebox:latest
    restart: unless-stopped
    environment:
      - LANG=en_US.UTF-8
      - LC_ALL=en_US.UTF-8
      - TZ=America/Chicago
    volumes:
      - data:/App/data
      - keys:/root/.aspnet/DataProtection-Keys
    ports:
      - 8080:8080

volumes:
  data:
  keys:
```

`docker-compose.postgresql.yml` and `docker-compose.traefik.yml` work the same way as upstream.

**Changing the time zone.** A record's date is a calendar day, and Glovebox keeps showing the day that was entered when the server's `TZ` changes (in LubeLogger, moving a server from UTC to a zone west of it shows every older date a day early). Glovebox remembers the zones its database has been written in from now on. If your server ran somewhere other than UTC before it ran Glovebox 0.6 and its dates are a day off, name those zones once: `GLOVEBOX_PREVIOUS_TIMEZONES=America/Denver` (several, separated by commas). Records are still stored exactly the way LubeLogger stores them.

**When the database can't be reached** (PostgreSQL restarting, the network gone), Glovebox says so, on the page and with a `503` from the API, and saves nothing. It no longer shows an empty garage or reports a record as added that was not stored.

## Reminder notifications

1. Install the [ntfy app](https://ntfy.sh) and subscribe to a topic that's hard to guess, or use your own ntfy server.
2. In Glovebox, open **Settings > Notifications**, turn on **Send reminder notifications**, and enter the server and topic. Add an access token or a username and password if your topic is protected.
3. Set **Open this address when tapped** to the URL you use for Glovebox so a notification opens the right vehicle.
4. Click **Send a test**.

Glovebox checks reminders every 15 minutes and right after you add or change a record. Each stage (heads-up, due soon, urgent, overdue) is sent once per due cycle, so you won't get the same alert twice. When a recurring reminder rolls forward, the cycle starts over.

The default heads-up applies to every reminder. To change it for one reminder, open the reminder and pick **Custom** under **Heads-up before it's due**, or **None** to skip the early warning. **Mute all notifications for this reminder** silences it completely.

Every account sets up its own notifications. Tokens and passwords are stored on the server and never sent back to the browser.

## CANary diagnostics

> CANary is optional and **off by default**. Until the owner account turns it on under **Admin > CANary**, Glovebox shows no trace of it: no tab, no extra scripts, nothing in the data folder. If you ran the earlier `ghcr.io/au12/glovebox:canary` image, switch the container to `latest`; your data is picked up and the switch is already on.

[CANary](https://github.com/au12/CANary) is open firmware for the MeatPi WiCAN Pro, a small device that stays plugged into the car's OBD-II port; its engine also runs in the Glovebox app, with an ordinary OBD dongle. It watches the engine on every drive, and your phone (or your Wi-Fi) brings what it records to Glovebox. Every vehicle gets a **CANary** section under **Diagnostics**:

![Weekly report](docs/screenshots/canary-desktop-light.png)

<table>
  <tr>
    <td width="25%"><img src="docs/screenshots/canary-mobile-light.png" alt="Weekly report on a phone"></td>
    <td width="25%"><img src="docs/screenshots/canary-mobile-dark.png" alt="Findings on a phone, dark mode"></td>
    <td width="25%"><img src="docs/screenshots/canary-mobile-drives.png" alt="Drives by day on a phone"></td>
    <td width="25%"><img src="docs/screenshots/canary-mobile-trip.png" alt="One drive's recorded data on a phone"></td>
  </tr>
</table>

![One drive, charted from its raw data](docs/screenshots/canary-desktop-dark.png)

- **The odometer keeps itself up to date.** Every check-in records the reading: one record a day, tagged `canary`, moved forward as the day's readings come in and never backward.
- **A weekly report in plain language.** One verdict at the top ("All clear", "Two things need attention"), then every finding ordered by severity. Each one shows where the reading sits against its limits, how it has moved over the past weeks, how many drives it showed up on, what it means and the usual causes.
- **What changed since last week.** New findings, ones that got worse, ones that cleared.
- **Trouble codes with their meaning,** from every control unit the vehicle profile covers, marked stored, pending or permanent, with the conditions saved when each was set.
- **"What does this mean?"** for every finding, code and reading: what it measures, what is normal, the likely causes and what to check first.
- **What the car says about itself:** its own self-test results against their limits, battery health around each start, and on cars that count down to their next service, an optional reminder that follows the car. See [docs/canary.md](docs/canary.md).
- **Every drive, day by day,** with the raw recording behind it: pick any of the logged readings to chart, or download the log itself.
- **Prints as a report** you can hand to a mechanic, explanations included.
- **Goes by the VIN, not by who set it up.** Move a CANary to another car and its drives go to that one. In a car that isn't in your garage, Glovebox offers to add it, year, make and model filled in. See [Which car a CANary is in](docs/canary.md#which-car-a-canary-is-in).
- **Any phone may come along.** The first to connect has CANary for the drive, the other steps in when it leaves, and the mileage log knows whose drive it was.
- **Notifications through ntfy** when a warning, a critical finding or a stored code first appears, plus a short summary when a week has ended. A backlog uploaded days late does not page you.

<table>
  <tr>
    <td width="50%"><img src="docs/screenshots/canary-print-1.png" alt="Printed weekly report, first page"></td>
    <td width="50%"><img src="docs/screenshots/canary-print-2.png" alt="Printed weekly report, second page"></td>
  </tr>
</table>

### Connecting a device

The easy way is the [Glovebox app](docs/apps.md#canary-and-the-phone): in the car with the ignition on, open **Settings > Car device > Add a device** and tap the one it finds. Glovebox knows the car by its VIN, or offers to add it, and the app shows "It works" once Glovebox has heard from the device (switching CANary on first if you're the owner account). From then on the phone connects by itself in the car, collects every drive and delivers it, now or when it's next online. Nothing has to be set on the device.

No CANary device? An ordinary **OBD dongle** with Bluetooth works too: the app reads the car through it while you drive, more slowly and only with the phone in the car. See [The car's device](docs/apps.md#the-cars-device). For a dongle nobody has tried, **Test an OBD dongle** in the app makes the file that gets it supported.

Without the app:

1. Turn on **Admin > CANary**.
2. Open the vehicle, choose **CANary**, then **Settings**, and note the values shown: the address of your Glovebox, a key if your Glovebox has a login (the page makes one for you), and the vehicle number, which only counts for a car that gives no VIN.
3. Enter them on the device's own page under **Settings > Glovebox**. The first check-in appears within a minute.

Either way, nothing is sent anywhere but your Glovebox. **Admin > CANary** shows every device, when Glovebox last heard from it, and its key.

### How the report is made

The device uploads its raw recording of each drive. Glovebox runs the vehicle profile's health checks over that recording itself, so the report does not depend on what the device concluded at the time: when a profile improves, **Settings > Analyse every drive again** re-reads the history with the new rules. A week's verdict pools the week's drives, so a check that needs two minutes of hard acceleration can be judged from many short bursts. The analysis is a port of the firmware's own and is tested against it on every build (`dotnet run --project tools/CanarySelfTest`).

Everything is kept in `data/canary` inside the data folder, next to the database: one compressed log and one small summary per drive. Raw logs can be removed automatically after a number of months (the summaries, and with them the reports, stay). The built-in **Download backup** includes this folder, raw logs and all, so a server with years of drives makes a large backup. Details, including the device API, are in [docs/canary.md](docs/canary.md).

## Building it yourself

```
dotnet publish -c Release -o out
cd out && ./CarCareTracker
```

or `docker build -t glovebox .`. Tests, the release steps and how the image is published are in [docs/development.md](docs/development.md).

If the package page on GitHub shows the image as private after the first build, open **Package settings** and change its visibility to public so Unraid can pull it without signing in.

## More

- [CANary in Glovebox](docs/canary.md): the switch, the device API, what is kept and how a week of drives becomes a report
- [Help, debug mode and reports](docs/debug.md): checking each step, the one file to send, what debug mode records and what it never does
- [The VIN of every car](docs/vin.md): the label, scanning, filling in a car from its VIN, and what is asked of whom
- [Phone apps](docs/apps.md): the Android and iPhone apps, signing a phone in, linking one with a QR code, CANary over Bluetooth, and the routes the apps use
- [Development](docs/development.md): building, tests, releases and continuous integration
- [Roadmap](ROADMAP.md): what shipped, what is planned (the iPhone and Android apps among it) and what was decided against
- [Changelog](CHANGELOG.md)

## Credits

Glovebox is a fork of [LubeLogger](https://github.com/hargata/lubelog) by Hargata Softworks. LubeLogger's [documentation](https://docs.lubelogger.com) covers everything that works the same way, which is most of it: record types, the planner, inspections, supplies, the API, OpenID, PostgreSQL and backups.

Built with [Bootstrap](https://github.com/twbs/bootstrap), [Bootstrap Icons](https://github.com/twbs/icons), [LiteDB](https://github.com/mbdavid/litedb), [Npgsql](https://github.com/npgsql/npgsql), [Bootstrap-DatePicker](https://github.com/uxsolutions/bootstrap-datepicker), [SweetAlert2](https://github.com/sweetalert2/sweetalert2), [CsvHelper](https://github.com/JoshClose/CsvHelper), [Chart.js](https://github.com/chartjs/Chart.js), [marked](https://github.com/markedjs/marked), [DOMPurify](https://github.com/cure53/DOMPurify), [PDF.js](https://github.com/mozilla/pdf.js), [MailKit](https://github.com/jstedfast/MailKit), [Masonry](https://github.com/desandro/masonry), [QRCode-Generator](https://github.com/kazuhikoarase/qrcode-generator) and the [Barlow](https://github.com/jpt/barlow) typeface.

## License

MIT, the same as LubeLogger. See [LICENSE](LICENSE).
