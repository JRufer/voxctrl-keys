# Updates

VoxCtrl Keys can update itself from its
[GitHub releases](https://github.com/JRufer/voxctrl-keys/releases), the way
the VoxCtrl desktop app does.

## Checking

Settings → **Updates** → **Check for updates** asks GitHub for the latest
release. If it is newer than the version installed, the screen shows its
version and the start of its release notes, with **Install** and **Release
page**.

**Check automatically** is off by default. Turned on, the keyboard asks
GitHub once a day, when it is next opened, and shows "Update … is available"
on the bar for a moment the first time it finds one. Nothing is downloaded or
installed until you press Install in the settings.

Drafts and pre-releases are never offered: GitHub's `releases/latest`
leaves them out. The release workflow therefore publishes each version from
`main` as a full release marked latest
([Building and Signing Releases](./release-signing.md)). If GitHub has no
such release at all, the check says "No published release was found on
GitHub." rather than that the app is up to date.

## Installing

**Install** does this, in order:

1. Downloads the release's `.apk` and its `.apk.sha256` from
   `github.com/JRufer/voxctrl-keys`. No other address is accepted.
2. Checks the download's SHA-256 against the published one.
3. Checks that the file is this app, and a newer version of it.
4. Where Android lets an app read that, checks that it is signed with the same
   key as the copy installed now.
5. Hands it to Android, which shows its own "Update this app?" screen.

If any check fails the file is deleted and the reason is shown.

Android has the last word twice: it asks you before installing, and it
refuses any update that is not signed with the same key as the installed app,
whatever this app thought of it. The first time, Android also asks you to
allow VoxCtrl Keys to install apps ("Install unknown apps"); allow it for this
app, go back, and press Install again.

## What GitHub sees

One request to `api.github.com/repos/JRufer/voxctrl-keys/releases/latest` per
check, and the download itself when you install. Each carries a `User-Agent`
of `VoxCtrlKeys/<version>` and nothing else: no identifier, no device details,
nothing about your server or what you dictate. This is the only thing the app
contacts besides your own VoxCtrl server.

## A copy from an app store

If the app was installed by an app store, the store updates it. The Updates
section says so and offers nothing else.

## In the code

| | |
|---|---|
| `UpdateCheck` (core) | Reading GitHub's answer, comparing versions, checksums, and the two requests. Tested on the JVM |
| `Updater` (app) | The download, the checks that need Android, and the `PackageInstaller` session |
| `UpdateReceiver` (app) | Shows Android's confirmation screen when the system asks for it |
| `UpdateSection` (app) | The settings section |

The release workflow already publishes `VoxCtrl-Keys-<version>.apk.sha256`
beside each APK ([Building and Signing Releases](./release-signing.md)); the
updater depends on it.
