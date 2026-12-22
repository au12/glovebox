#!/usr/bin/env bash
# The iPhone app with an OBD dongle, without a car or a phone: its Bluetooth, its engine and its logic (check-app.sh),
# against CANary's simulated dongle (canary-elm) and this server.
#   apps/ios/tools/check-app.sh /tmp/ios-app && tools/link-rig/dongle.sh /tmp/ios-app /path/to/CANary SERVER_DIR [scenario...]
# The Android app's side of the same: apps/android/tools/dongle-rig.sh
set -uo pipefail
here="$(cd "$(dirname "$0")/../.." && pwd)"
app="$1"; canary="$(cd "$2" && pwd)"; out="$(cd "$3" && pwd)"; shift 3
all=(bmw clone itself)
[ $# -gt 0 ] && all=("$@")
work="${RIG_DIR:-$(mktemp -d /tmp/dongle-rig.XXXX)}"
port="${RIG_PORT:-8490}"
pids=()
trap 'for p in "${pids[@]}"; do kill "$p" 2>/dev/null; done; wait 2>/dev/null' EXIT
mkdir -p "$work/server"; cp -r "$out/." "$work/server/"
(cd "$work/server" && exec ${DOTNET:-dotnet} CarCareTracker.dll --urls "http://127.0.0.1:$port") > "$work/server.log" 2>&1 & pids+=($!)
url="http://127.0.0.1:$port"
for _ in $(seq 150); do curl -sf -m 2 "$url/api/whoami" >/dev/null 2>&1 && break; sleep 0.2; done
curl -sf -X POST "$url/Canary/SetEnabled" -d enabled=true >/dev/null
fails=0; n=0
run() { # name, the profile it should find, canary-elm's options, the app's options
  local name="$1" expect="$2" elm="$3" opts="$4"
  n=$((n + 1))
  local p=$((port + n))
  curl -sf -X POST "$url/api/vehicles/add" -H 'Content-Type: application/json' -d "{\"year\":\"20$((10 + n))\",\"make\":\"Rig\",\"model\":\"$name\",\"licensePlate\":\"D$n\",\"fuelType\":\"Gasoline\"}" >/dev/null || echo "no car made"
  "$canary/build-host/canary-elm" --port $p $elm > /dev/null 2>&1 & pids+=($!)
  sleep 0.5
  echo "── $name"
  mkdir -p "$work/$name"
  "$app" dongle=127.0.0.1:$p server=$url vehicle=$n dir="$work/$name" expect=$expect known="$canary/dongles/known.json" profiles="$canary/profiles" $opts 2>&1 | tee "$work/$name.log"
  [ "${PIPESTATUS[0]}" = 0 ] || fails=$((fails + 1))
}
for s in "${all[@]}"; do case "$s" in
  bmw) run bmw bmw-435i-f3x "--scenario bmw --latency 40 --minutes 3 --speed 2" "" ;;
  clone) run clone vw-tiguan-mk2 "--scenario worn --latency 40 --minutes 3 --speed 2 --clone 1" "name=OBDII" ;;
  itself) run itself vw-tiguan-mk2 "--scenario worn --latency 30 --minutes 3 --speed 2" "wait=1" ;; # nobody says the phone is in the car
  *) echo "no such scenario: $s"; fails=$((fails + 1)) ;;
esac; done
echo; [ $fails = 0 ] && echo "all well ($work)" || echo "$fails failed ($work)"
exit $fails
