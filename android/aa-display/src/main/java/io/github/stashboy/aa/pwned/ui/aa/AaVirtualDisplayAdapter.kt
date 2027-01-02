package io.github.stashboy.aa.pwned.ui.aa

import android.annotation.SuppressLint
import android.app.ActivityManager
import android.app.ActivityOptions
import android.app.ITaskStackListener
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.os.*
import android.view.*
import android.window.TaskSnapshot
import androidx.appcompat.app.AppCompatActivity
import androidx.core.graphics.drawable.toBitmap
import com.github.kyuubiran.ezxhelper.utils.*
import de.robv.android.xposed.XSharedPreferences
import io.github.stashboy.aa.pwned.BuildConfig
import io.github.stashboy.aa.pwned.model.RecentTask
import io.github.stashboy.aa.pwned.model.RecentTaskInfo
import io.github.stashboy.aa.pwned.service.ShellManagerService
import io.github.stashboy.aa.pwned.util.AADisplayConfig
import io.github.stashboy.aa.pwned.xposed.CoreManagerService
import io.github.stashboy.aa.pwned.xposed.IShellManager
import io.github.stashboy.aa.pwned.xposed.TipUtil
import io.github.stashboy.aa.pwned.xposed.log
import io.github.stashboy.aa.pwned.xposed.util.Instances
import io.github.nitsuya.template.bases.runMain


