#!/usr/bin/env bash
# Builds the iPhone app's side of the rig: its link, courier and deliverer with a socket in place of Bluetooth.
#   tools/link-rig/build-swift.sh OUT      then: RIG_APP=OUT tools/link-rig/run.sh SIM SERVER_DIR
set -euo pipefail
here="$(cd "$(dirname "$0")/../.." && pwd)"
s="$here/apps/ios/Glovebox/Sources"
exec "${SWIFTC:-swiftc}" -swift-version 5 -O -parse-as-library -o "$1" "$here/tools/link-rig/LinkRig.swift" \
  "$s"/{Trace,LinkCodec,LinkSession,CourierStore,Courier,Deliverer,VinGuess,DeviceTrace}.swift
