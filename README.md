# Awake
An Android app to stop your phone from going to sleep. It combines the ideas behind Wakey and KinScreen, and adds rotation control that follows your face.

## Tabs (the bar at the bottom, or swipe left and right)
A lens of clear glass lies over the open tab. It follows your finger while you swipe, and can be dragged itself. The bar slides away while you scroll down. Before Android 13 the lens is only an outline.

Each tab starts with a status card and a "Right now" card that shows what that section is seeing and deciding (sensor readings are under its Details). Unfolded, those sit on the left with the settings beside them. Longer explanations are behind *Learn more*. Deleting a preset, schedule or app rule, and *Turn everything off*, can be undone for a few seconds; clearing the history, restoring a backup and making a new token ask first. Tap the status card to see the history. Its Copy button copies it as plain text (with the "Why it turned off" filter, just those entries), to paste into a chat or bug report.

- **Eyes (Eye presence)**
  - **Caffeinate**: a big button that keeps the screen on, with an optional timer (15 min to 2 h), and "keep on while charging". While it's on it is the only thing shown as keeping the screen on, and the angle, hand and face checks rest to save battery. By default it ends (with its timer) when you turn the screen off, and when Falling asleep sees you nod off; both can be changed in Settings.
  - *Keep on while I'm looking*: the front camera checks for your face every few seconds (2 s to 5 min), optionally only when your eyes are open. Touching the screen also counts as being there, so the camera isn't used while you're scrolling. When it's too dark for the camera, it can fall back to Hand presence. If another app keeps the screen on (a video playing to an empty room) and it doesn't see you, it checks less and less often, down to once a minute, until it sees you or you touch the screen. If another app is using the camera, the Right now card says so and it tries again shortly.
  - *Dim first*: before the screen goes off, it fades darker for a few seconds, timed to when the phone's own screen timeout would end after your last touch (so not while you've just been scrolling). If the camera is allowed, it first looks for you once and only dims if it doesn't see you, so a phone on a stand or flat on a table that Hand presence lets go of stays on while you watch it. Touch the screen or look at it to keep it on; if it sees you, it stays on while you keep looking.
  - *Pause when I fall asleep*: while a video or music plays and you're holding the phone, if your eyes stay closed for the time you set (seen closed twice in a row, so a blink doesn't count), it pauses playback and lets the screen sleep. Never with the phone resting on a table or bedside, or with the screen off.
- **Hand (Hand presence)**
  - *Angle*: keep on while the phone is tilted within a range (0° flat face up, 90° upright, 180° face down above you).
  - *Not when resting on a surface*: lying back with the phone above your face and lying face down on a table both read about 180°. A phone in your hand always wobbles slightly, so the angle only counts while the gyroscope sees that wobble, and not when the proximity sensor is covered face down.
  - *In your hand*: keep on at any angle while the phone moves like it's held.
  - *Setup wizard*: three 6-second steps (in your hand, put down, lying back) tune the wobble threshold and the angle range to you.
  - *Pocket detection*: with the proximity sensor covered in the dark (a pocket, a bag, something on top of the phone), nothing automatic keeps the screen on and the camera isn't used. Caffeinate, schedules and app rules still do.
- **Rotate**
  - *System*: Android's own rotation setting is in charge.
  - *Auto*: the screen turns with the phone.
  - *Portrait*: always portrait, in every app, even lying on your side.
  - *Follow face*: auto-rotate, except when your eyes turn with the phone. Lying on your side, a phone held upright to you stays portrait; on your back with the phone above you, it stays the way your eyes are. Turning the phone always rotates at once, like auto-rotate, so apps such as YouTube behave as usual (turn to landscape and it goes full screen). Only a camera look since the phone last turned can hold the screen, and only when it shows your eyes turned with the phone; lying down, the screen may turn for a moment before that look holds it back. One look is enough to keep portrait; turning the screen any other way takes several that agree, as a dark room gives odd readings, and never upside down while you hold the phone upright. When the camera can't see you (dark, no face), it's plain auto-rotate.
  - Camera readings with your head tilted about halfway between two directions are ignored, and a reading that disagrees with gravity needs one extra check. Optionally, *Trust gravity while upright* lets the tilt win and uses the camera only with the phone flat.
  - *When you rotate yourself*: tap auto-rotate or the rotate button and Awake leaves rotation to you for a while (1–30 min), or until you pick a rotation in Awake.
  - The inner (unfolded) screen can have its own rotation, and can keep the screen on while unfolded.
