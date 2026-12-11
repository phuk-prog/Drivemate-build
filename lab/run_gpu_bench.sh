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
python3 - <<'PY'
import glob, json
f = glob.glob("results/device-files/**/result.json", recursive=True)
if not f:
    print("SUMMARY no result.json found")
else:
    r = json.load(open(f[0]))
    print("SUMMARY machine speed before/after (ms, lower is faster):", r.get("machineMs"), r.get("machineMsAfter"))
    print("SUMMARY time to first roads (ms):", r.get("roadsAfterMs"))
    for name, d in r.get("pairedAB", {}).items():
        off, on, q = d["off"], d["on"], d["onOverOff"]
        print("SUMMARY %-10s improvements OFF -> ON | draw p50 %.1f -> %.1f ms | draw p95 %.1f -> %.1f ms | worst %.1f -> %.1f ms | gaps>50ms %d -> %d | fps %.1f -> %.1f"
              % (name, off["drawP50Ms"], on["drawP50Ms"], off["drawP95Ms"], on["drawP95Ms"], off["drawWorstMs"], on["drawWorstMs"],
                 off["gaps50"], on["gaps50"], off["glSubmissionFps"], on["glSubmissionFps"]))
        worse = [k for k in ("drawP50Ms", "drawP95Ms", "gaps50") if q[k] > 1.10 and on[k] - off[k] > 1.0]
        better = [k for k in ("drawP50Ms", "drawP95Ms", "gaps50") if q[k] < 0.90 and off[k] - on[k] > 1.0]
        print("SUMMARY %-10s verdict: %s" % (name, "WORSE on " + ",".join(worse) if worse else ("BETTER on " + ",".join(better) if better else "same within 10%")))
PY
grep -h "GpuBench" results/logcat.txt | sed 's/^/BENCH_LOG /' | tail -400
grep -Eq 'OK \([0-9]+ tests?\)' results/instrumentation.txt || { echo "instrumentation did not pass (exit $status)"; tail -40 results/instrumentation.txt; exit 1; }
