package io.github.stashboy.aa.pwned.xposed

import android.annotation.SuppressLint
import android.app.*
import android.content.*
import android.os.*
import android.view.*
import com.github.kyuubiran.ezxhelper.utils.*
import de.robv.android.xposed.XSharedPreferences
import io.github.stashboy.aa.pwned.BuildConfig
import io.github.stashboy.aa.pwned.model.RecentTask
import io.github.stashboy.aa.pwned.ui.aa.AaVirtualDisplayAdapter
import io.github.stashboy.aa.pwned.ui.window.DisplayWindow
import io.github.stashboy.aa.pwned.util.AADisplayConfig
import io.github.stashboy.aa.pwned.xposed.util.Instances
import io.github.nitsuya.template.bases.runIO
import io.github.nitsuya.template.bases.runMain
import io.github.qauxv.ui.CommonContextWrapper
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

class CoreManagerService private constructor(): ICoreManager.Stub() {
    companion object {
        const val TAG = "CoreManagerService"

        val instance: CoreManagerService by lazy {
            CoreManagerService().apply {
                log(TAG, "AADisplay service initialized")
            }
        }

        @SuppressLint("StaticFieldLeak")
        private lateinit var systemContextHost: Context
        var systemContext: Context
            get() = systemContextHost
            set(value) {
                log(TAG, "SystemContext.params is null: ${value.params}")
                systemContextHost = value.createContext(value.params ?: ContextParams.Builder().build())
            }

        // Created in systemReady(), while the boot-time module APK still exists: XSharedPreferences
        // resolves the prefs file path in its constructor by parsing the module APK. A module update
        // installed without a reboot deletes that APK, so a first construction after it would fall
        // back to an unreadable legacy path and system_server would run on default settings.
        // reload() later re-reads the already resolved file.
        private val configPrefs: XSharedPreferences by lazy {
            XSharedPreferences(BuildConfig.APPLICATION_ID, AADisplayConfig.ConfigName)
        }
        @Volatile private var configUnreadableLogged = false
        val config: XSharedPreferences?
            get() {
                val prefs = configPrefs
                if (prefs.file.canRead()) {
                    configUnreadableLogged = false
                    return prefs
                }
                if (!configUnreadableLogged) {
                    configUnreadableLogged = true
                    log(TAG, "config unreadable: ${prefs.file}; using defaults")
                }
                return null
            }

        private var mDisplayWindow: DisplayWindow? = null
        private var mAaVirtualDisplayAdapter: AaVirtualDisplayAdapter? = null
        private var mDisplayCreateInProgress = false
        // A teardown request that arrived while a new session was still being created (there is no
        // DisplayWindow yet to run it). Run once the session exists, unless a newer create supersedes it.
        private var mPendingTeardownReason: String? = null
        private data class DisplayProfile(
            val width: Int,
            val height: Int,
            val densityDpi: Int
        ) {
            val isLandscape: Boolean
                get() = width >= height
        }
        private var mLockedDisplayProfile: DisplayProfile? = null

        private fun sanitizeDisplayProfile(width: Int, height: Int, densityDpi: Int): DisplayProfile {
            return DisplayProfile(
                width = width.coerceAtLeast(1),
                height = height.coerceAtLeast(1),
                densityDpi = densityDpi.coerceAtLeast(1)
            )
        }

        /**
         * Lock profile per active AA display session.
         * - New display session: (re)learn from current size.
         * - Reconnect within same session: keep locked size unless orientation flips.
         */
        private fun resolveDisplayProfile(
            width: Int,
            height: Int,
            densityDpi: Int,
            newSession: Boolean
        ): DisplayProfile {
            val candidate = sanitizeDisplayProfile(width, height, densityDpi)
            val current = mLockedDisplayProfile
            if (current == null) {
                mLockedDisplayProfile = candidate
                log(TAG, "displayProfile locked: ${candidate.width}*${candidate.height},${candidate.densityDpi}")
                return candidate
            }
            if (newSession) {
                if (current != candidate) {
                    mLockedDisplayProfile = candidate
                    log(
                        TAG,
                        "displayProfile relocked(new-session): ${current.width}*${current.height},${current.densityDpi} -> ${candidate.width}*${candidate.height},${candidate.densityDpi}"
                    )
                }
                return mLockedDisplayProfile!!
            }
            if (current.isLandscape != candidate.isLandscape) {
                mLockedDisplayProfile = candidate
                log(
                    TAG,
                    "displayProfile relocked(orientation): ${current.width}*${current.height},${current.densityDpi} -> ${candidate.width}*${candidate.height},${candidate.densityDpi}"
                )
                return candidate
            }
            if (current != candidate) {
                log(
                    TAG,
                    "displayProfile keep-locked(reconnect): locked=${current.width}*${current.height},${current.densityDpi}, incoming=${candidate.width}*${candidate.height},${candidate.densityDpi}"
                )
            }
            return current
        }

        private fun clearDisplayProfileLock() {
            mLockedDisplayProfile?.also {
                log(TAG, "displayProfile cleared: ${it.width}*${it.height},${it.densityDpi}")
            }
            mLockedDisplayProfile = null
        }

        @SuppressLint("UnspecifiedRegisterReceiverFlag")
        fun systemReady() {
//            systemContext.registerReceiver(CoreBroadcastReceiver, IntentFilter().apply {
//                addAction("com.google.android.gearhead.ASSISTANT_STATE_CHANGED")
//                addAction("com.google.android.apps.auto.carservice.service.impl.NEARBY_ACTION_STOP_PROJECTION")
//                addAction("com.google.android.gms.car.STARTUP_LATENCY_MEASUREMENT_EVENT")
//                addAction("com.google.android.gms.car.FRX")
//                addAction("com.google.android.gms.car.DISCONNECTED")
//                addAction("com.google.android.gms.car.BIND_CAR_INPUT")
//                addAction("com.google.android.gms.car.PROJECTION_STARTED")
//                addAction("com.google.android.gms.car.PROJECTION_ENDED")
//                addAction("com.google.android.gms.car.FIRST_ACTIVITY")
//            })

            TipUtil.init(systemContext, "[AADisplay] ")
            Instances.init(systemContext)
            // Pin the module's resources so the floating controller keeps inflating after module
            // updates installed without a reboot. See ModuleAssets.
            ModuleAssets.pinForSystemServer(systemContext)
            // Resolve the module config path now, while the boot-time APK exists (see configPrefs).
            runCatching { log(TAG, "config path resolved at boot: ${configPrefs.file} (readable=${configPrefs.file.canRead()})") }
                .onFailure { e -> log(TAG, "config path resolve at boot failed", e) }

//            runIO {
//                try{
//                    com.google.android.gms.car.a::class.java.invokeStaticMethod("b", args(systemContext), argTypes(Context::class.java))
//                    val classDynamicApiFactory = com.google.android.gms.car.a::class.java.field("a", true, Class::class.java).get(null)
//                    val instance = PathClassLoader(
//                        "/data/local/car_sdk_impl/sdk_impl.jar",
//                        CarSdkClassLoader(this.javaClass.classLoader)
//                    )
//                    instance.loadClass("com.google.android.gms.car.internal.GmsVersionChecker").invokeStaticMethod("disableGmsVersionChecks")
//                    instance.loadClass("com.google.android.gms.car.CarVersionUtils").invokeStaticMethod("versionCheck")
//                    classDynamicApiFactory.field("instance", true, ClassLoader::class.java).set(null, instance)
//                    val car = Car.createCar(systemContext, object: CarConnectionCallback(){
//                        override fun onConnected(car: Car) {
//                            log(TAG, "AA已连接")
//                            val carManager = car.getCarManager("car_1p")
//                            Companion.instance?.showToast("AA carManager: ${carManager!=null} -> ${carManager?.javaClass?.name}")
//                            log(TAG, "AA carManager: ${carManager!=null} -> ${carManager?.javaClass?.name}") //CarFirstPartyManager
//                            Companion.instance?.showToast("AA已连接")
//                        }
//                        override fun onDisconnected(car: Car) {
//                            log(TAG, "AA已断开")
//                            Companion.instance?.showToast("AA 已断开")
//                        }
//                    }).apply {
//                        connect()
//                        log(TAG, "AA初始化完成")
//                        Companion.instance?.showToast("AA初始化完成")
//                    }
//                    if(car == null){
//                        Companion.instance?.showToast("AA初始化失败")
//                        log(TAG, "AA初始化失败")
//                    }
//                } catch (e: Throwable){
//                    Companion.instance?.showToast("AA初始化异常:" + e.message)
//                    log(TAG, "AA初始化异常", e)
//                }
//            }
        }

        fun getDisplayId(): Int{
            return mAaVirtualDisplayAdapter?.mDisplayId ?: Display.INVALID_DISPLAY
        }

        fun getDensityDpi(): Int{
            return mAaVirtualDisplayAdapter?.mDensityDpi ?: 0
        }
    }