- **Apps**: per-app rules (rotation and keep-on), and presets such as "Video apps" and "Photo apps" that set many apps at once. In split screen, a rule for either app applies. An app rule that keeps the screen on is shown as the only reason, like Caffeinate.
- **Schedules**: change settings from a time, sunrise or sunset, until a time, sunrise, sunset or until you fall asleep. Each schedule is shown as a flow: what starts it, what it changes, and what ends it. A schedule that sets Caffeinate off turns it off as it starts (you can turn it back on), and its rotation applies to the inner screen too.
- **Settings**: opens to Permissions, Notification and Island, Backup, and Advanced (battery guard, automation, diagnostics) pages, with Caffeinate's options and the history on the first page.
  - Permissions and the status notification. Its status bar icon can show always, while the screen is kept on, or never; while Caffeinate is on it is a coffee cup. While Caffeinate is on the notification says "Caffeinate" (or "Caffeinate timer, until 4:52 pm") and tapping it turns Caffeinate off; its buttons are No limit, 30 min and 1 hour (a tap restarts the countdown from now; the running one has a tick), and it can show as an Android 16 Live Update: a status bar chip that counts down the timer. Tapping a notification button closes the shade. Android always shows a Live Update expanded, with outlined buttons; without it the notification sorts below other apps' notifications so it starts shrunk (Android expands only the top one), and its buttons are plain text.
  - *Icon shows what's happening*: the status bar icon changes with the reason: an eye while it sees you, a finger while you touch the screen, a hand while it's held, an angle, a lightning bolt while charging, a clock for a schedule, for an app rule what it is doing right now (a face while it follows yours, an upright or sideways phone while it keeps portrait or landscape, a turning phone while the screen turns with the phone, an eye while it searches for you, or an app grid when it only keeps it on; with text on, the pill says so too, like "Keeping portrait"), Zz just before the screen sleeps (dimmed), a coffee cup for Caffeinate and a moon when it sleeps normally.
  - *Essentials Island*: shows that same icon and a short status in the Essentials Island, with Caffeinate, Eyes, Rotate and All off buttons when expanded, and turns off the status bar icon. It goes through the [Tasker Island Integration](https://github.com/Nes0x/TaskerIslandIntegration) app: install it, turn it on in Essentials under Island → Island apps, and paste its token into Awake. That app only tells Tasker about taps, so for the buttons either relay them with a Tasker profile (Intent Received `pl.nes0x.taskerislandintegration.TAPPED` → Send Intent `dev.awake.ISLAND_TAP` to package `dev.awake`, extras `id:%id` and `data:%data`) or turn on its "Allow commands without a token" (less private). Taps without Awake's secret are ignored. Settings → Notification and Island → How to set it up has the steps.
  - *Caffeinate*: end it when the screen turns off, and whether falling asleep ends it.
  - *Battery guard*: pauses camera checks when the battery is low.
  - *Heat protection* (always on): when the phone gets warm Awake checks the camera half as often, when hot it stops using the camera, and when very hot it lets the screen sleep (except Caffeinate). The history says what was probably warming it (charging, many camera checks, the screen kept on a long time).
  - *MacroDroid / Tasker* commands, the history, and "turn everything off".
  - *Record diagnostics* (Advanced): keeps a detailed log of every camera look and how the phone was turned in a file on the phone (up to 2 MB), for finding out later why something happened. History entries are copied into it too, for context.
  - *Share the log* (Advanced): sends the history and any recorded diagnostics as one text file to an app you choose. It names the apps you used and when, but holds no tokens, accounts or location. Over USB, `adb shell run-as dev.awake cat files/diagnostics.txt` still works.
  - *Copy recent* (Advanced): copies the latest part of the same log (about 100 KB) to paste into a chat. All of it can be too large to copy.

All the rules work together: the screen stays on if any one of them says so. Where one setting makes another pointless, the other can't be switched on meanwhile, and says why: *Angle* and *In your hand* (which works at any angle; both are fine with "Not when resting on a surface" off), *In the dark* while *In your hand* is on, and Eye, Hand and Angle in a schedule that keeps the screen on itself. A schedule that ends when you fall asleep always has Falling asleep on.

## Quick Settings tiles and widget

- Tiles: **Caffeinate**, **Rotation** (cycles the modes) and **Eye presence**. While the shade is open they follow changes made anywhere else (the app, the widget, the notification, automation).
- If the camera isn't allowed yet, the Eye presence tile and the widget's Eyes button open Awake to ask for it, then turn Eye presence on.
- A home screen widget shows what's keeping the screen on, with Keep on, Eyes and Rotation buttons. Made taller, it also shows the rotation and when it last saw your face; made narrower, the buttons show icons only.

## Automation (MacroDroid, Tasker)

Send a broadcast with action `dev.awake.COMMAND` and package `dev.awake` (Android only delivers it when the package is set: in MacroDroid "Send intent" or Tasker "Send Intent", target Broadcast, package dev.awake), with any of these extras:

- `token`: required. Your token is in Settings → Advanced → Automation (Copy token). Commands without it are ignored and noted in the history, so other apps can't control Awake.

| Extra | Values |
|---|---|
| `keep_on` | `true`, `false` or `toggle` |
| `timer` | minutes (used with `keep_on`) |
| `rotation` | `system`, `auto`, `portrait` or `face` |
| `eyes`, `hand`, `angle`, `asleep`, `charging`, `schedules`, `app_rules` | `true`, `false` or `toggle` |
| `all_off` | anything |

With "Status broadcasts" on (Settings → Advanced → Automation, off by default because any app could receive it), Awake broadcasts `dev.awake.STATE` whenever what keeps the screen on changes. Its extras are `awake` (true or false), `reasons`, `rotation` and `app`.

## How it works

- A foreground service holds an invisible 1×1 overlay window with `FLAG_KEEP_SCREEN_ON` and a `screenOrientation` request. Android applies both whatever app is open. Without the overlay permission it falls back to a screen wake lock, which keeps the screen on but can't rotate it.
- The inner screen of a foldable ignores apps' rotation requests, so Awake also sets the system rotation lock. That needs "Modify system settings". Your own rotation setting is put back afterwards.
- Face checks use CameraX and ML Kit face detection (bundled model, works offline). The camera opens for about a second per check, then closes. Each frame is searched at four rotations, so a sideways face is still found, and the rotation that finds it tells the app which way your head points.
- App rules use Usage access to see which app is open.

## Install

Open [the latest Awake.apk](https://github.com/bazuka1995/Awake/releases/latest/download/Awake.apk) on your phone, then open the downloaded file. It updates the copy you have and keeps your settings.

## Build

Open the folder in Android Studio, or run `./gradlew assembleDebug`. You need JDK 17 and Android SDK 37. Install the APK from `app/build/outputs/apk/debug/`.

**Building on a new computer:** its debug key is different, so (1) Google Drive sign-in fails until you add its SHA-1 as another Android client in the Google Cloud project (Google Auth Platform → Clients; get it with `keytool -list -v -keystore ~/.android/debug.keystore -storepass android -alias androiddebugkey`), and (2) it can't install over the copy on your phone without uninstalling, which erases settings: back up to Google Drive first, then sign in again and restore (it finds the earlier backup, asks, and doesn't overwrite it by itself).

## Permissions

These are asked for when a feature needs them, and Settings → Permissions has a button for each: Display over other apps, Modify system settings, Usage access, Camera, Notifications and Unrestricted battery. Location (approximate) is asked for only to work out sunrise and sunset for schedules. If you refused the camera with "Don't ask again", asking again opens Awake's page in Android's settings so you can allow it there.

## Licence

MIT: see [LICENSE](LICENSE).
