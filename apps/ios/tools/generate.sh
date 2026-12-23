#!/bin/sh
# Makes Glovebox.xcodeproj from project.yml (it isn't kept in the repo), with XcodeGen's own release: Homebrew has no
# build for Intel Macs any more and takes nine minutes to make one.
set -eu
cd "$(dirname "$0")/.."
version=2.49.1
sha256=85a9fc411a8d0c1679093b9cd56f6cc4d6b360758eb8a0819cc730e10730f63b
dir="${RUNNER_TEMP:-${TMPDIR:-/tmp}}/xcodegen-$version"
if [ ! -x "$dir/xcodegen/bin/xcodegen" ]; then
  mkdir -p "$dir"
  curl -fsSL --retry 5 -o "$dir/xcodegen.zip" "https://github.com/yonaskolb/XcodeGen/releases/download/$version/xcodegen.zip"
  echo "$sha256  $dir/xcodegen.zip" | shasum -a 256 -c -
  unzip -q -o "$dir/xcodegen.zip" -d "$dir"
fi
"$dir/xcodegen/bin/xcodegen" generate