    override fun getVersionName(): String {
        return BuildConfig.VERSION_NAME
    }

    override fun getVersionCode(): Int {
        return BuildConfig.VERSION_CODE
    }

    override fun getUid(): Int {
        return Process.myUid()
    }

    override fun getBuildTime(): Long {
        // Reports the system_server code version, not the build time, so app-only updates do
        // not show "Need Reboot". See SystemServiceVersion.
        return SystemServiceVersion.VERSION
    }

    override fun onCreateDisplay(width: Int, height: Int, densityDpi: Int, surface: Surface?, listener: IVirtualDisplayCreatedListener){
        runMain {
            log(
                TAG,
                "onCreateDisplay request: ${width}x$height,$densityDpi surface=${surface != null} existing=${mAaVirtualDisplayAdapter != null}"
            )
            val profile = resolveDisplayProfile(
                width = width,
                height = height,
                densityDpi = densityDpi,
                newSession = mAaVirtualDisplayAdapter == null
            )
            // A car screen asking for the display supersedes a teardown queued during creation.
            mPendingTeardownReason?.let {
                log(TAG, "deferred teardown ($it) dropped: car screen requested the display again")
                mPendingTeardownReason = null
            }
            mAaVirtualDisplayAdapter?.apply {
                onReconnected(profile.width, profile.height, profile.densityDpi)
                setSurface(surface)
                mDisplayWindow?.onResume(profile.width, profile.height)
                notifyDisplayAvailable(listener, this.mDisplayId, false)
                return@runMain
            }
            if (mDisplayCreateInProgress) {
                log(
                    TAG,
                    "onCreateDisplay ignored: display create already in progress for ${profile.width}x${profile.height},${profile.densityDpi}"
                )
                return@runMain
            }
            config?.apply {
                reload()
                log(TAG, "config: ${this.all.map { "${it.key}=${it.value}[${it.value?.javaClass?.name}]" }.joinToString() }")
            }
            mDisplayCreateInProgress = true
            AaVirtualDisplayAdapter(systemContext, config){
                try {
                    mAaVirtualDisplayAdapter = this
                    onConnected(profile.width, profile.height, profile.densityDpi, surface){ displayId ->
                        notifyDisplayAvailable(listener, displayId, true)
                    }
                    mDisplayWindow?.onDestroyPromptly()
                    mDisplayWindow = DisplayWindow(
                        CommonContextWrapper.createAppCompatContext(systemContext),
                        this,
                        profile.width,
                        profile.height,
                        profile.densityDpi,
                        onRequestDestroy = { this@CoreManagerService.requestTeardown("X button", userInitiated = true) }
                    )
                } finally {
                    mDisplayCreateInProgress = false
                }
                mPendingTeardownReason?.let { reason ->
                    mPendingTeardownReason = null
                    requestTeardown("$reason (deferred until the session was created)", userInitiated = false)
                } ?: run {
                    // The car screen that asked for this session may have died while it was being
                    // created; nothing would ever report that it closed, so start the teardown now.
                    if (!listener.asBinder().isBinderAlive) {
                        requestTeardown("car screen gone before the session was created", userInitiated = false)
                    }
                }
            }
        }
    }

