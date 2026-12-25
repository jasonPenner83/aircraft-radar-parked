#!/usr/bin/env bash
# Signs in on the phone screen of the emulator, then opens the app on a second screen like the truck's and checks
# that the dashboard gets 800 x 480 CSS pixels there.
set -euo pipefail

APP=io.homeassistant.companion.android.truck
ACTIVITY=io.homeassistant.companion.android.launch.LaunchActivity

screenshot() {
  adb exec-out screencap -p > "$1.png"
  convert "$1.png" -resize 720x1600 -quality 60 "$1.jpg"
  echo "BEGIN $1.jpg"; base64 -w 0 "$1.jpg"; echo; echo "END $1.jpg"
}

on_exit() {
  status=$?
  if [ $status -ne 0 ]; then
    screenshot failure || true
    adb shell uiautomator dump /sdcard/window.xml >/dev/null || true
    adb exec-out cat /sdcard/window.xml | grep -oE '(text|content-desc)="[^"]+"' || true
    docker logs --tail 200 ha 2>&1 | grep -v size.txt | cut -c1-250 || true
    adb logcat -d | grep -E "AndroidRuntime|FATAL|FrontendUrlManager|FrontendViewModel" | tail -40 || true
  fi
  exit $status
}
trap on_exit EXIT

# wait_for_size <regex>: waits until the dashboard, loaded after this call, reports a matching size
wait_for_size() {
  local since; since=$(date -u +%Y-%m-%dT%H:%M:%SZ)
  for _ in $(seq 1 60); do
    if docker logs --since "$since" ha 2>&1 | grep -oE 'size=[0-9]+x[0-9]+' | tail -1 | grep -E "^size=$1\$"; then return; fi
    sleep 2
  done
  echo "::error::No dashboard size matching $1. Seen: $(docker logs --since "$since" ha 2>&1 | grep -oE 'size=[0-9x]+' | sort | uniq -c | xargs)"
  return 1
}

# The emulator's own launcher hangs while it starts, and its "isn't responding" dialog covers the app. Let it settle,
# hide later dialogs, and stop the launcher to close one that already shows.
adb shell settings put global hide_error_dialogs 1
sleep 20
adb shell am force-stop com.google.android.apps.nexuslauncher
adb install -r out/HA-Truck-x86_64.apk

mkdir -p flows/subflows
cp ha-truck/test/onboarding.yaml flows/
for flow in enter-address login; do
  sed "s/^appId: .*/appId: $APP/" "upstream/.maestro/subflows/$flow.yaml" > "flows/subflows/$flow.yaml"
done
maestro test -e HOME_ASSISTANT_URL=http://10.0.2.2:8123 -e HOME_ASSISTANT_USERNAME=citest \
  -e 'HOME_ASSISTANT_PASSWORD=h7jk99&U' flows/onboarding.yaml

echo "Phone screen: opens the car dashboard at the normal phone scale"
wait_for_size '[0-9]+x[0-9]+'
screenshot phone

for density in 160 140 213; do
  echo "Car screen at $density dpi"
  adb shell am force-stop "$APP"
  adb shell settings put global overlay_display_devices none
  sleep 3
  adb shell settings put global overlay_display_devices "800x480/$density"
  sleep 5
  display=$(adb shell dumpsys display | grep -oE 'mDisplayId=[0-9]+' | cut -d= -f2 | sort -n | tail -1)
  [ "$display" -gt 0 ]
  adb shell am start --display "$display" -a android.intent.action.MAIN -n "$APP/$ACTIVITY"
  # Chromium rounds a fraction of a pixel up at densities other than 160
  wait_for_size '80[01]x48[01]'
  screenshot "car-$density"
done
