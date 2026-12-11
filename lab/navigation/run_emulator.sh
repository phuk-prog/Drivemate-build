#!/usr/bin/env bash
# Runs inside the emulator step: install both APKs, go offline, run the navigation lab test, pull its output.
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
adb logcat -b all -G 16M || true
adb logcat -c
set +e
# Heap probes (lab branch only): each in its own process
for t in manyRoutesPlain repeatTrips; do
  timeout 1500 adb shell am instrument -w -r -e class com.drivemate.app.HeapProbeTest#$t \
    "$PKG.test/androidx.test.runner.AndroidJUnitRunner" > results/probe_$t.txt 2>&1
  echo "probe $t exit $?"; tail -5 results/probe_$t.txt
done
adb logcat -d -s NavLab:I AndroidRuntime:E DriveLab:I > results/logcat_probes.txt || true
adb pull "/sdcard/Android/data/$PKG/files/navlab" results/ || true
if [ "${DIAG_ONLY:-1}" = "1" ]; then exit 0; fi
adb logcat -c
timeout 3000 adb shell am instrument -w -r -e class com.drivemate.app.NavLabDriveTest \
  "$PKG.test/androidx.test.runner.AndroidJUnitRunner" | tee results/instrumentation.txt
status=$?
set -e
adb logcat -d -s NavLab DriveLab:I > results/logcat.txt || true
adb pull "/sdcard/Android/data/$PKG/files/navlab" results/ || true
ls -l results
grep -Eq 'OK \([0-9]+ tests?\)' results/instrumentation.txt || { echo "instrumentation did not pass (exit $status)"; tail -40 results/instrumentation.txt; exit 1; }
test -s results/navlab/emulator.json