    // A binder call into the AAPwned car screen. It may already be dead; that must never throw
    // inside system_server.
    private fun notifyDisplayAvailable(listener: IVirtualDisplayCreatedListener, displayId: Int, create: Boolean) {
        try {
            listener.onAvailableDisplay(displayId, create)
        } catch (e: Throwable) {
            log(TAG, "car screen did not receive display $displayId (create=$create)", e)
        }
    }

    override fun setDisplaySurface(surface: Surface?){
        runMain {
            log(TAG, "setDisplaySurface: surface=${surface != null}, display=${mAaVirtualDisplayAdapter?.mDisplayId ?: Display.INVALID_DISPLAY}")
            mAaVirtualDisplayAdapter?.setSurface(surface)
        }
    }

    // Called by the AAPwned car screen when it closes (car disconnected or the screen was finished).
    override fun onDestroyDisplay(){
        requestTeardown("car screen closed", userInitiated = false)
    }

    /**
     * Starts the delayed session teardown. Sources: the car screen closing (onDestroyDisplay), the
     * X button, and AAPwned's app process dying mid-session (AaVirtualDisplayAdapter).
     */
    fun requestTeardown(reason: String, userInitiated: Boolean) {
        runMain {
            val window = mDisplayWindow
            if (window == null) {
                if (mDisplayCreateInProgress) {
                    log(TAG, "teardown ($reason) deferred: session is still being created")
                    mPendingTeardownReason = reason
                } else {
                    log(TAG, "teardown ($reason) ignored: no active session")
                }
                return@runMain
            }
            window.onDestroy(reason, userInitiated) {
                mAaVirtualDisplayAdapter?.onDestroy()
                mDisplayWindow = null
                mAaVirtualDisplayAdapter = null
                mDisplayCreateInProgress = false
                mPendingTeardownReason = null
                clearDisplayProfileLock()
            }
        }
    }

