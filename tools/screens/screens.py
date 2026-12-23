#!/usr/bin/env python3
"""Retakes Glovebox's screenshots against made-up data.

    cd out && LANG=en_US.UTF-8 ./CarCareTracker &     # a Glovebox with an EMPTY data folder
    python3 tools/screens/screens.py http://127.0.0.1:8080 docs/screenshots

It fills the server with three invented vehicles and their records, turns CANary on, uploads the
recorded test drive from tools/CanarySelfTest/fixtures, puts that CANary in two cars one after the
other and a second one in a car that isn't in the garage (its make and model come from NHTSA, so
this needs the internet), and saves desktop-*.jpg and mobile-*.jpg.
Last, it turns sign-in on (owner "adam", password "glovebox-demo"), adds two people, phones, an
invite and a key, sets the CANary device up with a key of its own, and saves the admin page
(desktop-admin-*.jpg, mobile-admin-*.jpg).
Needs `pip install playwright` and a Chromium (`playwright install chromium`, or set CHROME to a
Chrome or Chromium program).
"""
import datetime as dt
import gzip
import http.cookiejar
import io
import json
import os
import sys
import time
import urllib.parse
import urllib.request
import zipfile
import zlib
from pathlib import Path

from playwright.sync_api import sync_playwright

REPO = Path(__file__).resolve().parents[2]
FIXTURES = REPO / "tools" / "CanarySelfTest" / "fixtures"
TODAY = dt.date.today()
TIGUAN, BMW = "3VV2B7AX5JM012345", "WBA4B3C57GG000001"  # made up, as everything here


def call(base, method, path, body=None, form=None, ctype="application/json"):
    headers = {}
    if form is not None:
        body, ctype = urllib.parse.urlencode(form).encode(), "application/x-www-form-urlencoded"
    elif body is not None and not isinstance(body, bytes):
        body = json.dumps(body).encode()
    if body is not None:
        headers["Content-Type"] = ctype
    req = urllib.request.Request(base + path, data=body, method=method, headers=headers)
    with urllib.request.urlopen(req, timeout=60) as r:
        text = r.read()
    try:
        return json.loads(text)
    except ValueError:
        return text


def day(offset):
    return (TODAY + dt.timedelta(days=offset)).strftime("%m/%d/%Y")


