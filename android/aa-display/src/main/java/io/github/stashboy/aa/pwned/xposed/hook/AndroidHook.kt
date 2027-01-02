package io.github.stashboy.aa.pwned.xposed.hook

import android.content.Context
import android.content.pm.ActivityInfo
import android.content.pm.IPackageManager
import android.content.res.Configuration
import android.os.Build
import android.util.SparseBooleanArray
import android.view.Display
import com.github.kyuubiran.ezxhelper.utils.*
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.callbacks.XC_LoadPackage
import io.github.stashboy.aa.pwned.CoreApi
import io.github.stashboy.aa.pwned.IsSystemEnv
import io.github.stashboy.aa.pwned.xposed.BridgeService
import io.github.stashboy.aa.pwned.xposed.CoreManagerService
import io.github.stashboy.aa.pwned.xposed.log
import io.github.qauxv.util.Initiator

object AndroidHook : BaseHook() {
    override val tagName: String = "AAD_AndroidHook"
    override fun init(lpparam: XC_LoadPackage.LoadPackageParam) {
        Initiator.init(lpparam.classLoader)
        log(tagName, "xposed init")
        var serviceManagerHook: XC_MethodHook.Unhook? = null
        serviceManagerHook = findMethod("android.os.ServiceManager") {
            name == "addService"
        }.hookBefore { param ->
            if (param.args[0] == "package") {
                serviceManagerHook?.unhook()
                val pms = param.args[1] as IPackageManager
                log(tagName, "Got pms: $pms")
                runCatching {
                    BridgeService.register(pms)
                    log(tagName, "Bridge service injected")
                }.onFailure {
                    log(tagName, "System service crashed", it)
                }
            }
        }

        var activityManagerServiceConstructorHook: List<XC_MethodHook.Unhook> = emptyList()
        activityManagerServiceConstructorHook = findAllConstructors("com.android.server.am.ActivityManagerService") {
            parameterTypes[0] == Context::class.java
        }.hookAfter {
            activityManagerServiceConstructorHook.forEach { hook -> hook.unhook() }
            CoreManagerService.systemContext = it.thisObject.getObjectAs("mUiContext")
            log(tagName, "get systemUiContext")
        }.also {
            if (it.isEmpty())
                log(tagName, "no constructor with parameterTypes[0] == Context found")
        }

        var activityManagerServiceSystemReadyHook: XC_MethodHook.Unhook? = null
        activityManagerServiceSystemReadyHook = findMethod("com.android.server.am.ActivityManagerService") {
            name == "systemReady"
        }.hookAfter {
            activityManagerServiceSystemReadyHook?.unhook()
            CoreManagerService.systemReady()
            // Record display interactivity from boot on, so a mirror created while the phone is
            // already asleep can be made interactive immediately (see VirtualDisplayKeepOn).
            runCatching { VirtualDisplayKeepOn.installInputRecorder() }
                .onFailure { log(tagName, "VirtualDisplayKeepOn: input recorder install failed", it) }
            log(tagName, "system ready")
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {//10+
            var className = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S)  //12+
                "com.android.server.wm.ActivityTaskSupervisor"
            else  //10+
                "com.android.server.wm.ActivityStackSupervisor"
            findMethod(className){
                name == "isCallerAllowedToLaunchOnDisplay"
                && parameterCount == 4
                && parameterTypes[0] == Int::class.javaPrimitiveType //callingPid
                && parameterTypes[1] == Int::class.javaPrimitiveType //callingUid
                && parameterTypes[2] == Int::class.javaPrimitiveType //launchDisplayId
                && parameterTypes[3] == ActivityInfo::class.java
            }.hookAfter { param ->
                if((param.result as Boolean).not() && param.args[2] == CoreManagerService.getDisplayId()){
                    param.result = true
                    log(tagName,"hook isCallerAllowedToLaunchOnDisplay success")
                }
            }
        }

    }

