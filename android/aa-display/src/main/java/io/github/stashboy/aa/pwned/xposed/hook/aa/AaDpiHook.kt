package io.github.stashboy.aa.pwned.xposed.hook.aa

import android.content.SharedPreferences
import android.graphics.Point
import android.graphics.Rect
import android.util.Size
import com.github.kyuubiran.ezxhelper.utils.hookBefore
import com.github.kyuubiran.ezxhelper.utils.loadClass
import de.robv.android.xposed.XSharedPreferences
import de.robv.android.xposed.callbacks.XC_LoadPackage
import io.github.stashboy.aa.pwned.util.AADisplayConfig
import io.github.stashboy.aa.pwned.xposed.hook.AaHook
import io.github.stashboy.aa.pwned.xposed.log
import org.luckypray.dexkit.DexKitBridge
import org.luckypray.dexkit.query.enums.StringMatchType
import java.lang.reflect.Constructor

object AaDpiHook : AaHook() {
    override val tagName: String = "AAD_AaDpiHook"

    // DisplayParams.densityDpi is constructor argument 8.
    private const val DPI_ARG_INDEX = 8

    // Custom DPI range offered in the UI; a value outside it (including 0) means Auto = no override.
    private val CUSTOM_DPI = 100..400

    // Resolved independently: a miss on one leaves the other usable.
    private var displayParamsConstructor: Constructor<*>? = null
    private var carDisplayConstructor: Constructor<*>? = null

    // Index of the synthetic ctor's trailing default-args int mask, or -1 when the bound ctor is not
    // synthetic. A set bit N makes the ctor use the default for argument N, so the DPI write must
    // also clear bit DPI_ARG_INDEX. Note: AA builds one DisplayParams per projected display (main,
    // cluster, auxiliary), so a Custom DisplayDpi applies to all of them (the DisplayParams branch
    // has no main-display guard; the CarDisplay branch does, via args[1]==0).
    private var displayParamsMaskIndex: Int = -1

    override fun isSupportProcess(processName: String): Boolean {
        return processCar == processName
    }

    override fun loadDexClass(bridge: DexKitBridge, lpparam: XC_LoadPackage.LoadPackageParam) {
        runCatching { displayParamsConstructor = resolveDisplayParamsConstructor(bridge) }
            .onFailure { e -> log(tagName, "DisplayParams constructor not resolved; DisplayParams DPI override disabled", e) }
        runCatching { carDisplayConstructor = resolveCarDisplayConstructor() }
            .onFailure { e -> log(tagName, "CarDisplay constructor not resolved; CarDisplay DPI override disabled", e) }
        if (displayParamsConstructor == null && carDisplayConstructor == null) {
            throw NoSuchMethodException("AaDpiHook: neither DisplayParams nor CarDisplay constructor resolved")
        }
    }

