#!/usr/bin/env bash
set -euo pipefail
api="$1"
mkdir -p phase0-profile
test "$(adb shell getprop ro.build.version.sdk | tr -d '\r')" = "$api"
test "$(adb shell getprop ro.product.cpu.abi | tr -d '\r')" = "x86_64"
if adb shell pm list packages | grep -q 'package:com.google.android.gms'; then echo "Not the required AOSP default image"; exit 1; fi
adb shell wm size 1080x1920
adb shell wm density 420
adb shell settings put system font_scale 1.0
adb shell wm size | tee phase0-profile/screen.txt | grep -q '1080x1920'
adb shell wm density | tee -a phase0-profile/screen.txt | grep -q '420'
adb shell settings get system font_scale | tr -d '\r' | tee -a phase0-profile/screen.txt | grep -q '^1.0$'
adb shell getprop ro.build.fingerprint | tr -d '\r' > phase0-profile/fingerprint.txt
adb shell dumpsys display > phase0-profile/display.txt
adb shell getprop ro.build.version.sdk > phase0-profile/api.txt
# Read the installed package identity directly: launching a second emulator binary
# for --version can require shared audio libraries absent from headless runners.
test -s "$ANDROID_HOME/emulator/source.properties"
grep '^Pkg.Revision=' "$ANDROID_HOME/emulator/source.properties" | tee phase0-profile/emulator.txt
sha256sum "$ANDROID_HOME/emulator/source.properties" > phase0-profile/emulator-package-sha256.txt
sdkmanager --list_installed > phase0-profile/sdk.txt
sha256sum "$ANDROID_HOME/system-images/android-$api/default/x86_64/package.xml" > phase0-profile/image-package-sha256.txt
git rev-parse HEAD > phase0-profile/commit.txt
python3 - "$api" <<'PY'
import hashlib,json,sys
from pathlib import Path
p=json.loads(Path("lab/excellence/targets.json").read_text())["profiles"]["aosp-api"+sys.argv[1]]
data=json.dumps(p,sort_keys=True,separators=(",",":"),allow_nan=False).encode()
Path("phase0-profile/profile-sha256.txt").write_text(hashlib.sha256(data).hexdigest()+"\n")
PY
echo "AOSP API $api profile boot and configuration verified; no app performance claim"
