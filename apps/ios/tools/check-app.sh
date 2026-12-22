#!/usr/bin/env bash
# Compiles the iPhone app's code without its screens on Linux: the Bluetooth link, the courier's rounds, the server
# client, settings, debug mode and reports, against stand-ins for Apple's frameworks (stand-ins/). What comes out is
# that part of the app as a program, with a socket to CANary's simulator in place of the radio:
#
#   apps/ios/tools/check-app.sh OUT                      build it
#   RIG_APP=OUT tools/link-rig/run.sh SIM SERVER_DIR     let it bring drives from the simulator to a real server
#
# Needs a Swift toolchain (download.swift.org): SWIFT=/path/to/swift. The screens are compiled by CI only.
set -euo pipefail
here="$(cd "$(dirname "$0")/.." && pwd)"
work="${APP_DIR:-$(mktemp -d /tmp/glovebox-app.XXXX)}"
rm -rf "$work/Sources"
mkdir -p "$work/Sources/App" "$work/Sources/CoreBluetooth" "$work/Sources/UIKit"
ln -s "$here/tools/stand-ins/CoreBluetooth.swift" "$work/Sources/CoreBluetooth/"
ln -s "$here/tools/stand-ins/UIKit.swift" "$work/Sources/UIKit/"
ln -s "$here/tools/stand-ins/Others.swift" "$here/../../tools/link-rig/AppRig.swift" "$work/Sources/App/"
# CANary's engine, the same C as in the app
cpp="$here/../android/app/src/main/cpp"
mkdir -p "$work/Sources/CanaryEngine/include"
cp "$cpp/phone_engine.c" "$cpp"/canary_core/src/*.c "$cpp/cJSON/cJSON.c" "$work/Sources/CanaryEngine/"
cp -r "$cpp/canary_core/src/third_party" "$work/Sources/CanaryEngine/"
cp "$cpp/phone_engine.h" "$work/Sources/CanaryEngine/include/"
printf 'module CanaryEngine { header "phone_engine.h" export * }\n' > "$work/Sources/CanaryEngine/include/module.modulemap"
grep -L "import SwiftUI\|import WebKit\|import AppIntents\|UIActivityViewController" "$here"/Glovebox/Sources/*.swift | while read -r f; do ln -s "$f" "$work/Sources/App/"; done
empty=(AVFoundation BackgroundTasks Network MetricKit OSLog Security UserNotifications)
targets=""; names=""
for m in "${empty[@]}"; do mkdir -p "$work/Sources/$m"; echo "// empty: see stand-ins/Others.swift" > "$work/Sources/$m/$m.swift"; targets+=".target(name: \"$m\"), "; names+="\"$m\", "; done
cat > "$work/Package.swift" <<P
// swift-tools-version:5.9
import PackageDescription
let package = Package(name: "App", targets: [.target(name: "CoreBluetooth"), .target(name: "UIKit"), $targets
    .target(name: "CanaryEngine", exclude: ["third_party"], cSettings: [.unsafeFlags(["-w", "-O2", "-std=gnu11", "-I$cpp/canary_core/include", "-I$cpp/cJSON", "-include", "$cpp/canary_version.h"])]),
    .executableTarget(name: "App", dependencies: ["CoreBluetooth", "UIKit", "CanaryEngine", $names])])
P
cd "$work"
"${SWIFT:-swift}" build -c "${CONFIG:-debug}"
[ $# -gt 0 ] && cp "$("${SWIFT:-swift}" build -c "${CONFIG:-debug}" --show-bin-path)/App" "$1"
