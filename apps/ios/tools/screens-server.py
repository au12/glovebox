#!/usr/bin/env python3
"""A made-up Glovebox server for pictures of the iPhone app (GloveboxScreens, .github/workflows/screens.yml):
a garage with two cars, a CANary that has been in both, and a car that isn't in the garage yet.

    python3 apps/ios/tools/screens-server.py 8377
"""
import json
import sys
import time
from datetime import date, timedelta
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import parse_qs, urlparse

BMW, TIGUAN, TRUCK = "WBA4B3C57GG000001", "3VV2B7AX5JM012345", "1FTFW1E51NFA00001"
COUPE, SUV = "2016 BMW 435i xDrive Gran Coupe", "2018 Volkswagen Tiguan"
NOW = int(time.time())
phone = "iPhone 0a1"


def day(n):
    return (date.today() + timedelta(days=n)).isoformat()


def due(id, text, status, days=None, miles=None, at=None, progress=0.5, estimated=None):
    return {"id": id, "description": text, "urgency": {"overdue": "PastDue", "soon": "Urgent"}.get(status, "NotUrgent"), "status": status,
            "dueDate": day(days) if days is not None else None, "dueOdometer": at, "dueDays": days or 0, "dueDistance": miles or 0,
            "estimatedDays": days if days is not None else estimated, "notes": "", "recurring": True, "progress": progress, "headsUpMark": 0.7}


def device(id, miles):
    return {"id": id, "name": "CANary", "linkCode": "482913", "firmware": "0.10.0", "seenAt": NOW - 1800, "odometer": miles, "odometerAt": NOW - 1900, "recordsOdometer": True}


def garage():
    return {
        "version": "3f2a9c01aa77b0de",
        "server": {"glovebox": "0.14.0", "canary": True, "canaryByVin": True, "locale": "en-US", "currency": "$"},
        "account": {"name": "alex", "permissions": ["View", "Edit"], "sections": [], "hideCosts": False},
        "canaryPhones": [{"phone": phone, "driver": "Alex"}],
        "newCars": [{"id": 3, "vin": TRUCK, "name": "2022 Ford F-150", "year": 2022, "make": "Ford", "model": "F-150", "fuelType": "Gasoline", "details": "SuperCrew, Pickup, 5.0 L, 8 cylinders",
                     "device": "canary-demo02", "deviceName": "CANary", "since": NOW - 86400, "seenAt": NOW - 3600, "drives": 2, "near": None}],
        "canaries": [{"device": "canary-demo01", "name": "CANary", "firmware": "0.10.0", "vehicleId": 1, "newCar": 0, "vin": BMW, "seenAt": NOW - 1800, "unsure": False, "stays": [
            {"vehicleId": 1, "car": COUPE, "vin": BMW, "from": NOW - 11 * 86400, "to": 0, "how": "vin", "by": ""},
            {"vehicleId": 2, "car": SUV, "vin": TIGUAN, "from": NOW - 90 * 86400, "to": NOW - 11 * 86400, "how": "setup", "by": "alex"}]}],
        "vehicles": [
            {"id": 1, "vin": BMW, "year": 2016, "make": "BMW", "model": "435i xDrive Gran Coupe", "plate": "", "identifier": "GBX 435", "image": None, "odometer": 61207, "odometerUnit": "mi",
             "odometerDate": day(-1), "dailyDistance": 31.5, "usesHours": False, "canEdit": True, "canDelete": False, "canary": True, "canaryDevice": device("canary-demo01", 61236), "electric": False, "tags": [],
             "due": [due(2, "Registration", "overdue", days=-16, progress=1.0), due(4, "Oil service (counted by the car)", "soon", miles=1988, at=63195, progress=0.8, estimated=63),
                     due(5, "Brake fluid", "ok", days=166, progress=0.55)],
             "notes": [{"id": 7, "title": "Tire sizes", "text": "Front **225/40R19**, rear **255/35R19**", "pinned": True, "files": [], "tags": ["tires"]}], "documents": [],
             "history": [{"kind": "service", "recordId": 12, "date": day(-50), "odometer": 60900, "description": "Brake pads and rotors", "cost": 612.40, "files": 0},
                         {"kind": "service", "recordId": 11, "date": day(-124), "odometer": 57110, "description": "Oil service", "cost": 148.00, "files": 0}],
             "counts": {"reminder": 3, "service": 2, "repair": 0, "upgrade": 1, "fuel": 24, "odometer": 40, "tax": 1, "note": 1, "plan": 2, "supply": 3, "equipment": 1, "inspection": 0},
             "stats": {"fuelEconomy": "24.1", "fuelEconomyUnit": "mpg", "lastFuelDate": day(-4), "openPlans": 2, "costThisYear": 2314.85, "costTotal": 6120.10, "costPerDistance": 0.11}, "fillUps": [], "recalls": []},
            {"id": 2, "vin": TIGUAN, "year": 2018, "make": "Volkswagen", "model": "Tiguan", "plate": "", "identifier": "KLM-4821", "image": None, "odometer": 48120, "odometerUnit": "mi",
             "odometerDate": day(0), "usesHours": False, "canEdit": True, "canary": True, "canaryDevice": device("canary-demo07", 48120), "dailyDistance": 22.0,
             "due": [due(9, "Tire rotation", "info", miles=1880, at=50000, progress=0.75, estimated=85)], "notes": [], "documents": [], "history": [], "counts": {}, "stats": {}}]}


class Server(BaseHTTPRequestHandler):
    def answer(self, status, body):
        data = json.dumps(body).encode()
        self.send_response(status)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def do_GET(self):
        global phone
        at = urlparse(self.path)
        if at.path == "/this-is":  # the phone says what it calls itself, so that it has a driver
            phone = parse_qs(at.query).get("phone", [phone])[0]
            return self.answer(200, {"ok": True})
        if at.path == "/api/app/sync":
            return self.answer(200, garage())
        if at.path.startswith("/api/app/vin/"):
            return self.answer(200, {"ok": True, "vin": TRUCK, "whole": True, "checkDigit": True, "year": 2022, "make": "Ford", "model": "F-150", "fuelType": "Gasoline",
                                     "details": "SuperCrew, Pickup, 5.0 L, 8 cylinders", "source": "nhtsa", "vehicle": None})
        if at.path == "/api/app/canary/status":
            return self.answer(200, {"ok": True, "enabled": True, "canEnable": False, "serverTime": int(time.time()),
                                     "device": {"id": "canary-demo01", "name": "CANary", "drives": 47, "seenAt": NOW - 1800, "driveIds": []}})
        self.answer(404, {"ok": False, "error": "Not in this made-up server."})

    def do_POST(self):
        self.rfile.read(int(self.headers.get("Content-Length") or 0))
        self.answer(503, {"ok": False, "error": "This server only shows a garage."})

    do_PUT = do_POST

    def log_message(self, *_):
        pass


if __name__ == "__main__":
    ThreadingHTTPServer(("127.0.0.1", int(sys.argv[1]) if len(sys.argv) > 1 else 8377), Server).serve_forever()