def seed(base):
    if call(base, "GET", "/api/vehicles"):
        raise SystemExit("This Glovebox already has vehicles. Start one with an empty data folder.")
    garage = [
        ("2018", "Volkswagen", "Tiguan", "KLM-4821", 103000, TIGUAN),
        ("2016", "BMW", "435i xDrive", "RVT-2260", 86400, BMW),
        ("2009", "Toyota", "Tacoma", "HAUL-09", 187300, "5TETX22N89Z000001"),
    ]
    ids = []
    for year, make, model, plate, odo, vin in garage:
        reply = call(base, "POST", "/api/vehicles/add", {"year": year, "make": make, "model": model, "identifier": "LicensePlate",
                                                         "licensePlate": plate, "fuelType": "Gasoline"})
        vid = reply["additionalData"]["vehicleId"]
        ids.append(vid)
        call(base, "PUT", f"/api/app/vehicles/{vid}/vin", {"vin": vin})
        q = f"?vehicleId={vid}"
        for back, miles in ((-200, 6100), (-120, 3900), (-45, 1500), (-2, 60)):
            call(base, "POST", "/api/vehicle/odometerrecords/add" + q, {"date": day(back), "odometer": str(odo - miles), "notes": ""})
        call(base, "POST", "/api/vehicle/servicerecords/add" + q, {"date": day(-120), "odometer": str(odo - 3900), "description": "Oil and filter change",
                                                                    "cost": "89.40", "notes": "5W-40, OEM filter"})
        call(base, "POST", "/api/vehicle/servicerecords/add" + q, {"date": day(-200), "odometer": str(odo - 6100), "description": "Tire rotation", "cost": "30"})
        for back, miles, gal in ((-30, 900, "13.2"), (-16, 480, "12.7"), (-3, 90, "13.9")):
            call(base, "POST", "/api/vehicle/gasrecords/add" + q, {"date": day(back), "odometer": str(odo - miles), "fuelConsumed": gal,
                                                                    "cost": "44.10", "isFillToFull": "true", "missedFuelUp": "false"})
        call(base, "POST", "/api/vehicle/reminders/add" + q, {"description": "Oil and filter change", "dueDate": day(40), "dueOdometer": str(odo + 900), "metric": "Both"})
        call(base, "POST", "/api/vehicle/reminders/add" + q, {"description": "Registration renewal", "dueDate": day(12), "metric": "Date"})
        call(base, "POST", "/api/vehicle/reminders/add" + q, {"description": "Brake fluid", "dueDate": day(-6), "metric": "Date"})
        call(base, "POST", "/api/vehicle/notes/add" + q, {"description": "Tire sizes and pressures", "noteText": "**Front and rear:** 235/55 R18, 35 psi cold.\n\nTorque the wheel bolts to 103 lb ft."})

    # CANary: switch it on and give the first vehicle a device, a profile and one recorded drive.
    call(base, "POST", "/Canary/SetEnabled", form={"enabled": "true"})
    profile = (FIXTURES / "profile.json").read_bytes()
    raw = gzip.decompress((FIXTURES / "trip.cnl.gz").read_bytes())
    # the car's own self-test results, as CANary 0.2.0 records them on a drive (made-up figures)
    tests = [{"mid": 33, "tid": 128, "name": "Catalytic converter, bank 1", "value": 0.71, "min": 0, "max": 0.75, "unit": "", "passed": True},
             {"mid": 1, "tid": 1, "name": "Oxygen sensor, bank 1 sensor 1", "value": 0.455, "min": 0.4, "max": 0.5, "unit": "V", "passed": True},
             {"mid": 1, "tid": 5, "name": "Oxygen sensor, bank 1 sensor 1", "value": 62, "min": 0, "max": 120, "unit": "ms", "passed": True},
             {"mid": 2, "tid": 1, "name": "Oxygen sensor, bank 1 sensor 2", "value": 0.45, "min": 0.4, "max": 0.5, "unit": "V", "passed": True},
             {"mid": 50, "tid": 128, "name": "EGR or variable valve timing 2", "value": 1.2, "min": 0, "max": 4, "unit": "°", "passed": True}]
    raw = "\n".join(("!0 selftests " + json.dumps({"tests": tests}) + "\n" + line) if line.startswith("!0 dtc ") else line
                    for line in raw.decode().splitlines()).encode() + b"\n"
    h = 0x811C9DC5
    for b in profile:
        h = ((h ^ b) * 0x01000193) & 0xFFFFFFFF
    phash, now, v = f"{h:08x}", int(time.time()), ids[0]
    # it was in the BMW before: brought by a phone, since that says when
    for back, vin, km in ((26, BMW, 138900.0), (12, TIGUAN, 165200.0)):
        at = now - back * 86400
        call(base, "POST", f"/api/canary/checkin?via=phone&at={at}&phone=Pixel%209%203f2",
             {"device": "canary-demo01", "name": "CANary-mo01", "fw": "0.10.0", "board": "wican-pro", "vin": vin, "odometer_km": km, "odometer_time": at, "state": "off", "time": at})
    call(base, "POST", f"/api/canary/checkin?vehicleId={v}", {"device": "canary-demo01", "name": "CANary-mo01", "fw": "0.10.0", "board": "wican-pro", "vin": "3VV2B7AX5JM012345",
                                                               "profile": {"id": "vw-tiguan-mk2", "name": "Volkswagen Tiguan (2018+, 2.0 TSI)", "hash": phash},
                                                               "odometer_km": 165766.4, "odometer_time": now, "battery_v": 12.6, "state": "off", "time": now, "tz_offset_min": -300,
                                                               "battery": {"rest_v": 12.52, "crank_v": 10.4, "off_h": 11.2}})
    call(base, "PUT", f"/api/canary/profile?hash={phash}", profile)
    offset = 0
    while offset < len(raw):
        piece = raw[offset:offset + 65536]
        reply = call(base, "POST", f"/api/canary/trips/{TODAY:%Y%m%d}T120000Z-demo/chunk?vehicleId={v}&offset={offset}&total={len(raw)}"
                                   f"&crc={zlib.crc32(piece) & 0xFFFFFFFF:08x}&device=canary-demo01&start={now - 5400}", piece, ctype="application/octet-stream")
        offset = reply["received"]
    return ids