    /**
     * Keeps the AADisplay mirror rendering (and touchable) while the phone's own screen sleeps.
     *
     * Android 17 / One UI 9: DisplayManagerFlags.separateTimeouts is on, and DisplayGroupAllocator
     * only grants a separate display group to desktop-capable EXTERNAL/OVERLAY displays, so our
     * plain createVirtualDisplay() + FLAG_OWN_DISPLAY_GROUP is IGNORED and the mirror is placed in
     * the phone's display group (group 0). When the phone sleeps, group 0 sleeps, and with it the
     * car screen (black stream) and its touch input. Confirmed on SM-F971U (2027-01-01): the mirror
     * reports displayGroupId 0 while gearhead's own VirtualDeviceManager display gets its own group.
     *
     * Rather than fight the grouping (the allocator is Samsung DeX-specific and demoting into its
     * "secondary_mode" group would impose desktop-window behaviour on the mirror), this forces ONLY
     * our display to stay ON/interactive, per-display, without changing any group's wakefulness - so
     * the phone still sleeps normally. Proven on Android 17 by the nickcatslin/AADisplay-Beta fork
     * (GPL-3.0, credited in the README). Every hook is isolated in try/catch; a throw can only let
     * the car screen sleep, never crash system_server.
     */
    object VirtualDisplayKeepOn {
        private const val CLASS_VIRTUAL_DISPLAY_DEVICE = "com.android.server.display.VirtualDisplayAdapter\$VirtualDisplayDevice"
        private const val CLASS_DISPLAY_POWER_REQUEST = "android.hardware.display.DisplayManagerInternal\$DisplayPowerRequest"
        // Android 14 shipped both (flag-selected); 15+ only has DisplayPowerController.
        private val CLASSES_DISPLAY_POWER_CONTROLLER = arrayOf(
            "com.android.server.display.DisplayPowerController",
            "com.android.server.display.DisplayPowerController2",
        )
        private const val POLICY_BRIGHT = 3 // DisplayPowerRequest.POLICY_BRIGHT

        // The default EzXHelper classloader throws ClassNotFoundException for com.android.server.display.*
        // / .input.* on some One UI 9 builds (verified SM-F971U) even though they are in services.jar -
        // One UI can split system_server classes across loaders. Resolve each class through the loaders
        // of the LIVE system services that own its package: in system_server, ServiceManager.getService()
        // returns the local service object, and its classloader holds that package's com.android.server.*
        // classes. Fall back to AMS's loader and finally the default EzXHelper loader. Cached.
        private val candidateClassLoaders: List<ClassLoader> by lazy {
            val loaders = linkedSetOf<ClassLoader>()
            for (svc in arrayOf("display", "input", "window", "activity", "activity_task")) {
                runCatching { android.os.ServiceManager.getService(svc)?.javaClass?.classLoader }.getOrNull()?.let { loaders.add(it) }
            }
            runCatching {
                findMethod("com.android.server.am.ActivityManagerService") { name == "systemReady" }.declaringClass.classLoader
            }.getOrNull()?.let { loaders.add(it) }
            log(tagName, "VirtualDisplayKeepOn: ${loaders.size} candidate classloader(s) for system_server class resolution")
            loaders.toList()
        }
        private fun resolveSysClass(name: String): Class<*> {
            for (cl in candidateClassLoaders) {
                runCatching { return Class.forName(name, false, cl) }
            }
            return loadClass(name) // last resort: default EzXHelper classloader (throws CNFE if truly absent)
        }

        /**
         * On an OFF policy the per-display DisplayPowerController first drops the ColorFade level to
         * 0 (a black surface on the display's layer stack) and only then asks for STATE_OFF, so the
         * request must never reach our display. When PowerManager hands the controller for our
         * displayId a non-BRIGHT policy, substitute a COPY of the request whose policy is BRIGHT.
         * The request object is shared with every other display of the group, hence the copy.
         */
        private val dpcRequestPowerState by lazy {
            if(!IsSystemEnv) return@lazy null
            CLASSES_DISPLAY_POWER_CONTROLLER.flatMap { cls ->
                try {
                    findAllMethods(resolveSysClass(cls)) {
                        name == "requestPowerState"
                            && parameterCount == 2
                            && parameterTypes[0].name == CLASS_DISPLAY_POWER_REQUEST
                            && parameterTypes[1] == Boolean::class.javaPrimitiveType
                    }.toList()
                } catch (e: Throwable) {
                    log(tagName, "VirtualDisplayKeepOn: $cls.requestPowerState unavailable (${e.javaClass.simpleName})")
                    emptyList()
                }
            }.also {
                if (it.isEmpty()) log(tagName, "VirtualDisplayKeepOn: no DisplayPowerController.requestPowerState found")
            }
        }