    override fun startLauncher() {
        runIO {
            mAaVirtualDisplayAdapter?.run {
                startLauncher()
            }
        }
    }

    override fun startActivity(packageName: String, userId: Int) {
        runIO {
            mAaVirtualDisplayAdapter?.run {
                startActivity(packageName, userId)
            }
        }
    }

    override fun startTaskId(taskId: Int, packageName: String, userId: Int) {
        runIO {
            mAaVirtualDisplayAdapter?.startTaskId(taskId, packageName, userId)
        }
    }

    override fun moveTaskId(taskId: Int, isVirtualDisplay: Boolean) {
        runIO {
            mAaVirtualDisplayAdapter?.moveTaskId(taskId, isVirtualDisplay)
        }
    }

    override fun moveTaskToFront(taskId: Int) {
        runIO {
            mAaVirtualDisplayAdapter?.moveTaskToFront(taskId)
        }
    }

    override fun moveSecondTaskToFront() {
        runIO {
            mAaVirtualDisplayAdapter?.moveSecondTaskToFront()
        }
    }

    @SuppressLint("MissingPermission")
    override fun removeTask(taskId: Int){
        runIO {
            mAaVirtualDisplayAdapter?.removeTask(taskId)
        }
    }

    override fun pressKey(action: Int) {
        runIO {
            mAaVirtualDisplayAdapter?.onPressKey(action)
        }
    }

    override fun touch(event: MotionEvent) {
        runBlocking(Dispatchers.IO) {
//        runMain {
            mAaVirtualDisplayAdapter?.onTouch(event)
        }
    }

//    private var repairDownTime: Long = Long.MIN_VALUE
//    fun touch2(event: MotionEvent, ratio: Float, repairDownTime: Long) {
//        mAaVirtualDisplayAdapter?.run {
//            val pointerCoords: Array<MotionEvent.PointerCoords?> = arrayOfNulls(event.pointerCount)
//            val pointerProperties: Array<MotionEvent.PointerProperties?> = arrayOfNulls(event.pointerCount)
//            val oldCoords = MotionEvent.PointerCoords()
//            for (i in 0 until event.pointerCount) {
//                val pointerProperty = MotionEvent.PointerProperties()
//                event.getPointerCoords(i, oldCoords)
//                event.getPointerProperties(i, pointerProperty)
//                pointerCoords[i] = MotionEvent.PointerCoords()
//                pointerCoords[i]!!.apply {
//                    x = if(ratio == 1f) oldCoords.x else oldCoords.x / ratio
//                    y = if(ratio == 1f) oldCoords.y else oldCoords.y / ratio
//                }
//                pointerProperties[i] = pointerProperty
//            }
//
//            val newEvent = MotionEvent.obtain(
//                if(repairDownTime == Long.MIN_VALUE) event.downTime else repairDownTime,
//                if(repairDownTime == Long.MIN_VALUE) event.eventTime else SystemClock.uptimeMillis(),
//                event.action,
//                event.pointerCount,
//                pointerProperties,
//                pointerCoords,
//                event.metaState,
//                event.buttonState,
//                event.xPrecision,
//                event.yPrecision,
//                event.deviceId,
//                event.edgeFlags,
//                event.source,
//                event.flags
//            )
//            onTouch(event)
//            newEvent.recycle()
//        }
//    }

