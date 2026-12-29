package io.github.stashboy.aa.pwned.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.support.car.Car
import android.support.car.CarConnectionCallback
import android.util.Log
import com.google.android.gms.car.CarFirstPartyManager
import io.github.stashboy.aa.pwned.ui.aa.AaDisplayActivity
import io.github.stashboy.aa.pwned.util.AABroadcastConst
import io.github.stashboy.aa.pwned.util.AADisplayConfig
import io.github.stashboy.aa.pwned.util.SharedPreferencesAccess
import io.github.stashboy.aa.pwned.util.getGmsCarFirstPartyManager
import io.github.stashboy.aa.pwned.util.startCarAaDisplay

/**
 * Opens AAPwned on the car screen when Android Auto asks for it (Auto Open).
 *
 * Android Auto's projection process sends one explicit broadcast per car session. The car
 * connection is made HERE, in AAPwned's own process, because the aauto SDK resolves its API
 * interface classes (e.g. com.google.android.gms.car.Version) through the caller's class loader:
 * AAPwned bundles them, Android Auto does not, so connecting from inside Android Auto fails.
 *
 * The setting is read on every request, so turning Auto Open on or off takes effect on the next
 * connection without restarting anything. After asking Android Auto to open the car screen we
 * check that it actually appeared, and ask again a couple of times if it did not.
 *
 * Approach adapted from sangas's AAPwned fork (CarLaunchReceiver / AaAutoOpenHook, GPL-3.0).
 */
class CarLaunchReceiver : BroadcastReceiver() {
    companion object {
        private const val TAG = "AAPwned_AutoOpen"
        private const val GEARHEAD = "com.google.android.projection.gearhead"

        // goAsync() budget: the sender marks the broadcast foreground, so the system allows 10 s.
        // Launches at ~0, 2 and 4 s, last check at ~6 s, hard stop at 7 s: well inside the limit.
        private const val DEADLINE_MS = 7_000L
        private const val VERIFY_MS = 2_000L
        private const val RECONNECT_MS = 500L
        private const val MAX_LAUNCHES = 3

        // Main thread only.
        private var active: LaunchRequest? = null
    }

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != AABroadcastConst.ACTION_AUTO_OPEN) return
        if (!isFromAndroidAuto()) {
            Log.w(TAG, "ignored request from ${senderForLog()}")
            return
        }
        val config = SharedPreferencesAccess.openForHooks(context, AADisplayConfig.ConfigName)
        if (!AADisplayConfig.AutoOpen.get(config)) {
            Log.i(TAG, "Auto Open is off; nothing to do")
            return
        }
        if (AaDisplayActivity.isResumed()) {
            Log.i(TAG, "already on the car screen")
            return
        }
        if (active != null) {
            Log.i(TAG, "request already in progress")
            return
        }
        LaunchRequest(context.applicationContext, goAsync()).also { active = it }.start()
    }

    private fun isFromAndroidAuto(): Boolean {
        // The sender shares its identity (BroadcastOptions.setShareIdentityEnabled) on API 34+.
        // Below 34 there is no way to tell; the worst a forged request can do is open AAPwned's
        // car screen while Auto Open is on, which is what the setting asks for anyway.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return true
        return sentFromPackage == GEARHEAD
    }

    private fun senderForLog(): String =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) "${sentFromPackage}/${sentFromUid}" else "unknown"

    private class LaunchRequest(private val context: Context, private val pending: PendingResult) {
        private val handler = Handler(Looper.getMainLooper())
        private val startedAt = SystemClock.elapsedRealtime()
        private var car: Car? = null
        private var manager: CarFirstPartyManager? = null
        private var launches = 0
        private var connects = 0
        private var reconnectPending = false
        private var finished = false

        private val callback = object : CarConnectionCallback() {
            // Leave the SDK callback before doing any work, and never disconnect inside it.
            override fun onConnected(connectedCar: Car) {
                handler.post { onCarConnected(connectedCar) }
            }

            override fun onDisconnected(disconnectedCar: Car) {
                handler.post {
                    manager = null
                    if (!finished) scheduleReconnect("car disconnected")
                }
            }
        }

        fun start() {
            Log.i(TAG, "request received")
            handler.postDelayed({ finish("timed out") }, DEADLINE_MS)
            connect()
        }

        private fun connect() {
            reconnectPending = false
            if (finished) return
            connects++
            try {
                val c = Car.createCar(context, callback)
                if (c == null) {
                    scheduleReconnect("createCar returned null")
                    return
                }
                car = c
                c.connect()
            } catch (e: Throwable) {
                Log.w(TAG, "car connect failed (attempt $connects)", e)
                scheduleReconnect("connect threw")
            }
        }

        private fun onCarConnected(connectedCar: Car) {
            if (finished) return
            manager = try {
                connectedCar.getGmsCarFirstPartyManager()
            } catch (e: Throwable) {
                Log.w(TAG, "first-party car manager unavailable", e)
                null
            }
            if (manager == null) {
                scheduleReconnect("no first-party car manager")
                return
            }
            launch()
        }

        private fun scheduleReconnect(reason: String) {
            if (finished || reconnectPending) return
            reconnectPending = true
            Log.i(TAG, "reconnecting: $reason")
            disconnectQuietly()
            handler.postDelayed({ connect() }, RECONNECT_MS)
        }

        private fun launch() {
            if (finished) return
            if (AaDisplayActivity.resumedSince(startedAt)) {
                finish("shown")
                return
            }
            if (launches >= MAX_LAUNCHES) {
                finish("not shown after $launches attempts")
                return
            }
            launches++
            try {
                manager.startCarAaDisplay()
                Log.i(TAG, "asked Android Auto to open the car screen (attempt $launches)")
            } catch (e: Throwable) {
                Log.w(TAG, "startCarActivity failed (attempt $launches)", e)
            }
            handler.postDelayed({ verify() }, VERIFY_MS)
        }

        private fun verify() {
            if (finished) return
            when {
                AaDisplayActivity.resumedSince(startedAt) -> finish("shown")
                manager != null -> launch()
                // Otherwise a reconnect is pending; onCarConnected() calls launch() again.
            }
        }

        private fun finish(result: String) {
            if (finished) return
            finished = true
            handler.removeCallbacksAndMessages(null)
            Log.i(
                TAG,
                "done: $result (launches=$launches, connects=$connects, ${SystemClock.elapsedRealtime() - startedAt} ms)"
            )
            disconnectQuietly()
            if (active === this) active = null
            runCatching { pending.finish() }
        }

        private fun disconnectQuietly() {
            car?.let { runCatching { it.disconnect() } }
            car = null
            manager = null
        }
    }
}
