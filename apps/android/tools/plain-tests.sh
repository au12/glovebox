#!/usr/bin/env bash
# Runs the app's plain JVM tests (parsers, wording, numbers, outbox, fuzzing) without Gradle's test task.
# For when Robolectric's runtime jar can't be downloaded (a rate-limited proxy): those tests need none of it.
#   tools/plain-tests.sh                 # after ./gradlew :app:compileDebugUnitTestKotlin
#   FUZZ_SECONDS=600 tools/plain-tests.sh
set -euo pipefail
cd "$(dirname "$0")/.."
jar() { find ~/.gradle/caches/modules-2 -name "$1" | grep -v sources | sort | tail -1; }
cp="app/build/tmp/kotlin-classes/debug:app/build/tmp/kotlin-classes/debugUnitTest"
for j in "kotlin-stdlib-2.*.jar" "kotlinx-coroutines-core-jvm-1.10*.jar" "json-20250517.jar" "junit-4.13.2.jar" "hamcrest-core-1.3.jar"; do cp="$cp:$(jar "$j")"; done
java -Dfuzz.seconds="${FUZZ_SECONDS:-8}" ${FUZZ_SEED:+-Dfuzz.seed=$FUZZ_SEED} -cp "$cp" org.junit.runner.JUnitCore \
  com.au12.glovebox.data.GarageParserTest com.au12.glovebox.data.DueTest com.au12.glovebox.data.GoalsTest com.au12.glovebox.data.MarkdownTest \
  com.au12.glovebox.data.DocumentNamesTest com.au12.glovebox.data.NumbersTest com.au12.glovebox.data.OutboxTest com.au12.glovebox.data.VinTest \
  com.au12.glovebox.data.FuzzTest com.au12.glovebox.canary.LinkCodecTest com.au12.glovebox.canary.CourierTest com.au12.glovebox.debug.TombstoneTest