        /**
         * Input side. With the mirror in group 0 it is reported non-interactive together with the
         * phone screen, so the dispatcher drops every injected touch/key. PowerManager publishes that
         * state through InputManagerInternal.setDisplayInteractivities(); mark our display interactive
         * in a copy of the map before it reaches InputManagerService.
         */
        private val imsSetDisplayInteractivities by lazy {
            if(!IsSystemEnv) return@lazy null
            try {
                findAllMethods(resolveSysClass("com.android.server.input.InputManagerService\$LocalService")) {
                    name == "setDisplayInteractivities"
                        && parameterCount == 1
                        && parameterTypes[0] == SparseBooleanArray::class.java
                }.also {
                    if (it.isEmpty()) log(tagName, "VirtualDisplayKeepOn: InputManagerService.setDisplayInteractivities not found (pre-Android 15?)")
                }
            } catch (e: Throwable) {
                log(tagName, "VirtualDisplayKeepOn: InputManagerService\$LocalService unavailable (${e.javaClass.simpleName})")
                null
            }
        }

        private val requestDisplayStateLocked by lazy {
            if(!IsSystemEnv) return@lazy null
            try {
                findAllMethods(resolveSysClass(CLASS_VIRTUAL_DISPLAY_DEVICE)) {
                    name == "requestDisplayStateLocked"
                        && parameterCount >= 1
                        && parameterTypes[0] == Int::class.javaPrimitiveType // state
                }.also {
                    if (it.isEmpty()) log(tagName, "VirtualDisplayKeepOn: requestDisplayStateLocked not found")
                }
            } catch (e: Throwable) {
                log(tagName, "VirtualDisplayKeepOn: $CLASS_VIRTUAL_DISPLAY_DEVICE.requestDisplayStateLocked", e)
                null
            }
        }

        @Volatile private var displayName: String? = null
        @Volatile private var displayId: Int = -1
        private var hooks: List<XC_MethodHook.Unhook> = emptyList()

        // requestPowerState fires in bursts (many per ms across system_server threads) at every
        // screen-off transition. Cache the class-constant reflection so we don't re-resolve the
        // DisplayPowerRequest policy field + copy constructor on each call, and log the force only
        // ONCE per session (per flag below) instead of per call -- the per-call log was a disk write
        // (XposedBridge.log) on a system_server thread and flooded the Vector log.
        private var reqClass: Class<*>? = null
        private var reqPolicyField: java.lang.reflect.Field? = null
        private var reqCopyCtor: java.lang.reflect.Constructor<*>? = null
        private var loggedPowerForce = false
        private var loggedStateForce = false

        // Input recorder is installed once, at system ready, and stays installed. PowerManager only
        // publishes display interactivity on a wakefulness/group change, so a mirror started while the
        // phone is already asleep was marked non-interactive before [hook] ran; recording the last map
        // lets [hook] replay it immediately through the patched method.
        private val inputLock = Any()
        private var inputRecorder: List<XC_MethodHook.Unhook>? = null
        private var lastImsService: Any? = null
        private var lastInteractivities: SparseBooleanArray? = null

        fun installInputRecorder() = synchronized(inputLock) {
            if (inputRecorder != null) return@synchronized
            inputRecorder = imsSetDisplayInteractivities?.hookBefore { param ->
                try {
                    val map = param.args[0] as? SparseBooleanArray ?: return@hookBefore
                    synchronized(inputLock) {
                        lastImsService = param.thisObject
                        lastInteractivities = map.clone()
                    }
                    val target = displayId
                    if (target < 0) return@hookBefore
                    // Absent = interactive as far as InputManagerService is concerned; only flip false.
                    if (map.indexOfKey(target) < 0 || map.get(target)) return@hookBefore
                    param.args[0] = map.clone().apply { put(target, true) }
                    log(tagName, "VirtualDisplayKeepOn: display $target reported non-interactive -> kept interactive")
                } catch (e: Throwable) {
                    log(tagName, "VirtualDisplayKeepOn setDisplayInteractivities hook error", e)
                }
            } ?: emptyList()
            log(tagName, "VirtualDisplayKeepOn: input interactivity recorder installed (${inputRecorder?.size ?: 0} method)")
        }

