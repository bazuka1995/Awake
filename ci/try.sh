#!/bin/bash
# Runs Awake on an emulator and checks the one thing it's for: the screen stays on when asked to, and sleeps when not.
P=dev.awake; mkdir -p tryout
shot() { adb exec-out screencap -p > "tryout/$1.png"; echo "SHOT $1 $(python3 -c "import base64,sys; print(base64.b64encode(open('tryout/$1.png','rb').read()).decode())")"; }
fail() { echo "Missing: $1"; shot failed; adb logcat -d -s AndroidRuntime ActivityManager | tail -60; exit 1; }
find_text() { # Prints the middle of whatever shows this text.
  adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1; adb shell cat /sdcard/ui.xml > tryout/ui.xml
  python3 - "$1" <<'P'
import re, sys
m = re.search(r'text="%s"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]' % re.escape(sys.argv[1]), open('tryout/ui.xml', errors='ignore').read())
if m: a = [int(x) for x in m.groups()]; print((a[0] + a[2]) // 2, (a[1] + a[3]) // 2)
P
}
wait_text() { local at n; for n in 1 2 3 4 5 6 7 8; do at=$(find_text "$1"); [ -n "$at" ] && { echo "$at"; return 0; }; sleep 3; done; return 1; }
awake() { adb shell dumpsys power | grep -q 'mWakefulness=Awake'; }

adb install -r out/Awake.apk || exit 1
adb shell settings put global hide_error_dialogs 1 # Slow emulators show "isn't responding" over the app.
adb shell appops set $P SYSTEM_ALERT_WINDOW allow
adb shell pm grant $P android.permission.POST_NOTIFICATIONS
adb shell svc power stayon false; adb shell settings put system screen_off_timeout 600000 # Slow emulators take a while to draw the app.
adb logcat -c
adb shell input keyevent WAKEUP; adb shell wm dismiss-keyguard
adb shell am start -W -n $P/.MainActivity

AT=$(wait_text "Tap to keep the screen on") || fail "the keep-on button"
shot 1-home; adb shell settings put system screen_off_timeout 15000; adb shell input tap $AT
AT=$(wait_text "Keeping the screen on") || fail "Caffeinate turning on"
shot 2-on; sleep 40
awake || fail "the screen staying on: it slept with Caffeinate on"
adb shell dumpsys activity services $P | grep -q 'isForeground=true' || fail "Awake's service"
echo "The screen stayed on past its 15 s timeout"

adb shell input tap $AT
wait_text "Tap to keep the screen on" >/dev/null || fail "Caffeinate turning off"
for i in $(seq 1 20); do sleep 3; awake || break; done
awake && fail "the screen sleeping: it stayed on with Caffeinate off"
echo "The screen slept once Caffeinate was off"
adb logcat -d -s AndroidRuntime | grep -A 25 "Process: $P" && fail "a clean run: Awake crashed"
adb shell pidof $P >/dev/null || echo "(Awake isn't running any more, which is fine with nothing switched on)"
echo "All good"
