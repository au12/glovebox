#!/usr/bin/env bash
# The whole way of a drive, for real, without a car or a phone: CANary's engine (canary-sim from au12/CANary, playing
# a car that drives), the Android app's own link, courier and deliverer (its compiled classes), and this server.
# The Bluetooth in between is a socket that can be made slow, late, stalling and prone to drop.
#
#   tools/link-rig/run.sh SIM SERVER_DIR [scenario...]
#
#   SIM         path of canary-sim (cmake -S host -B build-host in au12/CANary)
#   SERVER_DIR  a published server (dotnet publish -c Release -o out)
#   scenario    clean slow drops stalls offline restart bluetooth: a bad connection, one way or another
#               two-phones: the first phone has CANary, the second steps in when it is gone
#               take: the second phone is told to take over in the middle of a copy
#               new-car: a car that isn't in the garage, which is then added
#               moved: a CANary that is unplugged and put in another car, with drives of both waiting
#               no-vin: a car that gives no VIN, so its person says which one it is
#               (default: all)
#
# Build the app's classes first: apps/android $ ./gradlew :app:compileDebugUnitTestKotlin
# For the iPhone app instead, all of it but its screens: apps/ios/tools/check-app.sh OUT, then set RIG_APP=OUT
# ("bluetooth" switches the phone's Bluetooth off and on in the middle; only the iPhone's side can do that here)
#
# Against the release before, one side at a time: SIM or SERVER_DIR from its tag (a server before 0.14 also wants
# RIG_OLD_SERVER=1), the app with RIG_CLASSES (its build/tmp/kotlin-classes) or its own RIG_APP; RIG_SECOND_CLASSES and
# RIG_SECOND_APP for the second of two phones only, since a family rarely updates both at once (with RIG_OLD_PHONE=1 when
# either is from before 0.14: it doesn't say when it has CANary, so CANary's own count is taken). A canary-sim before 0.10
# is always the same CANary in the same car: RIG_VIN says which VIN that is, and only one scenario can run at a time.
set -uo pipefail
here="$(cd "$(dirname "$0")/../.." && pwd)"
sim="$1"; out="$(cd "$2" && pwd)"; shift 2
all=(clean slow drops stalls offline restart bluetooth two-phones take new-car moved no-vin)
[ $# -gt 0 ] && all=("$@")
work="${RIG_DIR:-$(mktemp -d /tmp/link-rig.XXXX)}"
port="${RIG_PORT:-8470}"
: "${RIG_PROFILES:?set RIG_PROFILES to au12/CANary/profiles}" "${RIG_WEB:?set RIG_WEB to au12/CANary/firmware/web}"
jar() { find ~/.gradle/caches/modules-2 -name "$1" | grep -v sources | sort -V | tail -1; }
jars=""
for j in "kotlin-stdlib-2.*.jar" "json-20250517.jar" "kotlinx-coroutines-core-jvm-1.10*.jar"; do jars="$jars:$(jar "$j")"; done
android() { app=(java -cp "$1/debug:$1/debugUnitTest$jars" com.au12.glovebox.canary.LinkRig); }
android "${RIG_CLASSES:-$here/apps/android/app/build/tmp/kotlin-classes}"
[ -n "${RIG_APP:-}" ] && app=("$RIG_APP")
pids=()
trap 'for p in "${pids[@]}"; do kill "$p" 2>/dev/null; done; wait 2>/dev/null' EXIT
wait_for() { for _ in $(seq 150); do curl -sf -m 2 "$1" >/dev/null 2>&1 && return 0; sleep 0.2; done; echo "never answered: $1"; return 1; }

# ── the server, empty, sign-in off, with CANary on
rm -rf "$work"; mkdir -p "$work/server"; cp -r "$out/." "$work/server/"
(cd "$work/server" && exec ${DOTNET:-dotnet} CarCareTracker.dll --urls "http://127.0.0.1:$port") > "$work/server.log" 2>&1 & pids+=($!)
url="http://127.0.0.1:$port"
wait_for "$url/api/whoami" || { tail -20 "$work/server.log"; exit 1; }
curl -sf -X POST "$url/Canary/SetEnabled" -d enabled=true >/dev/null

# ── the pieces
fails=0; n=0; cars=0; seconds="${RIG_SECONDS:-150}"
bad() { echo "   FAILED: $1"; fails=$((fails + 1)); }
vin() { # a VIN of its own for the n-th car, with the right check digit
  [ -n "${RIG_VIN:-}" ] && { echo "$RIG_VIN"; return; }
  python3 -c 'import sys
v="1RGTESTA0HA%06d"%int(sys.argv[1]); t=dict(zip("ABCDEFGHJKLMNPRSTUVWXYZ",[1,2,3,4,5,6,7,8,1,2,3,4,5,7,9,2,3,4,5,6,7,8,9])); w=[8,7,6,5,4,3,2,10,0,9,8,7,6,5,4,3,2]
d=sum((int(c) if c.isdigit() else t[c])*x for c,x in zip(v,w))%11; print(v[:8]+("X" if d==10 else str(d))+v[9:])' "$1"
}
add_car() { # name, VIN or nothing; its number in $car
  cars=$((cars + 1)); car=$cars
  curl -sf -X POST "$url/api/vehicles/add" -H 'Content-Type: application/json' -d "{\"year\":\"2017\",\"make\":\"Rig\",\"model\":\"$1\",\"licensePlate\":\"R$car\",\"fuelType\":\"Gasoline\"}" >/dev/null || echo "no car made"
  [ -z "$2" ] || [ -n "${RIG_OLD_SERVER:-}" ] || curl -sf -X PUT "$url/api/app/vehicles/$car/vin" -H 'Content-Type: application/json' -d "{\"vin\":\"$2\"}" >/dev/null || echo "its VIN wasn't saved"
}
start_sim() { # its options; its process in $simpid
  "$sim" --device "$device" --state "$dir/sim" --port "$http" --link "$link" --profiles "$RIG_PROFILES" --web "$RIG_WEB" "$@" >> "$dir/sim.log" 2>&1 &
  simpid=$!; pids+=("$simpid")
  wait_for "http://127.0.0.1:$http/api/status"
}
phone() { # folder, the app's options; prints what it says
  local d="$dir/$1"; shift; mkdir -p "$d"
  "${app[@]}" link=127.0.0.1:"$link" server="$url" dir="$d" seconds="$seconds" trace=1 ${RIG_OLD_SERVER:+old-server=1} "$@" 2>&1 | grep -v "Picked up" | tee "$d.log"
  return "${PIPESTATUS[0]}"
}
said() { curl -s "http://127.0.0.1:$http/api/$1"; }
count() { grep -o '"id":"' | wc -l; }
drives_in() { ls "$work/server/data/canary/$1/trips"/*.json 2>/dev/null | wc -l; }
halves() { find "$work/server/data/canary" -name '*.part' 2>/dev/null | wc -l; }
begin() { n=$((n + 1)); http=$((port + 10 * n)); link=$((port + 10 * n + 1)); dir="$work/$1"; device=$(printf 'canary-%06x' $((0xa10000 + n))); mkdir -p "$dir"; echo "── $1"; } # each has a CANary of its own
end() { # what should be where: pairs of folder and number
  local left; left=$(said outbox | count)
  while [ $# -gt 0 ]; do [ "$(drives_in "$1")" = "$2" ] || bad "$1 has $(drives_in "$1") drives, not $2"; shift 2; done
  [ "$(halves)" = 0 ] || bad "$(halves) half uploads left"
  [ "$left" = 0 ] || bad "CANary still waits to hand over $left"
  kill "$simpid" 2>/dev/null
}
never_two() { # CANary had one phone at a time: the stretches in which each said it had it don't overlap
  if [ -n "${RIG_OLD_PHONE:-}" ]; then
    local away; away=$(said link | python3 -c 'import json,sys; print(json.load(sys.stdin)["seat"]["turned_away"])')
    echo "   CANary turned a phone away $away times"
    [ "${away:-0}" -gt 0 ] || bad "CANary never told the second phone that it is taken"
    return
  fi
  python3 -c 'import sys
def had(f):
    t=[l.split() for l in open(f) if l.split()[:1] in (["HAS"],["LET"])]
    return [(int(a[1]),int(b[1])) for a,b in zip(t,t[1:]) if a[0]=="HAS" and b[0]=="LET"]
first,second=had(sys.argv[1]),had(sys.argv[2])
both=max([min(a[1],b[1])-max(a[0],b[0]) for a in first for b in second] or [0])
print("   the first had it %d times, the second %d times, both at once for %d ms at most" % (len(first),len(second),max(both,0)))
sys.exit(not first or not second or both>1500)' "$1" "$2" || bad "CANary had two phones at once, or one never had it"
}

# ── the scenarios
plain() { # name, days of driving, the simulator's options, the app's options
  begin "$1"; add_car "$1" "$(vin $((cars + 1)))"
  start_sim --scenario worn --days "$2" --vin "$(vin "$car")" $3 || return
  local waiting; waiting=$(said trips | count)
  if [ "$1" = restart ]; then ( sleep 4; kill -9 "$simpid"; sleep 1; "$sim" --device "$device" --scenario worn --days 0 --vin "$(vin "$car")" --state "$dir/sim" --port "$http" --link "$link" --profiles "$RIG_PROFILES" --web "$RIG_WEB" $3 >> "$dir/sim.log" 2>&1 & echo $! > "$dir/sim2.pid" ) & fi
  phone phone vehicle="$car" want="$waiting" $4 || bad "the phone wasn't done"
  [ -f "$dir/sim2.pid" ] && simpid=$(cat "$dir/sim2.pid") && pids+=("$simpid")
  end "v$car" "$waiting"
}
code() { said link | sed 's/.*"code":"\([0-9]*\)".*/\1/'; }
paired() { for _ in $(seq 150); do said link | grep -q '"phones":[1-9]' && return; sleep 0.1; done; }
two() { # name, the simulator's options, the second phone's options, the first one's
  begin "$1"; add_car "$1" "$(vin $((cars + 1)))"
  start_sim --scenario worn --days 3 --vin "$(vin "$car")" $2 || return
  local waiting; waiting=$(said trips | count)
  # the second phone joins once the first has paired, with the code Glovebox would have given it
  ( [ -n "${RIG_SECOND_CLASSES:-}" ] && android "$RIG_SECOND_CLASSES"; [ -n "${RIG_SECOND_APP:-}" ] && app=("$RIG_SECOND_APP")
    paired; phone second vehicle="$car" phone=SecondPhone key=secondphonekey012345 code="$(code)" shared=1 $3 > "$dir/second.out" ) & local second=$!
  phone first vehicle="$car" shared=1 $4 || bad "the first phone wasn't done"
  wait "$second" || bad "the second phone wasn't done"
  sed 's/^/   second phone: /' "$dir/second.out"
  never_two "$dir/first.log" "$dir/second.log"
  end "v$car" "$waiting"
}
new_car() {
  begin new-car
  start_sim --scenario worn --days 2 --vin "$(vin 900)" || return
  local waiting; waiting=$(said trips | count)
  phone phone want="$waiting" add=1 || bad "the phone wasn't done"
  if [ -z "${RIG_APP:-}" ]; then # the iPhone's program adds it itself, as its app does
    local found; found=$(curl -s "$url/api/app/sync" | python3 -c 'import json,sys; c=json.load(sys.stdin)["newCars"][0]; print(json.dumps({"year":c["year"] or 2017,"make":c["make"] or "Rig","model":c["model"] or "Found","vin":c["vin"],"fuelType":"Gasoline","newCar":c["id"]}))')
    echo "   Glovebox offers: $found"
    curl -sf -X POST "$url/api/app/vehicles" -H 'Content-Type: application/json' -d "$found" | sed 's/^/   added: /'; echo
  fi
  cars=$((cars + 1))
  end "v$cars" "$waiting" new/1 0
}
moved() {
  begin moved; add_car first "$(vin $((cars + 1)))"; local a=$car; add_car second "$(vin $((cars + 1)))"; local b=$car
  start_sim --scenario worn --days 2 --vin "$(vin "$a")" || return
  local from_a; from_a=$(said trips | count)
  sleep 1; kill -9 "$simpid"; wait "$simpid" 2>/dev/null
  start_sim --scenario worn --days 1 --vin "$(vin "$b")" --unplugged 1 --odometer 42000 || return
  local both; both=$(said trips | count)
  echo "   $from_a drives in the first car, then $((both - from_a)) in the second"
  phone phone want="$both" || bad "the phone wasn't done"
  end "v$a" "$from_a" "v$b" $((both - from_a))
}
no_vin() {
  begin no-vin; add_car no-vin ""
  start_sim --scenario worn --days 2 --vin none || return
  local waiting; waiting=$(said trips | count)
  phone phone vehicle="$car" pick=1 want="$waiting" || bad "the phone wasn't done"
  end "v$car" "$waiting"
}
for s in "${all[@]}"; do
  case "$s" in
    clean)      plain clean 3 "" "" ;;
    slow)       plain slow 2 "--link-kbps 12 --link-latency 40" "" ;;
    drops)      plain drops 3 "--link-kbps 60 --link-drop 3" "" ;;
    stalls)     plain stalls 2 "--link-kbps 60 --link-stall 4000" "" ;;
    offline)    plain offline 2 "--link-kbps 200" "offline=20" ;;
    restart)    plain restart 3 "--link-kbps 40" "" ;;
    bluetooth)  plain bluetooth 2 "--link-kbps 60" "bluetooth-off=6" ;;
    two-phones) two two-phones "--link-kbps 80" "again=5" "" ;;
    take)       two take "--link-kbps 25" "take=3" "again=5" ;;
    new-car)    new_car ;;
    moved)      moved ;;
    no-vin)     no_vin ;;
    *) echo "unknown scenario $s"; exit 2 ;;
  esac
done
echo
[ $fails = 0 ] && echo "link rig: all good" || echo "link rig: $fails failed (logs in $work)"
exit $fails
