#!/bin/bash
# Runs Awake on an emulator and checks the one thing it's for: the screen stays on when asked to, and sleeps when not.
P=dev.awake; mkdir -p tryout
shot() { adb exec-out screencap -p > "tryout/$1.png"; echo "SHOT $1 $(python3 -c "import base64,sys; print(base64.b64encode(open('tryout/$1.png','rb').read()).decode())")"; }
fail() { echo "Missing: $1"; shot failed; adb shell dumpsys window | grep -E 'mCurrentFocus|mFocusedApp'
  adb logcat -d -s AndroidRuntime ActivityManager Awake AwakeService | grep -vE 'freez|frozen' | tail -60; exit 1; }
find_text() { # Prints the middle of whatever shows this text.
  adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1; adb shell cat /sdcard/ui.xml > tryout/ui.xml
  python3 - "$1" <<'P'
import re, sys
m = re.search(r'text="%s"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]' % re.escape(sys.argv[1]), open('tryout/ui.xml', errors='ignore').read())
if m: a = [int(x) for x in m.groups()]; print((a[0] + a[2]) // 2, (a[1] + a[3]) // 2)
P
}
# A slow emulator's own apps can freeze, and Android's message about it covers Awake. Awake itself freezing is a failure.
unblock() {
  grep -q 'responding' tryout/ui.xml || return 0
  grep -qE 'text="Awake (isn|keeps)' tryout/ui.xml && { echo "Awake isn't responding" >&2; return 1; }
  local at; at=$(find_text "Wait"); echo "(Another app isn't responding: tapping Wait)" >&2; [ -n "$at" ] && adb shell input tap $at; return 0
}
wait_text() { local at n; for n in 1 2 3 4 5 6 7 8; do at=$(find_text "$1"); [ -n "$at" ] && { echo "$at"; return 0; }; unblock || return 1; sleep 3; done; return 1; }
# Taps the button saying $1 until it says $2. Again only while it still says $1: a frozen emulator can lose a tap.
press() {
  local at n
  for n in 1 2 3; do
    at=$(wait_text "$1") || return 1
    [ $n = 1 ] || echo "(Tap $((n - 1)) on '$1' did nothing: tapping again)"
    adb shell input tap $at
    wait_text "$2" >/dev/null && return 0
  done
  return 1
}
awake() { adb shell dumpsys power | grep -q 'mWakefulness=Awake'; }

adb install -r out/Awake.apk || exit 1
adb shell settings put global hide_error_dialogs 1 # Slow emulators show "isn't responding" over the app.
adb shell appops set $P SYSTEM_ALERT_WINDOW allow
adb shell pm grant $P android.permission.POST_NOTIFICATIONS
adb shell svc power stayon false; adb shell settings put system screen_off_timeout 600000 # Slow emulators take a while to draw the app.
adb logcat -c
adb shell input keyevent WAKEUP; adb shell wm dismiss-keyguard
adb shell am start -W -n $P/.MainActivity

wait_text "Tap to keep the screen on" >/dev/null || fail "the keep-on button"
shot 1-home
press "Tap to keep the screen on" "Keeping the screen on" || fail "Caffeinate turning on"
shot 2-on; adb shell settings put system screen_off_timeout 15000; sleep 40
awake || fail "the screen staying on: it slept with Caffeinate on"
adb shell dumpsys activity services $P | grep -q 'isForeground=true' || fail "Awake's service"
echo "The screen stayed on past its 15 s timeout"

press "Keeping the screen on" "Tap to keep the screen on" || fail "Caffeinate turning off"
for i in $(seq 1 20); do sleep 3; awake || break; done
awake && fail "the screen sleeping: it stayed on with Caffeinate off"
echo "The screen slept once Caffeinate was off"
grep -q "no glass" <<< "$(adb logcat -d -s Awake)" && fail "the glass of the bar"
adb logcat -d -s AndroidRuntime | grep -A 25 "Process: $P" && fail "a clean run: Awake crashed"
adb shell pidof $P >/dev/null || echo "(Awake isn't running any more, which is fine with nothing switched on)"
echo "All good"
