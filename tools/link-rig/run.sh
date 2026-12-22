#!/usr/bin/env bash
# The whole way of a drive, for real, without a car or a phone: CANary's engine (canary-sim from au12/CANary, playing
# a car that drives), the Android app's own link, courier and deliverer (its compiled classes), and this server.
# The Bluetooth in between is a socket that can be made slow, late, stalling and prone to drop.
#
#   tools/link-rig/run.sh SIM SERVER_DIR [scenario...]
#
#   SIM         path of canary-sim (cmake -S host -B build-host in au12/CANary)
#   SERVER_DIR  a published server (dotnet publish -c Release -o out)
#   scenario    clean | slow | drops | stalls | offline | restart | two-phones | bluetooth ...  (default: all)
#
# Build the app's classes first: apps/android $ ./gradlew :app:compileDebugUnitTestKotlin
# For the iPhone app instead, all of it but its screens: apps/ios/tools/check-app.sh OUT, then set RIG_APP=OUT
# ("bluetooth" switches the phone's Bluetooth off and on in the middle; only the iPhone's side can do that here)
set -uo pipefail
here="$(cd "$(dirname "$0")/../.." && pwd)"
sim="$1"; out="$(cd "$2" && pwd)"; shift 2
all=(clean slow drops stalls offline restart two-phones bluetooth)
[ $# -gt 0 ] && all=("$@")
work="${RIG_DIR:-$(mktemp -d /tmp/link-rig.XXXX)}"
port="${RIG_PORT:-8470}"
jar() { find ~/.gradle/caches/modules-2 -name "$1" | grep -v sources | sort -V | tail -1; }
cp="$here/apps/android/app/build/tmp/kotlin-classes/debug:$here/apps/android/app/build/tmp/kotlin-classes/debugUnitTest"
for j in "kotlin-stdlib-2.*.jar" "json-20250517.jar" "kotlinx-coroutines-core-jvm-1.10*.jar"; do cp="$cp:$(jar "$j")"; done
app=(java -cp "$cp" com.au12.glovebox.canary.LinkRig)
[ -n "${RIG_APP:-}" ] && app=("$RIG_APP")
pids=()
trap 'for p in "${pids[@]}"; do kill "$p" 2>/dev/null; done; wait 2>/dev/null' EXIT
wait_for() { for _ in $(seq 150); do curl -sf -m 2 "$1" >/dev/null 2>&1 && return 0; sleep 0.2; done; echo "never answered: $1"; return 1; }

# ── the server, empty, sign-in off, with one car and CANary on
rm -rf "$work"; mkdir -p "$work/server"; cp -r "$out/." "$work/server/"
(cd "$work/server" && exec ${DOTNET:-dotnet} CarCareTracker.dll --urls "http://127.0.0.1:$port") > "$work/server.log" 2>&1 & pids+=($!)
url="http://127.0.0.1:$port"
wait_for "$url/api/whoami" || { tail -20 "$work/server.log"; exit 1; }

fails=0
n=0
run() { # name, sim options, app options
  local name="$1" simopts="$2" appopts="$3" want="${4:-3}"
  n=$((n + 1))
  local http=$((port + 10 * n)) link=$((port + 10 * n + 1)) dir="$work/$name"
  curl -sf -X POST "$url/api/vehicles/add" -H 'Content-Type: application/json' -d "{\"year\":\"20$((10 + n))\",\"make\":\"Rig\",\"model\":\"$name\",\"licensePlate\":\"R$n\",\"fuelType\":\"Gasoline\"}" >/dev/null || echo "no car made"
  curl -sf -X POST "$url/Canary/SetEnabled" -d enabled=true >/dev/null
  mkdir -p "$dir"
  "$sim" --scenario worn --days "$want" --state "$dir/sim" --port "$http" --link "$link" --profiles "${RIG_PROFILES:?set RIG_PROFILES to au12/CANary/profiles}" \
    --web "${RIG_WEB:?set RIG_WEB to au12/CANary/firmware/web}" $simopts > "$dir/sim.log" 2>&1 &
  pids+=($!); local simpid=$!
  wait_for "http://127.0.0.1:$http/api/status" || return 1
  echo "── $name"
  if [ "$name" = restart ]; then ( sleep 4; kill -9 $simpid; sleep 1; "$sim" --scenario worn --days 0 --state "$dir/sim" --port "$http" --link "$link" --profiles "$RIG_PROFILES" --web "$RIG_WEB" $simopts >> "$dir/sim.log" 2>&1 & echo $! > "$dir/sim2.pid" ) & fi
  if [ "$name" = two-phones ]; then
    # the second phone joins once the first has paired, with the code Glovebox would have given it; both work at once
    appopts="$appopts shared=1"
    ( for _ in $(seq 100); do curl -s "http://127.0.0.1:$http/api/link" | grep -q '"phones":[1-9]' && break; sleep 0.1; done
    "${app[@]}" link=127.0.0.1:$link server=$url vehicle=$n dir="$dir/phone2" phone=SecondPhone key=secondphonekey012345 code="$(curl -s "http://127.0.0.1:$http/api/link" | sed 's/.*"code":"\([0-9]*\)".*/\1/')" shared=1 seconds="${RIG_SECONDS:-150}" trace=1 > "$dir/phone2.log" 2>&1 ) &
    local second=$!; pids+=($second)
  fi
  local waiting; waiting=$(curl -s "http://127.0.0.1:$http/api/trips" | grep -o '"id":"' | wc -l)
  "${app[@]}" link=127.0.0.1:$link server=$url vehicle=$n dir="$dir/phone" want="$waiting" seconds="${RIG_SECONDS:-150}" trace=1 $appopts 2>&1 | grep -v "Picked up" | tee "$dir/phone.log"
  local ok=${PIPESTATUS[0]}
  if [ "$name" = two-phones ]; then wait "$second"; grep -v "Picked up" "$dir/phone2.log" | sed 's/^/   second phone: /'; fi
  local there; there=$(ls "$work/server/data/canary/v$n/trips"/*.json 2>/dev/null | wc -l)
  local parts; parts=$(ls "$work/server/data/canary/v$n/trips"/*.part 2>/dev/null | wc -l)
  local left; left=$(curl -s "http://127.0.0.1:$http/api/outbox" | grep -o '"id":"' | wc -l)
  echo "   server has $there of $waiting drives, $parts half uploads; CANary still waits to hand over $left"
  if [ "$ok" != 0 ] || [ "$there" != "$waiting" ] || [ "$left" != 0 ]; then echo "   FAILED"; fails=$((fails + 1)); fi
  kill $simpid 2>/dev/null; [ -f "$dir/sim2.pid" ] && kill "$(cat "$dir/sim2.pid")" 2>/dev/null
}
for s in "${all[@]}"; do
  case "$s" in
    clean)      run clean "" "" 3 ;;
    slow)       run slow "--link-kbps 12 --link-latency 40" "" 2 ;;
    drops)      run drops "--link-kbps 60 --link-drop 3" "" 3 ;;
    stalls)     run stalls "--link-kbps 60 --link-stall 4000" "" 2 ;;
    offline)    run offline "--link-kbps 200" "offline=20" 2 ;;
    restart)    run restart "--link-kbps 40" "" 3 ;;
    two-phones) run two-phones "--link-kbps 80" "" 3 ;;
    bluetooth)  run bluetooth "--link-kbps 60" "bluetooth-off=6" 2 ;;
    *) echo "unknown scenario $s"; exit 2 ;;
  esac
done
echo
[ $fails = 0 ] && echo "link rig: all good" || echo "link rig: $fails failed (logs in $work)"
exit $fails
