# Awake
An Android app to stop your phone from going to sleep. It combines the ideas behind Wakey and KinScreen, and adds rotation control that follows your face.

## Sections (the floating pill at the bottom)

- **Wakey**: a big button keeps the screen on, with an optional timer (15 min to 2 h) and an "always on while charging" option. There's also a "Stay awake" Quick Settings tile.
- **KinScreen**
  - *Angle*: keep on while the phone is tilted within a range (0° flat face up, 90° upright, 180° face down above you).
  - *Not when resting on a surface*: lying on your back with the phone above your face and lying face down on a table both read about 180°. A phone in your hand always wobbles slightly, so the angle only counts while the gyroscope sees that wobble, and not when the proximity sensor is covered face down.
  - *In your hand*: keep on at any angle while the phone moves like it's held.
  - *Looking*: the front camera checks for your face every few seconds, optionally only when your eyes are open. If every other rule says sleep, it checks for you first.
- **Rotate**: System, always Portrait (in every app, even lying on your side), or *Follow face*, which turns the screen to match which way your head points instead of which way is down.
- **Settings**: permissions, how often the camera checks, and "turn everything off".

All the rules work together: the screen stays on if any one of them says so.

## How it works

- A foreground service holds an invisible 1×1 overlay window with `FLAG_KEEP_SCREEN_ON` and a `screenOrientation` request. Android applies both whatever app is open. Without the overlay permission it falls back to a screen wake lock, which keeps the screen on but can't rotate it.
- Face checks use CameraX and ML Kit face detection (bundled model, works offline). The camera opens for about a second per check, then closes. Each frame is searched at four rotations, so a sideways face is still found, and the rotation that finds it tells the app which way your head points.

## Build

Open the folder in Android Studio, or run `./gradlew assembleDebug`. You need JDK 17 and Android SDK 37. Install the APK from `app/build/outputs/apk/debug/`.

## Permissions to grant on first run

Display over other apps, Camera (for face features), Notifications, and Unrestricted battery. The Settings tab has a button for each one.