def found(base):
    """A second CANary, in a car that isn't in the garage, with two drives."""
    now = int(time.time())
    raw = gzip.decompress((FIXTURES / "trip.cnl.gz").read_bytes())
    call(base, "POST", "/api/canary/checkin", {"device": "canary-demo02", "name": "CANary-mo02", "fw": "0.10.0", "board": "wican-pro", "vin": "1FTFW1E51NFA00001",
                                               "odometer_km": 48210.0, "odometer_time": now, "state": "off", "time": now})
    other = raw.replace(b"3VV2B7AX5JM012345", b"1FTFW1E51NFA00001")
    for n in range(2):
        call(base, "POST", f"/api/canary/trips/{TODAY:%Y%m%d}T1{n}0000Z-dem{n}/chunk?vin=1FTFW1E51NFA00001&offset=0&total={len(other)}"
                           f"&crc={zlib.crc32(other) & 0xFFFFFFFF:08x}&device=canary-demo02&start={now - 9000 + n * 3000}", other, ctype="application/octet-stream")
    for _ in range(20):  # the lookup answers a moment later
        cars = call(base, "GET", "/api/app/sync")["newCars"]
        if cars and cars[0]["model"]:
            break
        time.sleep(1)


def sections(browser, base):
    """Switches every section on, which a new server leaves to its owner."""
    pg = browser.new_page()
    pg.goto(base + "/Home/Index?tab=settings", wait_until="networkidle")
    pg.wait_for_selector("#visibleTabs input", state="attached", timeout=15000)
    with pg.expect_response("**/Home/WriteToSettings"):
        pg.evaluate("document.querySelectorAll('#visibleTabs input[type=checkbox]').forEach(c => c.checked = true); updateSettings()")
    pg.close()


