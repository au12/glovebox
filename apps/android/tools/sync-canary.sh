#!/bin/sh
# Copies CANary's engine, its vehicle profiles and its device pages into the phone apps.
#   tools/sync-canary.sh /path/to/CANary
# The apps run the same engine as the WiCAN Pro, with an OBD dongle doing the talking. The iPhone app uses the same
# copy (apps/ios/project.yml).
# Run it from apps/android after changing the engine in au12/CANary, then commit the result here.
set -eu
src=${1:?usage: tools/sync-canary.sh /path/to/CANary}
here=$(cd "$(dirname "$0")/.." && pwd)
cpp="$here/app/src/main/cpp"
assets="$here/app/src/main/assets/canary"
core="$src/firmware/components/canary_core"
[ -f "$core/include/canary/core.h" ] || { echo "no CANary engine at $src" >&2; exit 1; }

rm -rf "$cpp/canary_core" "$cpp/cJSON" "$assets"
mkdir -p "$cpp/canary_core/include/canary" "$cpp/canary_core/src" "$cpp/cJSON" "$assets/profiles" "$assets/web"
cp "$core/include/canary/core.h" "$cpp/canary_core/include/canary/"
cp "$core"/src/*.c "$cpp/canary_core/src/"
[ -d "$core/src/third_party" ] && cp -r "$core/src/third_party" "$cpp/canary_core/src/" # sdefl, for packed uploads
cp "$src/host/third_party/cJSON/cJSON.c" "$src/host/third_party/cJSON/cJSON.h" "$src/host/third_party/cJSON/LICENSE" "$cpp/cJSON/"
cp "$src/LICENSE" "$cpp/canary_core/LICENSE"
tr -d '[:space:]' < "$src/firmware/version.txt" > "$cpp/canary_core/VERSION"
printf '/* Made by tools/sync-canary.sh, for the iPhone app: its build has no other way to read the VERSION file. */\n#define CN_FW_VERSION "%s-app"\n' "$(cat "$cpp/canary_core/VERSION")" > "$cpp/canary_version.h"
(cd "$src" && git rev-parse HEAD 2>/dev/null || echo unknown) > "$cpp/canary_core/COMMIT"
cp "$src"/profiles/*.json "$assets/profiles/"
cp "$src/dongles/known.json" "$assets/dongles.json"
cp -r "$src"/firmware/web/. "$assets/web/"
echo "CANary $(cat "$cpp/canary_core/VERSION") ($(cut -c1-7 "$cpp/canary_core/COMMIT")): $(ls "$assets/profiles" | wc -l) profiles"