    private fun resolveDisplayParamsConstructor(bridge: DexKitBridge): Constructor<*> {
        val classes = bridge.findClass {
            searchPackages = listOf("")
            matcher {
                usingStrings {
                    add("DisplayParams(selectedIndex=", StringMatchType.StartsWith, false)
                }
            }
        }
        if (classes.isEmpty() || classes.size > 1) {
            throw NoSuchMethodException("AaDpiHook: not found DisplayParams class: ${classes.size}")
        }

        val displayParamsClass = loadClass(classes[0].name)
        val candidates = displayParamsClass.declaredConstructors.filter { ctor ->
            val p = ctor.parameterTypes
            p.size >= 17 &&
                (0..8).all { p[it] == Int::class.javaPrimitiveType } &&
                p[9] == Float::class.javaPrimitiveType &&
                p[10] == Int::class.javaPrimitiveType &&
                p[11] == Float::class.javaPrimitiveType &&
                p[12] == Size::class.java &&
                p[13] == Rect::class.java &&
                p[14] == Rect::class.java &&
                List::class.java.isAssignableFrom(p[15]) &&
                p[16].name == "com.google.android.gms.car.display.CarDisplayUiFeatures"
        }
        // Prefer a real primary constructor. Since AA 18.1, R8 has merged the primary into the
        // Kotlin synthetic default-args constructor (trailing int mask), which is then the only
        // candidate; v0.23.18 required !isSynthetic and so never bound. A lone non-synthetic
        // candidate wins; otherwise exactly one candidate is required, and zero or several throw.
        val ctor = candidates.filter { !it.isSynthetic }.singleOrNull()
            ?: candidates.singleOrNull()
            ?: throw NoSuchMethodException("AaDpiHook: not found compatible DisplayParams constructor: ${candidates.size} candidates")
        ctor.isAccessible = true
        val p = ctor.parameterTypes
        displayParamsMaskIndex = if (ctor.isSynthetic && p.last() == Int::class.javaPrimitiveType) p.size - 1 else -1
        log(tagName, "DisplayParams constructor bound: params=${p.size}, synthetic=${ctor.isSynthetic}, maskIndex=$displayParamsMaskIndex")
        return ctor
    }

    private fun resolveCarDisplayConstructor(): Constructor<*> {
        val carDisplayClass = loadClass("com.google.android.gms.car.display.CarDisplay")
        val ctor = carDisplayClass.declaredConstructors.firstOrNull { ctor ->
            val p = ctor.parameterTypes
            (p.size == 9 || p.size == 10) &&
                p[0].name == "com.google.android.gms.car.display.CarDisplayId" &&
                p[1] == Int::class.javaPrimitiveType &&
                p[2] == Int::class.javaPrimitiveType &&
                p[3] == Point::class.java &&
                p[4] == Rect::class.java &&
                p[5] == Rect::class.java &&
                List::class.java.isAssignableFrom(p[6]) &&
                p[7] == Int::class.javaPrimitiveType &&
                p[8] == String::class.java
        } ?: throw NoSuchMethodException("AaDpiHook: not found compatible CarDisplay constructor")
        ctor.isAccessible = true
        return ctor
    }

    override fun hook(config: SharedPreferences?, lpparam: XC_LoadPackage.LoadPackageParam) {
        // Install unconditionally and read the value per construction, so switching Auto<->Custom (or
        // changing the number) applies on the next connection with no Android Auto force-stop. On Auto
        // the hooks are no-ops and AA keeps the car's reported DPI.
        displayParamsConstructor?.let { ctor ->
            ctor.hookBefore { param ->
                val dpi = currentDpi(config)
                if (dpi in CUSTOM_DPI) {
                    param.args[DPI_ARG_INDEX] = dpi
                    val maskIndex = displayParamsMaskIndex
                    if (maskIndex >= 0) {
                        val mask = param.args[maskIndex] as? Int
                        if (mask != null) param.args[maskIndex] = mask and (1 shl DPI_ARG_INDEX).inv()
                    }
                }
            }
            log(tagName, "DisplayParams DPI override installed (maskIndex=$displayParamsMaskIndex)")
        } ?: log(tagName, "DisplayParams DPI override unavailable")
        carDisplayConstructor?.let { ctor ->
            ctor.hookBefore { param ->
                val dpi = currentDpi(config)
                // CarDisplay carries the display index in arg 1; guard to the main display (0) only.
                if (dpi in CUSTOM_DPI && param.args[1] == 0 && param.args[2] != dpi) {
                    param.args[2] = dpi
                }
            }
            log(tagName, "CarDisplay DPI override installed")
        } ?: log(tagName, "CarDisplay DPI override unavailable")
    }

    /** Reloads XSharedPreferences on change so a settings edit applies without a process restart. */
    private fun currentDpi(config: SharedPreferences?): Int {
        if (config is XSharedPreferences && config.hasFileChanged()) runCatching { config.reload() }
        return AADisplayConfig.DisplayDpi.get(config)
    }
}
