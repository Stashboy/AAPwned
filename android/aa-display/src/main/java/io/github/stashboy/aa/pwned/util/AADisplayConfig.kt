package io.github.stashboy.aa.pwned.util

import android.content.SharedPreferences
import com.github.kyuubiran.ezxhelper.utils.tryOrNull
import java.io.StringReader
import java.util.*

sealed class AADisplayConfig<T>(val key: String) {
    companion object {
        const val ConfigName = "aadisplay_config"
    }

    abstract fun get(config: SharedPreferences?): T

    object LauncherPackage: StringConfig("LauncherPackage", null)
    object HomePackage: StringConfig("HomePackage", null)
    // Optional app opened on top of the launcher when a new car-screen session starts
    // ("Launch on connect"). Blank = launcher only (previous behavior).
    object AutoLaunchPackage: StringConfig("AutoLaunchPackage", null)
    object AutoOpen: BooleanConfig("AutoOpen", false)
    object DisableWazeOnAa: BooleanConfig("DisableWazeOnAa", false)
    // Car-screen density. 0 = Auto (adaptive per head unit); a Custom value is 100..400 and applies
    // to both the mirrored app display and Android Auto. Replaces the old VirtualDisplayDpi +
    // AndroidAutoDpi keys (dropped so a forgotten hidden value can't keep applying).
    object DisplayDpi: IntConfig("DisplayDpi", 0)
    object DelayDestroyTime: IntConfig("DelayDestroyTime", 180)
    object ScreenOffReplaceLockScreen: BooleanConfig("ScreenOffReplaceLockScreen", false)
    object CloseLauncherDashboard: BooleanConfig("CloseLauncherDashboard", false)
    object ForceRightAngle: BooleanConfig("ForceRightAngle", true)
    object DisplayImePolicy: IntConfig("DisplayImePolicy", 0) //WindowManager.DISPLAY_IME_POLICY_LOCAL:0, WindowManager.DISPLAY_IME_POLICY_FALLBACK_DISPLAY:1
    object VoiceAssistShell: StringConfig("VoiceAssistShell", null)
    object CreateVirtualDisplayBefore: ArrayStringConfig("CreateVirtualDisplayBefore")
    object DestroyVirtualDisplayAfter: ArrayStringConfig("DestroyVirtualDisplayAfter")
    object ComGoogleAndroidGmsCarProps: PropertiesConfig("ComGoogleAndroidGmsCarProps")
    object ComGoogleAndroidProjectionGearheadProps: PropertiesConfig("ComGoogleAndroidProjectionGearheadProps")
    // AA-only home background. Mode: "device" (unchanged), "color" (AaBgColor), "image" (AaBgImage).
    object AaBgMode: StringConfig("AaBgMode", "device")
    // ARGB int, default opaque black.
    object AaBgColor: IntConfig("AaBgColor", -16777216)
    // Base64 of a downscaled JPEG the hook decodes into the AA backdrop.
    object AaBgImage: StringConfig("AaBgImage", null)


    abstract class StringConfig(key: String, private val defValue: String? = null): AADisplayConfig<String?>(key){
        override fun get(config: SharedPreferences?): String? = config?.getString(key, defValue)?.trim()?.let {
            it.ifBlank { defValue }
        } ?: defValue
    }
    abstract class BooleanConfig(key: String, private val defValue: Boolean = false): AADisplayConfig<Boolean>(key){
        override fun get(config: SharedPreferences?): Boolean = config?.getBoolean(key, defValue) ?: defValue
    }
    abstract class IntConfig(key: String, private val defValue: Int = 0): AADisplayConfig<Int>(key){
        private val defValueStr = defValue.toString()
        override fun get(config: SharedPreferences?): Int = tryOrNull { config?.getString(key, defValueStr)?.toInt() } ?: defValue
    }
    abstract class ArrayStringConfig(key: String): AADisplayConfig<Array<String>>(key){
        override fun get(config: SharedPreferences?): Array<String>{
            return config?.getString(key, null)?.let {
                it.split("\n")
                    .map(String::trim)
                    .filter(String::isNotBlank)
                    .toTypedArray()
            } ?: emptyArray()
        }
    }
    abstract class PropertiesConfig(key: String): AADisplayConfig<Properties?>(key){
        override fun get(config: SharedPreferences?): Properties?{
            return config?.getString(key, null)?.let {
                Properties().apply {
                    load(StringReader(it))
                }
            } ?: null
        }
    }

}
