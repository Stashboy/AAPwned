package io.github.stashboy.aa.pwned.ui.window

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.graphics.PixelFormat
import android.content.res.Configuration
import android.os.Build
import android.os.CountDownTimer
import android.view.animation.DecelerateInterpolator
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.view.*
import androidx.core.view.ViewCompat
import androidx.core.view.allViews
import androidx.core.view.updateLayoutParams
import androidx.recyclerview.widget.LinearLayoutManager
import com.github.kyuubiran.ezxhelper.utils.tryOrNull
import io.github.stashboy.aa.pwned.BuildConfig
import io.github.stashboy.aa.pwned.R
import io.github.stashboy.aa.pwned.databinding.WindowControllerBinding
import io.github.stashboy.aa.pwned.databinding.WindowMirrorBinding
import io.github.stashboy.aa.pwned.ui.aa.AaVirtualDisplayAdapter
import io.github.stashboy.aa.pwned.util.AADisplayConfig
import io.github.stashboy.aa.pwned.xposed.CoreManagerService
import io.github.stashboy.aa.pwned.xposed.TipUtil
import io.github.stashboy.aa.pwned.xposed.hook.AndroidHook
import io.github.stashboy.aa.pwned.xposed.log
import io.github.stashboy.aa.pwned.xposed.util.Instances
import io.github.stashboy.aa.pwned.xposed.util.RomUtil
import io.github.nitsuya.template.bases.runIO
import io.github.nitsuya.template.bases.runMain
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.sqrt