        /** Re-sends the last interactivity map; the recorder hook applies the current override. */
        private fun replayInteractivities() {
            val (service, map) = synchronized(inputLock) { lastImsService to lastInteractivities?.clone() }
            if (service == null || map == null) {
                log(tagName, "VirtualDisplayKeepOn: no interactivity map recorded yet, nothing to replay")
                return
            }
            val method = imsSetDisplayInteractivities?.firstOrNull() ?: return
            runCatching { method.invoke(service, map) }
                .onSuccess { log(tagName, "VirtualDisplayKeepOn: replayed display interactivities ($map)") }
                .onFailure { log(tagName, "VirtualDisplayKeepOn: replay of display interactivities failed", it) }
        }

        /**
         * @param name the VirtualDisplay name passed to DisplayManager.createVirtualDisplay().
         * @param id   its logical display id.
         */
        fun hook(name: String, id: Int) {
            unHook()
            loggedPowerForce = false
            loggedStateForce = false
            displayName = name
            displayId = id
            val dpcHooks = dpcRequestPowerState?.hookBefore { param ->
                try {
                    val target = displayId
                    if (target < 0 || param.thisObject.getObjectOrNull("mDisplayId") != target) return@hookBefore
                    val request = param.args[0] ?: return@hookBefore
                    if (reqPolicyField == null || reqClass != request.javaClass) {
                        reqClass = request.javaClass
                        reqPolicyField = request.javaClass.getField("policy")
                        reqCopyCtor = request.javaClass.getConstructor(request.javaClass)
                    }
                    val policyField = reqPolicyField!!
                    val policy = policyField.getInt(request)
                    if (policy == POLICY_BRIGHT) return@hookBefore
                    val copy = reqCopyCtor!!.newInstance(request)
                    policyField.setInt(copy, POLICY_BRIGHT)
                    param.args[0] = copy
                    if (!loggedPowerForce) {
                        loggedPowerForce = true
                        log(tagName, "VirtualDisplayKeepOn: display $target power policy $policy -> BRIGHT (further forces this session not logged)")
                    }
                } catch (e: Throwable) {
                    log(tagName, "VirtualDisplayKeepOn requestPowerState hook error", e)
                }
            } ?: emptyList()
            // Track the live dpc hook immediately, so if installInputRecorder()/deviceHooks install
            // below throws, a later unHook() can still remove it (no untracked leaked hook).
            hooks = dpcHooks
            installInputRecorder() // normally already done at system ready
            val deviceHooks = requestDisplayStateLocked?.hookBefore { param ->
                try {
                    val target = displayName ?: return@hookBefore
                    if (param.thisObject.getObjectOrNull("mName") != target) return@hookBefore
                    val state = param.args[0] as Int
                    if (state != Display.STATE_ON) {
                        param.args[0] = Display.STATE_ON
                        if (!loggedStateForce) {
                            loggedStateForce = true
                            log(tagName, "VirtualDisplayKeepOn: '$target' requested state $state -> forced STATE_ON (further forces this session not logged)")
                        }
                    }
                } catch (e: Throwable) {
                    log(tagName, "VirtualDisplayKeepOn hook error", e)
                }
            } ?: emptyList()
            hooks = dpcHooks + deviceHooks
            log(tagName, "VirtualDisplayKeepOn: hooked ${dpcHooks.size} requestPowerState + ${inputRecorder?.size ?: 0} setDisplayInteractivities + ${deviceHooks.size} requestDisplayStateLocked for '$name' (display $id)")
            // The display may already be marked non-interactive (created while the phone sleeps).
            replayInteractivities()
        }

