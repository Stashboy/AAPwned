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
    const val VERSION: Long = 3L
}
