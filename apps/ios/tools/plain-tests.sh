#!/usr/bin/env bash
# Runs the tests of the app's parts without UI or Bluetooth (the link, the courier, the parsers) with a Swift toolchain
# from download.swift.org, on Linux too. CI runs the same tests on a simulator.
#   apps/ios/tools/plain-tests.sh [swift test options, such as --filter CourierTests]
set -euo pipefail
here="$(cd "$(dirname "$0")/.." && pwd)"
work="${PLAIN_DIR:-$(mktemp -d /tmp/glovebox-swift.XXXX)}"
mkdir -p "$work/Sources/Plain" "$work/Tests/PlainTests"
# the files the test target of project.yml lists; the tests are compiled together with them, as there
for f in $(sed -n '/GloveboxTests:/,/settings:/s#.*path: Glovebox/Sources/\(.*\.swift\)#\1#p' "$here/project.yml"); do ln -sf "$here/Glovebox/Sources/$f" "$work/Tests/PlainTests/$f"; done
for f in "$here"/GloveboxTests/*.swift; do ln -sf "$f" "$work/Tests/PlainTests/"; done
echo "" > "$work/Sources/Plain/Plain.swift"
cat > "$work/Package.swift" <<'P'
// swift-tools-version:5.9
import PackageDescription
let package = Package(name: "Plain", targets: [.target(name: "Plain"), .testTarget(name: "PlainTests", dependencies: ["Plain"])])
P
cd "$work" && exec "${SWIFT:-swift}" test "$@"