class AaVirtualDisplayAdapter(
      private val context: Context
    , private val config: XSharedPreferences?
    , private val onReady: (suspend AaVirtualDisplayAdapter.(it:AaVirtualDisplayAdapter) -> Unit)
) {
    companion object {
        const val TAG = "AADisplay_AaVirtualDisplayAdapter"
        private const val WINDOWING_MODE_PINNED = 2
        private const val DISPLAY_IME_POLICY_LOCAL = 0

        /**
         * AAPwned's own built-in car launcher, stored as a "package/class" component string so the
         * existing component-launch path (resolveLaunchComponent -> startActivity) runs it on the
         * mirror. Being our own activity it renders on any device with no launcher3 per-display
         * gating, is sized for the car screen, and guarantees the mirror is never left black.
         */
        const val BUILTIN_LAUNCHER = "io.github.stashboy.aa.pwned/.ui.launcher.AaBuiltinLauncherActivity"

        /** Package names to ignore in recent task list */
        private val IGNORE_RECENT_PACKAGE = setOf(
            BuildConfig.APPLICATION_ID,
            "com.android.launcher3"
        )

        /**
         * Shared platform components that can show a sheet or dialog inside a car-screen app's task
         * (sign-in, permissions, chooser, installer, file picker). Force-stopping them at teardown
         * would break push and other apps on the phone, so they are never session apps.
         */
        private val NEVER_FORCE_STOP = setOf(
            "android",
            "com.android.systemui",
            "com.android.phone",
            "com.google.android.gms",
            "com.google.android.gsf",
            "com.android.vending",
            "com.google.android.projection.gearhead",
            "com.android.intentresolver",
            "com.android.credentialmanager",
            "com.android.permissioncontroller",
            "com.google.android.permissioncontroller",
            "com.android.packageinstaller",
            "com.google.android.packageinstaller",
            "com.android.documentsui",
            "com.google.android.documentsui",
            "com.android.providers.media.module",
            "com.google.android.providers.media.module",
        )

        private val BLOCKED_HOME_PACKAGES = setOf(
            BuildConfig.APPLICATION_ID,
            "android",
            "com.android.internal.app",
            "com.android.settings"
        )

        /** Delay before the "Launch on connect" app starts, so it lands on top of the launcher. */
        private const val AUTO_LAUNCH_DELAY_MS = 800L
        /** Delay before checking that the session actually shows something / the app opened. */
        private const val STARTUP_CHECK_DELAY_MS = 2000L
        private const val STARTUP_CHECK_MAX_RELAUNCH = 2
    }

    /** "Launch on connect" app, resolved from AutoLaunchPackage; null = launcher only. */
    private var mAutoLaunchPackage: String? = null
    private val mMainHandler = Handler(Looper.getMainLooper())

    /** Default launch package name: the app package to launch when virtual display is created, can be null */
    private var mLauncherPackage: String? = null

    /** Home package for AADisplay task-view behavior, internally synced to launch package. */
    private var mHomePackage: String? = null
    
    /** Task ID of the Home package */
    private var mHomeTaskId: Int? = null
    private var mIsDestroying = false
    private val mTrackedPackageUsers = linkedMapOf<String, MutableSet<Int>>()
    /** Session apps whose task the user moved from the car display to the phone. Guarded by mTrackedPackageUsers. */
    private val mHandedOffPackages = linkedSetOf<String>()
    private val mTaskStackListener = TaskStackListener()
    var mDisplayId = Display.INVALID_DISPLAY
    var mDensityDpi: Int = 0

    private val mTransaction = SurfaceControl.Transaction()
    private var mSurfaceControls = mutableMapOf<SurfaceControl, SurfaceControl>()
    public lateinit var mVirtualDisplay: VirtualDisplay
    private lateinit var mDisplayWindowManager: WindowManager
    private val mForceView = View(context)

    private var mDoInit = false
    private var mShellManager: IShellManager? = null
    private var mServiceConnection = object: ServiceConnection {
        override fun onServiceConnected(name: ComponentName, service: IBinder) {
            log(TAG, "ShellManagerService connected: $name")
            mShellManager = IShellManager.Stub.asInterface(service)
            if(mDoInit) return
            mDoInit = !mDoInit
            // Binder call into AAPwned's app process; it may die at any moment.
            try {
                mShellManager?.createVirtualDisplayBefore()
            } catch (e: Throwable) {
                log(TAG, "createVirtualDisplayBefore ignored:", e)
            }
            runMain {
               onReady(this@AaVirtualDisplayAdapter)
            }
        }
        override fun onServiceDisconnected(name: ComponentName) {
            log(TAG, "ShellManagerService disconnected: $name")
            mShellManager = null
            // ShellManagerService lives in AAPwned's app process, the same process as the car
            // screen. If that process dies mid-session, the car screen can no longer report that it
            // closed, so start the teardown here (a reconnect within the countdown cancels it).
            if (!mIsDestroying && mDisplayId != Display.INVALID_DISPLAY) {
                CoreManagerService.instance.requestTeardown("AAPwned app process died", userInitiated = false)
            }
        }
    }

    init {
        refreshLauncherPackage("init")
        val bound = CoreManagerService.systemContext.bindService(
            Intent(ShellManagerService::class.java.name).apply {
                setPackage(BuildConfig.APPLICATION_ID)
            }
            , mServiceConnection
            , AppCompatActivity.BIND_AUTO_CREATE
        )
        log(TAG, "bind ShellManagerService requested=$bound")
        // The session is created when ShellManagerService connects (it runs the optional
        // "before create" shell commands). If it never connects, create the session anyway
        // instead of leaving every later create blocked behind mDisplayCreateInProgress.
        mMainHandler.postDelayed({
            if (!mDoInit) {
                mDoInit = true
                log(TAG, "ShellManagerService did not connect (bound=$bound); creating the session without it")
                runMain { onReady(this@AaVirtualDisplayAdapter) }
            }
        }, if (bound) 3000L else 0L)
    }

    fun setSurface(surface: Surface?){
        if (!::mVirtualDisplay.isInitialized) {
            log(TAG, "setSurface ignored before virtual display init: surface=${surface != null}")
            return
        }
        log(TAG, "setSurface: surface=${surface != null}, display=$mDisplayId")
        mVirtualDisplay.surface = surface
    }

    @SuppressLint("WrongConstant")
    fun onConnected(width: Int, height: Int, densityDpi: Int, surface: Surface?, onVirtualDisplayCreated: ((Int) -> Unit)) {
        mIsDestroying = false
        synchronized(mTrackedPackageUsers) {
            mTrackedPackageUsers.clear()
            mHandedOffPackages.clear()
        }
        refreshLauncherPackage("connect")
        trackPackage(mLauncherPackage, 0)
        trackPackage(mHomePackage, 0)
        val indent = Binder.clearCallingIdentity()
        try {
            val vdName = "AADisplay-${System.currentTimeMillis()}"
            val baseFlags = (DisplayManager.VIRTUAL_DISPLAY_FLAG_PUBLIC
                    or DisplayManager.VIRTUAL_DISPLAY_FLAG_SECURE
                    // Disabled 2026-10-17: FLAG_PRESENTATION makes media apps (e.g. YouTube) treat
                    // this as a cast/secondary presentation screen, auto-entering fullscreen and
                    // suppressing the in-video minimize/exit controls. Removing it restores normal
                    // on-display app behavior. Re-enable (uncomment) if the AA display regresses.
                    //or DisplayManager.VIRTUAL_DISPLAY_FLAG_PRESENTATION
                    or DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY
                    // Anything still on the car display when the session ends is destroyed with it,
                    // never moved onto the phone screen (teardown removes the tasks first; this
                    // covers one that appears in between).
                    or (1 shl 8) //DisplayManager.VIRTUAL_DISPLAY_FLAG_DESTROY_CONTENT_ON_REMOVAL
                    or (1 shl 10) //DisplayManager.VIRTUAL_DISPLAY_FLAG_TRUSTED
                    or (1 shl 11) //DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_DISPLAY_GROUP
                    or (1 shl 12) //DisplayManager.VIRTUAL_DISPLAY_FLAG_ALWAYS_UNLOCKED
                    or (1 shl 13)) //DisplayManager.VIRTUAL_DISPLAY_FLAG_TOUCH_FEEDBACK_DISABLED
            // 1 shl 9 = VIRTUAL_DISPLAY_FLAG_SHOULD_SHOW_SYSTEM_DECORATIONS. Without it, Android 17's
            // Pixel Launcher (launcher3) refuses to build a per-display component for this mirror
            // ("PerDisplayInstanceRepo ... not allowed by lifecycle manager") and crashes to a black
            // car screen, so the device's own home launcher can't be used as the Home Launcher. The
            // flag is only permitted on a TRUSTED (1 shl 10) display, which is already set above.
            // Fail-safe: if a platform rejects the flag, retry without it so a display is always made.
            // Only make the mirror "system-decoration capable" (1 shl 9) when the chosen launcher is a
            // real device/3rd-party launcher PACKAGE. launcher3/Pixel Launcher needs it (without it it
            // crashes: "not allowed by lifecycle manager"), but the flag also makes launcher3 MANAGE the
            // display, which adds a nav bar + taskbar. AAPwned's own built-in launcher is a plain
            // activity that renders without decorations (like any app), so the default built-in case
            // gets a clean mirror (no nav bar, no taskbar) with no decor flag at all.
            val wantDecor = mLauncherPackage != null && mLauncherPackage != BUILTIN_LAUNCHER
            val flags = if (wantDecor) baseFlags or (1 shl 9) else baseFlags
            mVirtualDisplay = try {
                Instances.displayManager.createVirtualDisplay(vdName, width, height, densityDpi, surface, flags)
            } catch (e: Throwable) {
                log(TAG, "createVirtualDisplay failed with flags=$flags; retrying minimal:", e)
                Instances.displayManager.createVirtualDisplay(vdName, width, height, densityDpi, surface, baseFlags)
            }
            log(TAG, "mirror decor=$wantDecor (launcher=${mLauncherPackage.orEmpty()})")
        } finally {
            Binder.restoreCallingIdentity(indent)
        }
        mDisplayId = mVirtualDisplay.display.displayId
        mDensityDpi = densityDpi
        log(TAG, "virtual display created: id=$mDisplayId, ${width}x$height,$densityDpi, surface=${surface != null}, launcher=${mLauncherPackage.orEmpty()}")

        try {
            Instances.iWindowManager.apply {
                val configuredImePolicy = AADisplayConfig.DisplayImePolicy.get(config)
                if (configuredImePolicy != DISPLAY_IME_POLICY_LOCAL) {
                    log(TAG, "override display IME policy: $configuredImePolicy -> $DISPLAY_IME_POLICY_LOCAL")
                }
                setDisplayImePolicy(mDisplayId, DISPLAY_IME_POLICY_LOCAL)
                setShouldShowWithInsecureKeyguard(mDisplayId, false)
                // Intentionally NOT calling setShouldShowSystemDecors(mDisplayId, false): we now WANT
                // system decorations on the mirror so launcher3/Pixel Launcher will accept it as a
                // home-capable display (see the 1 shl 9 flag at createVirtualDisplay above). On Android
                // 17 this IWindowManager setter was removed (AOSP 400864452) so the call was already a
                // dead no-op there; on pre-A17 it would turn decorations back off and fight the fix.
            }
        } catch (e : Throwable){
            log(TAG, "设置虚拟屏幕参数失败: ", e)
        }

        // Hide the navigation bar on the MIRROR ONLY. The 1 shl 9 system-decorations flag (needed so
        // launcher3/Pixel Launcher accepts this display as home-capable) also turns the nav bar on.
        // On a secondary display the bar is gated by DisplayPolicy.mHasNavigationBar, which is set
        // once in its constructor to DisplayContent.isSystemDecorationsSupported(); flipping it false
        // makes WMS.hasNavigationBar() return false, so SystemUI never creates the TYPE_NAVIGATION_BAR
        // window and its inset space is reclaimed (not just painted over). Home-capability does NOT
        // depend on the nav bar (that checks canHostHomeTask/isHomeSupported). One-shot write to a
        // volatile field; not a per-frame/hot path. STRICTLY scoped to the mirror display id; display
        // 0 (the phone) has its own DisplayPolicy object this never reaches. Fail-safe: any throw
        // (e.g. a renamed field on a future build) only leaves the nav bar visible, never a soft-reboot.
        runCatching {
            if (mDisplayId != Display.INVALID_DISPLAY && mDisplayId != Display.DEFAULT_DISPLAY) {
                val wms: Any = ServiceManager.getService(Context.WINDOW_SERVICE)
                val mRoot = wms.javaClass.getDeclaredField("mRoot").apply { isAccessible = true }.get(wms)
                val dc = mRoot?.javaClass?.getMethod("getDisplayContent", Integer.TYPE)?.invoke(mRoot, mDisplayId)
                val policy = dc?.javaClass?.getMethod("getDisplayPolicy")?.invoke(dc)
                if (policy != null) {
                    policy.javaClass.getDeclaredField("mHasNavigationBar")
                        .apply { isAccessible = true }
                        .setBoolean(policy, false)
                    log(TAG, "mirror nav bar suppressed (mHasNavigationBar=false) on display=$mDisplayId")
                }
            }
        }.onFailure { log(TAG, "nav bar suppress failed (non-fatal):", it) }
        //mDisplayWindowManager = context.createDisplayContext(mVirtualDisplay.display).getSystemService(WindowManager::class.java).apply {
        mDisplayWindowManager = context.createDisplayContext(mVirtualDisplay.display).createWindowContext(mVirtualDisplay.display, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null).getSystemService(WindowManager::class.java).apply {
            addView(
                mForceView,
                WindowManager.LayoutParams(
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                            or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                    PixelFormat.TRANSPARENT
                ).also {
                    it.gravity = Gravity.START or Gravity.TOP
                    it.screenOrientation = if (width > height) {
                        ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
                    } else {
                        ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                    }
                    it.alpha = 0f
                    it.width = 0
                    it.height = 0
                }
            )
        }
        Instances.iActivityTaskManager.registerTaskStackListener(mTaskStackListener)
        // Launcher first (LauncherPackage and HomePackage are the same resolved launcher). It sits
        // underneath, so Back from the auto-launch app or a failed launch shows the launcher, not black.
        startHomeLauncher()
        val token = mDisplayId
        scheduleStartupCheck(token, 0)
        mAutoLaunchPackage?.let { pkg ->
            // Posted so it runs after CoreManagerService has built the DisplayWindow for this session.
            mMainHandler.postDelayed({ launchAutoApp(pkg, token, allowRetry = true) }, AUTO_LAUNCH_DELAY_MS)
        }
        onVirtualDisplayCreated(mDisplayId)
    }

    /**
     * Startup guard: if the car display still has no task with a visible activity shortly after the
     * session starts (launch rejected, rerouted to another display, or never started), relaunch the
     * launcher. It never acts while any task is on the display, so it cannot override user choices.
     * Note: it does not detect a task that exists but draws nothing.
     */
    private fun scheduleStartupCheck(token: Int, attempt: Int) {
        mMainHandler.postDelayed({
            if (mIsDestroying || mDisplayId != token) return@postDelayed
            val tasks = tryOrNull { Instances.iActivityTaskManager.getAllRootTaskInfosOnDisplay(token) }
                ?.filter { it.topActivity != null }
            if (tasks == null) {
                log(TAG, "startup check skipped: task list unavailable (display=$token)")
                return@postDelayed
            }
            if (tasks.isEmpty()) {
                val home = mHomePackage
                if (home == null) {
                    log(TAG, "startup check: display empty and no launcher package (display=$token)")
                    return@postDelayed
                }
                log(TAG, "startup check: display empty, relaunch launcher (attempt ${attempt + 1}, display=$token)")
                mHomeTaskId = null
                startActivity(home, 0)
                if (attempt + 1 < STARTUP_CHECK_MAX_RELAUNCH) scheduleStartupCheck(token, attempt + 1)
            } else {
                log(TAG, "startup check ok: top=${tasks.first().topActivity?.packageName}, tasks=${tasks.size} (display=$token)")
            }
        }, STARTUP_CHECK_DELAY_MS)
    }

    /** Opens the "Launch on connect" app on the car display; verifies it and retries at most once. */
    private fun launchAutoApp(packageName: String, token: Int, allowRetry: Boolean) {
        if (mIsDestroying || mDisplayId != token) return
        val started = startAppOnDisplay(packageName, 0)
        log(TAG, "autoLaunch: start $packageName on display=$token started=$started retry=${!allowRetry}")
        mMainHandler.postDelayed({
            if (mIsDestroying || mDisplayId != token) return@postDelayed
            val tasks = tryOrNull { Instances.iActivityTaskManager.getAllRootTaskInfosOnDisplay(token) }
                ?.filter { it.topActivity != null } ?: return@postDelayed
            val present = tasks.any { it.topActivity?.packageName == packageName || it.baseActivity?.packageName == packageName }
            if (present) {
                log(TAG, "autoLaunch ok: $packageName on display=$token")
                return@postDelayed
            }
            // Retry only while nothing but the launcher is on the car screen (the user has not moved on).
            val onlyLauncher = tasks.all { it.topActivity?.packageName == mHomePackage }
            if (allowRetry && onlyLauncher) {
                launchAutoApp(packageName, token, allowRetry = false)
            } else {
                log(TAG, "autoLaunch failed: $packageName not on display=$token (onlyLauncher=$onlyLauncher)")
            }
        }, STARTUP_CHECK_DELAY_MS)
    }

    fun onReconnected(width: Int, height: Int, densityDpi: Int){
        mVirtualDisplay.resize(width, height, densityDpi)
        mDensityDpi = densityDpi
        refreshLauncherPackage("reconnect")
        trackPackage(mLauncherPackage, 0)
        trackPackage(mHomePackage, 0)
    }

    fun onDestroy() {
        mIsDestroying = true
        // Drop pending auto-launch / startup-check callbacks for this session.
        mMainHandler.removeCallbacksAndMessages(null)
        trackPackage(mLauncherPackage, 0)
        trackPackage(mHomePackage, 0)
        // Only apps used in this AAPwned session (on the car display) are force-stopped. Never:
        // AAPwned, the launchers, shared system components, an app the user is looking at on the
        // phone, or a session app the user moved to the phone (it is now "open on the phone").
        val protectedPackages = linkedSetOf<String>().apply {
            add(BuildConfig.APPLICATION_ID)
            mLauncherPackage?.trim()?.takeIf { it.isNotEmpty() }?.let { add(it) }
            mHomePackage?.trim()?.takeIf { it.isNotEmpty() }?.let { add(it) }
            tryOrNull { resolveDefaultHomePackage() }?.let { add(it) }
            addAll(NEVER_FORCE_STOP)
            addAll(getVisiblePackagesOnDisplay(Display.DEFAULT_DISPLAY))
        }
        tryOrNull { Instances.iActivityTaskManager.unregisterTaskStackListener(mTaskStackListener) }
        tryOrNull {
            val taskInfos = Instances.iActivityTaskManager.getAllRootTaskInfosOnDisplay(mDisplayId)
            val onCarNow = linkedSetOf<String>()
            taskInfos.forEach { task ->
                trackPackageFromTask(task)
                task.topActivity?.packageName?.let { onCarNow.add(it) }
                task.baseActivity?.packageName?.let { onCarNow.add(it) }
                removeTask(task.taskId)
            }
            val sessionPackages = synchronized(mTrackedPackageUsers) {
                // Handed off to the phone and not back on the car display at the end: leave it.
                protectedPackages.addAll(mHandedOffPackages.filter { it !in onCarNow })
                mHandedOffPackages.clear()
                mTrackedPackageUsers.mapValues { (_, users) -> users.toSet() }.also { mTrackedPackageUsers.clear() }
            }
            sessionPackages.keys.filter { !protectedPackages.contains(it) && isPersistentPackage(it) }
                .forEach { protectedPackages.add(it) }
            val skipped = sessionPackages.keys.filter { protectedPackages.contains(it) }
            if (skipped.isNotEmpty()) log(TAG, "onDestroy keep (AAPwned/launcher/system/on phone): ${skipped.joinToString()}")
            sessionPackages
                .filterKeys { pkg -> pkg.isNotBlank() && !protectedPackages.contains(pkg) }
                .forEach { (pkg, userIds) ->
                    userIds.ifEmpty { mutableSetOf(0) }.forEach { userId ->
                        try {
                            Instances.activityManagerHidden.forceStopPackageAsUser(pkg, userId)
                            log(TAG, "onDestroy forceStop: $pkg (user=$userId)")
                        } catch (e: Throwable) {
                            log(TAG, "onDestroy forceStop failed: $pkg (user=$userId)", e)
                        }
                    }
                }
        }
        tryOrNull {
            if(mDisplayId != Display.INVALID_DISPLAY) {
                // Second pass after initial removals to catch tasks recreated during teardown races.
                val remains = Instances.iActivityTaskManager.getAllRootTaskInfosOnDisplay(mDisplayId)
                remains.forEach { task ->
                    removeTask(task.taskId)
                }
            }
        }
        // ShellManager may already be dead during teardown; never let this crash system_server.
        try {
            mShellManager?.destroyVirtualDisplayAfter()
        } catch (e: Throwable) {
            log(TAG, "onDestroy destroyVirtualDisplayAfter ignored:", e)
        } finally {
            mShellManager = null
        }
        tryOrNull { CoreManagerService.systemContext.unbindService(mServiceConnection) }
        mSurfaceControls.values.forEach { it.release() }
        mSurfaceControls.clear()
        tryOrNull { mDisplayWindowManager.removeView(mForceView) }
        mVirtualDisplay.release()
        mDisplayId = Display.INVALID_DISPLAY
        mDensityDpi = 0
    }

    fun onTouch(event: MotionEvent) = injectInputEvent(event)

    fun onPressKey(action: Int) {
        injectInputEvent(createKeyEvent(KeyEvent.ACTION_DOWN, action))
        injectInputEvent(createKeyEvent(KeyEvent.ACTION_UP, action))
        if (action == KeyEvent.KEYCODE_BACK) {
            // Match Home-button behavior: if back navigation returns to home and a PiP task is left
            // pinned, remove it so the launcher view is clean.
            Handler(Looper.getMainLooper()).post {
                clearPinnedTasksIfHomeFront("back")
            }
            Handler(Looper.getMainLooper()).postDelayed({
                clearPinnedTasksIfHomeFront("back-delay")
            }, 350L)
        }
    }

    fun addMirror(surfaceControl: SurfaceControl){
        val sc = SurfaceControl::class.java.newInstance(args(), argTypes()) as SurfaceControl
        try{
            if(!Instances.iWindowManager.mirrorDisplay(mDisplayId, sc)){
                sc.release()
                return
            }
        } catch (e: Throwable){
            TipUtil.showToast("addMirror error: ${e.message}")
            log(TAG, "addMirror error:", e)
            sc.release()
            return
        }
        if (!sc.isValid) {
            sc.release()
            TipUtil.showToast("addMirror not Valid")
            return
        }
        try {
            mTransaction
                .apply {
                    invokeMethod("show", args(sc), argTypes(SurfaceControl::class.java))
                }
                .reparent(sc, surfaceControl)
                .apply()
        } catch (e: Throwable){
            log(TAG, "addMirror show error:", e)
            return
        }
        mSurfaceControls.put(surfaceControl, sc)?.release()
    }

    fun removeMirror(surfaceControl: SurfaceControl){
        mSurfaceControls.remove(surfaceControl)?.also {sc ->
            mTransaction.apply {
                invokeMethod("remove", args(sc), argTypes(SurfaceControl::class.java))
            }.apply()
            sc.release()
        }
    }

    fun getRecentTask(): RecentTask {
        return try{
            RecentTask(
                recentTaskInfo(0),
                if(mDisplayId == Display.INVALID_DISPLAY) emptyList() else recentTaskInfo(mDisplayId)
            )
        } catch (e: Throwable){
            log(TAG, "RecentTask Exception", e)
            RecentTask(emptyList(), emptyList())
        }
    }

    /**
     * Launch the app corresponding to Home key (usually the launcher)
     * Called when user presses Home key
     */
    fun startLauncher(){
        startHomeLauncher()
        // On some ROMs, moving Home to front auto-pins the previous video task (PiP).
        // Clean up pinned tasks on the AA virtual display so Home returns to a normal state.
        clearPinnedTasksOnDisplay("home")
        Handler(Looper.getMainLooper()).postDelayed({
            clearPinnedTasksOnDisplay("home-delay")
        }, 350L)
    }

    /**
     * Launch the app corresponding to Home package name
     * If the app is already running, bring it to front; otherwise start a new instance
     */
    private fun startHomeLauncher(){
        val home = mHomePackage
        if(home == null) {
            log(TAG, "startHomeLauncher skipped: no launcher package")
            return
        }
        // Only bring the recorded Home task forward if it is actually on the car display. A stale
        // id, or a launcher task that lives on the phone display, would otherwise make Home a no-op.
        val recorded = mHomeTaskId
        if (recorded != null && isTaskOnDisplay(recorded)) {
            if (moveTaskToFront(recorded)) return
        }
        // A launcher task already on the car display under a different id: reuse it.
        val existing = findTaskOnDisplay(home)
        if (existing != null) {
            mHomeTaskId = existing
            if (moveTaskToFront(existing)) return
        }
        mHomeTaskId = null
        startActivity(home, 0)
    }

    private fun childTaskIds(taskInfo: Any): IntArray? =
        runCatching { taskInfo.javaClass.getField("childTaskIds").get(taskInfo) as? IntArray }.getOrNull()

    private fun isTaskOnDisplay(taskId: Int): Boolean {
        val tasks = tryOrNull { Instances.iActivityTaskManager.getAllRootTaskInfosOnDisplay(mDisplayId) } ?: return false
        return tasks.any { it.taskId == taskId || childTaskIds(it)?.contains(taskId) == true }
    }

    private fun findTaskOnDisplay(packageName: String): Int? {
        val tasks = tryOrNull { Instances.iActivityTaskManager.getAllRootTaskInfosOnDisplay(mDisplayId) } ?: return null
        return tasks.firstOrNull { it.topActivity?.packageName == packageName || it.baseActivity?.packageName == packageName }?.taskId
    }

    /**
     * Starts a regular app on the car display the way a home screen does: its MAIN/LAUNCHER launch
     * intent (not the launcher-style ACTION_VIEW intent used for the Home launcher).
     */
    private fun startAppOnDisplay(packageName: String, userId: Int): Boolean {
        try {
            if (mDisplayId == Display.INVALID_DISPLAY) return false
            val launchIntent = Instances.packageManager.getLaunchIntentForPackage(packageName) ?: run {
                log(TAG, "autoLaunch: no launch intent for $packageName")
                return false
            }
            launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            log(TAG, "startAppOnDisplay: ${launchIntent.component} on display=$mDisplayId user=$userId")
            context.invokeMethod(
                "startActivityAsUser",
                args(
                    launchIntent,
                    ActivityOptions.makeBasic().apply {
                        launchDisplayId = mDisplayId
                        this.invokeMethod("setCallerDisplayId", args(mDisplayId), argTypes(Integer.TYPE))
                    }.toBundle(),
                    UserHandle::class.java.newInstance(args(userId), argTypes(Integer.TYPE))
                ), argTypes(Intent::class.java, Bundle::class.java, UserHandle::class.java)
            )
            return true
        } catch (e: Throwable) {
            log(TAG, "startAppOnDisplay error: $packageName", e)
            return false
        }
    }

    fun startActivity(packageName: String, userId: Int): Boolean{
        try {
            if(mDisplayId == Display.INVALID_DISPLAY) return false
            val componentName = resolveLaunchComponent(packageName) ?: return false
            log(TAG, "startActivity: $componentName on display=$mDisplayId user=$userId")
            context.invokeMethod(
                "startActivityAsUser",
                args(
                    Intent().apply {
                        //addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        component = componentName
                        `package` = component?.packageName ?: return false
                        action = Intent.ACTION_VIEW
                        putExtra("displayId", mDisplayId)
                        //putExtra("isUcarMode", true)
                        setFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    },
                    ActivityOptions.makeBasic().apply {
                        launchDisplayId = mDisplayId
                        this.invokeMethod("setCallerDisplayId", args(mDisplayId), argTypes(Integer.TYPE))
                    }.toBundle(),
                    UserHandle::class.java.newInstance(
                        args(userId),
                        argTypes(Integer.TYPE)
                    )
                ), argTypes(Intent::class.java, Bundle::class.java, UserHandle::class.java)
            )
            return true
      } catch (e: Throwable) {
          log(TAG, "startActivity error:", e)
          return false
      }
    }

    private fun refreshLauncherPackage(reason: String) {
        config?.reload()
        val configured = AADisplayConfig.LauncherPackage.get(config)
        val resolved = resolveLauncherPackage(configured)
        if (mLauncherPackage != resolved) {
            log(TAG, "launcher[$reason]: configured=${configured.orEmpty()}, resolved=${resolved.orEmpty()}")
        }
        mLauncherPackage = resolved
        mHomePackage = resolved

        // "Launch on connect": any launchable app other than AAPwned, the launcher, or the device home.
        val autoConfigured = AADisplayConfig.AutoLaunchPackage.get(config)?.trim()?.takeIf { it.isNotEmpty() }
        val autoResolved = autoConfigured?.takeIf { pkg ->
            pkg != resolved &&
                pkg != BuildConfig.APPLICATION_ID &&
                pkg != resolveDefaultHomePackage() &&
                tryOrNull { Instances.packageManager.getLaunchIntentForPackage(pkg) } != null
        }
        if (mAutoLaunchPackage != autoResolved || (autoConfigured != null && autoResolved == null)) {
            log(TAG, "autoLaunch[$reason]: configured=${autoConfigured.orEmpty()}, resolved=${autoResolved ?: "none"}")
        }
        mAutoLaunchPackage = autoResolved
    }

    private fun resolveLauncherPackage(configured: String?): String? {
        val requested = configured?.trim()?.takeIf { it.isNotEmpty() }
        if (requested != null && resolveLaunchComponent(requested) != null) {
            return requested
        }
        if (requested != null) {
            log(TAG, "configured launcher unavailable: $requested")
        }

        val defaultHome = resolveDefaultHomePackage()
        val homeCandidates = queryHomeLauncherPackages()
        val fallback = homeCandidates.firstOrNull { pkg -> pkg != defaultHome }

        log(
            TAG,
            "launcher fallback: defaultHome=${defaultHome.orEmpty()}, candidates=${homeCandidates.joinToString()}, selected=${fallback.orEmpty()}"
        )
        // Never leave the mirror empty/black: fall back to AAPwned's own built-in launcher.
        return fallback ?: BUILTIN_LAUNCHER
    }

    private fun resolveLaunchComponent(packageName: String): ComponentName? {
        val requested = packageName.trim()
        if (requested.isEmpty()) return null
        return if (requested.contains("/")) {
            val packageComponent = requested.split("/", limit = 2)
            if (packageComponent.size != 2) return null
            ComponentName.createRelative(packageComponent[0], packageComponent[1])
        } else {
            Instances.packageManager.getLaunchIntentForPackage(requested)?.component
        }
    }

    private fun resolveDefaultHomePackage(): String? {
        val homeIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        val resolveInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.packageManager.resolveActivity(
                homeIntent,
                PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_DEFAULT_ONLY.toLong())
            )
        } else {
            @Suppress("DEPRECATION")
            context.packageManager.resolveActivity(homeIntent, PackageManager.MATCH_DEFAULT_ONLY)
        } ?: return null

        val pkg = resolveInfo.activityInfo?.packageName?.trim().orEmpty()
        val cls = resolveInfo.activityInfo?.name?.trim().orEmpty()
        return pkg.takeIf { isHomeCandidateAllowed(it, cls) }
    }

    private fun queryHomeLauncherPackages(): List<String> {
        val homeIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        val candidates = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.packageManager.queryIntentActivities(
                homeIntent,
                PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_ALL.toLong())
            )
        } else {
            @Suppress("DEPRECATION")
            context.packageManager.queryIntentActivities(homeIntent, PackageManager.MATCH_ALL)
        }

        return candidates
            .mapNotNull { resolveInfo ->
                val pkg = resolveInfo.activityInfo?.packageName?.trim().orEmpty()
                val cls = resolveInfo.activityInfo?.name?.trim().orEmpty()
                pkg.takeIf { isHomeCandidateAllowed(it, cls) && resolveLaunchComponent(it) != null }
            }
            .distinct()
    }

    private fun isHomeCandidateAllowed(pkg: String, cls: String): Boolean {
        if (pkg.isBlank() || BLOCKED_HOME_PACKAGES.contains(pkg)) return false
        if (cls.contains("FallbackHome", ignoreCase = true)) return false
        if (cls.contains("ResolverActivity", ignoreCase = true)) return false
        return true
    }

    fun startTaskId(taskId: Int?, packageName: String, userId: Int): Boolean {
        if(mDisplayId == Display.INVALID_DISPLAY) return false
        if(taskId == null){
            return startActivity(packageName, userId)
        }
        return try {
            moveTaskId(taskId, true)
        } catch (e: Throwable){
            log(TAG,"startTaskId error:", e)
            startActivity(packageName, userId)
        }
    }

    fun moveTaskId(taskId: Int, isVirtualDisplay: Boolean): Boolean {
        if(mDisplayId == Display.INVALID_DISPLAY) return false
        if (!isVirtualDisplay) {
            // Moving a car-screen task to the phone hands its app over to the phone.
            tryOrNull { Instances.iActivityTaskManager.getAllRootTaskInfosOnDisplay(mDisplayId) }
                ?.firstOrNull { it.taskId == taskId || childTaskIds(it)?.contains(taskId) == true }
                ?.let { markHandedOff(packagesOfTask(it)) }
        }
        try {
            Instances.iActivityTaskManager.moveRootTaskToDisplay(taskId, if(isVirtualDisplay) mDisplayId else 0)
        } catch (e: Throwable){
            log(TAG,"moveTaskId error:", e)
        }
        return try {
            moveTaskToFront(taskId)
        } catch (e: Throwable){
            log(TAG,"moveTaskId error:", e)
            false
        }
    }

    @SuppressLint("MissingPermission")
    fun moveTaskToFront(taskId: Int): Boolean {
        if(mDisplayId == Display.INVALID_DISPLAY) return false
        return try {
            Instances.activityManager.moveTaskToFront(taskId, 0)
            true
        } catch (e: Throwable){
            log(TAG,"moveTaskToFront error:", e)
            false
        }
    }

    fun removeTask(taskId: Int): Boolean {
        if(mDisplayId == Display.INVALID_DISPLAY) return false
        return try {
            Instances.iActivityTaskManager.removeTask(taskId)
            true
        } catch (e: Throwable){
            log(TAG,"removeTask error:", e)
            false
        }
    }

    /**
     * Move the second task to front
     * If the second task is the Home package app, move the third task to front instead
     */
    fun moveSecondTaskToFront(){
        if(mDisplayId == Display.INVALID_DISPLAY)
            return
        val allRootTaskInfosOnDisplay = Instances.iActivityTaskManager.getAllRootTaskInfosOnDisplay(mDisplayId).filter { i -> i.topActivity != null }
        if(allRootTaskInfosOnDisplay.size < 2){
            return
        }
        moveTaskToFront(
            if(allRootTaskInfosOnDisplay.size == 2 || allRootTaskInfosOnDisplay[1].topActivity!!.packageName != mHomePackage){
                allRootTaskInfosOnDisplay[1].taskId
            } else {
                allRootTaskInfosOnDisplay[2].taskId
            }
        )
    }

    private fun clearPinnedTasksOnDisplay(reason: String) {
        if (mDisplayId == Display.INVALID_DISPLAY) return
        val tasks = try {
            Instances.iActivityTaskManager.getAllRootTaskInfosOnDisplay(mDisplayId)
        } catch (e: Throwable) {
            log(TAG, "clearPinnedTasksOnDisplay error:", e)
            return
        }
        tasks
            .filter { taskInfo ->
                taskInfo.topActivity != null && isPinnedWindowMode(taskInfo)
            }
            .forEach { taskInfo ->
                log(
                    TAG,
                    "clearPinnedTasksOnDisplay[$reason]: remove task=${taskInfo.taskId}, top=${taskInfo.topActivity?.flattenToShortString()}"
                )
                removeTask(taskInfo.taskId)
            }
    }

    private fun clearPinnedTasksIfHomeFront(reason: String) {
        if (mDisplayId == Display.INVALID_DISPLAY) return
        val tasks = try {
            Instances.iActivityTaskManager.getAllRootTaskInfosOnDisplay(mDisplayId)
        } catch (e: Throwable) {
            log(TAG, "clearPinnedTasksIfHomeFront error:", e)
            return
        }
        if (tasks.isEmpty()) return
        val front = tasks.firstOrNull { it.topActivity != null }
        val frontPackage = front?.topActivity?.packageName
        if (frontPackage == null || mHomePackage == null) return
        if (frontPackage == mHomePackage) {
            clearPinnedTasksOnDisplay(reason)
        }
    }

    private fun isPinnedWindowMode(taskInfo: Any): Boolean {
        return try {
            val mode = taskInfo.invokeMethod("getWindowingMode", args(), argTypes()) as? Int
            mode == WINDOWING_MODE_PINNED
        } catch (_: Throwable) {
            false
        }
    }

    private fun injectInputEvent(event: InputEvent): Boolean {
        if (mDisplayId == Display.INVALID_DISPLAY) return false
        return try {
            event.invokeMethod("setDisplayId", args(mDisplayId), argTypes(Integer.TYPE))
            val result = Instances.iInputManager.injectInputEvent(event, 0)
            if (!result) {
                log(TAG, "injectInputEvent failed: ${event.javaClass.simpleName}")
            }
            result
        } catch (e: Throwable) {
            log(TAG, "injectInputEvent exception:", e)
            false
        }
    }

    /**
     * Matches Android's VirtualDisplayTaskEmbedder key event shape for back navigation.
     * See AOSP: VirtualDisplayTaskEmbedder#createKeyEvent()
     */
    private fun createKeyEvent(action: Int, keyCode: Int): KeyEvent {
        val whenMillis = SystemClock.uptimeMillis()
        return KeyEvent(
            whenMillis,
            whenMillis,
            action,
            keyCode,
            0,
            0,
            KeyCharacterMap.VIRTUAL_KEYBOARD,
            0,
            KeyEvent.FLAG_FROM_SYSTEM or KeyEvent.FLAG_VIRTUAL_HARD_KEY,
            InputDevice.SOURCE_KEYBOARD
        )
    }

    // Task-stack callbacks arrive on a system_server worker thread; teardown runs on main.
    private fun trackPackage(packageName: String?, userId: Int = 0) {
        val pkg = packageName?.trim()?.takeIf { it.isNotEmpty() } ?: return
        synchronized(mTrackedPackageUsers) {
            mTrackedPackageUsers.getOrPut(pkg) { linkedSetOf() }.add(userId)
        }
    }

    // Persistent system apps (telephony, system UI and similar) are never session apps.
    private fun isPersistentPackage(pkg: String): Boolean = runCatching {
        (Instances.packageManager.getApplicationInfo(pkg, 0).flags and android.content.pm.ApplicationInfo.FLAG_PERSISTENT) != 0
    }.getOrDefault(false)

    /** Records the session packages of a car-display task the user is moving to the phone. */
    private fun markHandedOff(packages: Collection<String>) {
        if (packages.isEmpty()) return
        synchronized(mTrackedPackageUsers) {
            packages.filter { mTrackedPackageUsers.containsKey(it) }.forEach { mHandedOffPackages.add(it) }
        }
    }

    private fun packagesOfTask(task: Any): Set<String> {
        val packages = linkedSetOf<String>()
        runCatching { task.getObjectAs("topActivity", ComponentName::class.java) as? ComponentName }.getOrNull()?.packageName?.let { packages.add(it) }
        runCatching { task.getObjectAs("baseActivity", ComponentName::class.java) as? ComponentName }.getOrNull()?.packageName?.let { packages.add(it) }
        return packages
    }

    private fun taskDisplayId(taskInfo: Any): Int =
        runCatching { taskInfo.javaClass.getField("displayId").getInt(taskInfo) }.getOrDefault(Display.INVALID_DISPLAY)

    /**
     * Packages the user is looking at on [displayId] right now (visible tasks). At teardown, a
     * session app that was moved to the phone and is in use there is left alone. A background task
     * on the phone does not protect it: the user asked for session apps (e.g. YouTube watched on
     * the car screen) to be stopped. With the phone locked after car-off nothing is visible.
     * Falls back to the top task if TaskInfo.isVisible cannot be read.
     */
    private fun getVisiblePackagesOnDisplay(displayId: Int): Set<String> {
        val tasks = tryOrNull { Instances.iActivityTaskManager.getAllRootTaskInfosOnDisplay(displayId) } ?: return emptySet()
        val visibleField = runCatching { tasks.firstOrNull()?.javaClass?.getField("isVisible") }.getOrNull()
        val shown = if (visibleField != null) {
            tasks.filter { task -> runCatching { visibleField.getBoolean(task) }.getOrDefault(false) }
        } else {
            listOfNotNull(tasks.firstOrNull { it.topActivity != null })
        }
        val packages = linkedSetOf<String>()
        shown.forEach { task ->
            task.topActivity?.packageName?.takeIf { it.isNotBlank() }?.let { packages.add(it) }
            task.baseActivity?.packageName?.takeIf { it.isNotBlank() }?.let { packages.add(it) }
        }
        return packages
    }

    private fun trackPackageFromTask(taskInfo: Any) {
        val userId = runCatching {
            taskInfo.getObjectAs("userId", Int::class.javaPrimitiveType) as? Int
        }.getOrNull() ?: 0
        runCatching {
            taskInfo.getObjectAs("topActivity", ComponentName::class.java) as? ComponentName
        }.getOrNull()?.packageName?.let { trackPackage(it, userId) }
        runCatching {
            taskInfo.getObjectAs("baseActivity", ComponentName::class.java) as? ComponentName
        }.getOrNull()?.packageName?.let { trackPackage(it, userId) }
        runCatching {
            taskInfo.getObjectAs("baseIntent", Intent::class.java) as? Intent
        }.getOrNull()?.component?.packageName?.let { trackPackage(it, userId) }
    }

    /**
     * Get recent task list for the specified display
     * Filter out ignored package names and Home package app
     */
    private fun recentTaskInfo(displayId: Int): List<RecentTaskInfo> {
        val allRootTaskInfosOnDisplay = Instances.iActivityTaskManager.getAllRootTaskInfosOnDisplay(displayId)
        log(TAG, "RecentTask $displayId, ${allRootTaskInfosOnDisplay.size}")
        return allRootTaskInfosOnDisplay
            .map { taskInfo ->
                val topActivity = taskInfo.topActivity ?: return@map null
                // Filter out ignored package names and Home package
                if(IGNORE_RECENT_PACKAGE.contains(topActivity.packageName) || mHomePackage == topActivity.packageName) {
                    return@map null
                }

                var taskDescription = taskInfo.taskDescription
                if(taskDescription == null){
                    taskDescription = Instances.iActivityTaskManager.getTaskDescription(taskInfo.taskId) ?: return@map null
                }

                var icon = runCatching { taskDescription.icon }.getOrNull()
                if (icon == null) {
                    icon = Instances.packageManager.getActivityIcon(topActivity).toBitmap()
                }
                var label = taskDescription.label
                if(label == null){
                    label = Instances.packageManager.getActivityInfo(topActivity, 0).loadLabel(Instances.packageManager).toString()
                }

                val packageName = topActivity.packageName

                var snapshot: Bitmap? = runCatching {
                    try {
                        if (Build.VERSION.SDK_INT >= 34) {//14+
                            Instances.iActivityTaskManager.getTaskSnapshot(taskInfo.taskId, true, true)
                        } else {
                            Instances.iActivityTaskManager.getTaskSnapshot(taskInfo.taskId, true)
                        }
                    } catch (e: Throwable){
                        Instances.iActivityTaskManager.getTaskSnapshot(taskInfo.taskId, true)
                    }?.let { taskSnapshot ->
                        taskSnapshot.hardwareBuffer?.let { buffer ->
                            Bitmap.wrapHardwareBuffer(buffer, taskSnapshot.colorSpace)
                        }
                    }
                }.let { result ->
                    if(result.isFailure){
                        log(TAG,"load snapshot exception", result.exceptionOrNull())
                        null
                    } else {
                        result.getOrNull()
                    }
                }

                log(TAG, "RecentTask: $packageName, ${taskInfo.taskId}, snapshot:${snapshot != null}")

                RecentTaskInfo(
                    icon,
                    taskInfo.taskId,
                    label,
                    snapshot
                )
            }
            .filterNotNull()
    }


    inner class TaskStackListener : ITaskStackListener.Stub() {
        override fun onTaskStackChanged() {}
        override fun onActivityPinned(packageName: String?, userId: Int, taskId: Int, stackId: Int) {}
        override fun onActivityUnpinned() {}
        override fun onActivityRestartAttempt(task: ActivityManager.RunningTaskInfo?, homeTaskVisible: Boolean, clearedTask: Boolean, wasVisible: Boolean) {}
        override fun onActivityForcedResizable(packageName: String?, taskId: Int, reason: Int) {}
        override fun onActivityDismissingDockedTask() {}
        override fun onActivityLaunchOnSecondaryDisplayFailed(taskInfo: ActivityManager.RunningTaskInfo?, requestedDisplayId: Int) {
            if (requestedDisplayId == mDisplayId) {
                log(TAG, "launch on car display FAILED: ${taskInfo?.topActivity ?: taskInfo?.baseActivity} (display=$requestedDisplayId)")
            }
        }
        override fun onActivityLaunchOnSecondaryDisplayRerouted(taskInfo: ActivityManager.RunningTaskInfo?, requestedDisplayId: Int) {
            if (requestedDisplayId == mDisplayId) {
                log(TAG, "launch on car display REROUTED: ${taskInfo?.topActivity ?: taskInfo?.baseActivity} (display=$requestedDisplayId)")
            }
        }
        /**
         * Called when a new task is created
         * Record task IDs for Home package and default launch package
         */
        override fun onTaskCreated(taskId: Int, componentName: ComponentName?) {
            // This fires for tasks created on ANY display, so it must not feed the teardown
            // force-stop list (that used to kill every app opened on the phone during a drive).
            // Session apps are recorded from the car display only: onTaskMovedToFront,
            // onTaskDescriptionChanged, onTaskDisplayChanged and the teardown snapshot (a launch is
            // recorded once it actually shows on the car display, not when it is requested).
            val packageName = componentName?.packageName ?: return
            if(packageName == mHomePackage) {
                mHomeTaskId = taskId
            }
        }

        /**
         * Called when a task is removed
         * If the removed task is the Home package, restart it
         */
        override fun onTaskRemoved(taskId: Int) {
            if(mIsDestroying) {
                if(mHomeTaskId == taskId) {
                    mHomeTaskId = null
                }
                return
            }
            if(mHomeTaskId == taskId) {
                mHomeTaskId = null
                startHomeLauncher()
            }
        }
        override fun onTaskMovedToFront(taskInfo: ActivityManager.RunningTaskInfo) {
            // Every app shown on the car display comes to the front there at least once.
            if (!mIsDestroying && mDisplayId != Display.INVALID_DISPLAY && taskDisplayId(taskInfo) == mDisplayId) {
                trackPackageFromTask(taskInfo)
            }
        }
        override fun onTaskDescriptionChanged(taskInfo: ActivityManager.RunningTaskInfo) {
            // Fires as each new activity sets its task description, which also catches an app that
            // opened inside another app's task on the car display and closed again before teardown.
            if (!mIsDestroying && mDisplayId != Display.INVALID_DISPLAY && taskDisplayId(taskInfo) == mDisplayId) {
                trackPackageFromTask(taskInfo)
            }
        }
        override fun onActivityRequestedOrientationChanged(taskId: Int, requestedOrientation: Int) {}
        override fun onTaskRemovalStarted(taskInfo: ActivityManager.RunningTaskInfo?) {}
        override fun onTaskProfileLocked(taskInfo: ActivityManager.RunningTaskInfo?) {}
        override fun onTaskProfileLocked(taskInfo: ActivityManager.RunningTaskInfo?, userId: Int) {}
        override fun onTaskSnapshotChanged(taskId: Int, snapshot: TaskSnapshot?) {}
        override fun onBackPressedOnTaskRoot(taskInfo: ActivityManager.RunningTaskInfo?) {}
        override fun onTaskDisplayChanged(taskId: Int, newDisplayId: Int) {
            if (mIsDestroying || mDisplayId == Display.INVALID_DISPLAY) return
            val task = tryOrNull { Instances.iActivityTaskManager.getAllRootTaskInfosOnDisplay(newDisplayId) }
                ?.firstOrNull { it.taskId == taskId || childTaskIds(it)?.contains(taskId) == true } ?: return
            if (newDisplayId == mDisplayId) {
                // A phone app moved onto the car display (recent-task panel) joins the session.
                trackPackageFromTask(task)
                synchronized(mTrackedPackageUsers) { mHandedOffPackages.removeAll(packagesOfTask(task)) }
            } else if (newDisplayId == Display.DEFAULT_DISPLAY) {
                // A session app moved to the phone is now open on the phone: do not stop it later.
                markHandedOff(packagesOfTask(task))
            }
        }
        override fun onRecentTaskListUpdated() {}
        override fun onRecentTaskRemovedForAddTask(taskId: Int) {}
        // Added to ITaskStackListener in One UI 9 / Android 17 (verified on SM-F971U, F971USQS5AZL7).
        // system_server invokes local listeners directly (TaskChangeNotificationController
        // .forAllLocalListeners), so a missing override is an AbstractMethodError on a system_server
        // thread -> system_server killed -> soft reboot. No-op is correct: real task lifecycle is
        // already tracked via onTaskRemoved / onTaskMovedToFront / onTaskDescriptionChanged.
        override fun onRecentTaskRemoved(taskId: Int) {}
        override fun onRecentTaskListFrozenChanged(frozen: Boolean) {}
        override fun onTaskFocusChanged(taskId: Int, focused: Boolean) {}
        override fun onTaskRequestedOrientationChanged(taskId: Int, requestedOrientation: Int) {}
        override fun onActivityRotation(displayId: Int) {}
        override fun onTaskMovedToBack(taskInfo: ActivityManager.RunningTaskInfo?) {}
        override fun onLockTaskModeChanged(mode: Int) {}
        override fun onTaskSnapshotInvalidated(taskId: Int) {}

        //Samsung OneUi
        override fun onActivityDismissingSplitTask(str: String?) {}
        override fun onOccludeChangeNotice(componentName: ComponentName?, z: Boolean) {}
        override fun onTaskbarIconVisibleChangeRequest(componentName: ComponentName?, z: Boolean) {}
        //Samsung OneUi 7
        override fun onTaskWindowingModeChanged(i: Int) {}
    }
}