class DisplayWindow(
      private val mContext: Context
    , private val displayAdapter: AaVirtualDisplayAdapter
    , private var mDisplayWidth: Int
    , private var mDisplayHeight: Int
    , private var mDensityDpi: Int
    , private val onRequestDestroy: () -> Unit = {}
): View.OnTouchListener {
    companion object {
        private const val TAG = "AADisplay_DisplayWindow"
    }

    private var mControllerBinding: WindowControllerBinding? = null
    private lateinit var mControllerLayoutParams: WindowManager.LayoutParams

    private var mMirrorBinding: WindowMirrorBinding? = null
    private lateinit var mMirrorLayoutParams: WindowManager.LayoutParams

    private var mControllerStatus = false
    private var mMirrorStatus = false
    private var mControllerCollapsed = true
    private var mControllerDockRight = true
    // Extra distance the panel slides past the edge during the collapse animation, so it fully
    // clears the screen before the slim handle re-docks flush against the edge.
    private val mControllerEdgeGapPx by lazy { (mContext.resources.displayMetrics.density * 6f).toInt() }

    private var mDisplayRatio = 1f
    private var mDisplayPower = true

    private var mDestroyJob: Job? = null
    // True when the running countdown was started with the X button. X then cancels it (by design).
    // A countdown started because the car side went away is not cancelled by X: X kills right away.
    private var mDestroyUserInitiated = false
    // Bumped by every onDestroy / onResume / onDestroyPromptly / abort. A teardown that was
    // suspended in cancelAndJoin() while a newer call ran must not arm a countdown afterwards.
    private var mTeardownGeneration = 0
    // Set when the controller was expanded only to show the countdown; collapsed again on cancel.
    private var mExpandedForTeardown = false
    // Holds the CPU awake while the countdown runs. Without it the countdown (Handler time, which
    // stops in deep sleep) froze with the phone locked after car-off and the session never ended.
    private val mTeardownWakeLock by lazy {
        Instances.powerManager.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "${BuildConfig.APPLICATION_ID}:Teardown").apply {
            setReferenceCounted(false)
        }
    }
    private var mChangeAlphaCountDownTimer = object : CountDownTimer(5000,5000){
        override fun onFinish() {
            mControllerBinding?.apply {
                ViewCompat.animate(root).setDuration(500).alpha(0.5F).start()
            }
        }
        override fun onTick(millisUntilFinished: Long) {}
    }

    private var mScreenOffReplaceLockScreen = AADisplayConfig.ScreenOffReplaceLockScreen.get(CoreManagerService.config)
    private val mDelayDestroyTime = AADisplayConfig.DelayDestroyTime.get(CoreManagerService.config).let { value ->
        if (value < 0) 0 else value
    }

    private val isSupportInteractive = RomUtil.isMiui()
    private var interactiveMonitor = object: BroadcastReceiver(){
        val monitor by lazy {
            Instances.powerManagerHidden.newWakeLock(
                        PowerManager.SCREEN_BRIGHT_WAKE_LOCK
                , "${BuildConfig.APPLICATION_ID}:Monitor", displayAdapter.mVirtualDisplay.display.displayId).apply {
                    setReferenceCounted(false)
            }
        }
        fun addAction(intentFilter: IntentFilter): IntentFilter {
            return intentFilter.apply {
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_SCREEN_OFF)
            }
        }
        override fun onReceive(context: Context, intent: Intent) {
            intent.action?.let { action ->
                onReceive(context, action)
            }
        }
        fun onReceive(context: Context, action: String){
            if(!isSupportInteractive) return
            try {
                when(action){
                    Intent.ACTION_SCREEN_ON -> Settings.Secure.putInt(context.contentResolver, "synergy_mode", 0)
                    Intent.ACTION_SCREEN_OFF -> Settings.Secure.putInt(context.contentResolver, "synergy_mode", 1)
                    //miui
                    //Settings.Global.putInt(contentResolver, "ucar_casting_state", 1);
                    //Settings.Secure.putInt(contentResolver, "screen_project_in_screening", 1);
                    //Settings.Secure.putInt(context.contentResolver, "synergy_mode", 1);
                }
            } catch (e : Throwable){}
        }
        // init()/release() pair up; calling either twice in a row (reconnects, overlapping teardown
        // requests) used to double-register / double-unregister the MIUI receiver.
        private var active = false
        // A17+ (One UI 9 etc.): createVirtualDisplay + FLAG_OWN_DISPLAY_GROUP is ignored, so the
        // mirror lands in the phone's display group (group 0) and sleeps with the phone. Use the
        // per-display VirtualDisplayKeepOn force-ON hooks instead, and do NOT hold the display-bound
        // SCREEN_BRIGHT wake lock: in group 0 it would keep the phone's own screen from timing out
        // (the owner requires the phone to still sleep normally during a session). On A16 and below
        // the mirror gets its own group, so the legacy wake-lock path is kept unchanged.
        private val useKeepOn = Build.VERSION.SDK_INT >= 37
        fun init(){
            if (active) return
            active = true
            if(mScreenOffReplaceLockScreen){
                AndroidHook.Power.hook()
            } else if(isSupportInteractive){
                mContext.registerReceiver(this, addAction(IntentFilter()))
                onReceive(mContext, if(Instances.powerManager.isInteractive) Intent.ACTION_SCREEN_ON else Intent.ACTION_SCREEN_OFF)
            } else if(!useKeepOn) {
                // Wrapped: the lazy builds the hidden newWakeLock(flags,tag,displayId) by reflection,
                // and init() runs outside the constructor's runCatching, so a throw here would reach
                // the DisplayWindow constructor on the system_server thread (bootloop). Never fatal.
                try {
                    if (!monitor.isHeld) monitor.acquire()
                } catch (e: Throwable) {
                    log(TAG, "screen-bright monitor acquire failed (non-fatal)", e)
                }
            }
            if (useKeepOn) {
                runCatching {
                    AndroidHook.VirtualDisplayKeepOn.hook(
                        displayAdapter.mVirtualDisplay.display.name,
                        displayAdapter.mDisplayId
                    )
                }.onFailure { log(TAG, "VirtualDisplayKeepOn.hook failed (non-fatal)", it) }
            }
            AndroidHook.FuckAppUseApplicationContext.hook()
        }
        fun release(){
            if (!active) return
            active = false
            if (useKeepOn) {
                runCatching { AndroidHook.VirtualDisplayKeepOn.unHook() }
                    .onFailure { log(TAG, "VirtualDisplayKeepOn.unHook failed (non-fatal)", it) }
            }
            if(mScreenOffReplaceLockScreen){
                AndroidHook.Power.unHook()
            } else if(isSupportInteractive){
                mContext.unregisterReceiver(this)
                onReceive(mContext, Intent.ACTION_SCREEN_ON)
            } else if(!useKeepOn) {
                runCatching { monitor.release() }
            }
            AndroidHook.FuckAppUseApplicationContext.unHook()
        }
    }



    init {
        runCatching {
            with(ContextThemeWrapper(mContext, R.style.Theme_AADisplay_Window)){
                mControllerBinding = WindowControllerBinding.inflate(LayoutInflater.from(this))
                mMirrorBinding = WindowMirrorBinding.inflate(LayoutInflater.from(this)).apply {
                    llRecentTask.setPadding(0, getStatusBarHeight(), 0, 0)
                }
            }
        }.onFailure {
            log(TAG, "init: new window failed may you forget reboot", it)
            TipUtil.showToast("new window failed\nmay you forget reboot")
        }.onSuccess {
            doInit()
        }
        interactiveMonitor.init()
    }

    fun doInit() {
        initLayoutParams()
        mControllerBinding?.apply {
            root.allViews.forEach {
                it.setOnTouchListener(this@DisplayWindow)
            }
            ibHandle.setOnClickListener {
                expandController()
            }
            ibHideController.setOnClickListener {
                // Toggle session teardown. First press starts the standard teardown (same path as
                // car-off): the monitor icon turns into a countdown you can tap to kill instantly.
                // Pressing X again while an X-started countdown runs CANCELS the teardown and keeps
                // the session alive. If the countdown was started because the car went away, there
                // is nothing to keep alive, so X kills right away instead of cancelling.
                // (To just tuck the toolbar away, slide it off the screen edge.)
                if (mDestroyJob?.isActive == true) {
                    if (mDestroyUserInitiated) {
                        abortDestroy()
                    } else {
                        log(TAG, "X during car-off countdown: kill now")
                        tvDestroyTime.performClick()
                    }
                } else {
                    onRequestDestroy()
                }
            }
            if(mScreenOffReplaceLockScreen){
                ibExtinguish.visibility = View.VISIBLE
                ibExtinguish.setOnClickListener {
                    toggleDisplayPower(false)
                }
            }
            ibMirrorDisplay.setOnClickListener {
                hideController()
                showMirror()
            }
            ibMirrorDisplay.setOnLongClickListener {
                collapseController()
                true
            }
            ibExpand.setOnClickListener {
                expandController()
            }
            // The docked position is an absolute x, so after a rotation the collapsed handle could
            // sit fully off-screen (toolbar looked gone while the session was alive). Re-dock when
            // the toolbar's own window reports a configuration change. A hidden child view gets it
            // through its window, so nothing is registered process-wide in system_server.
            root.addView(object : View(root.context) {
                override fun onConfigurationChanged(newConfig: Configuration?) {
                    super.onConfigurationChanged(newConfig)
                    post {
                        if (mControllerStatus) {
                            runCatching { applyControllerDockPosition() }
                                .onFailure { log(TAG, "re-dock after configuration change failed", it) }
                        }
                    }
                }
            }.apply { visibility = View.GONE }, 0, 0)
        }
        mMirrorBinding?.apply {
            arrayOf(vHeightUmbrella1, vHeightUmbrella2).forEach {
                it.setOnClickListener {
                    hideMirror()
                    showController()
                }
            }
            ibBack.setOnClickListener {
                displayAdapter.onPressKey(KeyEvent.KEYCODE_BACK)
            }
            ibHome.setOnClickListener {
                displayAdapter.startLauncher()
            }
            ibRecentTask.setOnClickListener { v ->
                val tapCount = v.getTag(R.id.tap_count) as? Int ?: 0
                v.setTag(R.id.tap_count,   tapCount + 1)
                if(tapCount > 0) return@setOnClickListener
                runIO {
                    delay(300)
                    runMain {
                        when(v.getTag(R.id.tap_count) as? Int ?: 0){
                            1 -> toggleRecentTask()
                            2 -> displayAdapter.moveSecondTaskToFront()
                        }
                        v.setTag(R.id.tap_count,  0)
                    }
                }
            }
            tvVirtualDisplayInfo.text = "$mDisplayWidth*$mDisplayHeight,$mDensityDpi"
            rvRecentTaskLeft.apply {
                layoutManager = LinearLayoutManager(context)
                adapter = DisplayRecyclerViewAdapter(this) {
                    hideRecentTask()
                }
            }
            rvRecentTaskRight.apply {
                layoutManager = LinearLayoutManager(context)
                adapter = DisplayRecyclerViewAdapter(this){
                    hideRecentTask()
                }.apply {
                    otherAdapter = (rvRecentTaskLeft.adapter as DisplayRecyclerViewAdapter).also {
                        it.otherAdapter = this@apply
                    }
                }
            }
            arrayOf(rvRecentTaskLeft, rvRecentTaskRight).forEach {
                it.setOnTouchListener { v, event ->
                    when(event.action) {
                        MotionEvent.ACTION_DOWN -> {
                            v.setTag(R.id.drag_last_x, event.x)
                            v.setTag(R.id.drag_last_y, event.y)
                        }
                        MotionEvent.ACTION_UP -> {
                            if (v.id != 0
                                && abs((v.getTag(R.id.drag_last_x) as? Float ?: 0f) - event.x) <= 5
                                && abs((v.getTag(R.id.drag_last_y) as? Float ?: 0f) - event.y) <= 5) {
                                hideRecentTask()
                            }
                        }
                    }
                    return@setOnTouchListener false
                }
            }
        }
        updateDipslaySize()
        mMirrorBinding?.apply {
            svMirror.setOnTouchListener { _, event ->
                val pointerCoords: Array<MotionEvent.PointerCoords?> = arrayOfNulls(event.pointerCount)
                val pointerProperties: Array<MotionEvent.PointerProperties?> = arrayOfNulls(event.pointerCount)
                val oldCoords = MotionEvent.PointerCoords()
                for (i in 0 until event.pointerCount) {
                    val pointerProperty = MotionEvent.PointerProperties()
                    event.getPointerCoords(i, oldCoords)
                    event.getPointerProperties(i, pointerProperty)
                    pointerCoords[i] = MotionEvent.PointerCoords()
                    pointerCoords[i]!!.apply {
                        x = oldCoords.x / mDisplayRatio
                        y = oldCoords.y / mDisplayRatio
                    }
                    pointerProperties[i] = pointerProperty
                }
                val newEvent = MotionEvent.obtain(event.downTime, event.eventTime, event.action, event.pointerCount, pointerProperties, pointerCoords, event.metaState, event.buttonState, event.xPrecision, event.yPrecision, event.deviceId, event.edgeFlags, event.source, event.flags)
                displayAdapter.onTouch(newEvent)
                newEvent.recycle()
                true
            }
            svMirror.holder.addCallback(object: SurfaceHolder.Callback {
                override fun surfaceCreated(holder: SurfaceHolder) {
                    displayAdapter.addMirror(svMirror.surfaceControl)
                }
                override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {}
                override fun surfaceDestroyed(holder: SurfaceHolder) {
                    displayAdapter.removeMirror(svMirror.surfaceControl)
                }
            })
        }
        showController()
    }

    private fun initLayoutParams() {
        mControllerLayoutParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
             WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
                or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                or WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM
                or (if(mScreenOffReplaceLockScreen) WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON else 0),
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.START or Gravity.TOP
            x = 0
            y = 0
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        }

        mMirrorLayoutParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
             WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
                or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                or WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM
                or (if(mScreenOffReplaceLockScreen) WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON else 0)
                or WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED
                or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
            ,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.START or Gravity.TOP
            screenOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        }
    }

    private fun updateDipslaySize(){
        mControllerBinding?.apply {
            ibMirrorDisplay.visibility = View.VISIBLE
        }
        mDisplayRatio = Instances.windowManager.currentWindowMetrics.bounds.let {
            (it.width().toFloat() / mDisplayWidth).coerceAtMost(it.height().toFloat() / mDisplayHeight)
        }
        mMirrorBinding?.apply {
            svMirror.holder.setFixedSize(mDisplayWidth, mDisplayHeight)
            svMirror.updateLayoutParams{
                width = (mDisplayWidth * mDisplayRatio).toInt()
                height = (mDisplayHeight * mDisplayRatio).toInt()
            }
        }
    }

    suspend fun onResume(width: Int, height: Int){
        mTeardownGeneration++
        mDisplayWidth = width
        mDisplayHeight = height
        mMirrorBinding?.tvVirtualDisplayInfo?.text = "$mDisplayWidth*$mDisplayHeight,$mDensityDpi"
        interactiveMonitor.init()
        if (mDestroyJob?.isActive == true) {
            log(TAG, "teardown countdown cancelled: car screen reconnected")
        }
        mDestroyJob?.cancelAndJoin()
        mDestroyJob = null
        releaseTeardownWakeLock()
        updateDipslaySize()
        mControllerBinding?.apply {
            tvDestroyTime.visibility = View.GONE
            ibMirrorDisplay.visibility = View.VISIBLE
        }
        showController()
        collapseIfExpandedForTeardown()
    }

    suspend fun onDestroyPromptly() {
        mTeardownGeneration++
        interactiveMonitor.release()
        toggleDisplayPower(true)
        mDestroyJob?.cancelAndJoin()
        mDestroyJob = null
        releaseTeardownWakeLock()
        close()
    }

    /**
     * Starts the delayed teardown. [reason] is logged; [userInitiated] is true for the X button.
     * The countdown is measured against elapsedRealtime and the CPU is held awake while it runs,
     * so it ends on time even with the phone locked and asleep after the car is switched off.
     */
    suspend fun onDestroy(reason: String, userInitiated: Boolean, onDestroySucceed: () -> Unit) {
        if (mDestroyJob?.isActive == true) {
            // A countdown is already running (e.g. car screen closed, then AAPwned's process died):
            // keep its deadline instead of starting over. If the car side is now gone, X should end
            // the session right away rather than cancel it.
            if (!userInitiated && mDestroyUserInitiated) {
                mDestroyUserInitiated = false
            }
            log(TAG, "teardown ($reason): countdown already running, keeping its deadline")
            return
        }
        val generation = ++mTeardownGeneration
        holdTeardownWakeLock()
        interactiveMonitor.release()
        toggleDisplayPower(true)
        mDestroyJob?.cancelAndJoin()
        if (generation != mTeardownGeneration) {
            log(TAG, "teardown ($reason) superseded by a newer request")
            return
        }
        mDestroyUserInitiated = userInitiated
        val startElapsed = SystemClock.elapsedRealtime()
        val startUptime = SystemClock.uptimeMillis()
        val finish = { how: String ->
            log(TAG, "teardown: $how after ${(SystemClock.elapsedRealtime() - startElapsed) / 1000}s (awake ${(SystemClock.uptimeMillis() - startUptime) / 1000}s)")
            try {
                close()
                onDestroySucceed()
            } finally {
                releaseTeardownWakeLock()
            }
        }

        // Without a controller window (e.g. inflation failed) there is no countdown UI to finish
        // the delayed teardown, so tear down now instead of leaving the virtual display alive.
        if(mDelayDestroyTime == 0 || mControllerBinding == null){
            log(TAG, "teardown requested ($reason): no countdown")
            finish("done")
            return
        }
        log(TAG, "teardown countdown started: $reason, ${mDelayDestroyTime}s, xButton=$userInitiated")
        // Re-take the wake lock here: a reconnect that ran while we waited in cancelAndJoin() may
        // have released it.
        holdTeardownWakeLock()
        revealCountdown()
        mControllerBinding?.apply {
            ibMirrorDisplay.visibility = View.GONE
            tvDestroyTime.setOnClickListener {
                mDestroyJob?.cancel()
                finish("killed now")
            }
            val deadline = startElapsed + mDelayDestroyTime * 1000L
            mDestroyJob = flow {
                while (true) {
                    val remaining = deadline - SystemClock.elapsedRealtime()
                    if (remaining <= 0) break
                    emit(((remaining + 999) / 1000).toInt())
                    // Wake on the next whole second of the deadline; recomputed each tick, so a
                    // late wake-up (if the CPU slept anyway) catches up instead of drifting.
                    delay(((remaining - 1) % 1000) + 1)
                }
            }.onStart {
                tvDestroyTime.visibility = View.VISIBLE
            }.onEach {
                tvDestroyTime.text = "${it}S"
            }.onCompletion {
                if(it == null){
                    finish("countdown finished")
                }
            }.launchIn(CoroutineScope(Dispatchers.Main))
        }
    }

    // Cancel an in-progress teardown (started by the X button) and keep the session alive. The
    // countdown has not destroyed anything yet, so this just stops the timer, restores the toolbar
    // (countdown -> monitor icon), and re-acquires what onDestroy released (screen-bright monitor).
    private fun abortDestroy() {
        mTeardownGeneration++
        mDestroyJob?.cancel()
        mDestroyJob = null
        releaseTeardownWakeLock()
        log(TAG, "teardown countdown cancelled: X pressed again")
        mControllerBinding?.apply {
            tvDestroyTime.visibility = View.GONE
            ibMirrorDisplay.visibility = View.VISIBLE
        }
        collapseIfExpandedForTeardown()
        interactiveMonitor.init()
    }

    private fun holdTeardownWakeLock() {
        runCatching { mTeardownWakeLock.acquire((mDelayDestroyTime + 30) * 1000L) }
            .onFailure { log(TAG, "teardown wake lock acquire failed", it) }
    }

    private fun releaseTeardownWakeLock() {
        runCatching { if (mTeardownWakeLock.isHeld) mTeardownWakeLock.release() }
    }

    // A countdown nobody can see looks like no countdown: leave the mirror view, show the toolbar
    // and expand it if it was tucked to the edge handle.
    private fun revealCountdown() {
        showController()
        if (mControllerCollapsed && mControllerBinding != null) {
            mExpandedForTeardown = true
            expandController()
        }
    }

    private fun collapseIfExpandedForTeardown() {
        if (mExpandedForTeardown) {
            mExpandedForTeardown = false
            collapseController()
        }
    }

    fun toggleDisplayPower(displayPower: Boolean = !mDisplayPower){
        try {
            if(mScreenOffReplaceLockScreen){
                mDisplayPower = displayPower
                if(mDisplayPower){
                    SurfaceControlHidden.setDisplayPowerMode(SurfaceControlHidden.getInternalDisplayToken(), SurfaceControlHidden.POWER_MODE_NORMAL)
                } else {
                    SurfaceControlHidden.setDisplayPowerMode(SurfaceControlHidden.getInternalDisplayToken(), SurfaceControlHidden.POWER_MODE_OFF)
                }
            } else {
                Instances.powerManager.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP, "${BuildConfig.APPLICATION_ID}:wakeup").apply {
                    acquire()
                    release()
                }
            }
        } catch (e : Throwable){
            log(TAG, "", e)
        }
    }

    private fun showController(){
        if(mMirrorStatus){
            hideMirror()
        }
        if(mControllerStatus) return
        mControllerBinding?.apply {
            val added = tryOrNull { Instances.windowManager.addView(root, mControllerLayoutParams); true } ?: false
            applyControllerCollapsedState()
            root.post {
                applyControllerDockPosition()
            }
            mChangeAlphaCountDownTimer.start()
            mControllerStatus = true
            log(TAG, "showController: addView=$added collapsed=$mControllerCollapsed")
        }
    }
    private fun hideController(){
        if(!mControllerStatus) return
        mControllerBinding?.apply {
            tryOrNull { Instances.windowManager.removeView(root) }
            mControllerStatus = false
        }
    }

    private fun showMirror(){
        if(mMirrorStatus) return
        hideRecentTask()
        mMirrorBinding?.apply {
            tryOrNull { Instances.windowManager.addView(root, mMirrorLayoutParams) }
            mMirrorStatus = true
        }
    }
    private fun hideMirror(){
        if(!mMirrorStatus) return
        mMirrorBinding?.apply {
            tryOrNull { Instances.windowManager.removeView(root) }
            mMirrorStatus = false
        }
    }

    private fun toggleRecentTask(){
        mMirrorBinding?.apply {
            if(llRecentTask.visibility == View.VISIBLE){
                hideRecentTask()
                return
            }
            llRecentTask.visibility = View.VISIBLE
            vHeightUmbrella1.visibility = View.GONE
            runIO {
                displayAdapter.getRecentTask().also {recentTask ->
                    runMain {
                        (rvRecentTaskLeft.adapter as DisplayRecyclerViewAdapter)?.setItems(recentTask.virtualDisplay)
                        (rvRecentTaskRight.adapter as DisplayRecyclerViewAdapter)?.setItems(recentTask.mainDisplay)
                    }
                }
            }
        }
    }
    private fun hideRecentTask(){
        mMirrorBinding?.apply {
            llRecentTask.visibility = View.GONE
            vHeightUmbrella1.visibility = View.VISIBLE
            (rvRecentTaskLeft.adapter as DisplayRecyclerViewAdapter)?.clearItem()
            (rvRecentTaskRight.adapter as DisplayRecyclerViewAdapter)?.clearItem()
        }
    }

    private fun expandController(){
        setControllerCollapsed(false)
    }
    private fun collapseController(){
        setControllerCollapsed(true)
    }

    private var mDockAnimator: ValueAnimator? = null

    private fun setControllerCollapsed(collapsed: Boolean) {
        val binding = mControllerBinding ?: return
        val displayMetrics = mContext.resources.displayMetrics
        if (collapsed) {
            // Slide the panel fully off the dock edge, then swap to the handle (which re-docks
            // fully on-screen) -- a smooth tuck like the native edge panel rather than an instant jump.
            val panelWidth = getControllerVisibleWidth(binding)
            val targetX = if (mControllerDockRight) {
                displayMetrics.widthPixels + mControllerEdgeGapPx
            } else {
                -(panelWidth + mControllerEdgeGapPx)
            }
            animateControllerX(targetX) {
                mControllerCollapsed = true
                applyControllerCollapsedState()
                binding.root.post { applyControllerDockPosition() }
            }
        } else {
            // Show the panel at the current (tucked) edge, then slide it out to its full position.
            mControllerCollapsed = false
            applyControllerCollapsedState()
            binding.root.post {
                val panelWidth = getControllerVisibleWidth(binding)
                val targetX = if (mControllerDockRight) displayMetrics.widthPixels - panelWidth else 0
                animateControllerX(targetX)
            }
        }
    }

    private fun animateControllerX(targetX: Int, onEnd: (() -> Unit)? = null) {
        val binding = mControllerBinding ?: run { onEnd?.invoke(); return }
        mDockAnimator?.cancel()
        val startX = mControllerLayoutParams.x
        if (startX == targetX) { onEnd?.invoke(); return }
        mDockAnimator = ValueAnimator.ofInt(startX, targetX).apply {
            duration = 220
            interpolator = DecelerateInterpolator()
            addUpdateListener { a ->
                mControllerLayoutParams.x = a.animatedValue as Int
                tryOrNull { Instances.windowManager.updateViewLayout(binding.root, mControllerLayoutParams) }
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) { onEnd?.invoke() }
            })
            start()
        }
    }

    private fun applyControllerCollapsedState() {
        mControllerBinding?.apply {
            cvPanel.visibility = if (mControllerCollapsed) View.GONE else View.VISIBLE
            cvHandle.visibility = if (mControllerCollapsed) View.VISIBLE else View.GONE
            llPanel.visibility = if (mControllerCollapsed) View.GONE else View.VISIBLE
            ibExpand.visibility = View.GONE
            // Put the visible handle bar on whichever edge we're docked to; the rest of cvHandle is a
            // transparent inward grab margin so the bar stays flush but is still easy to grab.
            (handleBar.layoutParams as? android.widget.FrameLayout.LayoutParams)?.let {
                it.gravity = (if (mControllerDockRight) Gravity.END else Gravity.START) or Gravity.CENTER_VERTICAL
                handleBar.layoutParams = it
            }
        }
    }

    private fun applyControllerDockPosition(attempt: Int = 0) {
        val binding = mControllerBinding ?: return
        val displayMetrics = mContext.resources.displayMetrics
        var visibleWidth = getControllerVisibleWidth(binding)
        var visibleHeight = getControllerVisibleHeight(binding)
        if (visibleWidth <= 0 || visibleHeight <= 0) {
            // Not laid out yet. Force a measure so we can still dock correctly, instead of leaving a
            // slim handle stranded at x=0 (top-left), where it looks like it never appeared.
            val v = if (mControllerCollapsed) binding.cvHandle else binding.cvPanel
            v.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
            visibleWidth = v.measuredWidth
            visibleHeight = v.measuredHeight
        }
        if (visibleWidth <= 0 || visibleHeight <= 0) {
            if (attempt < 5) binding.root.postDelayed({ applyControllerDockPosition(attempt + 1) }, 16)
            else log(TAG, "controller dock gave up measuring after $attempt tries")
            return
        }

        // Dock flush to the chosen edge: the slim handle tucks into the edge like the native edge
        // panel, and the expanded toolbar snaps flush when docked.
        mControllerLayoutParams.x = if (mControllerDockRight) {
            displayMetrics.widthPixels - visibleWidth
        } else {
            0
        }
        mControllerLayoutParams.y = mControllerLayoutParams.y.coerceIn(
            0,
            (displayMetrics.heightPixels - visibleHeight).coerceAtLeast(0)
        )
        tryOrNull { Instances.windowManager.updateViewLayout(binding.root, mControllerLayoutParams) }
        log(TAG, "controller docked: collapsed=$mControllerCollapsed x=${mControllerLayoutParams.x} w=$visibleWidth dockRight=$mControllerDockRight")
    }

    private fun getControllerVisibleWidth(binding: WindowControllerBinding): Int {
        return if (mControllerCollapsed) {
            binding.cvHandle.width.takeIf { it > 0 } ?: binding.cvHandle.measuredWidth
        } else {
            binding.cvPanel.width.takeIf { it > 0 } ?: binding.cvPanel.measuredWidth
        }
    }

    private fun getControllerVisibleHeight(binding: WindowControllerBinding): Int {
        return if (mControllerCollapsed) {
            binding.cvHandle.height.takeIf { it > 0 } ?: binding.cvHandle.measuredHeight
        } else {
            binding.cvPanel.height.takeIf { it > 0 } ?: binding.cvPanel.measuredHeight
        }
    }

    private fun close() {
        mChangeAlphaCountDownTimer.cancel()
        hideMirror()
        hideController()
    }

    private fun getStatusBarHeight(): Int {
        var result = 0
        val resourceId: Int = mContext.resources.getIdentifier("status_bar_height", "dimen", "android")
        if (resourceId > 0) {
            result = mContext.resources.getDimensionPixelSize(resourceId)
        }
        return result
    }

    override fun onTouch(v: View, event: MotionEvent): Boolean {
        return mControllerBinding?.run {
            var isDrag = false
            when(event.action) {
                MotionEvent.ACTION_DOWN -> {
                    v.apply {
                        setTag(R.id.is_drag, false)
                        setTag(R.id.drag_last_x, event.rawX)
                        setTag(R.id.drag_last_y, event.rawY)
                        setTag(R.id.drag_distance, 0f)
                    }
                    mChangeAlphaCountDownTimer.cancel()
                    mDockAnimator?.cancel()
                    ViewCompat.animate(root).setDuration(200).alpha(0.9f).start()
                }
                MotionEvent.ACTION_MOVE -> {
                    isDrag = v.getTag(R.id.is_drag) as Boolean
                    val dragMoveX = event.rawX
                    val dragMoveY = event.rawY
                    val dragLastX = (v.getTag(R.id.drag_last_x) as? Float ?: 0f)
                    val dragLastY = (v.getTag(R.id.drag_last_y) as? Float ?: 0f)
                    if(!isDrag){
                        val dragSumDistance = abs(sqrt((dragMoveX - dragLastX).pow(2) + (dragMoveY - dragLastY).pow(2))) + (v.getTag(R.id.drag_distance) as? Float ?: 0f)
                        if(dragSumDistance > 5f){
                            isDrag = true
                            v.apply {
                                setTag(R.id.is_drag, true)
                                onTouchEvent(MotionEvent.obtain(event).apply {
                                    action = MotionEvent.ACTION_CANCEL
                                })
                            }
                        } else {
                            v.setTag(R.id.drag_distance, dragSumDistance)
                        }
                    }
                    Instances.windowManager.updateViewLayout(root, mControllerLayoutParams.apply {
                        x = (dragMoveX - dragLastX + x).toInt()
                        y = (dragMoveY - dragLastY + y).toInt()
                    })
                    v.apply {
                        setTag(R.id.drag_last_x, dragMoveX)
                        setTag(R.id.drag_last_y, dragMoveY)
                    }
                }
                MotionEvent.ACTION_UP -> {
                    isDrag = v.getTag(R.id.is_drag) as Boolean
                    val displayMetrics = mContext.resources.displayMetrics
                    val visibleWidth = getControllerVisibleWidth(this)
                    val visibleHeight = getControllerVisibleHeight(this)
                    val draggedX = mControllerLayoutParams.x
                    val center = draggedX + visibleWidth / 2f
                    // Within this band of either edge counts as "at the edge" (tuck); released past it,
                    // out toward the middle, counts as "pulled out" (open / free placement).
                    val snapMargin = displayMetrics.widthPixels * 0.18f
                    val nearLeft = draggedX <= snapMargin
                    val nearRight = draggedX + visibleWidth >= displayMetrics.widthPixels - snapMargin
                    mControllerDockRight = center > (displayMetrics.widthPixels / 2f)
                    if (mControllerCollapsed) {
                        if (isDrag && !nearLeft && !nearRight) {
                            // Dragged the handle out toward the middle -> open it (no click needed).
                            expandController()
                        } else {
                            // At an edge (or a tap / tiny nudge) -> tuck flush to the nearer edge,
                            // keeping the new vertical position. Re-apply collapsed state first so the
                            // visible handle bar's edge gravity follows mControllerDockRight if the
                            // drag crossed to the other edge.
                            applyControllerCollapsedState()
                            applyControllerDockPosition()
                        }
                    } else {
                        if (isDrag && (nearLeft || nearRight)) {
                            // Dragged the open toolbar to an edge -> tuck it away into that edge.
                            setControllerCollapsed(true)
                        } else {
                            // Free placement: leave the toolbar wherever it was dropped, only clamped
                            // fully on-screen so it can never be lost off an edge.
                            mControllerLayoutParams.x = draggedX.coerceIn(
                                0, (displayMetrics.widthPixels - visibleWidth).coerceAtLeast(0))
                            mControllerLayoutParams.y = mControllerLayoutParams.y.coerceIn(
                                0, (displayMetrics.heightPixels - visibleHeight).coerceAtLeast(0))
                            tryOrNull { Instances.windowManager.updateViewLayout(root, mControllerLayoutParams) }
                        }
                    }
                    mChangeAlphaCountDownTimer.start()
                }
            }
            return if(isDrag) true else v.onTouchEvent(event)
        } ?: false
    }



}