def shoot(base, out, ids):
    out.mkdir(parents=True, exist_ok=True)
    sizes = {"desktop": (1440, 900, False), "mobile": (390, 844, True)}
    pages = [
        ("garage", "/Home/Index", None),
        ("overview", f"/Vehicle/Index?vehicleId={ids[0]}", None),
        ("vin", f"/Vehicle/Index?vehicleId={ids[0]}", "vin"),
        ("canary-history", f"/Vehicle/Index?vehicleId={ids[0]}", "stays"),
        ("canary", f"/Vehicle/Index?vehicleId={ids[0]}", "canary"),
        ("canary-own-tests", f"/Vehicle/Index?vehicleId={ids[0]}", "selftests"),
    ]
    admin = ["overview", "people", "keys", "canary", "server", "help"]
    with sync_playwright() as p:
        chrome = os.environ.get("CHROME")
        browser = p.chromium.launch(executable_path=chrome) if chrome else p.chromium.launch()
        sections(browser, base)
        for size, (w, h, mobile) in sizes.items():
            ctx = browser.new_context(viewport={"width": w, "height": h}, device_scale_factor=2, is_mobile=mobile, has_touch=mobile)
            pg = ctx.new_page()
            for name, path, then in pages:
                pg.goto(base + path, wait_until="networkidle")
                pg.wait_for_timeout(700)
                if then == "selftests":
                    pg.evaluate("document.getElementById('canary-tab').click()")
                    pg.wait_for_selector("#canary-tab-pane details.cn-fold", timeout=15000)
                    fold = pg.locator("#canary-tab-pane details.cn-fold", has_text="own tests").first
                    fold.evaluate("d => { d.open = true; window.scrollTo(0, d.getBoundingClientRect().top + window.scrollY - 140); }")
                    pg.wait_for_timeout(500)
                    box = fold.bounding_box()
                    pg.screenshot(path=str(out / f"{size}-{name}.jpg"), type="jpeg", quality=88,
                                  clip={"x": 0, "y": box["y"] - 16, "width": w, "height": min(box["height"] + 32, h - box["y"] + 16)})
                    print("saved", f"{size}-{name}.jpg")
                    continue
                if then == "vin":
                    pg.locator(".gb-vin-toggle").first.click()
                    pg.wait_for_timeout(900)
                    box = pg.locator(".gb-ov-hero").first.bounding_box()
                    pg.screenshot(path=str(out / f"{size}-{name}.jpg"), type="jpeg", quality=88,
                                  clip={"x": 0, "y": 0, "width": w, "height": h} if mobile else {"x": box["x"] - 24, "y": box["y"] - 16, "width": min(box["width"] + 48, w - box["x"] + 24), "height": box["height"] + 32})
                    print("saved", f"{size}-{name}.jpg")
                    continue
                if then == "stays":
                    pg.evaluate("document.getElementById('canary-tab').click()")
                    pg.wait_for_selector("#canary-tab-pane .cn-verdict, #canary-tab-pane h3", timeout=15000)
                    pg.evaluate("canarySettings()")
                    pg.wait_for_selector("#canarySettingsModal .gb-stays-move", timeout=15000)
                    pg.wait_for_timeout(500)
                    head = pg.locator("#canarySettingsModal h3", has_text="Which car it is in")
                    head.evaluate("h => h.scrollIntoView({block: 'start'})")
                    pg.wait_for_timeout(400)
                    top, last = head.bounding_box(), pg.locator("#canarySettingsModal .gb-stays-move").bounding_box()
                    body = pg.locator("#canarySettingsModal .modal-content").bounding_box()
                    pg.screenshot(path=str(out / f"{size}-{name}.jpg"), type="jpeg", quality=90,
                                  clip={"x": body["x"], "y": top["y"] - 4, "width": body["width"], "height": last["y"] + last["height"] - top["y"] + 24})
                    print("saved", f"{size}-{name}.jpg")
                    continue
                if then == "canary":
                    pg.evaluate("document.getElementById('canary-tab').click()")
                    pg.wait_for_selector("#canary-tab-pane .cn-verdict, #canary-tab-pane h3", timeout=15000)
                elif then == "server":
                    pg.evaluate("[...document.querySelectorAll('.gb-settings-nav button')].find(b => b.textContent.trim() === 'Server').click()")
                pg.wait_for_timeout(900)
                pg.screenshot(path=str(out / f"{size}-{name}.jpg"), type="jpeg", quality=88)
                print("saved", f"{size}-{name}.jpg")
            ctx.close()
        # the README's two: a car on the desk by day and on the phone by night
        for name, (w, h, mobile), scale, scheme in (("desktop-overview-light", sizes["desktop"], 1, "light"), ("mobile-overview-dark", sizes["mobile"], 2, "dark")):
            ctx = browser.new_context(viewport={"width": w, "height": h}, device_scale_factor=scale, is_mobile=mobile, has_touch=mobile, color_scheme=scheme)
            pg = ctx.new_page()
            pg.goto(f"{base}/Vehicle/Index?vehicleId={ids[0]}", wait_until="networkidle")
            if scheme == "dark":
                pg.evaluate("document.documentElement.setAttribute('data-bs-theme', 'dark')")
            pg.wait_for_timeout(1500)
            if mobile:
                pg.evaluate("window.scrollTo(0, document.querySelector('.gb-ov-ident').getBoundingClientRect().top + window.scrollY - 60)")
                pg.wait_for_timeout(500)
            pg.screenshot(path=str(out / f"{name}.png"))
            print("saved", f"{name}.png")
            ctx.close()
        found(base)
        for size, (w, h, mobile) in sizes.items():
            ctx = browser.new_context(viewport={"width": w if mobile else 1000, "height": h}, device_scale_factor=2, is_mobile=mobile, has_touch=mobile)
            pg = ctx.new_page()
            pg.goto(base + "/Home/Index", wait_until="networkidle")
            pg.wait_for_timeout(700)
            pg.locator(".gb-newcar").first.screenshot(path=str(out / f"{size}-new-car.jpg"), type="jpeg", quality=90)
            print("saved", f"{size}-new-car.jpg")
            ctx.close()
        people(base, ids)
        for size, (w, h, mobile) in sizes.items():
            ctx = browser.new_context(viewport={"width": w, "height": h}, device_scale_factor=2, is_mobile=mobile, has_touch=mobile)
            ctx.request.post(base + "/Login/Login", form={"userName": "adam", "password": "glovebox-demo", "isPersistent": "true"})
            pg = ctx.new_page()
            for section in admin:
                pg.goto(f"{base}/Admin#{section}", wait_until="networkidle")
                pg.wait_for_timeout(600)
                pg.screenshot(path=str(out / f"{size}-admin-{section}.jpg"), type="jpeg", quality=88, full_page=not mobile)
                print("saved", f"{size}-admin-{section}.jpg")
            pg.goto(f"{base}/Admin#people", wait_until="networkidle")
            pg.locator(".gb-admin-person", has_text="sarah").click()
            pg.wait_for_timeout(700)
            pg.screenshot(path=str(out / f"{size}-admin-person.jpg"), type="jpeg", quality=88)
            print("saved", f"{size}-admin-person.jpg")
            ctx.close()
        browser.close()


