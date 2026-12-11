#!/usr/bin/env bash
# Runs inside the emulator step: install both APKs, run the GPU display benchmark, pull its output.
set -euo pipefail
PKG=com.drivemate.android.mapzoom
mkdir -p results
adb install -r -t app/build/outputs/apk/debug/app-debug.apk
adb install -r -t app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb shell pm grant "$PKG" android.permission.ACCESS_FINE_LOCATION
adb shell pm grant "$PKG" android.permission.ACCESS_COARSE_LOCATION
adb shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS || true
adb shell cmd connectivity airplane-mode enable
adb shell svc wifi disable
adb shell svc data disable
adb logcat -c
set +e
timeout 2400 adb shell am instrument -w -r -e class com.drivemate.app.GpuEngineBenchmarkTest \
  "$PKG.test/androidx.test.runner.AndroidJUnitRunner" | tee results/instrumentation.txt
status=$?
set -e
adb logcat -d -s GpuBench:I > results/logcat.txt || true
adb pull "/sdcard/Android/data/$PKG/files" results/device-files || true
grep -h "GpuBench" results/logcat.txt | sed 's/^/BENCH_LOG /' | tail -400
grep -Eq 'OK \([0-9]+ tests?\)' results/instrumentation.txt || { echo "instrumentation did not pass (exit $status)"; tail -40 results/instrumentation.txt; exit 1; }
