#!/usr/bin/env bash
# The app's way to an OBD dongle without a phone: its pipe and native bridge with CANary's engine, against CANary's
# simulated dongle (canary-elm). After ./gradlew :app:compileDebugUnitTestKotlin.
#   tools/dongle-rig.sh /path/to/CANary
set -euo pipefail
canary=$(cd "${1:?usage: tools/dongle-rig.sh /path/to/CANary}" && pwd)
cd "$(dirname "$0")/.."
work=$(mktemp -d); trap 'kill $(jobs -p) 2>/dev/null || true; rm -rf "$work"' EXIT
jh=$(dirname "$(dirname "$(readlink -f "$(command -v javac)")")")
mkdir -p "$work/stub/android" "$work/lib"
printf '#include <stdio.h>\n#define ANDROID_LOG_ERROR 6\n#define ANDROID_LOG_INFO 4\n#define __android_log_print(l, t, ...) (void)fprintf(stderr, __VA_ARGS__)\n' > "$work/stub/android/log.h"
cpp=app/src/main/cpp
gcc -shared -fPIC -O1 -std=gnu11 -w -D_GNU_SOURCE -DCN_FW_VERSION="\"$(cat $cpp/canary_core/VERSION)-rig\"" -I"$jh/include" -I"$jh/include/linux" -I"$work/stub" \
  -I$cpp/canary_core/include -I$cpp/cJSON $cpp/canary_jni.c $cpp/phone_engine.c $cpp/canary_core/src/*.c $cpp/cJSON/cJSON.c -lm -lpthread -o "$work/lib/libcanary.so"
jar() { find ~/.gradle/caches/modules-2 -name "$1" | grep -v sources | sort | tail -1; }
cp="app/build/tmp/kotlin-classes/debug:app/build/tmp/kotlin-classes/debugUnitTest"
for j in "kotlin-stdlib-2.*.jar" "kotlinx-coroutines-core-jvm-1.10*.jar" "json-20250517.jar"; do cp="$cp:$(jar "$j")"; done
cp="$cp:${ANDROID_HOME:-/opt/android}/platforms/android-36/android.jar"
python3 - "$work" <<'P'
import json,glob,os,sys
o=[]
for f in sorted(glob.glob('app/src/main/assets/canary/profiles/*.json')):
    d=json.load(open(f)); o.append({'id':os.path.basename(f)[:-5],'name':d.get('name'),'description':d.get('description')})
os.makedirs(sys.argv[1]+'/profiles'); json.dump(o,open(sys.argv[1]+'/profiles/index.json','w'))
P
cp app/src/main/assets/canary/profiles/*.json "$work/profiles/"
run() { # name port profile args...
  local name=$1 port=$2 profile=$3; shift 3
  "$canary/build-host/canary-elm" --port "$port" "$@" > /dev/null 2>&1 &
  sleep 1
  echo "== $name"
  java -Djava.library.path="$work/lib" -cp "$cp" com.au12.glovebox.canary.DongleRig "$port" "$work/profiles" "$profile" app/src/main/assets/canary/dongles.json "$work/data-$port" 2>"$work/err" || { tail -20 "$work/err"; exit 1; }
}
run "a BMW, slow Bluetooth" 35101 bmw-435i-f3x --scenario bmw --latency 60 --speed 2
run "a Volkswagen through a clone" 35102 vw-tiguan-mk2 --scenario worn --latency 40 --clone 1 --speed 2
run "an older car on KWP2000" 35103 generic-obd2 --latency 40 --bus 5 --speed 2