def people(base, ids):
    """Sign-in on, a family on the server: two people, their phones, an invite, a Home Assistant key, and CANary's own key."""
    call(base, "POST", "/Login/CreateLoginCreds", form={"userName": "adam", "password": "glovebox-demo"})
    jar = http.cookiejar.CookieJar()
    web = urllib.request.build_opener(urllib.request.HTTPCookieProcessor(jar))

    def post(path, form):
        req = urllib.request.Request(base + path, data=urllib.parse.urlencode(form, doseq=True).encode(), method="POST",
                                     headers={"Content-Type": "application/x-www-form-urlencoded"})
        with web.open(req, timeout=60) as r:
            text = r.read()
        try:
            return json.loads(text)
        except ValueError:
            return text

    for _ in range(40):
        time.sleep(0.25)
        try:
            if post("/Login/Login", {"userName": "adam", "password": "glovebox-demo", "isPersistent": "true"}).get("success"):
                break
        except (OSError, AttributeError):
            pass
    post("/Admin/AddUser", {"userName": "sarah", "email": "sarah@example.com", "password": "tiguan-2018-demo", "isAdmin": "false", "vehicleIds": [str(ids[0])]})
    post("/Admin/AddUser", {"userName": "max", "email": "", "password": "tacoma-2009-demo", "isAdmin": "false", "vehicleIds": [str(ids[2])]})
    post("/Admin/Invite", {"email": "jamie@example.com", "send": "false"})
    post("/Admin/AddKey", {"name": "Home Assistant", "access": "editor"})
    post("/Admin/ServerAddress", {"address": "https://glovebox.example.com"})
    owner = call(base, "POST", "/api/app/signin", {"username": "adam", "password": "glovebox-demo", "device": "Adam's Pixel 9"})["token"]
    call(base, "POST", "/api/app/signin", {"username": "sarah", "password": "tiguan-2018-demo", "device": "Sarah's iPhone"})

    def with_key(method, path, key, body):
        req = urllib.request.Request(base + path, data=json.dumps(body).encode(), method=method, headers={"x-api-key": key, "Content-Type": "application/json"})
        with urllib.request.urlopen(req, timeout=60) as r:
            return json.loads(r.read())

    setup = with_key("POST", f"/api/app/canary/setup?vehicleId={ids[0]}", owner, {})
    now = int(time.time())
    with_key("POST", f"/api/canary/checkin?vehicleId={ids[0]}", setup["apiKey"],
             {"device": "canary-demo01", "name": "CANary-mo01", "fw": "0.10.0", "board": "wican-pro", "vin": "3VV2B7AX5JM012345",
              "odometer_km": 165790.0, "odometer_time": now, "battery_v": 12.6, "state": "off", "time": now, "tz_offset_min": -300, "link_code": "482913"})
    # debug mode on, and a report a phone sent
    with_key("POST", "/api/app/debug", owner, {"on": True})
    zipped = io.BytesIO()
    with zipfile.ZipFile(zipped, "w") as z:
        z.writestr("summary.md", "made up\n" * 200)
        z.writestr("timeline.log", os.urandom(180_000).hex())
    req = urllib.request.Request(base + "/api/app/debug/report", data=zipped.getvalue(), method="POST", headers={"x-api-key": owner, "Content-Type": "application/zip"})
    urllib.request.urlopen(req, timeout=60).read()
    time.sleep(1)


def main():
    if len(sys.argv) != 3:
        raise SystemExit(__doc__)
    base, out = sys.argv[1].rstrip("/"), Path(sys.argv[2])
    shoot(base, out, seed(base))


if __name__ == "__main__":
    main()
