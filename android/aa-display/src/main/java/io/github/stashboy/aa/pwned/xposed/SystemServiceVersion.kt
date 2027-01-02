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
    // 10 = One UI 9 / Android 17 crash fix: AaVirtualDisplayAdapter.TaskStackListener now overrides
    // ITaskStackListener.onRecentTaskRemoved(int) (added in One UI 9). Without it, any recent-task
    // removal during a mirror session threw AbstractMethodError in system_server -> soft reboot
    // (verified SM-F971U, F971USQS5AZL7). No behavior change beyond not crashing.
    // 11 = One UI 9 / Android 17 sleep fix (issue #3): on A17 createVirtualDisplay + OWN_DISPLAY_GROUP
    // is ignored and the mirror lands in the phone's display group (group 0, dumpsys-confirmed on
    // SM-F971U), so it sleeps with the phone. New AndroidHook.VirtualDisplayKeepOn forces ONLY our
    // display ON/interactive per-display (requestPowerState->BRIGHT on a copied request,
    // requestDisplayStateLocked->STATE_ON, setDisplayInteractivities keeps it interactive); on A17 the
    // SCREEN_BRIGHT wake lock is dropped (in group 0 it kept the phone awake). A16 and below unchanged.
    // Credit: nickcatslin/AADisplay-Beta (GPL-3.0). Also hardened the A16 monitor.acquire() try/catch.
    // 12 = sleep-fix resolver fix: on One UI 9 the default EzXHelper classloader throws CNFE for
    // com.android.server.display.* / .input.*, so VirtualDisplayKeepOn's 3 hooks armed 0/0/0 under 11.
    // Now resolve those classes through ActivityManagerService's classloader (the real services.jar
    // loader) via resolveSysClass(). No behavior change vs 11's intent; just makes the hooks resolve.
    // 13 = floating controller ("sidebar") polish: the collapsed handle now docks fully on-screen
    // with a small edge gap (DisplayWindow.applyControllerDockPosition / setControllerCollapsed)
    // instead of a 14dp sliver buried in the edge-gesture zone, so it is easy to grab to pop out.
    // Also a resource-only change (Theme.AADisplay.Window now inherits the app's mono palette, so the
    // controller + mirror overlays are black/white instead of Material3 default purple).
    // 14 = controller reworked into a native-edge-panel-style handle: the idle handle is a slim, tall
    // tab (window_controller.xml cv_handle, 14x96dp) tucked FLUSH to the edge (r13's fully-on-screen
    // square was bulky/in-the-way). Gestures (DisplayWindow.onTouch ACTION_UP): drag the handle out
    // toward the middle to OPEN it (no click needed); release the handle near either edge to tuck it
    // there; the expanded toolbar tucks when dragged to an edge and is otherwise freely placeable.
    // Dock is now flush (applyControllerDockPosition). Removed the unused mControllerPeekPx.
    // 15 = sidebar fixes after Fold testing: (a) re-show bug — on an X-close + reopen the new
    // session's slim handle could strand at x=0 (invisible); applyControllerDockPosition now
    // force-measures + retries so it always docks flush (and logs "controller docked: ..."). (b) grab
    // on the narrow cover screen — the handle is now a slim VISIBLE bar (handle_bar) inside a wider
    // transparent touch area (cv_handle 36dp), so it's easy to grab even where the OS reserves the
    // edge; handle_bar is gravity'd to the docked edge. showController logs addView result.
    // 16 = pre-push review fixes: VirtualDisplayKeepOn.requestPowerState/requestDisplayStateLocked
    // now cache the DisplayPowerRequest policy field + copy constructor (class-constant) and log the
    // force only ONCE per session instead of per call (the per-call log was a disk write on a
    // system_server thread and, in the screen-off force-BRIGHT burst, flooded the Vector log / burned
    // CPU). Also: dragging the collapsed handle to the opposite edge now re-applies the handle-bar
    // edge gravity (applyControllerCollapsedState) so the visible bar stays flush to the new edge.
    const val VERSION: Long = 16L
}
