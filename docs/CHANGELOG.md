# Changelog

## 0.23.23 (2027-01-01)

### Fixed
- **Android 17 / One UI 9 crash.** `AaVirtualDisplayAdapter.TaskStackListener` now overrides
  `ITaskStackListener.onRecentTaskRemoved(int)`, which newer Android added to the interface. Without
  it, a recent-task removal during a mirror session threw `AbstractMethodError` on a system_server
  thread and soft-rebooted the phone. No behavior change beyond not crashing.
- **Car screen sleeping with the phone (issue #3).** On Android 17 / One UI 9 the virtual display was
  placed in the phone's display group despite `FLAG_OWN_DISPLAY_GROUP`, so the mirror went black and
  lost touch when the phone screen turned off. A new `AndroidHook.VirtualDisplayKeepOn` forces only
  our display on/interactive per-display (a copied `requestPowerState` → BRIGHT, `requestDisplayState`
  → ON, and keep-interactive via `setDisplayInteractivities`), resolving those framework classes
  through the live system services' own classloader. On Android 17 it also drops the display-bound
  `SCREEN_BRIGHT` wake lock (in the shared group that lock kept the phone awake), so the phone still
  sleeps normally. A16 and below are unchanged. Ported, with thanks, from nickcatslin/AADisplay-Beta
  (GPL-3.0). Gated to SDK ≥ 37.
- **App Library search.** The built-in launcher's search now refreshes results while the on-screen
  keyboard is open (`flagNoExtractUi` + `adjustResize`), instead of only after dismissing it, and
  snaps the top match back into view.

### Changed
- **Floating controller reworked into a native-edge-panel-style handle.** The idle handle is a slim
  bar tucked flush to the screen edge inside a wider transparent touch area (so it is easy to grab
  even where the OS reserves the very edge). Drag it inward to open the toolbar; drag it to either
  edge to tuck it away; the open toolbar is still freely placeable. The docked position is
  force-measured so the handle can no longer be stranded off-screen between sessions. The controller
  and mirror overlays now use the app's monochrome palette instead of the Material default purple
  (`Theme.AADisplay.Window` inherits `Theme.AADisplay`).

### Note
- This release changes system_server code (the crash fix, the sleep fix, and the floating
  controller), so it needs a one-time reboot after install.

## 0.23.22 (2027-01-01)

### Added
- **Built-in AAPwned launcher.** A car-optimized home launcher built into the module and set as the
  default Home Launcher, so the car screen works with no second launcher to install. A drag-and-drop
  Home grid (seeded with a few apps on first run so it is never blank, and saved independently of the
  phone's own home) plus a searchable App Library (swipe up to open; ranked prefix / word-start /
  acronym / substring search), with gesture navigation (swipe up opens, swipe down or Home closes)
  and a bottom handle. It is AAPwned's own activity on the mirror display, so it renders on any device
  with no launcher3 per-display gating. On Android 17 the mirror is made system-decoration-capable
  only when a real third-party launcher package is chosen (launcher3 requires it), and the mirror
  navigation bar is suppressed. Offered as the default choice in Settings → Home Launcher; third-party
  launchers are still selectable from the dropdown.
- **Display DPI setting.** One setting (Auto, or Custom 100–400) replacing the two hidden DPI keys.
  Auto keeps the previous behavior; Custom applies on the next connection. A value above the Auto one
  can bring back YouTube's fullscreen lock, which the setting notes.

### Changed
- **Honest Save.** Settings that do not depend on the Home Launcher now always save; an invalid
  launcher choice (for example the phone's own launcher) no longer silently drops Auto Open, Disable
  Waze and the others. The toast reports what was not applied instead of always claiming success.
- **Settings cleanup.** Removed the "Default Home Launcher:" line and the write-only `HomePackage`
  key, and removed dead system-service launcher code (`startDefaultPackage`, `mLauncherPackageTaskId`).

### Note
- This release changes system_server code (the launcher's display handling), so it needs a one-time
  reboot after install.

## 0.23.21 (2026-12-30)

### Added
- **AA Background.** A new setting sets the native Android Auto home background (the one tied to the
  device launcher, not AAPwned's own virtual-display launcher) to a solid color or a gallery image,
  on the car screen only. The phone wallpaper is left untouched. Three modes: Device (default, no
  change), Solid color (hex, with a live swatch), and Image (a photo picked from the gallery, stored
  as base64 in config). Implemented by injecting our `CarIcon` into the launcher
  `GridWrapperTemplate.backgroundImage` field at construction when `isLauncher` is true — the Coolwalk
  launcher leaves that field null and draws the phone wallpaper on a surface behind the grid, and its
  getter is inlined, so the field is set directly. Host-agnostic (classic and Compose launcher hosts)
  and launcher-only; a secondary hook covers the large-display backdrop CarWindow. Runs in the
  gearhead processes only; no system_server change.

### Changed
- **App icon** is now black and white instead of purple.
- **In-app theme** is a dark monochrome theme (black background, grey cards) in place of the purple
  theme, including the legacy raster launcher icons.

## 0.23.20 (2026-12-29)

### Added
- **Launch on connect (optional).** A new setting opens a chosen app (for example a map) on top of
  the Home Launcher each time a new car-screen session starts. Home and Back still go to the
  launcher. It uses the app's normal launch intent, verifies the app opened after 2 s, and retries
  once only while nothing but the launcher is on the car screen. Off (None) by default, so
  connect behavior is unchanged unless it is set. Requested in issue #1; idea from AADisplay-Beta.
- **Startup guard.** If the car screen still has no task 2 s after a session starts (launch
  rejected or rerouted), the launcher is relaunched (at most twice). Launches that fail or get
  rerouted off the car display are now logged.

### Fixed
- **Auto Open works again.** Since AA 17.8 it connected to the car from inside Android Auto, where
  the car SDK cannot load its own classes (`com.google.android.gms.car.Version`), so it always
  failed. Android Auto now sends one request per car connection to AAPwned's new
  `CarLaunchReceiver`, which connects from AAPwned's own process, checks that the car screen
  opened and retries briefly. The setting is read on every connection, so changing it no longer
  needs Android Auto restarted. It fires once per connection (the first car rail attached after
  none for 5 s), so it never pulls you back after you leave AAPwned, after the X kill switch, or
  when Android Auto rebuilds its rail mid-session. ProGuard now keeps the bundled car SDK, which
  release builds need for `Car.createCar`. Approach adapted from sangas's AAPwned fork.
- **Teardown force-stopped your phone apps.** Every app opened anywhere on the phone during a drive
  (mail, chat, Settings, even Android Auto) was force-stopped when the session ended, so
  they lost notifications until reopened. Only apps used on the car screen during the AAPwned
  session are force-stopped now. Never: one you are looking at on the phone, one you moved from
  the car screen to the phone, shared system components (Play services, Play Store, permission,
  chooser, installer and file-picker UIs), persistent system apps, or the phone's home launcher.
- **Car-off teardown sometimes never finished.** The countdown counted only awake time and
  teardown dropped the session's wake lock, so with the phone locked after car-off it froze for as
  long as the phone slept. It now holds a wake lock for the countdown and counts real time.
  Teardown also starts if AAPwned's app process dies mid-session, a teardown requested while a
  session is still starting is no longer dropped, and the countdown can no longer be armed by a
  superseded request.
- **X after car-off cancelled the teardown for good.** X during a countdown started by the car
  going away now ends the session immediately. X during a countdown you started with X still
  cancels it, as before.
- **Countdown hidden.** When teardown starts, the toolbar now leaves the mirror view and expands
  from the edge handle so the countdown is visible. The handle is re-docked after rotation, so it
  can no longer end up off-screen. A second teardown request keeps the running countdown's
  deadline instead of restarting it.
- **system_server hardening.** Calls into a car screen that already died no longer throw inside
  system_server, and a session whose car screen died while it was being created is torn down.
- **Leftovers on the phone screen.** Anything still on the car display when the session ends is
  now destroyed with the display instead of being moved to the phone.
- **Home could do nothing.** Home brought a recorded launcher task to the front even when that task
  was stale or sat on the phone's display. It now does so only if the task is on the car display;
  otherwise it reuses a launcher task found there, or relaunches the launcher.

### Changed
- The "Default Launch Package" setting is now labelled **Home Launcher** (same saved key).
- Teardown logs why it started, the countdown, cancellations, and which apps were kept.
- `SystemServiceVersion` 1 → 3 (system_server code changed): this release needs one reboot.
- Version updated to `versionName` `0.23#18.2-r2`, `versionCode` `3039`.

## 0.23.19 (2026-12-29)

### Fixed
- **Android Auto DPI hook (`AndroidAutoDpi`) works again.** It had been dead since 0.23.18. R8 merged
  the real `DisplayParams` constructor into its synthetic default-arguments constructor, which is now
  the only candidate, and 0.23.18 required a non-synthetic one. The hook now prefers a real
  constructor and otherwise binds the unique synthetic one, clearing its default-mask bit for the
  density argument so the override is not replaced by the default. `DisplayParams` and `CarDisplay`
  now resolve independently.
- **Android Auto flag overrides persist on AA 18.2.** The anchored method became the flag's cache-miss
  loader, so scalar overrides applied once and then reverted. The override is now also written into
  the flag's own cache through its holder's setter. `Double` flags are now supported. The override
  map is now a `ConcurrentHashMap`, so concurrent first reads cannot drop an override.
- **Floating controller survives module updates without a reboot.** system_server inflated the
  phone-side controller from the module APK path recorded at boot, which `install -r` deletes, so
  the window failed ("new window failed") and car-off teardown stalled. At systemReady the boot-time
  APK is now copied to `/data/system/aapwned/module-resources.apk`, and system_server loads its
  module resources from that copy (`ModuleAssets`). If the controller window is missing, car-off
  now tears down immediately.
- **system_server keeps the user's settings after a no-reboot update.** Its `XSharedPreferences`
  was first built at the first display session, and it resolves the prefs path by parsing the module
  APK. After an update deleted the boot-time APK, that fell back to an unreadable path and
  system_server ran on defaults (e.g. a 180 s teardown delay instead of the configured value). The
  prefs path is now resolved at boot.

### Changed
- **Status check no longer demands a reboot after app-side updates.** The system service now reports
  `SystemServiceVersion.VERSION` instead of its build time. Bump that value only when code that runs
  in system_server changes. Gearhead-only updates reload by force-stopping Android Auto, the way a
  Play Store update does.
- AaUiHook: a `LayoutInfo` miss disables only the layout override. AaSignatureHook: guarded install.
- Version updated to `versionName` `0.23#18.2-r1`, `versionCode` `3038`.

## 0.23.18 (2026-12-14)

### Fixed
- **Android Auto 18.1 compatibility — restores the three layout modes.** AA 18.1 inserted a new
  parameter into its internal `LayoutInfo` constructor (shifting the object parameter from index 6 to
  7), which no longer matched the layout hook's rigid constructor shape, so it threw. Because the hook
  dispatcher ran every hook's class-resolution in one pass without isolation, that single throw
  aborted the entire Android Auto integration — leaving Android Auto stuck in the multitasking/dashboard
  layout on every screen (multitasking / single-app / fullscreen no longer switchable), and the
  facet-bar Home button and DPI hook disabled. The `LayoutInfo` matcher now keys off only the stable
  leading parameters.
- **Fixed the DPI hook's `DisplayParams` constructor match** — AA 18.1 appended an object parameter,
  so the old `last-param-is-int` check matched the synthetic default constructor; it now targets the
  real one.

### Changed
- **Hardened the Android Auto hook dispatcher** — each hook now resolves and installs in its own
  try/catch, so a future AA offset drift disables only that feature instead of the whole module.
- Version updated to `versionName` `0.23#18.1-r1`, `versionCode` `3037`.

## 0.23.17 (2026-11-02)

### Fixed
- **Android Auto's native Home button returns to the Dashboard again.** The `CloseLauncherDashboard`
  option remaps the native Home/Dashboard button so a tap performs a long-press (opening the all-apps
  launcher instead of the Coolwalk Dashboard). It defaulted on with no UI toggle, so the split
  map + media + cards "multitasking" view was unreachable from the Home button once you left it. The
  default is now **off**, restoring stock Android Auto behavior. The option remains available on the
  backend for anyone who deliberately wants the old behavior; nothing was removed.

### Changed
- Version updated to `versionName` `0.23#17.8-r21`, `versionCode` `3036`.

## 0.23.16 (2026-10-22)

### Changed
- Version updated to `versionName` `0.23#17.8-r20`, `versionCode` `3035`.
- **"Disable Waze on Android Auto" simplified to the mechanism that actually works.** The feature now
  relies solely on the car-connection intercept (Waze is told it is not connected, so it keeps its
  map on the phone). The secondary app-list filter was **removed**: it hooked
  `queryIntentServices/queryIntentActivities` inside the Android Auto process, but Android Auto's
  Coolwalk launcher builds its app grid from a car-app registry enumerated by Google Play services
  (a process this module does not hook), so the filter never hid Waze and only added per-call work on
  hot code paths.
- **Corrects v0.23.15's note** that Waze is "hidden from the Android Auto app list" — that never
  worked. Waze remains listed and can still be launched explicitly on the car; an explicit launch
  projects normally (it is not governed by the connection signal).
- **Performance:** the toggle value is now cached and refreshed at most once per second instead of
  re-reading the config file from disk on every intercepted call, and the per-call log on the
  intercept path was removed. Removes per-call disk I/O on Android Auto's hot paths.
- Hardened the connection-intercept cursor to read the query projection from its fixed argument
  position rather than guessing the first string array.

### Notes
- Investigated a projection "frames backlog" reported by the Desktop Head Unit. It is **inherent
  decode load** — high-motion content (e.g. YouTube) mirrored at the head unit's resolution produces
  frame bursts the DHU's software decoder cannot keep up with. It is not caused by this module (it
  persists with the Waze hook's per-call work removed, and is triggered by content, not the hook).
  No change made.

## 0.23.15 (2026-10-22)

### Fixed
- **Activation fix (regression from v0.23.14).** The v0.23.14 rename missed the extensionless
  `assets/xposed_init` entry file, which still pointed at the old `io.github.nitsuya.aa.display`
  entry class. LSPosed could not find the module entry point, so v0.23.14 installed as **Not
  Activated** and hooked nothing. `xposed_init` now points at
  `io.github.stashboy.aa.pwned.xposed.XposedInit`; the module activates and hooks normally.

### Added
- **"Disable Waze on Android Auto" toggle (re-implemented).** When enabled, Waze keeps its map on
  the phone (visible on-device) while connected to Android Auto, instead of projecting to the car
  head unit, and is hidden from the Android Auto app list. When disabled, Waze projects to Android
  Auto as normal.
  - Implemented entirely **Android Auto-side**: a hook on Android Auto's own car-connection provider
    (`androidx.car.app.connection` / `ProjectionStateProvider`) reports "not connected" to **Waze
    only** (by calling package), so Waze runs on the phone; every other app still sees the true
    connection state. A second hook drops Waze from Android Auto's app discovery.
  - Uses only stable framework APIs and the `com.waze` package name — **no Waze code is hooked and
    no Waze offsets are used**, so Waze app updates do not affect it. The toggle is read live (no
    reboot needed to change it once the module is loaded).

### Changed
- Version updated to `versionName` `0.23#17.8-r19`, `versionCode` `3034`.
- Hardened the app-list filter so it only rewrites a multi-resolver query result and never returns an
  empty list, so no gearhead caller that dereferences the first result can crash.

### Verification
- Confirmed on the owner's device and in-vehicle: with the toggle on, Waze's map stays on the phone
  while Android Auto is connected and Waze does not appear or run on the car screen; with it off,
  Waze projects to Android Auto normally. Module reports **Activated** after the `xposed_init` fix.

## 0.23.14 (2026-10-22)

### Changed
- Version updated to `versionName` `0.23#17.8-r15`, `versionCode` `3030`.
- **Rebranded from AADisplay to AAPwned**, and renamed the application package from
  `io.github.nitsuya.aa.display` to `io.github.stashboy.aa.pwned`. The module label, Xposed
  description, launcher name, and in-app text now read "AAPwned"; the release asset is now
  `aapwned-<version>.apk`.
- No functional changes — behavior is identical to v0.23.13.

### Note
- Because the application package changed, this installs as a **new** module. Uninstall AADisplay,
  install AAPwned, re-enable it in LSPosed, re-grant its scope, and reboot; prior settings do not
  carry over.

### Credits
- AAPwned remains a fork of [Nitsuya/AADisplay](https://github.com/Nitsuya/AADisplay); credit for the
  original module is in the README (deliberately not in the installed package listing). Bundled
  template/helper code from duzhaokun123 and QAuxiliary (cinit) is retained under their licenses.

## 0.23.13 (2026-10-22)

### Changed
- Version updated to `versionName` `0.23#17.8-r14`, `versionCode` `3029`.
- Removed the Waze integration entirely: the "Disable Waze on AA" toggle, its persisted config
  option, UI row and strings, the Waze content-provider hook, the component/global-setting manager,
  and the Waze entry in the LSPosed scope. Google Maps support was already removed in v0.23.11, so
  the module no longer ties into any navigation app. Waze behaves as a normal, untied app.
- Floating controller: the close ("X") button is now a **session kill switch**. It runs the standard
  teardown (the same countdown path used when the car disconnects). Pressing "X" again during the
  countdown **cancels** the teardown and keeps the session; tapping the countdown kills immediately.
- Tucking the controller is now a **gesture**: drag it off the screen edge to tuck it to the peek,
  with a smooth slide animation. The controller also now stays **wherever you drop it** (free
  placement; it no longer snaps to the nearest side).
- When the mirror session is destroyed, Android Auto now **returns to its native launcher
  automatically** (via `CarActivityHost.finish()`) instead of freezing on the dead mirror surface.
  It returns home immediately on a real kill; a session restart (old display replaced by a new one)
  is detected and left running.

### Verification
- Confirmed on a connected Desktop Head Unit and the owner's device: kill returns to the Android Auto
  launcher near-instantly, cancel works, the tuck slides smoothly, the controller free-drags and
  stays put, Waze is restored to normal on-device, and session restart still works.

## 0.23.12 (2026-10-18)

### Changed
- Version updated to `versionName` `0.23#17.8-r8`, `versionCode` `3023`.
- Replaced the Android Auto Coolwalk facet-bar microphone/assistant slot with the AADisplay Home
  button, keeping the rest of Android Auto's native vertical rail intact (recents, AA's own Home
  button, and the recent-apps dock). Implemented as a single opaque overlay on the assistant slot
  (no bar rebuild, no per-frame listeners), so there is no projection-encoder frame backlog.

### Verification
- Confirmed on a connected Desktop Head Unit: only the Home icon shows in the slot, the native bar
  is intact, and no frames are dropped.

## 0.23.11 (2026-10-18)

### Changed
- Version updated to `versionName` `0.23#17.8-r3`, `versionCode` `3018`.
- Android Auto compatibility baseline updated to `17.8.663884-release`.
- Restored the AADisplay auto-open launcher for Android Auto 17.8, which removed
  `com.google.android.projection.gearhead.service.CarSystemUiControllerService`. Auto-open now
  launches via the first-party car SDK (`CarFirstPartyManager.startCarActivity`) instead of the
  obfuscated gearhead-internal class, removing the version-fragile dependency. Fully guarded.
- `AutoOpen` now defaults to off (opt-in); it no longer auto-opens on unreadable preferences.
- Added adaptive virtual-display DPI: when `VirtualDisplayDpi` is auto (0), density is set to the
  highest value keeping smallestWidthDp >= 600 (`shortSidePx * 160 / 600`), so mirrored apps use the
  large-screen layout and do not force-lock fullscreen (fixes YouTube opening/locking in fullscreen).
  Auto-tunes per head unit (720x480->128, 1920x720->192, 1920x1080->288); a manual value overrides.
- Removed `VIRTUAL_DISPLAY_FLAG_PRESENTATION` from the mirror virtual display.
- Rolls up the previously-unpublished 17.3 -> 17.6 candidates (v0.23.7 - v0.23.10), including removal
  of the Google Maps-on-Android-Auto toggle. Independent Waze control unchanged.

### Verification
- Clean release build `0.23#17.8-r3` (`versionCode` `3018`) installed in place; installed APK matched the built artifact.
- YouTube fullscreen-lock confirmed fixed on a connected Desktop Head Unit after the DPI change (2nd display density 128, smallestWidthDp 600, video exitable); the adaptive path reproduces this automatically.
- Android Auto 17.8 offset check: 8/9 hook fingerprint groups resolve unchanged; the only drift (auto-open launcher class) is addressed above.
- Full live in-vehicle head-unit validation still recommended.

## 0.23.10 (2026-09-20)

### Changed
- Compatibility candidate version updated to:
  - `versionName`: `0.23#17.6-r1`
  - `versionCode`: `3015`
- Android Auto compatibility baseline updated from `17.5.663214-release` to `17.6.663454-release`.
- No hook name, constructor shape, argument index, or resource-name change was made. Runtime evidence and direct APK comparison proved that the existing semantic and resource-name resolvers already follow the Android Auto 17.6 obfuscation changes.

### Verification
- Confirmed the Play-installed Android Auto `17.6.663454-release` package and all four base/split hashes before and after reboot.
- Confirmed the existing AADisplay build completed resolver loading in the active Android Auto projection, shared, and car processes without an AADisplay-tagged resolver failure or AndroidRuntime fatal exception.
- Compared the Android Auto 17.5 and 17.6 DEX/resource contracts used by AADisplay and verified that constructor semantics, argument positions, the fixed launcher method, button-action contracts, required resource names, and target layout structures remain compatible.
- Clean-built and in-place installed the release candidate, rebooted, verified that the installed APK matched the built artifact, and confirmed the app/module version handshake reports `0.23#17.6-r1`.
- Repeated the Android Auto projection, shared, and car resolver capture from the installed build with no AADisplay-tagged failure or AndroidRuntime fatal exception.
- Live head-unit validation remains required before promoting this candidate as production-verified.

## 0.23.9 (2026-09-07)

### Changed
- Compatibility candidate version updated to:
  - `versionName`: `0.23#17.5-r1`
  - `versionCode`: `3014`
- Android Auto compatibility baseline updated from `17.4.663054-release` to `17.5.663214-release`.
- Removed the Google Maps-on-Android-Auto toggle, its persisted config option, UI strings/layout, component manager, and all active Google Maps package/component/global-setting manipulation. The independent Waze control remains unchanged.
- No hook name, constructor shape, argument index, or resource-name change was made. Post-reboot runtime evidence and direct APK comparison proved that the existing semantic and resource-name resolvers already follow the Android Auto 17.5 obfuscation changes.

### Verification
- Confirmed the Play-installed Android Auto `17.5.663214-release` package and its base/split hashes before and after reboot.
- Confirmed the AADisplay hook resolver chain completed in the active Android Auto projection, shared, car, and provider processes without an AADisplay-tagged resolver failure or fatal exception.
- Compared the Android Auto 17.4 and 17.5 DEX/resource contracts used by AADisplay and verified that constructor semantics, argument positions, the fixed launcher method, button-action contracts, and required resource names remain compatible.
- Reset all five legacy Google Maps component overrides to their manifest-default state and removed the legacy AADisplay global setting from the test device.
- Clean-built and in-place installed the release candidate, rebooted, verified that the installed APK matched the built artifact, and confirmed the app/module version handshake reports `0.23#17.5-r1`.
- Repeated the Android Auto projection, shared, and car resolver capture from the installed build with no AADisplay-tagged failure or AndroidRuntime fatal exception.
- Confirmed after reboot that the Google Maps setting is absent from the live AADisplay UI and that the legacy global setting and component overrides remain removed.
- Live head-unit validation remains required before promoting this candidate as production-verified.

## 0.23.8 (2026-08-29)

### Changed
- Compatibility candidate version updated to:
  - `versionName`: `0.23#17.4-r1`
  - `versionCode`: `3013`
- Android Auto compatibility baseline updated from `17.3.662854-release` to `17.4.663054-release`.
- No hook name, constructor shape, argument index, or resource-name change was made. Post-reboot runtime evidence and direct APK comparison proved that the existing semantic and resource-name resolvers already follow the Android Auto 17.4 obfuscation and numeric resource-ID changes.

### Verification
- Confirmed the Play-installed Android Auto `17.4.663054-release` package after reboot.
- Confirmed the AADisplay hook resolver chain completed in the active Android Auto projection, shared, and car processes without an AADisplay-tagged resolver failure or fatal exception.
- Compared the Android Auto 17.3 and 17.4 DEX/resource contracts used by AADisplay and verified that constructor semantics, argument positions, the fixed launcher method, button-action contracts, and required resource names remain compatible.
- Clean-built and in-place installed the release candidate, rebooted, verified that the installed APK matched the built artifact, and confirmed the app/module version handshake reports `0.23#17.4-r1`.
- Repeated the Android Auto projection, shared, and car resolver capture from the installed build with no AADisplay-tagged failure or AndroidRuntime fatal exception.
- Live head-unit validation remains required before promoting this candidate as production-verified.

## 0.23.7 (2026-08-14)

### Changed
- Compatibility candidate version updated to:
  - `versionName`: `0.23#17.3-r1`
  - `versionCode`: `3012`
- Android Auto compatibility baseline updated from `17.2.662634-release` to `17.3.662854-release`.
- No hook name, constructor shape, argument index, or resource-name change was made. Runtime resolver evidence and direct APK comparison proved that the existing semantic resolvers already follow the Android Auto 17.3 obfuscation changes.

### Verification
- Updated Android Auto through Google Play and confirmed the installed `17.3.662854-release` package after reboot.
- Confirmed the AADisplay hook resolver chain completed in the active Android Auto projection, shared, and car processes without an AADisplay-tagged resolver failure or fatal exception.
- Compared the Android Auto 17.2 and 17.3 DEX/resource contracts used by AADisplay and verified that constructor semantics, argument positions, the fixed launcher method, and required resource names remain compatible.
- Clean-built and in-place installed the release candidate, rebooted, verified that the installed APK matched the built artifact, and confirmed the app/module version handshake reports `0.23#17.3-r1`.
- Repeated the Android Auto projection, shared, and car resolver capture from the corrected installed build with no AADisplay-tagged failure or AndroidRuntime fatal exception.
- Live head-unit validation remains required before promoting this candidate as production-verified.

## 0.23.6 (2026-07-26)

### Changed
- Production version updated to:
  - `versionName`: `0.23#17.2-r5`
  - `versionCode`: `3011`
- AADisplay now creates its virtual display with the active Android Auto `TextureView` surface immediately instead of creating a surface-less display and attaching later.
- Default launcher startup now resolves from installed home launchers at runtime when no explicit launch package is configured, avoiding stale hard-coded package defaults.

### Fixed
- Fixed blank AADisplay rendering on Android Auto `17.2` by preserving the `TextureView` surface, attaching it during virtual-display creation, and reattaching it on reconnect.
- Prevented duplicate virtual display creation during rapid Android Auto lifecycle callbacks.
- Made hook preference access resilient under LSPosed by committing preferences synchronously and verifying hook-readable preference files.
- Android Auto hooks now continue with safe defaults if preference access is temporarily unavailable instead of aborting all hook setup.

### Verification
- Built successfully:
  - `:aa-display:assembleRelease`
- Installed and reboot-tested on the connected device.
- Live Android Auto validation confirmed:
  - AADisplay side control panel works
  - on-device Android Auto controls work
  - AADisplay opens and renders launcher content
  - backend virtual display and AA-hosted display both showed the same rendered content

## 0.23.4 (2026-05-23)

### Added
- Separate production toggle for Google Maps-on-phone while Android Auto remains connected:
  - new persisted setting `DisableGoogleMapsOnAa`
  - component-level enable/disable manager for Maps projection services + ghost activity

### Changed
- Production version updated to:
  - `versionName`: `0.23#16.8-r1`
  - `versionCode`: `3006`
- Waze component toggle execution now uses the same success gating strategy as Google Maps (all component operations must succeed before returning success).

### Fixed
- Android Auto UI/resource hook stability:
  - `AaUiHook` now skips optional hooks when required resources are missing instead of asserting/crashing.
  - projection decoration constructor hook now uses compatible constructor matching rather than hard-coded constructor lookup.
- Gearhead phenotype property hook robustness:
  - `AaPropsHook` now resolves string fields dynamically to reduce obfuscation fragility.

### Cleanup
- Removed dead/unused code and assets not used by current production flow:
  - removed `AaControlService`, `AaCarService`, `SettingsActivity`, legacy `LauncherHook`, deprecated pref XML, and orphaned resources.
- Removed obsolete global build-feature flag from `gradle.properties` (now explicitly configured in module build config).

### Evidence / Validation
- Built successfully:
  - `:aa-display:assembleRelease`
  - `:aa-display:lintDebug`
- Verified on connected device app targets:
  - Android Auto `16.8.661854-release`
  - Google Maps `26.20.01.913318892`
  - Waze `5.18.5.6`
- Waze and Maps toggles validated as separate independent controls in app flow.

## 0.23.3 (2026-05-05)

### Added
- Smart-sidebar style controller flow:
  - floating controller now starts minimized by default
  - tap edge handle to open, tap close to hide, drag and snap left/right edge

### Changed
- Keyboard routing on virtual display now enforces local IME policy (`DisplayImePolicy=0`) for on-screen input on AADisplay side instead of fallback-to-phone behavior.

### Fixed
- Removed the non-functional disconnect-type (`A`) button from the floating controller.
- Disconnect countdown now replaces the monitor button slot directly during disconnect flow for a cleaner 2-control vertical stack.

### Verification
- `:aa-display:assembleDebug` passed after controller + IME policy updates.
- Installed successfully to test device for live verification.

## 0.23.2 (2026-05-05)

### Changed
- Release build signing now falls back to debug signing when `KEY_ANDROID` is not present, so maintainers can still produce a release artifact locally without exposing private signing credentials.

### Fixed
- Prevented DHU disconnect teardown from forcing the phone back to launcher/home when AADisplay session closes on the virtual-display home screen.
- Teardown package-stop logic now excludes:
  - AADisplay itself
  - configured launch/home package
  - current foreground package on the primary phone display

### Verification
- Reproduced issue with config where `LauncherPackage` and `HomePackage` were both launcher-based, then validated corrected behavior after patch.
- `:aa-display:assembleDebug` succeeds with this change.
- Installed and prepared for live device retest flow.

## 0.23.1 (2026-05-04)

### Added
- In-app GitHub menu now points to the production fork: `https://github.com/Stashboy/AADisplay`.

### Changed
- Internal AADisplay behavior now syncs `HomePackage` to `LauncherPackage` so task-view home behavior is consistent with selected launch package.
- Sidebar Back key handling now uses Android virtual-display key event semantics (`FLAG_FROM_SYSTEM | FLAG_VIRTUAL_HARD_KEY`) for more reliable back navigation.

### Fixed
- Sidebar Back now works reliably in task-view sessions.
- Backing out to AADisplay home now clears pinned PiP state using the same cleanup strategy as Home (with front-home checks).

### Cleanup / Optimization (Evidence-Based)
- Fixed a real API-compatibility risk in `AADisplayConfig`: replaced Java Stream `.toList()` usage (API 34+) with Kotlin collection operators (safe for min SDK 31).
- Added missing `super.onDestroy()` in `AaControlService` to resolve lifecycle correctness lint error.
- Removed unused settings warning view/resources and unused string bloat in main settings screen.
- Internationalization cleanup for top-right menu title (`GitHub` moved to string resource).

### Verification
- `:aa-display:assembleDebug` succeeds after all changes.
- `:aa-display:lintDebug` re-run confirms resolved issues for:
  - `MissingSuperCall` (AaControlService)
  - `NewApi` (AADisplayConfig stream/toList path)
  - `HardcodedText` (`menu_main.xml` GitHub title)
- Runtime verification completed against Android Auto `16.6` behavior in both DHU and real head unit sessions.

## 0.23.0 (2026-05-04)

### Added
- Dynamic TaskView sizing lock to stabilize UI rendering across different head unit dimensions.
- Better teardown behavior for TaskView sessions to reduce lingering app states on disconnect/exit.
- Android Auto 16.6 hook compatibility updates.

### Changed
- Simplified settings UI to a single screen with only production-relevant options:
  - Auto Open
  - Default Launch Package
  - Delay Destroy Time
- Default GitHub menu flow retained from the main screen (settings gear flow removed).
- Production version string updated to `0.23#16.6-r1`.

### Fixed
- Kernel panic scenario during specific TaskView lifecycle transitions.
- Home/exit transition handling that previously left abnormal PiP-like states.
- Inconsistent YouTube rendering outcomes caused by unstable virtual display dimensions.

### Security / Privacy
- Removed repository-tracked signing key material from source control.
- Added keystore patterns to `.gitignore`.
- Removed machine-specific Gradle JDK path from tracked config.

### Compatibility
- Validated behavior against Android Auto 16.6 and device-side testing with real head unit workflow.
