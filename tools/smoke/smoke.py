#!/usr/bin/env python3
"""Smoke test for a built Glovebox: starts the published app on an empty data folder and checks the
things a release must never break.

    dotnet publish -c Release -o out
    python3 tools/smoke/smoke.py out

What it checks:
  - the app starts and reports the version from the VERSION file
  - CANary is off on a new server: no tab, no scripts, /api/canary answers 404, nothing on disk
  - the switch turns it on; a device can check in, the odometer is recorded, and a recorded drive
    (the self-test fixture) uploads in pieces and is analysed into a report that says what to check
    first, and whose readings are explained on request
  - switching it off hides everything again and keeps the files
  - a backup carries CANary's files and a restore brings them back
  - a server that already holds CANary data starts with the switch on (the upgrade path)
  - the phone apps' API: sign-in, sync, and /api/app's typed records, vehicles, summary and uploads,
    for every record kind, including on a server whose language writes decimals with a comma
  - what a phone brings for CANary: a check-in taken hours ago, a drive in pieces, another car's drive
  - debug mode: off by default and without a trace, who may switch it on, what it records and what it
    leaves out, reports from phones, the one file to download
  - service goals: starters, nesting, logging a goal, inspections, changing and deleting goals, the
    service type list and suggestions, and both in the backup
  - there is one Unraid template, and the icon's two copies are identical

Needs Python 3.9+ and nothing else. Exit code 0 means every check passed.
"""
import gzip
import json
import os
import shutil
import signal
import socket
import subprocess
import sys
import tempfile
import time
import urllib.error
import urllib.parse
import urllib.request
import zipfile
import zlib
from pathlib import Path

REPO = Path(__file__).resolve().parents[2]
FIXTURES = REPO / "tools" / "CanarySelfTest" / "fixtures"
failures = []


def check(name, ok, detail=""):
    print(("  ok    " if ok else "  FAIL  ") + name + (f"  ({detail})" if detail and not ok else ""))
    if not ok:
        failures.append(name)


def free_port():
    with socket.socket() as s:
        s.bind(("127.0.0.1", 0))
        return s.getsockname()[1]


class Server:
    def __init__(self, app_dir, env=None):
        self.extra_env = env or {}
        self.app_dir = Path(app_dir)
        self.port = free_port()
        self.base = f"http://127.0.0.1:{self.port}"
        self.proc = None

    def start(self):
        env = dict(os.environ, ASPNETCORE_URLS=self.base, DOTNET_NOLOGO="1", **self.extra_env)
        exe = self.app_dir / "CarCareTracker"
        cmd = [str(exe)] if exe.exists() and os.access(exe, os.X_OK) and env.get("DOTNET_ROOT") else ["dotnet", str(self.app_dir / "CarCareTracker.dll")]
        self.log = open(self.app_dir / "smoke.log", "ab")
        self.proc = subprocess.Popen(cmd, cwd=self.app_dir, env=env, stdout=self.log, stderr=subprocess.STDOUT)
        for _ in range(120):
            try:
                if self.get("/health")[0] == 200:
                    return
            except OSError:
                pass
            if self.proc.poll() is not None:
                break
            time.sleep(0.5)
        raise SystemExit("Glovebox did not start; see " + str(self.app_dir / "smoke.log"))

    def stop(self):
        if self.proc and self.proc.poll() is None:
            self.proc.send_signal(signal.SIGTERM)
            try:
                self.proc.wait(20)
            except subprocess.TimeoutExpired:
                self.proc.kill()
        self.proc = None

    def request(self, method, path, body=None, headers=None, form=None):
        if form is not None:
            body = urllib.parse.urlencode(form).encode()
            headers = dict(headers or {}, **{"Content-Type": "application/x-www-form-urlencoded"})
        req = urllib.request.Request(self.base + path, data=body, method=method, headers=headers or {})
        try:
            with urllib.request.urlopen(req, timeout=60) as r:
                return r.status, r.read()
        except urllib.error.HTTPError as e:
            return e.code, e.read()

    def get(self, path):
        return self.request("GET", path)

    def json(self, method, path, **kw):
        status, body = self.request(method, path, **kw)
        try:
            return status, json.loads(body or b"null")
        except ValueError:
            return status, None


def fnv1a32(data):
    h = 0x811C9DC5
    for b in data:
        h = ((h ^ b) * 0x01000193) & 0xFFFFFFFF
    return f"{h:08x}"


