# AAPwned v0.23.19

Verified against Android Auto **18.2** (`18.2.664664`). The core features (the three layout modes, the facet-bar Home button, Disable Waze, the kill switch and adaptive display DPI) already worked on 18.2. This release fixes two optional hooks that were silently not working, and makes module updates apply **without a phone reboot**.

## What changed

- **Fixed the Android Auto DPI setting (`AndroidAutoDpi`).**
  - It had not applied since v0.23.18. Android Auto's build tool merged the real `DisplayParams` constructor into its generated default-values constructor, so that is the only one that exists. The v0.23.18 fix had told the hook to skip generated constructors, so it found nothing.
  - The hook now accepts that constructor when it's the only match. It also clears the constructor's "use default" flag for the density value, so the override sticks.
  - `DisplayParams` and `CarDisplay` now resolve independently, so a miss on one no longer disables the other.
  - Verified on the DHU: setting 200 dpi changed Android Auto's layout from 800×480 dp to 640×384 dp, and it went back when the setting was removed.
- **Fixed Android Auto flag overrides (`ComGoogleAndroidProjectionGearheadProps`).**
  - In 18.2, Android Auto reads each flag through a cache. The hooked method now runs only when the cache is empty, so true/false, number and text overrides applied once and then quietly reverted.
  - The override is now also written into the flag's own cache, so it stays in effect.
  - Decimal (`Double`) flags are now supported.
  - Verified on the DHU with a true/false flag and a decimal flag.
- **The floating controller survives updates.**
  - The phone's floating controller (with the kill switch) runs inside Android's system process. That process used to load AAPwned's resources from the APK path recorded at boot.
  - Installing an update without a reboot deletes that path. The controller could then fail with "new window failed", and car-off teardown could stall.
  - The system process now keeps its own copy of AAPwned's resources, taken at boot, so later updates can't break it.
  - If the controller window still fails to open, car-off now tears the virtual display down right away instead of leaving it running.
  - The system process also locates your settings file at boot. An update can no longer leave it running on default settings, such as the teardown delay or launcher, until the next reboot.
- **No more "Need Reboot" after every update.**
  - The status screen used to compare build times, so any reinstall showed "Need Reboot".
  - It now compares a version number for the small part of AAPwned that runs inside Android's system process. That number changes only when that code changes.
  - Updates that only touch the Android Auto side now apply the way a Play Store update does: install it, then force-stop Android Auto (or just reconnect the car after Android Auto restarts).
- **Hardening:**
  - If Android Auto's layout class isn't found, only the layout override is disabled; the facet-bar Home button still installs.
  - Hooks whose lookup failed now skip their install step cleanly instead of logging an error.

## Install (no reboot)

1. Install `aapwned-0.23-18.2-r1.apk` over the existing AAPwned.
2. Force-stop **Android Auto**: Settings → Apps → Android Auto → Force stop.
3. Force-stop AAPwned too, so its settings screen reloads.
4. Reconnect the car or the DHU.

**This release needs one reboot.** It changes the system-process part: the resource copy and the version check.
- The Android Auto hooks (DPI and flag-override fixes, layout modes, facet-bar Home, Waze) update immediately after the force-stop.
- Reboot once before your next drive. Until you do, the status screen shows "Need Reboot" and the floating controller may not open.
- After that reboot, future updates that only touch the Android Auto side install with no reboot at all.

## Notes

- `AndroidAutoDpi` applies to every display Android Auto projects to (main, cluster and auxiliary), as it did before 0.23.18.
- On the DHU, the DPI override's debug line that prints the constructed `DisplayParams` did not appear in the module log, even though the density change took effect. This is unexplained and affects logging only.

## Credits

AAPwned is a fork of **[Nitsuya/AADisplay](https://github.com/Nitsuya/AADisplay)**. All credit for the original module goes to Nitsuya. Credit is kept here in the repo and README, never in the installed package listing. Bundled template/helper code from duzhaokun123 and QAuxiliary (cinit) is retained under their respective licenses.

versionName `0.23#18.2-r1` · versionCode `3038`
