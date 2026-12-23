# Awake: notes for Claude

- Sole developer: commit and push straight to `main` (no feature branches). Only commit or push when asked.
  This applies to cloud sessions too: the developer has explicitly authorised pushing to `main`, even when the session
  is set up with its own `claude/...` branch. Work on `main` and don't push that branch.
- Version numbers come from git (see app/build.gradle.kts): code = commit count, name = last `vX.Y` tag + commits since.

## New computer? Remind the user first
Google Drive backup sign-in only works for builds signed with a key whose SHA-1 is registered in the Google Cloud project
"Awake" (Google Auth Platform → Clients → Android client, package `dev.awake`). Each computer has its own debug key.
At the start of a session on a computer that hasn't been set up, remind the user to add this computer's SHA-1:

    keytool -list -v -keystore ~/.android/debug.keystore -storepass android -alias androiddebugkey

Registered so far: 3C:58:96:2D:05:27:2A:D3:90:76:B3:30:7C:38:7B:50:4E:02:AA:B3 (the first computer).
A new computer's debug key also can't install over the phone's copy (different signature): that needs an uninstall,
which erases settings, so back up to Drive first. A shared release key would avoid both problems.