def main():
    if len(sys.argv) != 2:
        raise SystemExit(__doc__)
    published = Path(sys.argv[1]).resolve()
    if not (published / "CarCareTracker.dll").exists():
        raise SystemExit(f"{published} is not a published Glovebox (no CarCareTracker.dll)")
    version = (REPO / "VERSION").read_text().strip()

    work = Path(tempfile.mkdtemp(prefix="glovebox-smoke-"))
    app = work / "app"
    shutil.copytree(published, app, ignore=shutil.ignore_patterns("data", "smoke.log"))
    data = app / "data"
    srv = Server(app)
    try:
        print("New server")
        srv.start()
        status, hello = srv.json("GET", "/api/canary/hello")
        check("CANary is off by default: /api/canary/hello answers 404", status == 404 and hello and hello.get("ok") is False, f"{status} {hello}")
        check("nothing is written under data/canary while it is off", not (data / "canary").exists())
        status, added = srv.json("POST", "/api/vehicles/add", body=json.dumps({
            "year": "2018", "make": "Volkswagen", "model": "Tiguan", "identifier": "LicensePlate",
            "licensePlate": "SMOKE-1", "fuelType": "Gasoline"}).encode(), headers={"Content-Type": "application/json"})
        vehicle = (added or {}).get("additionalData", {}).get("vehicleId")
        check("a vehicle can be added through the API", status == 200 and vehicle, f"{status} {added}")
        page = srv.get(f"/Vehicle/Index?vehicleId={vehicle}")[1].decode("utf-8", "replace")
        check("the vehicle page has no trace of CANary while it is off", "canary" not in page.lower())
        check("its pages answer 404 while it is off", srv.get(f"/Canary/Report?vehicleId={vehicle}")[0] == 404)
        admin = srv.get("/Admin")[1].decode("utf-8", "replace")
        check("the admin page shows the CANary switch, unchecked", 'id="adminCanary"' in admin and 'id="adminCanary" onchange="adminSetCanary(this)" checked' not in admin)
        check("the admin page asks to turn sign-in on before people can be added", "Turn on sign-in to add people" in admin)
        settings = srv.get("/Home/Settings")[1].decode("utf-8", "replace")
        check("Settings > Server points to the admin page", 'href="/Admin#people"' in settings and 'href="/Admin#canary"' in settings)

        print("Switched on")
        status, reply = srv.json("POST", "/Canary/SetEnabled", form={"enabled": "true"})
        check("the switch turns CANary on", status == 200 and reply and reply.get("success"), f"{status} {reply}")
        status, hello = srv.json("GET", "/api/canary/hello")
        check("/api/canary/hello now names a CANary server with this version", status == 200 and hello and hello.get("canary_api") == 1 and hello.get("version") == version, f"{status} {hello} want {version}")
        check("the switch is saved in data/canary/server.json", json.loads((data / "canary" / "server.json").read_text()).get("enabled") is True)
        page = srv.get(f"/Vehicle/Index?vehicleId={vehicle}")[1].decode("utf-8", "replace")
        check("the vehicle page shows the CANary tab", 'id="canary-tab"' in page and "canary.js" in page)

        profile = (FIXTURES / "profile.json").read_bytes()
        raw = gzip.decompress((FIXTURES / "trip.cnl.gz").read_bytes())
        phash = fnv1a32(profile)
        now = int(time.time())
        checkin = {"device": "canary-smoke", "name": "", "fw": "0.0.0", "board": "smoke-test", "vin": "3VV2B7AX5JM012345",
                   "profile": {"id": "smoke", "name": "Smoke test", "hash": phash},
                   "odometer_km": 165766.4, "odometer_time": now, "battery_v": 12.6, "state": "off", "time": now,
                   "tz_offset_min": -300, "pending_trips": 1}
        status, reply = srv.json("POST", f"/api/canary/checkin?vehicleId={vehicle}", body=json.dumps(checkin).encode(), headers={"Content-Type": "application/json"})
        check("a device can check in", status == 200 and reply and reply.get("ok") and reply.get("have_profile") is False, f"{status} {reply}")
        check("the check-in records the odometer", bool(reply and reply.get("odometer", {}).get("recorded")), str(reply))
        status, records = srv.json("GET", f"/api/vehicle/odometerrecords?vehicleId={vehicle}")
        check("the odometer record is tagged canary", status == 200 and any("canary" in (r.get("tags") or "") for r in records or []), str(records)[:200])
        status, reply = srv.json("PUT", f"/api/canary/profile?hash={phash}", body=profile, headers={"Content-Type": "application/json"})
        check("the vehicle profile uploads", status == 200 and reply and reply.get("ok"), f"{status} {reply}")

        trip = "20261216T170406Z-smoke"
        offset, reply = 0, None
        while offset < len(raw):
            piece = raw[offset:offset + 65536]
            crc = f"{zlib.crc32(piece) & 0xFFFFFFFF:08x}"
            status, reply = srv.json("POST", f"/api/canary/trips/{trip}/chunk?vehicleId={vehicle}&offset={offset}&total={len(raw)}&crc={crc}&device=canary-smoke&start={now - 3600}",
                                     body=piece, headers={"Content-Type": "application/octet-stream"})
            if status != 200 or not reply or not reply.get("ok"):
                break
            offset = reply["received"]
        check("a recorded drive uploads in 64 KB pieces", bool(reply and reply.get("complete")), f"{status} {reply}")
        trips = data / "canary" / f"v{vehicle}" / "trips"
        check("the drive is stored compressed with its analysis beside it", (trips / f"{trip}.cnl.gz").exists() and (trips / f"{trip}.json").exists())
        summary = json.loads((trips / f"{trip}.json").read_text()) if (trips / f"{trip}.json").exists() else {}
        checks = summary.get("checks") or summary.get("Checks") or []
        check("the analysis reached verdicts for the drive", len(checks) > 5, f"{len(checks)} checks")
        status, body = srv.get(f"/Canary/Report?vehicleId={vehicle}")
        check("the weekly report page renders", status == 200 and b"cn-" in body, str(status))
        status, body = srv.get(f"/Canary/Explain?vehicleId={vehicle}&tripId={trip}&signal=coolant_temp")
        text = body.decode("utf-8", "replace")
        check("\"What does this mean?\" explains a reading against the drive", status == 200 and "coolant" in text.lower() and "On this drive" in text, f"{status} {text[:120]}")
        status, body = srv.get(f"/Canary/Explain?vehicleId={vehicle}&tripId={trip}&signal=no_such_reading")
        check("an unknown reading gets the guide's general answer", status == 200 and "cn-explain" in body.decode("utf-8", "replace"))
        report = srv.get(f"/Canary/Report?vehicleId={vehicle}")[1].decode("utf-8", "replace")
        check("findings in the report say what to check first", "What to check first" in report)
        print("What the car says about itself")
        tests = [{"mid": 33, "tid": 128, "name": "Catalytic converter, bank 1", "value": 0.71, "min": 0, "max": 0.75, "unit": "", "passed": True},
                 {"mid": 1, "tid": 1, "name": "Oxygen sensor, bank 1 sensor 1", "value": 0.45, "min": 0.4, "max": 0.5, "unit": "V", "passed": True}]
        frame = {"coolant_temp": 88.0, "rpm": 2150.0, "speed": 72.0}
        lines = []
        # recent, so the app is offered its fill-up, and after the first drive (a fixture just made is dated minutes ago)
        fixture_start = next((int(l.split()[1]) for l in raw.decode().splitlines() if l.startswith("#start ")), 0)
        start2 = max(now - 1800, fixture_start + 60)
        for line in raw.decode().splitlines():
            if line.startswith("!") and line.split(" ", 2)[1:2] == ["selftests"]:
                continue  # the recorded drive's own results; this drive carries the ones below
            if line.startswith("#start "):
                line = f"#start {start2}"
            if line.startswith("!0 dtc "):
                line = "!0 dtc " + json.dumps({"codes": [{"code": "P0301", "kind": "stored", "module": "Engine (OBD-II)", "frame": frame}]})
                lines.append("!0 selftests " + json.dumps({"tests": tests}))
                lines.append("!0 fillup " + json.dumps({"from": 18, "to": 92, "odo_km": 165700.4}))
                lines.append("!0 mark " + json.dumps({"n": 1, "note": "rattle over bumps", "odo_km": 165701.0}))
            lines.append(line)
        raw2 = ("\n".join(lines) + "\n").encode()
        trip2 = "20261216T190406Z-smoke"
        status, reply = srv.json("POST", f"/api/canary/trips/{trip2}/chunk?vehicleId={vehicle}&offset=0&total={len(raw2)}&crc={zlib.crc32(raw2) & 0xFFFFFFFF:08x}&device=canary-smoke&start={start2}",
                                 body=raw2, headers={"Content-Type": "application/octet-stream"})
        check("a drive with self-test results and a freeze frame uploads", bool(reply and reply.get("complete")), f"{status} {reply}")
        status, reply = srv.json("POST", "/Canary/SaveSettings", form={"vehicleId": str(vehicle), "recordOdometer": "true", "odometerUnit": "mi", "odometerOffset": "0",
                                                                       "weekStartsSunday": "false", "rawRetentionMonths": "0", "notify": "false", "weeklyDigest": "false", "serviceReminders": "true"})
        check("service reminders can be switched on", status == 200 and reply and reply.get("success"), f"{status} {reply}")
        checkin2 = dict(checkin, link_code="482913", odometer_km=165790.0, odometer_time=now + 60, time=now + 60, selftests=tests, selftests_time=now,
                        battery={"rest_v": 12.18, "crank_v": 9.4, "off_h": 9.5}, service=[{"item": "oil", "name": "Oil service", "km": 3200}])
        status, reply = srv.json("POST", f"/api/canary/checkin?vehicleId={vehicle}", body=json.dumps(checkin2).encode(), headers={"Content-Type": "application/json"})
        check("a check-in with self-tests, battery and service counters is accepted", status == 200 and reply and reply.get("ok"), f"{status} {reply}")
        device_file = json.loads((data / "canary" / f"v{vehicle}" / "device.json").read_text()) if (data / "canary" / f"v{vehicle}" / "device.json").exists() else {}
        lower = {k.lower(): v for k, v in device_file.items()}
        check("the device record keeps them", lower.get("batterycrankv") == 9.4 and len(lower.get("selftests") or []) == 2 and len(lower.get("service") or []) == 1, str(device_file)[:200])
        status, reminders = srv.json("GET", f"/api/vehicle/reminders?vehicleId={vehicle}")
        oil = [r for r in reminders or [] if "Oil service" in (r.get("description") or "")]
        due = int(float(oil[0].get("dueOdometer") or oil[0].get("mileage") or 0)) if oil else 0
        check("a reminder follows the car's oil service count, tagged canary", len(oil) == 1 and "canary" in (oil[0].get("tags") or "") and abs(due - (103016 + 1988)) <= 3, str(oil)[:300])
        srv.json("POST", f"/api/canary/checkin?vehicleId={vehicle}", body=json.dumps(dict(checkin2, time=now + 120)).encode(), headers={"Content-Type": "application/json"})
        status, reminders = srv.json("GET", f"/api/vehicle/reminders?vehicleId={vehicle}")
        check("checking in again does not make a second one", len([r for r in reminders or [] if "Oil service" in (r.get("description") or "")]) == 1)
        report = srv.get(f"/Canary/Report?vehicleId={vehicle}")[1].decode("utf-8", "replace")
        check("the report shows the car's own tests, the close one marked", "The car&#x27;s own tests" in report and "close to the limit" in report, "")
        check("the report shows the conditions saved with a code", "Conditions when it was stored" in report and "P0301" in report)
        check("the report shows the car's service count", "Service, as the car counts it" in report and "Oil service" in report)
        check("the report shows the battery checks' guide", srv.get(f"/Canary/Explain?vehicleId={vehicle}&tripId={trip}&signal=battery_crank")[0] == 200)
        status, reply = srv.json("GET", f"/api/canary/trips/{trip}/status?vehicleId={vehicle}")
        check("uploading the same drive again is recognised as complete", status == 200 and reply and reply.get("complete") is True, f"{status} {reply}")

        print("Another car")
        visit = dict(checkin, vin="WBA4B3C50GG000001", odometer_km=42000.0, odometer_time=now + 300, time=now + 300)
        status, reply = srv.json("POST", f"/api/canary/checkin?vehicleId={vehicle}", body=json.dumps(visit).encode(), headers={"Content-Type": "application/json"})
        check("a check-in from another car records no odometer", status == 200 and reply and not reply.get("odometer", {}).get("recorded"), f"{status} {reply}")
        check("it is said to be a car that isn't in the garage, by its VIN", reply and reply.get("how") == "new" and (reply.get("new_car") or {}).get("vin") == "WBA4B3C50GG000001" and "vehicle_id" not in reply, f"{reply}")
        other = ("\n".join("#vin WBA4B3C50GG000001" if l.startswith("#vin ") else l for l in raw.decode().splitlines()) + "\n").encode()
        trip3 = "20261216T210406Z-other"
        status, reply = srv.json("POST", f"/api/canary/trips/{trip3}/chunk?vehicleId={vehicle}&offset=0&total={len(other)}&crc={zlib.crc32(other) & 0xFFFFFFFF:08x}&device=canary-smoke&start={now - 600}",
                                 body=other, headers={"Content-Type": "application/octet-stream"})
        status2, page = srv.get(f"/Canary/Trip?vehicleId={vehicle}&tripId={trip3}")
        check("a drive of another car never lands on this one, whatever car the sender names", bool(reply and reply.get("complete")) and status2 == 404 and reply.get("how") == "new"
              and (data / "canary" / "new" / "1" / "trips" / f"{trip3}.cnl.gz").exists(), f"{status} {reply} page {status2}")
        srv.json("POST", f"/api/canary/checkin?vehicleId={vehicle}", body=json.dumps(dict(checkin2, time=now + 400)).encode(), headers={"Content-Type": "application/json"})

        print("Packed drives and the dash's oil service")
        status, reply = srv.json("POST", f"/api/canary/checkin?vehicleId={vehicle}", body=json.dumps(dict(checkin2, time=now + 180)).encode(), headers={"Content-Type": "application/json"})
        check("the check-in reply says drives may come packed", status == 200 and reply and reply.get("packed_uploads") == 1, f"{status} {reply}")
        # a later drive on which the cluster's oil wear counter reads 0: the oil service was reset on the dash
        wear = next((l.split()[1] for l in raw.decode().splitlines() if l.startswith("#sig ") and l.split()[2] == "dash_oil_thermal_wear"), None)
        lines3 = []
        for line in raw.decode().splitlines():
            if line.startswith("!") and line.split(" ", 2)[1:2] == ["selftests"]:
                continue
            if line.startswith("#start "):
                line = f"#start {start2 + 3600}"
            f = line.split(" ")
            if wear and len(f) == 3 and line[:1].isdigit() and f[1] == wear:
                line = f"{f[0]} {f[1]} 0"
            lines3.append(line)
        raw3 = ("\n".join(lines3) + "\n").encode()

        def pack(data):
            """What CANary 0.6 sends: each data line's time as the step from the one before, in gzip members."""
            out, prev = [], 0
            for line in data.decode().split("\n"):
                f = line.split(" ")
                if len(f) == 3 and line[:1].isdigit():
                    out.append(f"{int(f[0]) - prev} {f[1]} {f[2]}")
                    prev = int(f[0])
                else:
                    out.append(line)
            text = "\n".join(out).encode()
            return b"".join(gzip.compress(text[i:i + 131072], mtime=0) for i in range(0, len(text), 131072))

        packed = pack(raw3)
        check("packing makes a drive much smaller", len(packed) * 3 < len(raw3), f"{len(packed)} of {len(raw3)}")
        trip_packed = "20261216T210406Z-smoke"
        q = f"vehicleId={vehicle}&enc=cnz&rawsize={len(raw3)}&rawcrc={zlib.crc32(raw3) & 0xFFFFFFFF:08x}"
        status, reply = srv.json("GET", f"/api/canary/trips/{trip_packed}/status?{q}")
        check("a packed upload starts from nothing", status == 200 and reply.get("received") == 0 and reply.get("complete") is False, f"{status} {reply}")
        half = len(packed) // 2
        for off, piece in ((0, packed[:half]), (half, packed[half:])):
            status, reply = srv.json("POST", f"/api/canary/trips/{trip_packed}/chunk?{q}&offset={off}&total={len(packed)}&crc={zlib.crc32(piece) & 0xFFFFFFFF:08x}&device=canary-smoke&start={start2 + 3600}",
                                     body=piece, headers={"Content-Type": "application/octet-stream"})
        check("a packed drive arrives whole, unpacked to the recording", status == 200 and reply and reply.get("complete") is True, f"{status} {reply}")
        stored = gzip.decompress((data / "canary" / f"v{vehicle}" / "trips" / f"{trip_packed}.cnl.gz").read_bytes()) if (data / "canary" / f"v{vehicle}" / "trips" / f"{trip_packed}.cnl.gz").exists() else b""
        check("the server keeps the recording itself", stored == raw3, f"{len(stored)} bytes")
        bad = "20261216T220406Z-smoke"
        qb = f"vehicleId={vehicle}&enc=cnz&rawsize={len(raw3)}&rawcrc={(zlib.crc32(raw3) ^ 1) & 0xFFFFFFFF:08x}"
        status, reply = srv.json("POST", f"/api/canary/trips/{bad}/chunk?{qb}&offset=0&total={len(packed)}&crc={zlib.crc32(packed) & 0xFFFFFFFF:08x}&device=canary-smoke&start={start2 + 7200}",
                                 body=packed, headers={"Content-Type": "application/octet-stream"})
        check("a packed drive that does not unpack to the recording is refused with 422", status == 422 and reply and reply.get("received") == 0, f"{status} {reply}")
        status, body = srv.get(f"/Canary/Trip?vehicleId={vehicle}&tripId={trip_packed}")
        check("the drive page says the oil service was reset on the dash", status == 200 and "Oil service reset on the dash before this drive" in body.decode("utf-8", "replace"), f"{status}")

        print("Phone app API")
        status, reply = srv.json("POST", "/api/app/signin", body=json.dumps({"device": "Smoke phone"}).encode(), headers={"Content-Type": "application/json"})
        token = (reply or {}).get("token") or ""
        check("a phone can sign in and gets a token of its own", status == 200 and reply.get("ok") and len(token) >= 20 and reply["server"]["canary"] is True, f"{status} {reply}")
        app = {"x-api-key": token}

        print("What a phone brings for CANary (0.12)")
        device_path = data / "canary" / f"v{vehicle}" / "device.json"
        aj = dict(app, **{"Content-Type": "application/json"})
        fresh = int(time.time())
        status, reply = srv.json("POST", f"/api/canary/checkin?vehicleId={vehicle}&via=phone&at={fresh}&phone=whatever", body=json.dumps(dict(checkin2, time=fresh)).encode(), headers=aj)
        known = json.loads(device_path.read_text())
        check("a phone's own token is enough to deliver a check-in, and it is noted which phone", status == 200 and reply.get("ok") and "have_profile" in reply
              and known.get("seenThrough") == "Smoke phone", f"{status} {reply} {known.get('seenThrough')}")
        status, reply = srv.json("POST", f"/api/canary/checkin?vehicleId={vehicle}&via=phone&at={fresh - 7200}", body=json.dumps(dict(checkin2, fw="0.0.1", time=fresh - 7200)).encode(), headers=aj)
        known = json.loads(device_path.read_text())
        check("one it took two hours ago and brings now doesn't undo what is newer", status == 200 and reply.get("ok") and known.get("fw") != "0.0.1" and known.get("seenAt", 0) >= fresh - 5, f"{status} {known.get('fw')} {known.get('seenAt')}")
        carried = "20261216T230406Z-smoke"
        # a phone reading the car through an OBD dongle: its odometer counts, but it doesn't take the car's own device's place
        before = json.loads(device_path.read_text())
        dongle = {"device": "phone-smoke001", "name": "Veepeak", "fw": "0.9.0-app", "board": "Glovebox app (OBD dongle)", "vin": checkin2.get("vin"), "profile": checkin2.get("profile"),
                  "odometer_km": round((checkin2.get("odometer_km") or 165800) + 40), "odometer_time": now, "time": now + 500, "tz_offset_min": -300, "worst": "ok", "dongle": {"id": "ELM327 v1.5", "ms": 71}, "phone": "Pixel 5e6f"}
        status, reply = srv.json("POST", f"/api/canary/checkin?vehicleId={vehicle}", body=json.dumps(dongle).encode(), headers=aj)
        after = json.loads(device_path.read_text())
        check("a phone with a dongle checks in without becoming the car's device", status == 200 and reply.get("ok") and after["device"] == before["device"] and after["linkCode"] == before["linkCode"], f"{status} {reply} {after.get('Device')}")
        srv.json("POST", "/api/vehicles/add", body=json.dumps({"year": "2012", "make": "Test", "model": "Dongle", "licensePlate": "OBD 1", "fuelType": "Gasoline"}).encode(), headers={"Content-Type": "application/json"})
        cars = srv.json("GET", "/api/vehicles")[1]
        other_car = max(c["id"] for c in cars)
        status, reply = srv.json("POST", f"/api/canary/checkin?vehicleId={other_car}", body=json.dumps(dict(dongle, vin="", profile={"id": "generic-obd2", "name": "Generic OBD-II", "hash": "00000000"})).encode(), headers=aj)
        kept = json.loads((data / "canary" / f"v{other_car}" / "device.json").read_text())
        keys_file = data / "canary" / f"v{other_car}" / "keys.json"
        check("in a car without one it is the device, with its dongle, and the phone's token is not taken for a device key",
              status == 200 and kept["device"] == "phone-smoke001" and kept["dongleId"] == "ELM327 v1.5" and kept["dongleMs"] == 71 and not keys_file.exists(), f"{status} {reply} {kept.get('DongleId')} {keys_file.exists()}")
        page = srv.get("/Admin")[1]
        check("the admin page says what it is", "OBD dongle, read by a phone" in (page.decode() if isinstance(page, bytes) else page) and "71 ms a request" in (page.decode() if isinstance(page, bytes) else page))

        qc = f"vehicleId={vehicle}&enc=cnz&rawsize={len(raw3)}&rawcrc={zlib.crc32(raw3) & 0xFFFFFFFF:08x}&device=canary-smoke&start={start2 + 9000}"

        def bring(off, piece, total=len(packed)):
            return srv.json("POST", f"/api/canary/trips/{carried}/chunk?{qc}&offset={off}&total={total}&crc={zlib.crc32(piece) & 0xFFFFFFFF:08x}", body=piece, headers=dict(app, **{"Content-Type": "application/octet-stream"}))

        bring(0, packed[:half])
        status, reply = srv.json("GET", f"/api/canary/trips/{carried}/status?vehicleId={vehicle}&enc=cnz", headers=app)
        status2, again = bring(0, packed[:half])
        check("a drive the phone brings goes on from where the server says it stopped, however often a piece comes", status == 200 and reply.get("received") == half
              and again.get("received") == half and again.get("complete") is not True, f"{status} {reply} / {status2} {again}")
        status, reply = bring(half, packed[half:])
        check("and is complete with the last piece", status == 200 and reply.get("complete") is True and reply.get("kept", True) is True, f"{status} {reply}")
        carried = "20261216T233406Z-smoke"
        qc = f"vehicleId={vehicle}&device=canary-smoke&start={now - 500}"
        status, reply = bring(0, other, len(other))
        check("a drive of another car is taken, and kept apart from this one", status == 200 and reply.get("complete") is True and reply.get("kept", True) is True and reply.get("how") == "new", f"{status} {reply}")
        status, view = srv.json("GET", f"/api/app/canary/status?vehicleId={vehicle}", headers=app)
        dev = (view or {}).get("device") or {}
        check("the phone can ask which drives are here, so it doesn't collect them again", status == 200 and {trip, trip_packed} <= set(dev.get("driveIds") or []) and carried not in dev["driveIds"]
              and dev.get("lastDriveArrived", 0) >= fresh - 5 and dev.get("seenThrough") == "Smoke phone", f"{status} {str(dev)[:300]}")
        status, view = srv.json("GET", "/api/app/debug", headers=app)
        check("debug mode is off unless someone switches it on, and leaves nothing behind", status == 200 and view.get("on") is False and not (data / "glovebox" / "debug").exists()
              and "debug.js" not in srv.get("/Home/Index")[1].decode("utf-8", "replace"), f"{status} {view}")

        status, sync = srv.json("GET", "/api/app/sync", headers=app)
        v1 = next((v for v in (sync or {}).get("vehicles", []) if v["id"] == vehicle), None)
        check("the sync lists the garage with what's due, notes and documents", status == 200 and v1 is not None and isinstance(v1["due"], list) and v1["canary"] is True
              and any("Oil service" in d["description"] for d in v1["due"]), str(sync)[:300])
        status, again = srv.json("GET", f"/api/app/sync?version={sync.get('version')}", headers=app)
        fills = (v1 or {}).get("fillUps") or []
        check("the sync offers the fill-up CANary noticed", any(f.get("from") == 18 and f.get("to") == 92 and f.get("odometer") == round(165700.4 / 1.609344) for f in fills), str(fills)[:300])
        resets = (v1 or {}).get("serviceResets") or []
        check("the sync offers the oil service reset CANary noticed", any(r.get("item") == "oil" and r.get("description") == "Oil change" and r.get("tripId") == trip_packed for r in resets), str(resets)[:300])
        status, page = srv.get(f"/Canary/Trip?vehicleId={vehicle}&tripId={trip2}")
        page = page.decode() if isinstance(page, bytes) else page
        check("the drive page shows the marked moment and the fill-up", status == 200 and "rattle over bumps" in page and "Filled up before this drive" in page, str(status))
        status, reply = srv.json("POST", "/Canary/CheckRecalls", form={"vehicleId": str(vehicle)})
        check("a recall check answers (found, or says NHTSA couldn't be reached)", status == 200 and reply is not None and ("count" in reply), f"{status} {reply}")
        report = srv.get(f"/Canary/Report?vehicleId={vehicle}")[1].decode("utf-8", "replace")
        check("the report has a safety recalls section", "Safety recalls" in report and "canaryCheckRecalls" in report)
        status, reply = srv.json("POST", "/Canary/SetPurpose", form={"vehicleId": str(vehicle), "tripId": trip2, "purpose": "business"})
        check("a drive's purpose can be set for the mileage log", status == 200 and reply and reply.get("ok"), f"{status} {reply}")
        status, csv = srv.get(f"/Canary/MileageLog?vehicleId={vehicle}&from=2000-01-01&format=csv")
        csv = csv.decode() if isinstance(csv, bytes) else csv
        check("the mileage log downloads as CSV with the drive and its purpose", status == 200 and csv.startswith("Date,Start,Minutes") and ",business" in csv, csv[:200])
        status, page = srv.get(f"/Canary/MileageLog?vehicleId={vehicle}&from=2000-01-01")
        check("the mileage log page shows", status == 200 and b"mileage log" in page)
        status, page = srv.get(f"/Canary/Handoff?vehicleId={vehicle}")
        page = page.decode() if isinstance(page, bytes) else page
        check("the page for the mechanic has the code, its stored conditions and the marked moment",
              status == 200 and "P0301" in page and "When it was stored" in page and "rattle over bumps" in page and "3VV2B7AX5JM012345" in page, str(status))
        status, series = srv.json("GET", f"/Canary/Series?vehicleId={vehicle}&tripId={trip2}&signals=rpm")
        check("the drive's charts get the marked moment", bool(series) and any(m.get("note") == "rattle over bumps" for m in series.get("marks", [])), str(series)[:200])
        check("the sync hands the owner's phone the device's pairing code", (v1 or {}).get("canaryDevice", {}).get("linkCode") == "482913", str((v1 or {}).get("canaryDevice")))
        check("an unchanged sync says so instead of sending everything again", status == 200 and again.get("unchanged") is True, str(again)[:200])

        print("VINs, and which car a CANary is in (0.14)")
        status, cars = srv.json("GET", "/api/vehicles")
        mine = next(c for c in cars if c["id"] == vehicle)
        check("the VIN CANary read is saved to the vehicle", mine.get("vin") == "3VV2B7AX5JM012345", str(mine)[:300])
        page = srv.get(f"/Vehicle/GetVehicleOverview?vehicleId={vehicle}")[1].decode("utf-8", "replace")
        check("the vehicle page has the VIN's label, with its barcode and a copy button", "View VIN" in page and "gb-vin-bars" in page and ">3VV2B7AX5JM012345<" in page and "gbCopyVin" in page, page[:200])
        status, found = srv.json("GET", "/api/app/vin/wba4b3c5-0gg0-00001", headers=app)
        check("a VIN says what it can by itself, and more when the lookup answers", status == 200 and found.get("vin") == "WBA4B3C50GG000001" and found.get("make") == "BMW" and found.get("year") == 2016 and found.get("whole") is True, f"{status} {found}")
        status, sync = srv.json("GET", "/api/app/sync", headers=app)
        waiting = (sync or {}).get("newCars") or []
        check("the phone is offered the car that isn't in the garage, with its drives", len(waiting) == 1 and waiting[0]["vin"] == "WBA4B3C50GG000001" and waiting[0]["make"] == "BMW" and waiting[0]["drives"] == 2, str(waiting)[:400])
        whose = {p["phone"]: p["driver"] for p in sync.get("canaryPhones") or []}
        check("the sync says whose phones have been along, one that reads through a dongle too", len(whose) >= 2 and all(whose.values()) and "Pixel 5e6f" in whose, str(sync.get("canaryPhones"))[:300])
        check("the sync says the server decides by VIN, and where each CANary is", (sync.get("server") or {}).get("canaryByVin") is True and any(c["device"] == "canary-smoke" and c["vehicleId"] == vehicle and len(c["stays"]) >= 3 for c in sync.get("canaries") or []), str(sync.get("canaries"))[:400])
        garage = srv.get("/Home/Garage")[1].decode("utf-8", "replace")
        check("so is the web's garage", "CANary is in a car that isn" in garage and "WBA4B3C50GG000001" in garage)
        status, reply = srv.json("POST", "/api/app/vehicles", body=json.dumps({"year": 2016, "make": "BMW", "model": "435i", "newCar": waiting[0]["id"], "fuelType": "Gasoline"}).encode(), headers=dict(app, **{"Content-Type": "application/json"}))
        bmw = (reply or {}).get("id") or 0
        check("adding it takes one tap: no plate needed, and its drives join it", status == 201 and bmw > 0 and reply.get("drives") == 2, f"{status} {reply}")
        cars = srv.json("GET", "/api/vehicles")[1]
        bmw_car = next((c for c in cars if c["id"] == bmw), {})
        check("it has the VIN, and the odometer CANary read there", bmw_car.get("vin") == "WBA4B3C50GG000001" and not bmw_car.get("licensePlate") and srv.get(f"/api/vehicle/odometerrecords/latest?vehicleId={bmw}")[1].decode().strip('"') == str(int(42000 * 0.621371)), f"{str(bmw_car)[:200]} {srv.get(f'/api/vehicle/odometerrecords/latest?vehicleId={bmw}')[1]}")
        check("nothing is left waiting", (srv.json("GET", "/api/app/sync", headers=app)[1] or {}).get("newCars") == [] and not (data / "canary" / "new" / "1").exists())
        moved = dict(checkin2, vin="WBA4B3C50GG000001", odometer_km=42100.0, odometer_time=now + 900, time=now + 900, name="Mover")
        status, reply = srv.json("POST", f"/api/canary/checkin?vehicleId={vehicle}", body=json.dumps(moved).encode(), headers={"Content-Type": "application/json"})
        check("moved to a car in the garage: it goes by the VIN and says so", status == 200 and reply.get("vehicle_id") == bmw and reply.get("how") == "vin" and (reply.get("moved_from") or {}).get("vehicle_id") == vehicle, f"{status} {reply}")
        view = srv.json("GET", f"/api/app/canary/status?vehicleId={vehicle}", headers=app)[1]
        check("the car it left knows where it went", (view.get("device") or {}).get("leftTo") == "2016 BMW 435i", str(view.get("device"))[:200])
        report = srv.get(f"/Canary/Report?vehicleId={vehicle}")[1].decode("utf-8", "replace")
        check("and its report says so", "is in the 2016 BMW 435i now" in report)
        status, reply = srv.json("POST", "/api/canary/checkin", body=json.dumps(dict(moved, vin="", unsure=True, odometer_km=0)).encode(), headers={"Content-Type": "application/json"})
        check("unplugged, and no VIN yet: still counted there, but not sure", status == 200 and reply.get("how") == "unsure" and reply.get("vehicle_id") == bmw, f"{status} {reply}")
        srv.json("POST", "/api/canary/checkin", body=json.dumps(dict(checkin2, time=now + 1000)).encode(), headers={"Content-Type": "application/json"})
        check("and back, with no car named at all", srv.json("GET", f"/api/app/canary/status?vehicleId={vehicle}", headers=app)[1]["device"].get("leftAt") is None)
        both = "20261216T234406Z-smoke"
        piece = raw[:1000]
        q2 = f"device=canary-smoke&vin=3VV2B7AX5JM012345&offset=0&total={len(raw)}&crc={zlib.crc32(piece) & 0xFFFFFFFF:08x}"
        srv.json("POST", f"/api/canary/trips/{both}/chunk?{q2}&phone=Pixel%201a2b", body=piece, headers=dict(app, **{"Content-Type": "application/octet-stream"}))
        status, reply = srv.json("POST", f"/api/canary/trips/{both}/chunk?{q2}&phone=iPhone%203c4d", body=piece, headers=dict(app, **{"Content-Type": "application/octet-stream"}))
        check("two phones with the same drive: the second is told who sends it and when to ask again", status == 409 and reply.get("code") == "busy" and reply.get("by") == "Pixel 1a2b" and 60 < reply.get("retry_s", 0) <= 90, f"{status} {reply}")
        status, reply = srv.json("GET", f"/api/canary/trips/{both}/status?device=canary-smoke&vin=3VV2B7AX5JM012345&phone=Pixel%201a2b", headers=app)
        check("the first one goes on", status == 200 and reply.get("received") == 1000 and reply.get("vehicle_id") == vehicle, f"{status} {reply}")
        status, reply = srv.json("PUT", f"/api/app/vehicles/{other_car}/vin", body=json.dumps({"vin": "3VV2B7AX5JM012345"}).encode(), headers=dict(app, **{"Content-Type": "application/json"}))
        check("one VIN, one vehicle", status == 409 and "Tiguan" in reply.get("error", ""), f"{status} {reply}")
        status, reply = srv.json("PUT", f"/api/app/vehicles/{other_car}/vin", body=json.dumps({"vin": "1hgcm82633a0o4352"}).encode(), headers=dict(app, **{"Content-Type": "application/json"}))
        check("a letter no VIN has is pointed out", status == 400 and "I, O or Q" in reply.get("error", ""), f"{status} {reply}")
        status, reply = srv.json("PUT", f"/api/app/vehicles/{other_car}/vin", body=json.dumps({"vin": "1hgcm82633a004352"}).encode(), headers=dict(app, **{"Content-Type": "application/json"}))
        check("any vehicle can have one", status == 200 and reply.get("vin") == "1HGCM82633A004352" and reply.get("checkDigit") is True, f"{status} {reply}")
        rental = dict(moved, vin="KM8J3CA46JU000001")
        srv.json("POST", "/api/canary/checkin", body=json.dumps(rental).encode(), headers={"Content-Type": "application/json"})
        waiting = srv.json("GET", "/api/app/canary/cars", headers=app)[1]["newCars"]
        status, reply = srv.json("POST", f"/api/app/canary/cars/{waiting[0]['id']}/dismiss", body=b"{}", headers=dict(app, **{"Content-Type": "application/json"}))
        status2, reply2 = srv.json("POST", "/api/canary/checkin", body=json.dumps(rental).encode(), headers={"Content-Type": "application/json"})
        check("not my car: nothing is kept of it from then on", status == 200 and status2 == 200 and reply2.get("ignored") is True and srv.json("GET", "/api/app/canary/cars", headers=app)[1]["newCars"] == [], f"{status} {reply} {reply2}")
        srv.json("POST", "/api/canary/checkin", body=json.dumps(dict(checkin2, time=now + 1100)).encode(), headers={"Content-Type": "application/json"})
        page = srv.get("/Admin")[1].decode("utf-8", "replace")
        check("the admin page shows where each CANary is and was, and what someone said isn't theirs", "Where it has been" in page and "2016 BMW 435i" in page and "KM8J3CA46JU000001" in page)
        srv.json("GET", f"/api/canary/trips/{carried}/status?device=canary-smoke&vin=WBA4B3C50GG000001", headers=app)
        status, reply = srv.json("PUT", f"/api/app/vehicles/{vehicle}/drives/{trip2}/driver", body=json.dumps({"driver": "Sam"}).encode(), headers=dict(app, **{"Content-Type": "application/json"}))
        csv = srv.get(f"/Canary/MileageLog?vehicleId={vehicle}&from=2000-01-01&format=csv")[1].decode()
        check("the mileage log says who drove", status == 200 and csv.startswith("Date,Start,Minutes") and "Driver" in csv.splitlines()[0] and any(",business,Sam" in l for l in csv.splitlines()), csv[:300])

        status, report = srv.json("GET", f"/api/app/canary?vehicleId={vehicle}", headers=app)
        check("the CANary report comes as data, codes with their stored conditions", status == 200 and report.get("ok") and report["selfTests"] and any(c["code"] == "P0301" and c["frame"] for c in report["codes"]),
              str(report)[:300])
        status, guide = srv.request("GET", "/api/app/guide", headers=app)
        etag = None
        if status == 200:
            req = urllib.request.Request(srv.base + "/api/app/guide", headers=app)
            with urllib.request.urlopen(req, timeout=30) as r:
                etag = r.headers.get("ETag")
        status304, _ = srv.request("GET", "/api/app/guide", headers=dict(app, **{"If-None-Match": etag or "x"}))
        check("the guide downloads, and not again while it is unchanged", status == 200 and json.loads(guide).get("signals") and status304 == 304, f"{status} {status304}")
        status, _ = srv.request("GET", "/api/app/web?to=//evil.example", headers=app)
        check("the web pages open only on this server", status == 400)
        status, page = srv.request("GET", "/api/app/web?to=/", headers=app)
        check("the web pages open inside the app", status == 200 and b"<html" in page.lower()[:2000])
        status, setup = srv.json("POST", f"/api/app/canary/setup?vehicleId={vehicle}", body=b"{}", headers=dict(app, **{"Content-Type": "application/json"}))
        check("a phone gets what a CANary device needs for a car (no key on a server without a login)",
              status == 200 and setup and setup.get("ok") and setup.get("vehicleId") == vehicle and setup.get("apiKey") is None
              and setup.get("odometerUnit") in ("mi", "km") and "Tiguan" in setup.get("vehicleName", ""), f"{status} {setup}")
        status, _ = srv.json("POST", "/api/app/canary/setup?vehicleId=987654", body=b"{}", headers=dict(app, **{"Content-Type": "application/json"}))
        check("setting up CANary for a car that isn't there is refused", status in (403, 404), str(status))
        check("the sync says whether the server asks for a login", (sync or {}).get("server", {}).get("auth") is False, str((sync or {}).get("server")))
        print("Full app API")
        jh = dict(app, **{"Content-Type": "application/json"})

        def api(method, path, body=None):
            return srv.json(method, path, body=None if body is None else json.dumps(body).encode(), headers=jh)

        status, meta = api("GET", "/api/app/meta")
        kinds = {k["name"]: k for k in (meta or {}).get("kinds", [])}
        check("/api/app/meta describes every record kind and its fields", status == 200 and len(kinds) == 12 and kinds["fuel"]["writable"] and not kinds["inspection"]["writable"]
              and any(f["name"] == "fuelConsumed" and f["required"] for f in kinds["fuel"]["fields"]), f"{status} {str(meta)[:200]}")
        records = f"/api/app/vehicles/{vehicle}/records"
        samples = {
            "service": {"date": "2026-12-01", "odometer": 61000, "description": "Oil change", "cost": 89.5, "notes": "5W-30", "tags": ["oil", "diy"]},
            "repair": {"date": "2026-11-02", "odometer": 60500, "description": "Charge pipe", "cost": 210.25},
            "upgrade": {"date": "2026-10-02", "odometer": 60000, "description": "Intake", "cost": 399.99},
            "fuel": {"date": "2026-12-05", "odometer": 61200, "fuelConsumed": 12.345, "cost": 41.07, "isFillToFull": True, "missedFuelUp": False},
            "odometer": {"date": "2026-12-06", "odometer": 61250, "notes": "trip"},
            "tax": {"date": "2026-01-15", "description": "Registration", "cost": 120},
            "note": {"description": "Tire size", "noteText": "225/45R18", "pinned": True},
            "reminder": {"description": "Brake fluid", "metric": "Both", "dueDate": "2027-03-01", "dueOdometer": 65000},
            "plan": {"description": "Walnut blast", "type": "ServiceRecord", "priority": "Normal", "progress": "Backlog", "cost": 450},
            "supply": {"date": "2026-09-01", "description": "Oil filter", "partNumber": "HU6004x", "partSupplier": "FCP", "partQuantity": 2, "cost": 21.5},
            "equipment": {"description": "Winter wheels", "isEquipped": False},
        }
        made, wrong = {}, []
        for kind, body in samples.items():
            status, reply = api("POST", f"{records}/{kind}", body)
            record = (reply or {}).get("record") or {}
            if status != 201 or any(record.get(k) != v for k, v in body.items()):
                wrong.append(f"add {kind}: {status} {reply}")
                continue
            made[kind] = record["id"]
            status, one = api("GET", f"{records}/{kind}/{record['id']}")
            status2, listed = api("GET", f"{records}/{kind}")
            if status != 200 or one["record"] != record or status2 != 200 or not any(r["id"] == record["id"] for r in listed["records"]):
                wrong.append(f"read {kind}: {status} {one} / {status2}")
        check("every kind can be added and reads back as sent: dates as dates, numbers as numbers, tags as a list", not wrong and len(made) == len(samples), "; ".join(wrong)[:600])
        status, reply = api("PUT", f"{records}/service/{made.get('service', 0)}", {"cost": 95.75})
        record = (reply or {}).get("record") or {}
        check("a change sends only what changes and the rest is kept", status == 200 and record.get("cost") == 95.75 and record.get("description") == "Oil change"
              and record.get("tags") == ["oil", "diy"] and record.get("date") == "2026-12-01", f"{status} {reply}")
        status, upstream = srv.json("GET", f"/api/vehicle/servicerecords?vehicleId={vehicle}", headers=app)
        check("upstream's API holds the same record", status == 200 and any(r["description"] == "Oil change" and r["odometer"] == "61000" for r in upstream), str(upstream)[:200])
        status, reply = api("POST", f"{records}/service", {"date": "12/01/2026", "odometer": 1, "description": "x", "cost": 1})
        check("a date that isn't yyyy-mm-dd is refused, not guessed", status == 400 and "date" in reply.get("error", ""), f"{status} {reply}")
        status, reply = api("POST", f"{records}/service", {"date": "2026-12-01", "description": "x", "cost": 1})
        check("a missing field is named", status == 400 and "odometer" in reply.get("error", ""), f"{status} {reply}")
        status, reply = api("POST", f"{records}/plan", dict(samples["plan"], priority="Whenever"))
        check("upstream's own validation comes through", status == 400 and "Priority" in reply.get("error", ""), f"{status} {reply}")
        check("an unknown kind, record or vehicle is 404", api("GET", f"{records}/bogus")[0] == 404 and api("GET", f"{records}/service/99999")[0] == 404
              and api("POST", "/api/app/vehicles/9999/records/service", samples["service"])[0] == 404)
        check("inspections are read-only for now", api("POST", f"{records}/inspection", {"description": "x"})[0] == 405)
        status, reply = api("GET", f"{records}/service?from=2026-12-01&to=2026-12-31&tag=oil&limit=1")
        check("lists filter by date and tag and page", status == 200 and reply["total"] == 1 and len(reply["records"]) == 1, f"{status} {reply}")
        status, reply = api("GET", f"/api/app/vehicles/{vehicle}/summary")
        check("the summary counts and totals a car's records", status == 200 and reply["counts"]["service"] >= 1 and reply["totalCost"] > 700 and reply["vehicle"]["id"] == vehicle, f"{status} {str(reply)[:300]}")
        status, reply = api("GET", "/api/app/vehicles")
        check("the vehicle list is typed", status == 200 and any(v["id"] == vehicle and isinstance(v["odometer"], int) for v in reply["vehicles"]), f"{status} {str(reply)[:200]}")
        boundary = "smokeboundary"
        upload = (f"--{boundary}\r\nContent-Disposition: form-data; name=\"documents\"; filename=\"receipt.pdf\"\r\nContent-Type: application/pdf\r\n\r\npaid\r\n--{boundary}--\r\n").encode()
        status, reply = srv.json("POST", "/api/app/files", body=upload, headers=dict(app, **{"Content-Type": f"multipart/form-data; boundary={boundary}"}))
        stored = ((reply or {}).get("files") or [{}])[0]
        status2, reply2 = api("PUT", f"{records}/repair/{made.get('repair', 0)}", {"files": [stored]})
        check("a file can be uploaded and attached to a record", status == 201 and stored.get("url", "").startswith("/documents/") and status2 == 200
              and reply2["record"]["files"] == [stored] and srv.request("GET", stored["url"], headers=app)[1] == b"paid", f"{status} {reply} / {status2} {reply2}")
        # A web link attached to a record stays a web link, and a change that doesn't mention the files keeps them.
        link = {"name": "Owner's manual", "url": "https://example.com/manual.pdf"}
        status, reply = api("PUT", f"{records}/service/{made.get('service', 0)}", {"files": [stored, link]})
        status2, reply2 = api("PUT", f"{records}/service/{made.get('service', 0)}", {"notes": "5W-30, filter HU6004x"})
        kept = ((reply2 or {}).get("record") or {}).get("files") or []
        check("a web link attached to a record is kept as a link, through later changes", status == 200 and status2 == 200
              and [f["url"] for f in kept] == [stored.get("url"), link["url"]] and [f["kind"] for f in kept] == ["pdf", "link"], f"{status} {status2} {kept}")
        status, sync = srv.json("GET", "/api/app/sync", headers=app)
        v1 = next((v for v in (sync or {}).get("vehicles", []) if v["id"] == vehicle), {})
        docs = {(d["kind"], d["recordId"]): d for d in v1.get("documents", [])}
        doc = docs.get(("service", made.get("service", 0)), {})
        check("the sync lists each record's documents with where to get them and what they are",
              [f["url"] for f in doc.get("files", [])] == [stored.get("url"), link["url"]] and ("repair", made.get("repair", 0)) in docs, str(v1.get("documents"))[:300])
        account = (sync or {}).get("account") or {}
        check("the sync says what the phone's token may do and which sections are switched on",
              {"View", "Edit"} <= set(account.get("permissions", [])) and isinstance(account.get("sections"), list) and account.get("hideCosts") is False, str(account))
        check("the sync carries the car's figures, counts and recent history",
              v1.get("counts", {}).get("service", 0) >= 1 and v1.get("counts", {}).get("note", 0) >= 1 and v1.get("stats", {}).get("costTotal", 0) > 700
              and any(h["description"] == "Oil change" and h["kind"] == "service" and h["files"] == 2 for h in v1.get("history", []))
              and v1.get("odometerDate") and "dailyDistance" in v1, str({k: v1.get(k) for k in ("counts", "stats", "history", "odometerDate")})[:400])

        print("What's due, soonest first")
        from datetime import date, timedelta
        today = date.today()

        def day(offset):
            return (today + timedelta(days=offset)).isoformat()

        status, added = srv.json("POST", "/api/vehicles/add", headers=jh, body=json.dumps({
            "year": "2018", "make": "Volkswagen", "model": "Tiguan", "identifier": "LicensePlate", "licensePlate": "DUE 123", "fuelType": "Gasoline"}).encode())
        car2 = ((added or {}).get("additionalData") or {}).get("vehicleId", 0)
        r2 = f"/api/app/vehicles/{car2}/records"
        # 1,500 in 60 days: 25 a day, which turns a distance into days
        api("POST", f"{r2}/odometer", {"date": day(-60), "odometer": 50000})
        api("POST", f"{r2}/odometer", {"date": day(0), "odometer": 51500})
        for body in (
            {"description": "Tires", "metric": "Odometer", "dueOdometer": 55000},             # 3,500 away: about 140 days
            {"description": "Wipers", "metric": "Date", "dueDate": day(45)},                  # 45 days
            {"description": "Oil", "metric": "Odometer", "dueOdometer": 52300},               # 800 away: about 32 days
            {"description": "Coolant", "metric": "Both", "dueDate": day(400), "dueOdometer": 51560},  # 60 away: due soon
            {"description": "Inspection", "metric": "Date", "dueDate": day(-3)},              # overdue
        ):
            api("POST", f"{r2}/reminder", body)
        status, sync = srv.json("GET", "/api/app/sync", headers=app)
        v2 = next((v for v in (sync or {}).get("vehicles", []) if v["id"] == car2), {})
        due = {d["description"]: d for d in v2.get("due", [])}
        order = [d["description"] for d in v2.get("due", [])]
        check("what's due comes overdue first, then by how soon: distance counted in days at the car's pace",
              order == ["Inspection", "Coolant", "Oil", "Wipers", "Tires"], str(order))
        check("each due item says how it is due and how it should look",
              due.get("Inspection", {}).get("status") == "overdue" and due.get("Coolant", {}).get("status") == "soon" and due.get("Wipers", {}).get("status") == "ok"
              and due.get("Wipers", {}).get("dueDays") == 45 and due.get("Wipers", {}).get("dueOdometer") is None
              and due.get("Oil", {}).get("dueDate") is None and due.get("Oil", {}).get("dueDistance") == 800 and due.get("Oil", {}).get("estimatedDays") == 32
              and due.get("Coolant", {}).get("dueDate") == day(400) and due.get("Coolant", {}).get("dueOdometer") == 51560, str(due)[:500])
        check("the car's odometer comes with its date and pace", v2.get("odometer") == 51500 and v2.get("odometerDate") == day(0)
              and v2.get("dailyDistance") == 25 and v2.get("identifier") == "DUE 123", str({k: v2.get(k) for k in ("odometer", "odometerDate", "dailyDistance", "identifier")}))
        status, listed = api("GET", f"{r2}/reminder")
        figures = {r["description"]: r for r in (listed or {}).get("records", [])}
        check("the reminder list has the same figures", status == 200 and figures.get("Oil", {}).get("estimatedDays") == 32
              and figures.get("Inspection", {}).get("status") == "overdue" and figures.get("Wipers", {}).get("dueDistance") is None, str(figures)[:300])
        # a repeating reminder is made on the web page; the app marks it done
        srv.request("POST", "/Vehicle/SaveReminderRecordToVehicleId", form={"vehicleId": str(car2), "description": "Brake fluid", "date": day(10), "metric": "Date",
                                                                         "isRecurring": "true", "reminderMonthInterval": "OneYear"})
        status, listed = api("GET", f"{r2}/reminder")
        fluid = next((r for r in (listed or {}).get("records", []) if r["description"] == "Brake fluid"), {})
        status, reply = api("POST", f"/api/app/vehicles/{car2}/reminders/{fluid.get('id', 0)}/done", {"date": day(0), "odometer": 51500})
        moved = ((reply or {}).get("record") or {}).get("dueDate")
        check("a repeating reminder marked done moves on a year from the day the work was done", status == 200 and fluid.get("isRecurring") is True
              and moved is not None and moved[:4] == str(today.year + 1) and moved[4:] == day(0)[4:], f"{status} {reply}")
        status, reply = api("POST", f"/api/app/vehicles/{car2}/reminders/{figures.get('Oil', {}).get('id', 0)}/done")
        check("a reminder that doesn't repeat says so", status == 409 and "repeat" in (reply or {}).get("error", ""), f"{status} {reply}")
        check("a reminder is only reached through its own car", api("POST", f"/api/app/vehicles/{vehicle}/reminders/{fluid.get('id', 0)}/done")[0] == 404)

        print("Service goals and service types (0.9)")
        goals = f"/api/app/vehicles/{car2}/goals"
        status, starters = api("GET", f"{goals}/starters")
        check("the goal starters come in the car's unit", status == 200 and starters.get("unit") == "mi"
              and [x["key"] for x in starters.get("starters", [])] == ["oil", "brakes", "inspection", "major", "custom"], f"{status} {starters}")
        api("POST", f"{r2}/service", {"date": day(-150), "odometer": 49000, "description": "Oil change", "cost": 80})
        status, made_goal = api("POST", goals, {"starter": "oil"})
        oil = (made_goal or {}).get("goal") or {}
        oil_lines = {l["name"]: l for l in oil.get("lines", [])}
        check("a goal made from a starter makes its reminders, first due from the last time the job was logged",
              status == 201 and oil.get("name") == "Oil change" and oil.get("due", {}).get("dueOdometer") == 54000
              and set(oil_lines) == {"Oil filter", "Tire rotation", "Engine air filter"}, f"{status} {made_goal}")
        check("a line on the job's schedule is due with it; one on its own schedule isn't",
              oil_lines.get("Oil filter", {}).get("dueWithParent") is True and oil_lines.get("Oil filter", {}).get("nested") is True
              and oil_lines.get("Engine air filter", {}).get("dueWithParent") is False, str(oil_lines)[:400])
        status, sync = srv.json("GET", "/api/app/sync", headers=app)
        v2 = next((v for v in (sync or {}).get("vehicles", []) if v["id"] == car2), {})
        rows = {d["description"]: d for d in v2.get("due", [])}
        check("the sync keeps every reminder on its own row, marked with its goal (the apps nest them)",
              rows.get("Oil change", {}).get("goalId") == oil.get("id") and rows.get("Oil change", {}).get("goalParentId") is None
              and rows.get("Oil filter", {}).get("goalParentId") == oil.get("parentReminderId") and rows.get("Oil filter", {}).get("goalKind") == "service", str(rows)[:400])
        check("the sync carries the service names and what this car had done lately",
              "Spark plugs" in (sync or {}).get("serviceNames", []) and "Oil change" in v2.get("recentDescriptions", []), str(v2.get("recentDescriptions")))
        overview = srv.get(f"/Vehicle/GetVehicleOverview?vehicleId={car2}")[1].decode("utf-8", "replace")
        check("the overview folds the lines into the job's row", overview.count('class="gb-due-goal"') == 1 and "data-gb-goal=" in overview
              and overview.count(">Oil filter<") == 1 and "Engine air filter" in overview, str(overview.count("gb-due-goal")))
        tab = srv.get(f"/Vehicle/GetReminderRecordsByVehicleId?vehicleId={car2}")[1].decode("utf-8", "replace")
        check("the reminders tab still lists every reminder, marked", tab.count('class="gb-goal-tag') == 4, str(tab.count('class="gb-goal-tag')))
        status, done = api("POST", f"{goals}/{oil.get('id')}/done", {"cost": 95.5, "notes": "Synthetic", "odometer": 51500, "date": day(0)})
        record = (done or {}).get("record") or {}
        check("logging a goal stores one service record that says what was done",
              status == 201 and record.get("description") == "Oil change" and record.get("cost") == 95.5
              and record.get("notes") == "Synthetic\n\nDone: Oil filter, Tire rotation", f"{status} {done}")
        after = {l["name"]: l for l in (done or {}).get("goal", {}).get("lines", [])}
        check("the job and the lines done with it move on; a line not due stays put",
              (done or {}).get("goal", {}).get("due", {}).get("dueOdometer") == 56500 and after.get("Oil filter", {}).get("due", {}).get("dueOdometer") == 56500
              and after.get("Engine air filter", {}).get("due", {}).get("dueOdometer") == oil_lines.get("Engine air filter", {}).get("due", {}).get("dueOdometer")
              and len((done or {}).get("moved", [])) == 3, str(done)[:500])
        status, insp = api("POST", goals, {"starter": "inspection"})
        points = {l["name"]: l["reminderId"] for l in ((insp or {}).get("goal") or {}).get("lines", [])}
        status, done = api("POST", f"{goals}/{insp['goal']['id']}/done", {"lines": [rid for name, rid in points.items() if name != "Horn"]})
        check("an inspection notes the point that failed, and that point stays due",
              status == 201 and "Failed (still due): Horn" in ((done or {}).get("record") or {}).get("notes", "") and points.get("Horn") not in (done or {}).get("moved", []), str(done)[:300])
        status, reply = api("POST", goals, {"parentReminderId": oil.get("parentReminderId")})
        check("a reminder can't be in two goals", status == 409, f"{status} {reply}")
        status, reply = api("POST", goals, {"parentReminderId": figures.get("Wipers", {}).get("id", 0)})
        check("a reminder that doesn't repeat can't be a goal's job", status == 400 and "repeat" in (reply or {}).get("error", ""), f"{status} {reply}")
        status, from_existing = api("POST", goals, {"parentReminderId": fluid.get("id", 0), "lines": [{"name": "Brake pads"}]})
        check("a goal can start from a repeating reminder you already have", status == 201 and from_existing["goal"]["name"] == "Brake fluid"
              and [l["name"] for l in from_existing["goal"]["lines"]] == ["Brake pads"], f"{status} {from_existing}")
        keep_id = from_existing["goal"]["lines"][0]["reminderId"]
        status, changed = api("PUT", f"{goals}/{from_existing['goal']['id']}", {"lines": [], "add": [{"name": "Rotors", "every": {"months": 24}}], "kind": "inspection"})
        check("a goal's lines can be changed; a line taken out stays a reminder", status == 200 and [l["name"] for l in changed["goal"]["lines"]] == ["Rotors"]
              and changed["goal"]["kind"] == "inspection" and api("GET", f"{r2}/reminder/{keep_id}")[0] == 200, f"{status} {changed}")
        status, reply = api("DELETE", f"{goals}/{from_existing['goal']['id']}")
        check("deleting a goal keeps its reminders", status == 200 and api("GET", f"{r2}/reminder/{fluid.get('id', 0)}")[0] == 200
              and api("GET", f"{goals}/{from_existing['goal']['id']}")[0] == 404, f"{status} {reply}")
        check("goals are only reached through their own car", api("GET", f"/api/app/vehicles/{vehicle}/goals/{oil.get('id')}")[0] == 404)
        check("goals are files under data/goals, not in the database", (data / "goals" / f"vehicle-{car2}.json").exists())
        status, catalog = api("GET", "/api/app/catalog/services")
        check("the service type list starts with the built-in names", status == 200 and catalog["items"][0]["name"] == "Oil change" and catalog.get("canManageBuiltIns") is True, f"{status}")
        status, reply = api("POST", "/api/app/catalog/services", {"name": "  Valve   adjustment "})
        status2, _ = api("POST", "/api/app/catalog/services", {"name": "valve adjustment"})
        check("anyone who can edit adds a service type; the same name twice is refused", status == 201 and status2 == 409
              and any(x["name"] == "Valve adjustment" and x["canRemove"] for x in reply.get("items", [])), f"{status} {status2}")
        status, hints = api("GET", f"/api/app/vehicles/{car2}/suggestions")
        check("a car's description fields suggest what it had done, then the list", status == 200 and hints["names"][0] == "Oil change"
              and "Valve adjustment" in hints["names"] and len(hints["names"]) == len({n.lower() for n in hints["names"]}), str(hints)[:300])
        check("the list is a file under data/catalog", (data / "catalog" / "services.json").exists())

        gone = [kind for kind, rid in made.items() if api("DELETE", f"{records}/{kind}/{rid}")[0] != 200 or api("GET", f"{records}/{kind}/{rid}")[0] != 404]
        check("every kind can be deleted", not gone, str(gone))

        status, reply = srv.json("POST", "/api/app/signout", headers=app)
        check("signing out deletes the phone's token", status == 200 and reply.get("ok") is True, f"{status} {reply}")
        status, reply = srv.json("POST", "/api/app/signout", headers=app)
        check("the token no longer works for signing out again", status == 400, f"{status} {reply}")

        print("Backup and restore")
        status, name = srv.json("GET", "/Files/MakeBackup")
        backup = data / str(name).lstrip("/") if name else None
        inside = zipfile.ZipFile(backup).namelist() if backup and backup.exists() else []
        check("a backup includes CANary's files", f"canary/v{vehicle}/trips/{trip}.cnl.gz" in inside and "canary/server.json" in inside, f"{name}: {len(inside)} entries")
        check("a backup includes service goals and the service type list", f"goals/vehicle-{car2}.json" in inside and "catalog/services.json" in inside)
        shutil.rmtree(data / "canary")
        srv.request("POST", "/Canary/SetEnabled", form={"enabled": "false"})
        status, ok = srv.json("POST", "/Files/RestoreBackup", form={"fileName": name})
        check("a restore brings them back, switch included", ok is True and (trips / f"{trip}.json").exists() and srv.get("/api/canary/hello")[0] == 200, f"{status} {ok}")
        check("a restore brings the goals back with their database", (data / "goals" / f"vehicle-{car2}.json").exists()
              and srv.json("GET", f"/api/app/vehicles/{car2}/goals")[1].get("goals", [{}])[0].get("name") == "Oil change")

        print("Switched off again")
        srv.request("POST", "/Canary/SetEnabled", form={"enabled": "false"})
        check("/api/canary answers 404 again", srv.get("/api/canary/hello")[0] == 404)
        page = srv.get(f"/Vehicle/Index?vehicleId={vehicle}")[1].decode("utf-8", "replace")
        check("the tab is gone again", "canary" not in page.lower())
        check("every file is kept", (trips / f"{trip}.cnl.gz").exists())

        print("Upgrade from a server that already has CANary data")
        srv.stop()
        (data / "canary" / "server.json").unlink()
        srv.start()
        check("it starts with the switch on", srv.get("/api/canary/hello")[0] == 200)
        check("and writes the switch down", json.loads((data / "canary" / "server.json").read_text()).get("enabled") is True)
    finally:
        srv.stop()

    print("A server whose language writes 89,50")
    german = work / "german"
    shutil.copytree(published, german, ignore=shutil.ignore_patterns("data", "smoke.log"))
    srv = Server(german, env={"LC_ALL": "de_DE.UTF-8"})
    try:
        srv.start()
        jh = {"Content-Type": "application/json"}
        status, added = srv.json("POST", "/api/vehicles/add", body=json.dumps({
            "year": "2016", "make": "BMW", "model": "435i", "identifier": "LicensePlate", "licensePlate": "DE1", "fuelType": "Gasoline"}).encode(), headers=jh)
        car = ((added or {}).get("additionalData") or {}).get("vehicleId", 1)
        status, reply = srv.json("POST", f"/api/app/vehicles/{car}/records/fuel", headers=jh, body=json.dumps(
            {"date": "2026-12-05", "odometer": 61200, "fuelConsumed": 12.345, "cost": 41.07, "isFillToFull": True, "missedFuelUp": False}).encode())
        record = (reply or {}).get("record") or {}
        check("/api/app stores 41.07 as 41.07 whatever the server's language", status == 201 and record.get("cost") == 41.07 and record.get("fuelConsumed") == 12.345, f"{status} {reply}")
        status, upstream = srv.json("GET", f"/api/vehicle/gasrecords?vehicleId={car}")
        check("and upstream's API shows it the server's way", status == 200 and upstream and upstream[0]["cost"].startswith("41,07"), str(upstream)[:200])
    finally:
        srv.stop()

    print("A server with sign-in: people, phones and CANary keys")

    class NoRedirect(urllib.request.HTTPRedirectHandler):
        def redirect_request(self, *args, **kwargs):
            return None

    plain = urllib.request.build_opener(NoRedirect)

    def answer(method, path, body=None, headers=None):
        """The status as sent, a redirect to the sign-in page included (urllib would follow it)."""
        req = urllib.request.Request(srv.base + path, data=body, method=method, headers=headers or {})
        try:
            with plain.open(req, timeout=60) as r:
                return r.status
        except urllib.error.HTTPError as e:
            return e.code

    secure = work / "signin"
    shutil.copytree(published, secure, ignore=shutil.ignore_patterns("data", "smoke.log"))
    srv = Server(secure)
    try:
        srv.start()
        jh = {"Content-Type": "application/json"}
        status, added = srv.json("POST", "/api/vehicles/add", body=json.dumps({
            "year": "2016", "make": "BMW", "model": "435i", "identifier": "LicensePlate", "licensePlate": "OWN1", "fuelType": "Gasoline"}).encode(), headers=jh)
        car = ((added or {}).get("additionalData") or {}).get("vehicleId", 1)
        srv.request("POST", "/Canary/SetEnabled", form={"enabled": "true"})
        status, ok = srv.json("POST", "/Login/CreateLoginCreds", form={"userName": "owner", "password": "owner-pass-1"})
        signed_in_needed = False
        for _ in range(40):
            if answer("GET", "/api/app/sync") in (401, 302):
                signed_in_needed = True
                break
            time.sleep(0.25)
        check("turning sign-in on makes the API ask for it", ok is True and signed_in_needed, f"{status} {ok}")
        jar = __import__("http.cookiejar").cookiejar.CookieJar()
        browser = urllib.request.build_opener(urllib.request.HTTPCookieProcessor(jar))

        def web(method, path, form=None):
            data = urllib.parse.urlencode(form, doseq=True).encode() if form is not None else None
            req = urllib.request.Request(srv.base + path, data=data, method=method,
                                         headers={"Content-Type": "application/x-www-form-urlencoded"} if data is not None else {})
            try:
                with browser.open(req, timeout=60) as r:
                    body = r.read()
                    code = r.status
            except urllib.error.HTTPError as e:
                body, code = e.read(), e.code
            try:
                return code, json.loads(body)
            except ValueError:
                return code, body.decode("utf-8", "replace")

        status, reply = web("POST", "/Login/Login", {"userName": "owner", "password": "owner-pass-1", "isPersistent": "true"})
        status, page = web("GET", "/Admin")
        check("the owner account opens the admin page", status == 200 and "Owner account" in page and "Add a person" in page, str(status))

        def phone(username, password, device):
            status, reply = srv.json("POST", "/api/app/signin", body=json.dumps({"username": username, "password": password, "device": device}).encode(), headers=jh)
            return (reply or {}).get("token"), reply

        owner_token, reply = phone("owner", "owner-pass-1", "Owner's Pixel")
        oh = {"x-api-key": owner_token or "", "Content-Type": "application/json"}
        status, setup = srv.json("POST", f"/api/app/canary/setup?vehicleId={car}", body=b"{}", headers=oh)
        key1 = (setup or {}).get("apiKey")
        check("the owner account gets a key for CANary from the phone (0.7.1 refused it)", status == 200 and bool(key1) and setup.get("serverTime", 0) > 0, f"{status} {setup}")
        checkin = {"device": "canary-signin", "name": "CANary-S1", "fw": "0.4.0", "board": "smoke-test", "vin": "WBA4B3C51GG123456",
                   "profile": {"id": "smoke", "name": "Smoke", "hash": "00000000"}, "odometer_km": 100000.0, "odometer_time": int(time.time()),
                   "state": "off", "time": int(time.time()), "pending_trips": 0, "link_code": "246810"}
        status, reply = srv.json("POST", f"/api/canary/checkin?vehicleId={car}", body=json.dumps(checkin).encode(), headers={"x-api-key": key1 or "", **jh})
        check("CANary checks in with that key", status == 200 and (reply or {}).get("ok"), f"{status} {reply}")
        status, view = srv.json("GET", f"/api/app/canary/status?vehicleId={car}", headers=oh)
        check("the phone sees that Glovebox heard from CANary, and the key it uses", status == 200 and view.get("enabled") and (view.get("device") or {}).get("seenAt", 0) >= setup.get("serverTime", 0) - 5
              and (view.get("key") or {}).get("inUse") is True and (view.get("device") or {}).get("linkCode") == "246810", f"{status} {view}")
        odo = (view.get("device") or {}).get("odometer", 0)
        check("the phone sees the odometer CANary wrote to the car, so it can say no dongle is needed", odo > 0 and (view.get("device") or {}).get("recordsOdometer") is True
              and (view.get("device") or {}).get("odometerAt", 0) > 0, str(view.get("device")))
        status, sync = srv.json("GET", "/api/app/sync", headers=oh)
        dev = next((v.get("canaryDevice") for v in (sync or {}).get("vehicles", []) if v.get("id") == car), None) or {}
        check("the sync carries it too, for the phone to show offline", dev.get("odometer") == odo and dev.get("recordsOdometer") is True, str(dev))
        status, setup2 = srv.json("POST", f"/api/app/canary/setup?vehicleId={car}", body=b"{}", headers=oh)
        key2 = (setup2 or {}).get("apiKey")
        status, reply = srv.json("POST", f"/api/canary/checkin?vehicleId={car}", body=json.dumps(checkin).encode(), headers={"x-api-key": key1 or "", **jh})
        check("setting it up again keeps the old key working until the device moves on", status == 200, str(status))
        status, reply = srv.json("POST", f"/api/canary/checkin?vehicleId={car}", body=json.dumps(checkin).encode(), headers={"x-api-key": key2 or "", **jh})
        status_old = answer("POST", f"/api/canary/checkin?vehicleId={car}", body=json.dumps(checkin).encode(), headers={"x-api-key": key1 or "", **jh})
        check("once it checks in with the new key, the old one is gone", bool(key2) and key2 != key1 and status == 200 and status_old in (302, 401, 403), f"{status} {status_old}")
        status, match = srv.json("GET", "/api/app/canary/vehicle?vin=WBA4B3C51GG123456", headers=oh)
        check("the phone finds the car by CANary's VIN", status == 200 and match.get("vehicleId") == car, f"{status} {match}")

        status, reply = web("POST", "/Admin/AddUser", {"userName": "sarah", "email": "sarah@example.com", "password": "sarah-pass-1", "isAdmin": "false", "vehicleIds": [str(car)]})
        sarah = ((reply or {}).get("user") or {}).get("id")
        check("an admin adds a person straight away, with a password and a car", status == 200 and reply.get("ok") and sarah, f"{status} {reply}")
        status, reply = web("POST", "/Admin/AddUser", {"userName": "Sarah", "password": "whatever-1"})
        check("a second person with the same name is refused", status == 400 and "already" in (reply or {}).get("error", ""), f"{status} {reply}")
        sarah_token, reply = phone("sarah", "sarah-pass-1", "Sarah's iPhone")
        sh = {"x-api-key": sarah_token or "", "Content-Type": "application/json"}
        status, sync = srv.json("GET", "/api/app/sync", headers=sh)
        check("the new person signs in on a phone and sees the car given to them", bool(sarah_token) and status == 200
              and [v["id"] for v in sync.get("vehicles", [])] == [car] and sync["account"].get("owner") is False and sync["account"].get("admin") is False, f"{status} {str(sync)[:200]}")
        status, sync = srv.json("GET", "/api/app/sync", headers=oh)
        check("the owner's sync says it is the owner", status == 200 and sync["account"].get("owner") is True and sync["account"].get("admin") is True, str(sync.get("account")))
        status, reply = web("POST", "/Admin/SetUserPassword", {"userId": str(sarah), "password": "new-sarah-pass"})
        token, _ = phone("sarah", "new-sarah-pass", "Sarah's iPad")
        check("an admin sets a new password and it works at once", status == 200 and bool(token), f"{status} {reply}")
        status, reply = web("POST", "/Admin/SetUserVehicles", {"userId": str(sarah)})
        status2, sync = srv.json("GET", "/api/app/sync", headers=sh)
        check("taking a car away takes it off their phone", status == 200 and status2 == 200 and sync.get("vehicles") == [], f"{status} {str(sync)[:200]}")
        web("POST", "/Admin/SetUserVehicles", {"userId": str(sarah), "vehicleIds": [str(car)]})
        status, page = web("GET", "/Admin")
        check("the admin page lists the person and their phones", status == 200 and "sarah" in page and ("Sarah&#x27;s iPhone" in page or "Sarah's iPhone" in page), str(status))
        status, link = web("POST", "/Admin/LinkPhoneFor", {"userId": str(sarah), "device": "Sarah's Watch"})
        linked = urllib.parse.parse_qs(urllib.parse.urlparse((link or {}).get("link", "x://x?")).query).get("token", [""])[0]
        status2, sync = srv.json("GET", "/api/app/sync", headers={"x-api-key": linked})
        check("an admin links a phone for someone: the code signs the app in as them", status == 200 and linked and status2 == 200 and sync["account"]["name"] != "", f"{status} {link}")
        status, page = web("GET", "/Admin")
        found = __import__("re").search(r'<script type="application/json" id="adminData">(.*?)</script>', page, __import__("re").S)
        listed = json.loads(found.group(1)) if found else {"keys": []}
        sarahs = [k["id"] for k in listed["keys"] if k["user"] == sarah and k["kind"] == "phone"]
        revoked = sum(1 for kid in sarahs if web("POST", "/Admin/RevokeKey", {"keyId": str(kid)})[0] == 200)
        status = answer("GET", "/api/app/sync", headers=sh)
        status2 = answer("GET", "/api/app/sync", headers=oh)
        check("removing a phone's key signs that phone out, and only that one", revoked == 3 and status in (401, 302) and status2 == 200, f"{revoked} keys, sync {status} / owner {status2}")
        status, reply = web("POST", "/Admin/Invite", {"email": "brother@example.com", "send": "false"})
        invite = (reply or {}).get("link", "")
        status2, page = srv.request("GET", invite.replace(srv.base, "")) if invite.startswith(srv.base) else (0, b"")
        check("an invite is a link to the sign-up page with the code filled in", status == 200 and "/Login/Registration?token=" in invite and status2 == 200
              and reply["code"].encode() in page, f"{status} {reply}")
        status, reply = web("POST", "/Admin/ServerAddress", {"address": "glovebox.example.com"})
        stored = json.loads((secure / "data" / "config" / "serverConfig.json").read_text()) if (secure / "data" / "config" / "serverConfig.json").exists() else {}
        check("the server address is saved as https://, beside the other server settings", status == 200 and reply.get("address") == "https://glovebox.example.com"
              and stored.get("LUBELOGGER_DOMAIN") == "https://glovebox.example.com", f"{status} {reply} {stored}")
        status, reply = web("POST", "/Admin/ServerAddress", {"address": "http://192.168.1.20:8080"})
        check("a home-network address is accepted with a warning", status == 200 and "home network" in (reply.get("problem") or ""), f"{status} {reply}")
        web("POST", "/Admin/ServerAddress", {"address": ""})
        stored = json.loads((secure / "data" / "config" / "serverConfig.json").read_text())
        check("clearing it removes only that setting", "LUBELOGGER_DOMAIN" not in stored, str(stored))
        status, reply = web("POST", "/Admin/Registration", {"mode": "closed"})
        status2, reply2 = web("POST", "/Admin/Invite", {"email": "cousin@example.com"})
        check("with sign-up closed, invites are refused", status == 200 and status2 == 400, f"{status} {status2} {reply2}")
        web("POST", "/Admin/Registration", {"mode": "invite"})

        sarah_token, _ = phone("sarah", "new-sarah-pass", "Sarah's iPhone")
        sh = {"x-api-key": sarah_token or "", "Content-Type": "application/json"}
        web("POST", "/Canary/SetEnabled", {"enabled": "false"})
        status, reply = srv.json("POST", f"/api/app/canary/setup?vehicleId={car}", body=b"{}", headers=oh)
        status2, reply2 = srv.json("POST", f"/api/app/canary/setup?vehicleId={car}", body=b"{}", headers=sh)
        check("with CANary off, setup says so, and only the owner may switch it on", status == 409 and reply.get("code") == "canary_off" and reply.get("canEnable") is True
              and status2 == 409 and reply2.get("canEnable") is False, f"{status} {reply} / {status2} {reply2}")
        status, _ = srv.json("POST", "/api/app/canary/enable", body=b"{}", headers=sh)
        status2, reply2 = srv.json("POST", "/api/app/canary/enable", body=b"{}", headers=oh)
        check("the owner switches CANary on from the phone; others can't", status == 403 and status2 == 200 and srv.request("GET", "/api/canary/hello", headers={"x-api-key": key2 or ""})[0] == 200,
              f"{status} {status2} {reply2}")
        status, setup = srv.json("POST", f"/api/app/canary/setup?vehicleId={car}", body=b"{}", headers=sh)
        check("someone who can edit the car sets CANary up with a key of their own", status == 200 and bool(setup.get("apiKey")), f"{status} {setup}")

        jar2 = __import__("http.cookiejar").cookiejar.CookieJar()
        other = urllib.request.build_opener(urllib.request.HTTPCookieProcessor(jar2))
        other.open(urllib.request.Request(srv.base + "/Login/Login", data=urllib.parse.urlencode({"userName": "sarah", "password": "new-sarah-pass"}).encode(), method="POST"))
        try:
            code = other.open(urllib.request.Request(srv.base + "/Admin/AddUser", data=b"userName=x&password=12345678", method="POST")).status
        except urllib.error.HTTPError as e:
            code = e.code
        check("someone who isn't an admin can't use the admin page", code == 403, str(code))
        time.sleep(1)
        status, page = web("GET", "/Admin#keys")
        check("the admin page shows when each key was last used", status == 200 and "used just now" in page, str(status))

        print("Debug mode and reports (0.12)")
        record = secure / "data" / "glovebox" / "debug"
        status, view = srv.json("GET", "/api/app/debug", headers=sh)
        status2, reply = srv.json("POST", "/api/app/debug", body=b'{"on":true}', headers=sh)
        check("only an admin switches the server's debug mode on", status == 200 and view.get("on") is False and view.get("canChange") is False and status2 == 403 and not record.exists(), f"{status} {view} / {status2} {reply}")
        status, reply = srv.json("POST", "/api/debug/client", body=b'["before it is on"]', headers=oh)
        check("a page's errors go nowhere while it is off", status == 200 and reply.get("on") is False and not record.exists(), f"{status} {reply}")
        status, reply = srv.json("POST", "/api/app/debug", body=b'{"on":true}', headers=oh)
        check("the owner's phone switches it on, for a week", status == 200 and reply.get("on") is True and 6 * 86400 < reply.get("until", 0) - time.time() < 8 * 86400, f"{status} {reply}")
        status, page = web("GET", "/Admin")
        check("the pages say so to the browser, and the admin page shows the record", status == 200 and "debug.js" in page and "Help and diagnostics" in page, str(status))
        srv.json("GET", "/api/app/sync", headers=dict(oh, **{"X-Request-Id": "a-5m0ke1"}))
        srv.json("GET", "/api/app/canary/vehicle?vin=WBA4B3C51GG123456&token=hunter2hunter2", headers=dict(oh, **{"X-Request-Id": "a-5m0ke2"}))
        srv.json("POST", f"/api/canary/checkin?vehicleId={car}&via=phone&at={int(time.time())}", body=json.dumps(checkin).encode(), headers=dict(sh, **{"X-Request-Id": "a-5m0ke3"}))
        srv.json("GET", "/api/app/vehicles/987654/summary", headers=dict(oh, **{"X-Request-Id": "not a number!"}))
        srv.json("POST", "/api/debug/client", body=json.dumps(["error TypeError: x is undefined at gb.js:12", "a mail to sarah@example.com"]).encode(), headers=oh)
        status, _ = srv.json("GET", "/api/app/debug/server", headers=sh)
        status2, part = srv.json("GET", "/api/app/debug/server", headers=oh)
        files = {f["name"]: f["text"] for f in (part or {}).get("files", [])}
        lines = files.get("server.log", "").splitlines()
        by_id = {i: next((l for l in lines if f"id={i} " in l), "") for i in ("a-5m0ke1", "a-5m0ke2", "a-5m0ke3")}
        check("an admin's phone gets the server's part for its report; others don't", status == 403 and status2 == 200 and {"summary.md", "server.json", "canary.json", "keys.json", "problems.txt", "server.log"} <= set(files), f"{status} {status2} {list(files)}")
        check("every request is there with the phone's own number for it, its answer and its time", "GET /api/app/sync 200 ms=" in by_id["a-5m0ke1"] and "through=someone's iPhone" in by_id["a-5m0ke3"], str(by_id))
        check("a request number that isn't one gets the server's own", "not a number" not in files.get("server.log", "") and any("/987654/" in l and "id=s-" in l and " 404 " in l for l in lines), str([l for l in lines if "987654" in l])[:300])
        check("what a page reported is there", any(" web " in l and "TypeError" in l for l in lines), str(lines[-5:]))
        everything = "\n".join(files.values())
        everything_lower = everything.lower()
        named = [w for w in ("sarah", "brother", "cousin") if w in everything_lower]
        check("nobody's name is in it: accounts are numbers, phones are someone's", not named and "someone's iPhone" in everything.replace("\\u0027", "'"), str(named) + str([l for l in everything.splitlines() if "sarah" in l.lower()][:2]))
        leaks = [w for w in ("hunter2", "GG123456", "sarah@example.com", "owner-pass", owner_token, sarah_token, key2 or "none", "246810", "glovebox.example.com") if w in everything]
        check("no key, code, password, address, e-mail address or whole VIN is in it", not leaks and "WBA4B3C51GG" in everything, str(leaks))
        check("the summary names the CANary and what the requests did", "# Glovebox server report" in files.get("summary.md", "") and "## CANary devices" in files.get("summary.md", "") and "GET /api/app/sync" in files.get("summary.md", ""), files.get("summary.md", "")[:300])
        made = __import__("io").BytesIO()
        with zipfile.ZipFile(made, "w") as z:
            z.writestr("summary.md", "# a phone's report\n" * 20)
        status, reply = srv.json("POST", "/api/app/debug/report", body=made.getvalue(), headers=dict(sh, **{"Content-Type": "application/zip"}))
        report_id = (reply or {}).get("id") or ""
        status2, reply2 = srv.json("POST", "/api/app/debug/report", body=b"<html>" * 50, headers=dict(sh, **{"Content-Type": "application/zip"}))
        check("anyone's phone can send its report here; something else is refused", status == 200 and report_id.endswith(".zip") and status2 == 400, f"{status} {reply} / {status2} {reply2}")
        status, page = web("GET", "/Admin")
        help_part = page.split('data-admin-part="help"', 1)[-1]
        check("the admin page lists it with the phone's name", report_id != "" and report_id in help_part and "Sarah&#x27;s iPhone" in help_part.split("Reports from phones", 1)[-1], report_id)
        with browser.open(srv.base + "/Admin/Debug/Report", timeout=60) as r:
            whole = zipfile.ZipFile(__import__("io").BytesIO(r.read()))
        check("the one file to download holds the server's side and the phone's", {"README.txt", "summary.md", "server.log", f"phones/{report_id}"} <= set(whole.namelist()), str(whole.namelist()))
        codes = []
        for path in ("/Admin/Debug/Report", "/Admin/Debug/Summary", f"/Admin/Debug/PhoneReport?id={report_id}"):
            try:
                r = other.open(srv.base + path, timeout=60)
                codes.append(r.status if "/Admin/Debug" in r.url else 403) # sent elsewhere is a no as well
            except urllib.error.HTTPError as e:
                codes.append(e.code)
        check("someone who isn't an admin gets none of it", codes == [403, 403, 403], str(codes))
        status, reply = web("POST", "/Admin/Debug/DeletePhoneReport", {"id": "../../config/serverConfig.json"})
        status2, reply2 = web("POST", "/Admin/Debug/DeletePhoneReport", {"id": report_id})
        check("a phone's report can be deleted, and nothing but a report", status == 404 and status2 == 200 and (secure / "data" / "config" / "serverConfig.json").exists(), f"{status} {status2}")
        status, reply = web("POST", "/Admin/Debug/Set", {"on": "false"})
        time.sleep(0.6)
        before = sum(f.stat().st_size for f in record.glob("server-*"))
        srv.json("GET", "/api/app/sync", headers=oh)
        time.sleep(0.6)
        after = sum(f.stat().st_size for f in record.glob("server-*"))
        check("switched off, nothing more is written and what was recorded stays", status == 200 and reply.get("on") is False and before > 0 and after == before, f"{status} {reply} {before} {after}")
        status, _ = web("POST", "/Admin/Debug/Clear", {})
        check("deleting the record deletes it", status == 200 and not list(record.glob("server-*")), str(list(record.glob("*"))))
    finally:
        srv.stop()

    print("Repository")
    # Community Apps drops every copy when one repository has two templates with the same name.
    check("unraid/glovebox.xml is the only Unraid template", (REPO / "unraid" / "glovebox.xml").exists() and not (REPO / "templates" / "glovebox.xml").exists())
    check("icon.png and glovebox-icon.png are identical", (REPO / "icon.png").exists() and (REPO / "icon.png").read_bytes() == (REPO / "glovebox-icon.png").read_bytes())
    changelog = (REPO / "CHANGELOG.md").read_text(encoding="utf-8")
    check(f"CHANGELOG.md has a section for v{version}", f"\n## v{version} " in changelog)

    if failures:
        print(f"\n{len(failures)} check(s) failed.")
        return 1
    shutil.rmtree(work, ignore_errors=True)
    print("\nAll checks passed.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
