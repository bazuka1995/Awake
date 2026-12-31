# Awake: notes for Claude

- Sole developer: commit and push straight to `main` (no feature branches). Only commit or push when asked.
  This applies to cloud sessions too: the developer has explicitly authorised pushing to `main`, even when the session
  is set up with its own `claude/...` branch. Work on `main` and don't push that branch.
- Version numbers come from git (see app/build.gradle.kts): code = commit count, name = last `vX.Y` tag + commits since.
- The bar with the tabs (`ui/Glass.kt`) is Doorman's (the developer's other app), in the wallpaper's colours. `GlassBarTest` checks it, and
  `./gradlew recordRoborazziDebug` draws the screens into `app/build/outputs/roborazzi/`, to look at.
  The see-through bar, its opacity and the bounce of the lens came on 31 Dec 2026; Doorman's notes say how they're made. With it on, the bar doesn't hide while scrolling, as the developer asked.

## The Island
- `Island.kt` says what's shown, `IslandService.kt` is the connection, `ui/IslandPage.kt` the expanded pill. `com/sameerasw/island` (and `aidl/`)
  is Essentials' own provider SDK, copied unchanged from the Homey app (see its `NOTICE.txt`; the same as upstream on 31 Dec 2026).
- The Island moved out of Essentials into an app of its own (`com.sameerasw.island`) at the end of 2026. A provider whose SDK only knows
  `com.sameerasw.essentials` is refused with "This app doesn't trust this version of Island". Tasker Island Integration 1.7.1 has that, so
  Awake no longer goes through it.
- Every touch is answered at once (`keepAlive`), or the Island opens the app instead.
- Not tried on the phone yet: allowing it, the height and camera space of the expanded pills (folded and unfolded), the buttons.

## Releases
- Every push to `main` runs the unit tests, tries the app on an emulator (`ci/try.sh`) and, if both pass, **publishes a
  release**. Pushing again before it finishes cancels it. Put `[skip ci]` in the commit message for changes to notes only.
- It publishes the debug build, because reading the diagnostics file over USB (`run-as`) only works with that.
- The signing key is the first computer's debug key, kept in the repository's `AWAKE_KEYSTORE` secret (the keystore file as
  base64). It must never be committed or pasted into a chat: this repository is public. Without the secret a push is
  only tested. The workflow refuses to publish an APK whose key isn't the registered one (`KEY_SHA1`).
- The release tags (`v0.2.31`) don't affect version numbers; only `vX.Y` tags do.

## New computer? Remind the user first
Google Drive backup sign-in only works for builds signed with a key whose SHA-1 is registered in the Google Cloud project
"Awake" (Google Auth Platform → Clients → Android client, package `dev.awake`). Each computer has its own debug key.
At the start of a session on a computer that hasn't been set up, remind the user to add this computer's SHA-1:

    keytool -list -v -keystore ~/.android/debug.keystore -storepass android -alias androiddebugkey

Registered so far: 3C:58:96:2D:05:27:2A:D3:90:76:B3:30:7C:38:7B:50:4E:02:AA:B3 (the first computer).
A new computer's debug key also can't install over the phone's copy (different signature): that needs an uninstall,
which erases settings, so back up to Drive first. Neither matters if you install the GitHub releases instead.
