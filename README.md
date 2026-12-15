# Awake
An Android app to stop your phone from going to sleep. It combines the ideas behind Wakey and KinScreen, and adds rotation control that follows your face.

## Tabs (the floating pill at the bottom)

Each tab starts with a status card and a "Right now" card that shows what that section is seeing and deciding. Tap the status card to see the history.

- **Eyes (Eye presence)**
  - A big keep-on button with an optional timer (15 min to 2 h), and "keep on while charging".
  - *Keep on while I'm looking*: the front camera checks for your face every few seconds, optionally only when your eyes are open. Touching the screen also counts as being there, so the camera isn't used while you're scrolling. When it's too dark for the camera, it can fall back to Hand presence.
  - *Dim first*: before the screen goes off, it fades darker for a few seconds. Touch the screen or look at it to keep it on; if it sees you, it stays on while you keep looking.
  - *Pause when I fall asleep*: while a video or music plays and you're holding the phone, if your eyes stay closed for the time you set (seen closed twice in a row, so a blink doesn't count), it pauses playback and lets the screen sleep. Never with the phone resting on a table or bedside, or with the screen off.
- **Hand (Hand presence)**
  - *Angle*: keep on while the phone is tilted within a range (0° flat face up, 90° upright, 180° face down above you).
  - *Not when resting on a surface*: lying back with the phone above your face and lying face down on a table both read about 180°. A phone in your hand always wobbles slightly, so the angle only counts while the gyroscope sees that wobble, and not when the proximity sensor is covered face down.
  - *In your hand*: keep on at any angle while the phone moves like it's held.
  - *Setup wizard*: three 6-second steps (in your hand, put down, lying back) tune the wobble threshold and the angle range to you.
- **Rotate**
  - *System*: Android's own rotation setting is in charge.
  - *Auto*: the screen turns with the phone.
  - *Portrait*: always portrait, in every app, even lying on your side.
  - *Follow face*: the screen turns to match which way your head points instead of which way is down.
  - The inner (unfolded) screen can have its own rotation, and can keep the screen on while unfolded.
- **Apps**: per-app rules (rotation and keep-on), and presets such as "Video apps" and "Photo apps" that set many apps at once.
- **Settings**
  - Permissions and the status notification. Its status bar icon can show always, while the screen is kept on, or never. While Caffeinate is on it can show as an Android 16 Live Update: a status bar chip that counts down the timer.
  - *Schedules*: change settings from a time, sunrise or sunset, until a time, sunrise, sunset or until you fall asleep.
  - *Battery guard*: pauses camera checks when the battery is low or the phone is hot.
  - *MacroDroid / Tasker* commands, the history, and "turn everything off".

All the rules work together: the screen stays on if any one of them says so.

## Quick Settings tiles and widget

- Tiles: **Caffeinate** (keep-on button), **Rotation** (cycles the modes) and **Eye presence**.
- A home screen widget shows what's keeping the screen on, with Keep on, Eyes and Rotation buttons. Made taller, it also shows the rotation and when it last saw your face; made narrower, the buttons show icons only.

## Automation (MacroDroid, Tasker)

Send a broadcast with action `dev.awake.COMMAND` and package `dev.awake` (Android only delivers it when the package is set: in MacroDroid "Send intent" or Tasker "Send Intent", target Broadcast, package dev.awake), with any of these extras:

| Extra | Values |
|---|---|
| `keep_on` | `true`, `false` or `toggle` |
| `timer` | minutes (used with `keep_on`) |
| `rotation` | `system`, `auto`, `portrait` or `face` |
| `eyes`, `hand`, `angle`, `asleep`, `charging`, `schedules`, `app_rules` | `true`, `false` or `toggle` |
| `all_off` | anything |

Awake broadcasts `dev.awake.STATE` whenever what keeps the screen on changes. Its extras are `awake` (true or false), `reasons`, `rotation` and `app`.

## How it works

- A foreground service holds an invisible 1×1 overlay window with `FLAG_KEEP_SCREEN_ON` and a `screenOrientation` request. Android applies both whatever app is open. Without the overlay permission it falls back to a screen wake lock, which keeps the screen on but can't rotate it.
- The inner screen of a foldable ignores apps' rotation requests, so Awake also sets the system rotation lock. That needs "Modify system settings". Your own rotation setting is put back afterwards.
- Face checks use CameraX and ML Kit face detection (bundled model, works offline). The camera opens for about a second per check, then closes. Each frame is searched at four rotations, so a sideways face is still found, and the rotation that finds it tells the app which way your head points.
- App rules use Usage access to see which app is open.

## Build

Open the folder in Android Studio, or run `./gradlew assembleDebug`. You need JDK 17 and Android SDK 37. Install the APK from `app/build/outputs/apk/debug/`.

## Permissions

These are asked for when a feature needs them, and the Settings tab has a button for each: Display over other apps, Modify system settings, Usage access, Camera, Notifications and Unrestricted battery. Location (approximate) is asked for only to work out sunrise and sunset for schedules.
