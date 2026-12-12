#!/usr/bin/env bash
set -uo pipefail

api="$1"
mkdir -p phase0-app-smoke
echo "API $api; Wi-Fi and cellular data disabled; app launcher instrumentation only" > "phase0-app-smoke/device-state.txt"
adb shell svc wifi disable
adb shell svc data disable

set +e
./gradlew --no-daemon :app:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=com.drivemate.app.Phase0AppLaunchSmokeTest
test_status=$?
set -e

# Preserve the actual instrumentation failure in Actions logs and the uploaded artifact.
for results in app/build/outputs/androidTest-results/connected app/build/reports/androidTests/connected/debug; do
  if [ -d "$results" ]; then
    find "$results" -type f -name '*.xml' -print -exec cat {} \;
  fi
done
if [ "$test_status" -ne 0 ]; then
  exit "$test_status"
fi

echo "API $api launcher activity opened and attached" > "phase0-app-smoke/result.txt"
