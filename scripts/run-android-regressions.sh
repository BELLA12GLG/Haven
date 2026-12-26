#!/usr/bin/env bash

set -euo pipefail
sudo chmod a+rw /dev/kvm
emulator="$ANDROID_HOME/emulator/emulator"
"$emulator" -accel-check
export ANDROID_USER_HOME="$RUNNER_TEMP/haven-android"
export ANDROID_AVD_HOME="$ANDROID_USER_HOME/avd"
mkdir -p "$ANDROID_AVD_HOME"
adb start-server
printf 'no\n' | avdmanager create avd --force --name haven-regression-test \
  --package "system-images;android-35;google_apis;x86_64" \
  --path "$ANDROID_AVD_HOME/haven-regression-test.avd"
if ! "$emulator" -list-avds | grep -Fx 'haven-regression-test' >/dev/null; then
  echo "::error::Android emulator could not find haven-regression-test in $ANDROID_AVD_HOME."
  exit 1
fi
export ANDROID_SERIAL=emulator-5554
emulator_log="$RUNNER_TEMP/haven-emulator.log"
"$emulator" -avd haven-regression-test -port 5554 -accel on \
  -no-window -no-audio -no-boot-anim -no-snapshot -gpu swiftshader \
  -feature -Vulkan > "$emulator_log" 2>&1 &
emulator_pid=$!
cleanup() {
  local status=$?
  if (( status != 0 )); then
    if [[ -f "$emulator_log" ]]; then tail -n 50 "$emulator_log"; fi
    timeout 5 adb devices -l || true
    timeout 10 adb logcat -b crash -d -t 100 || true
  fi
  kill "$emulator_pid" 2>/dev/null || true
}
trap cleanup EXIT

boot_started=$SECONDS
boot_timeout=480
until [[ "$(timeout 5 adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" == 1 ]] &&
  timeout 5 adb shell cmd package path android >/dev/null 2>&1; do
  if ! kill -0 "$emulator_pid" 2>/dev/null; then
    echo "::error::Android emulator exited before boot completed."
    exit 1
  fi
  if (( SECONDS - boot_started >= boot_timeout )); then
    echo "::error::Android emulator did not finish booting within ${boot_timeout} seconds."
    exit 1
  fi
  sleep 2
done
echo "Android emulator booted in $((SECONDS - boot_started)) seconds."
adb shell input keyevent 82
adb shell settings put global window_animation_scale 0
adb shell settings put global transition_animation_scale 0
adb shell settings put global animator_duration_scale 0
if bash ./gradlew --no-daemon connectedDebugAndroidTest; then
  result=0
else
  result=$?
fi
python3 - <<'REPORT'
from pathlib import Path
import xml.etree.ElementTree as ET

reports = sorted(Path("app/build/outputs/androidTest-results").rglob("TEST-*.xml"))
for path in reports:
    suite = ET.parse(path).getroot()
    print(f"{suite.get('name')}: tests={suite.get('tests')}, "
          f"failures={suite.get('failures')}, errors={suite.get('errors')}")
    for test in suite.iter("testcase"):
        for issue in list(test.findall("failure")) + list(test.findall("error")):
            print(f"{test.get('classname')}#{test.get('name')}: "
                  f"{issue.get('message', '')}")
            if issue.text:
                lines = issue.text.splitlines()
                print(lines[0][:400])
                for line in lines[1:]:
                    if "com.arcturus.haven." in line and line.lstrip().startswith("at "):
                        print(line.strip())
REPORT
exit "$result"