    override fun toggleDisplayPower() {
        runIO {
            mDisplayWindow?.toggleDisplayPower()
        }
    }

    override fun displayPower(displayPower: Boolean) {
        runIO {
            mDisplayWindow?.toggleDisplayPower(displayPower)
        }
    }

    override fun addMirror(surfaceControl: SurfaceControl) {
        runIO {
            mAaVirtualDisplayAdapter?.addMirror(surfaceControl)
        }
    }

    override fun removeMirror(surfaceControl: SurfaceControl){
        runIO {
            mAaVirtualDisplayAdapter?.removeMirror(surfaceControl)
        }
    }

    override fun getRecentTask(): RecentTask {
        return runBlocking(Dispatchers.IO){
            mAaVirtualDisplayAdapter?.getRecentTask() ?: RecentTask(emptyList(), emptyList())
        }
    }

    @SuppressLint("RestrictedApi")
    override fun testCode(action: String){
//        runMain {
//            try {
//                when (action) {
//                    "displayPowerMode" -> {
//                        try{
//                            val internalDisplayToken = SurfaceControlHidden.getInternalDisplayToken()
//                            SurfaceControlHidden.setDisplayPowerMode(internalDisplayToken, 0) // POWER_MODE_OFF-0  POWER_MODE_NORMAL-2
//                        } catch (e: Throwable){
//                            log(TAG, "DisplayToken", e)
//                        }
//                    }
//                    "aaSdk" -> {
//                        try{
//                            com.google.android.gms.car.a::class.java.invokeStaticMethod("b", args(systemContext), argTypes(Context::class.java))
//                            val classDynamicApiFactory = com.google.android.gms.car.a::class.java.field("a", true, Class::class.java).get(null)
//                            val instance = PathClassLoader(
//                                "/data/local/car_sdk_impl/sdk_impl.jar",
//                                CarSdkClassLoader(this.javaClass.classLoader)
//                            )
//                            classDynamicApiFactory.field("instance", true, ClassLoader::class.java).set(null, instance)
//                            instance.loadClass("com.google.android.gms.car.internal.GmsVersionChecker").invokeStaticMethod("disableGmsVersionChecks")
//                            instance.loadClass("com.google.android.gms.car.CarVersionUtils").invokeStaticMethod("versionCheck")
//                            val car = Car.createCar(systemContext, object: CarConnectionCallback(){
//                                override fun onConnected(car: Car) {
//                                    log(TAG, "AA已连接")
//                                    TipUtil.showToast("AA已连接")
////                                    val carManager = car.getCarManager("car_1p")
////                                    showToast("AA carManager: ${carManager!=null} -> ${carManager?.javaClass?.name}")
////                                    log(TAG, "AA carManager: ${carManager!=null} -> ${carManager?.javaClass?.name}") //CarFirstPartyManager
//                                }
//                                override fun onDisconnected(car: Car) {
//                                    log(TAG, "AA已断开")
//                                    TipUtil.showToast("AA 已断开")
//                                }
//                            }).apply {
//                                connect()
//                                log(TAG, "AA初始化完成")
//                                TipUtil.showToast("AA初始化完成")
//                            }
//                            if(car == null){
//                                TipUtil.showToast("AA初始化失败")
//                                log(TAG, "AA初始化失败")
//                            }
//                        } catch (e: Throwable){
//                            TipUtil.showToast("AA初始化异常:" + e.message)
//                            log(TAG, "AA初始化异常", e)
//                        }
//                    }
//                }
//            }catch (e: Throwable){
//                TipUtil.showToast("TestCode[$action]: ${e.message}")
//                log(TAG, "TestCode[$action]:", e)
//            }
//        }
    }

    override fun toast(msg: String){
        runMain {
            TipUtil.showToast(msg)
        }
    }

    override fun printLog(tag: String, msg: String){
        runIO {
            log(tag, msg)
        }
    }
}
