package io.github.stashboy.aa.pwned.xposed

/**
 * Version of the module code that runs inside system_server: AndroidHook, CoreManagerService,
 * the ICoreManager AIDL, DisplayWindow and everything they call there. system_server keeps the
 * module code it loaded at boot, so only a change to that code needs a device restart. Its
 * resources (floating controller layouts) come from a copy pinned at boot (ModuleAssets), so
 * module updates that delete the old APK directory do not break them.
 *
 * The settings screen compares this value against what the running system service reports,
 * instead of comparing build times. An update that only changes Android Auto (gearhead) or
 * per-app hooks therefore reloads the Play Store way (install, then force-stop Android Auto)
 * and keeps reporting "Activated" with no reboot.
 *
 * BUMP THIS whenever code that executes in system_server changes. It must never equal 0
 * ("not activated") and must not look like a build timestamp; versions before 0.23.19
 * reported BuildConfig.BUILD_TIME here.
 */
object SystemServiceVersion {
    // 1 = v0.23.19 (pinned resources, boot-time prefs). 2 = unreleased v0.23.20 candidate.
    // 3 = v0.23.20 (Launch on connect, startup guard, Home hardening, session-only force-stop,
    // car-off teardown fixes: wake-locked countdown, process-death trigger, X kills after car-off).
    // 4 = A17 mirror system decorations: the virtual display is created with
    // SHOULD_SHOW_SYSTEM_DECORATIONS (1 shl 9) so launcher3/Pixel Launcher accepts it as a
    // home-capable display (fixes the "not allowed by lifecycle manager" crash / black car screen).
    // 5 = built-in launcher default (resolveLauncherPackage) + hide the mirror nav bar
    // (DisplayPolicy.mHasNavigationBar=false, reflective, mirror-only).
    // 6 = default to bundled Lawnchair when installed (resolveLauncherPackage), conditional decor flag
    // (decor only for real launcher packages, not the built-in), built-in launcher as fallback.
    // 7 = per-launch mirror density (sw480 launcher / sw600 apps via VirtualDisplay.resize).
    // 8 = REVERTED 6's Lawnchair bundling and 7's per-launch density (dropped by owner - building the
    // native AAPwned launcher up instead). KEPT: built-in launcher as the default + never-black
    // fallback, conditional decor (decor flag only for a real device/3rd-party launcher package, never
    // the built-in), and mirror nav-bar suppression. Back to a single adaptive display density.
    // 9 = Task 5 dead-code removal: dropped startDefaultPackage() and mLauncherPackageTaskId (never
    // called / never set, since mLauncherPackage always equals mHomePackage). Behavior unchanged.
    const val VERSION: Long = 9L
}