        fun unHook() {
            hooks.forEach { it.unhook() }
            hooks = emptyList()
            val wasActive = displayId >= 0
            displayName = null
            displayId = -1
            if (wasActive) replayInteractivities() // hand the honest state back to input
        }
    }

    object Power {
        private val powerPress by lazy {
            if(!IsSystemEnv) return@lazy null
            try{
                findMethod("com.android.server.policy.PhoneWindowManager") {
                    name == "powerPress"
                            && parameterCount == 3
                            && parameterTypes[0] == Long::class.javaPrimitiveType //eventTime
                            && parameterTypes[1] == Int::class.javaPrimitiveType //count
                            && parameterTypes[2] == Boolean::class.javaPrimitiveType //beganFromNonInteractive
                }
            } catch (e: Throwable){
                log(tagName,  "Power PhoneWindowManager.powerPress", e)
                null
            }
        }
        private var hookPower : XC_MethodHook.Unhook? = null
        fun hook(){
            unHook()
            hookPower = powerPress?.hookBefore {
                if (!(it.args[2] as Boolean)) {
                    CoreApi.toggleDisplayPower()
                    it.abortMethod()
                } else {
                    CoreApi.displayPower(true)
                }
            }
        }
        fun unHook(){
            hookPower?.unhook()
            hookPower = null
        }
    }
    object FuckAppUseApplicationContext {
        private val appInitUseDisplay: HashMap<String, Int> = hashMapOf()
        private val activityTaskManagerService_startProcessAsync by lazy {
            if(!IsSystemEnv) return@lazy null
            try{
                findMethod("com.android.server.wm.ActivityTaskManagerService"){
                    name == "startProcessAsync"
                }
            } catch (e: Throwable){
                log(tagName,  "FuckAppUseAppContext ActivityTaskManagerService.startProcessAsync method", e)
                null
            }
        }
        private val applicationThread_bindApplication by lazy {
            if(!IsSystemEnv) return@lazy null
            try{
                findMethod("android.app.IApplicationThread\$Stub\$Proxy"){
                    name == "bindApplication"
                }
            } catch (e: Throwable){
                log(tagName,  "FuckAppUseAppContext IApplicationThread.bindApplication method", e)
                null
            }
        }

        private var activityTaskManagerService_startProcessAsync_hook : XC_MethodHook.Unhook? = null
        private var applicationThread_bindApplication_hook : XC_MethodHook.Unhook? = null
        fun hook(){
            unHook()
            activityTaskManagerService_startProcessAsync_hook  = activityTaskManagerService_startProcessAsync?.hookBefore { param ->
                try {
                    val activityRecord = param.args[0]
                    val displayId = activityRecord.invokeMethod("getDisplayId") as Int
                    val packageName = activityRecord.getObject("packageName") as String
                    if(displayId == 0){
                        if(appInitUseDisplay.containsKey(packageName)){
                            appInitUseDisplay.remove(packageName)
                        }
                        return@hookBefore
                    }
                    appInitUseDisplay[packageName] = displayId
                } catch (e: Exception) {
                    log(tagName, "activityTaskManagerService_startProcessAsync Hook Exception", e)
                }
            }
            applicationThread_bindApplication_hook = applicationThread_bindApplication?.hookBefore { param ->
                try {
                    val configuration = param.args[15]
                    if(configuration !is Configuration){
                        return@hookBefore
                    }
                    val packageName = (param.args[0] as String).run {
                        this.substringBeforeLast(":")
                    }
                    if(appInitUseDisplay.containsKey(packageName)){
                        val densityDpi = CoreManagerService.getDensityDpi()
                        if(densityDpi != 0){
                            configuration.densityDpi = densityDpi
                        }
                    }
                } catch (e: Exception) {
                    log(tagName, "applicationThread_bindApplication Hook Exception", e)
                }
            }
        }

        fun unHook(){
            appInitUseDisplay.clear()
            activityTaskManagerService_startProcessAsync_hook?.apply { unhook() }
            activityTaskManagerService_startProcessAsync_hook = null

            applicationThread_bindApplication_hook?.apply { unhook() }
            applicationThread_bindApplication_hook = null
        }

    }
}