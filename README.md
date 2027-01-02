# AAPwned

[![Fork](https://img.shields.io/badge/Fork-Nitsuya%2FAADisplay-blue?logo=github)](https://github.com/Nitsuya/AADisplay)
![Xposed Module](https://img.shields.io/badge/Xposed-Module-blue)
![Android SDK min 31](https://img.shields.io/badge/Android%20SDK-%3E%3D%2031-brightgreen?logo=android)
![Android SDK target 36](https://img.shields.io/badge/Android%20SDK-target%2036-brightgreen?logo=android)

**AAPwned** (formerly **AADisplay**) is an LSPosed/Xposed module that mirrors Android Auto onto the phone's own screen via a virtual display, letting you run phone apps on the car head unit. Package: `io.github.stashboy.aa.pwned`.

> **Renamed:** This project was renamed from **AADisplay** to **AAPwned** (and the package from `io.github.nitsuya.aa.display` to `io.github.stashboy.aa.pwned`) as of v0.23.14. If you used AADisplay, see **[Migrating from AADisplay](#migrating-from-aadisplay)** below — because the package changed, AAPwned installs as a separate module and does not upgrade AADisplay in place.

## Migrating from AADisplay

AAPwned is the continuation of AADisplay under a new name and package, so it installs **alongside** the old AADisplay rather than replacing it. To switch over:

1. Install **AAPwned** (the `aapwned-*.apk` from [Releases](https://github.com/Stashboy/AAPwned/releases)).
2. In **LSPosed → Modules → AAPwned**: enable it and grant its scope (**System Framework** + **Android Auto**). *(This step must be done manually — LSPosed does not expose a way to automate module enablement or scope.)*
3. **Uninstall** the old **AADisplay** (and disable it in LSPosed).
4. **Reboot.**
5. Open **AAPwned** and reconfigure your settings (Home Launcher, Delay Destroy Time, etc.) — settings do not carry over from the old package.

AAPwned should then show **Activated**. The core of AADisplay works the same way; the main difference is that AAPwned now uses its own built-in car launcher by default (you can switch to a third-party launcher in settings), and later releases add features on top (see the [changelog](docs/CHANGELOG.md)).

## Credits

AAPwned is a fork of **[Nitsuya/AADisplay](https://github.com/Nitsuya/AADisplay)** — all credit for the original module and its core design goes to Nitsuya. This fork maintains Android Auto compatibility and adds features on top of that work. The Android 17 / One UI 9 car-screen sleep fix (v0.23.23) is ported from **[nickcatslin/AADisplay-Beta](https://github.com/nickcatslin/AADisplay-Beta)** (GPL-3.0). It also bundles template/helper code from [duzhaokun123](https://github.com/duzhaokun123) and [QAuxiliary (cinit)](https://github.com/cinit/QAuxiliary), under their respective licenses.

## Version

- Current module version: `0.23#18.2-r12` (Android Auto target 18.2)
- See the [changelog](docs/CHANGELOG.md) and the [latest release notes](docs/RELEASE_NOTES_v0.23.23.md).
  Older release notes are in [docs/release-notes](docs/release-notes).

## Requirements

- Android 12+ (SDK 31+)
- Rooted device with LSPosed (or compatible Xposed framework)
- Android Auto (`com.google.android.projection.gearhead`)

## Quick Start

1. Build and install the APK.
2. Enable the module in LSPosed for:
   - Android Auto
   - System Framework
3. Reboot device.
4. Open AAPwned, configure the following, and tap **Save**:
    - Auto Open: opens AAPwned on the car screen by itself once per connection (no tap needed)
    - Home Launcher: the launcher shown on the car screen and opened by Home. Defaults to the
      built-in AAPwned launcher (a car-optimized home + searchable app library); a third-party
      launcher can be chosen from the dropdown instead.
    - Display DPI: Auto (default), or a Custom value from 100 to 400 applied to the car screen on the
      next connection. A value above the Auto one can bring back YouTube's fullscreen lock.
    - Launch on connect (optional): an app (e.g. a map) opened on top of the Home Launcher when a car-screen
      session starts; Home and Back still go to the launcher. Off (None) by default. Thanks to the
      AADisplay-Beta project (koalaauto) for the idea.
    - Delay Destroy Time: how long the session stays alive after the car disconnects, so a quick
      reconnect resumes it. When it ends, apps you used on the car screen are closed (on the phone
      too), except one that is on the phone's screen at that moment or that you moved from the car
      screen to the phone. Apps you only used on the phone are left alone. The phone's floating
      toolbar shows the countdown; tap it to end now.
    - Disable Waze on Android Auto — keeps Waze's map on the phone while connected instead of
      auto-projecting to the car (Waze still opens on the car if you launch it there). Entirely
      Android Auto-side; no Waze changes required.

The reboot in step 3 is needed only once, when the System Framework part is first enabled.

## Updating (no reboot)

Updates install the way a Play Store update does:

1. Install the new APK over the existing one.
2. Force-stop **Android Auto**: Settings → Apps → Android Auto → Force stop.
3. Force-stop AAPwned too.
4. Reconnect the car.

Android Auto updates need nothing at all. Android Auto restarts after it updates, and AAPwned resolves its hooks again on the next connection.

A reboot is needed only when a release says it changed the **system service** part. That part includes the phone's floating controller and kill switch. The status screen then shows "Need Reboot".
- The Android Auto hooks still update right away.
- Reboot before your next drive so the new system service and floating controller load.

Since 0.23.19, the system service keeps its own copy of AAPwned's resources from boot. That means updates that don't change the system service no longer break the floating controller. The copy is at `/data/system/aapwned/module-resources.apk` and is refreshed on every boot. After uninstalling AAPwned you can delete that folder with root.

## Build

The Gradle project is in the `android` folder (open that folder in Android Studio).

```bash
cd android
./gradlew :aa-display:assembleDebug
./gradlew :aa-display:assembleRelease
```

## License

Inherited from upstream. See [LICENSE](LICENSE).
