package io.github.stashboy.aa.pwned.xposed.hook.aa

import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.util.Base64
import android.view.View
import com.github.kyuubiran.ezxhelper.utils.findMethod
import com.github.kyuubiran.ezxhelper.utils.hookBefore
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XSharedPreferences
import de.robv.android.xposed.callbacks.XC_LoadPackage
import io.github.stashboy.aa.pwned.util.AADisplayConfig
import io.github.stashboy.aa.pwned.xposed.hook.AaHook
import io.github.stashboy.aa.pwned.xposed.log
import org.luckypray.dexkit.DexKitBridge
import org.luckypray.dexkit.query.enums.StringMatchType

/**
 * Overrides the native Android Auto (Coolwalk) home background on the projection surface only,
 * leaving the phone wallpaper untouched.
 *
 * PRIMARY: the Coolwalk app-grid wallpaper is carried by the Car App Library holder
 * `GridWrapperTemplate`, a kept (non-obfuscated) public API class with a `private final CarIcon
 * backgroundImage` set in its constructor from the builder. Both launcher hosts (the classic
 * ImageView host `lcn` and the Compose host `lcc`) read that field through a trivial getter that
 * R8/ART inlines — so hooking `getBackgroundImage()` never fires (catalog #4). Instead we hook the
 * constructor and, when `isLauncher` is true, overwrite the backgroundImage field with our own
 * CarIcon. The field read at bind time then returns our image, host-agnostic and launcher-only, on
 * any display size. Fields are located by type (the single CarIcon field, the single boolean
 * field), so no obfuscated names are hard-coded.
 *
 * SECONDARY: the separate "backdrop" CarWindow (holder `nuw` -> View `nut`), used on larger
 * displays where the launcher template path may not apply. Resolved by DexKit via the holder's
 * unique "updateWallpaperBitmap updating bitmap" string; we swap the bitmap at the View's setter.
 *
 * In-gearhead-process hook only: a failure drops the AA background, never the phone or system_server.
 */
object AaBackgroundHook : AaHook() {
    override val tagName: String = "AAD_AaBackgroundHook"
    private const val GWT_CLASS = "com.android.car.libraries.apphost.external.model.GridWrapperTemplate"
    private const val CAR_ICON_CLASS = "androidx.car.app.model.CarIcon"

    private var holderClassName: String? = null

    @Volatile private var mode: String = "device"
    @Volatile private var color: Int = Color.BLACK
    @Volatile private var imageB64: String? = null
    private var lastModified: Long = -1L
    @Volatile private var gwtLogged: Boolean = false

    private var solidBitmap: Bitmap? = null
    private var solidColorCached: Int = 0
    private var imageBitmap: Bitmap? = null
    private var imageB64Cached: String? = null
    private var colorIcon: Any? = null
    private var colorIconColor: Int = 0
    private var imgIcon: Any? = null
    private var imgIconB64: String? = null

    override fun isSupportProcess(processName: String): Boolean =
        processProjection == processName || processMain == processName

    override fun loadDexClass(bridge: DexKitBridge, lpparam: XC_LoadPackage.LoadPackageParam) {
        // Backdrop holder (secondary path); not fatal if absent.
        runCatching {
            val classes = bridge.findClass {
                searchPackages = listOf("")
                matcher {
                    usingStrings {
                        add("updateWallpaperBitmap updating bitmap", StringMatchType.Equals, false)
                    }
                }
            }
            if (classes.size == 1) holderClassName = classes[0].name
            else log(tagName, "backdrop holder not uniquely found (${classes.size}); launcher path only")
        }.onFailure { e -> log(tagName, "backdrop holder resolve failed; launcher path only", e) }
    }

    override fun hook(config: SharedPreferences?, lpparam: XC_LoadPackage.LoadPackageParam) {
        readConfig(config)
        val cl = lpparam.classLoader

        // PRIMARY: inject our CarIcon into GridWrapperTemplate.backgroundImage at construction.
        runCatching {
            val gwt = cl.loadClass(GWT_CLASS)
            val carIconCls = cl.loadClass(CAR_ICON_CLASS)
            val bgField = gwt.declaredFields.first { it.type == carIconCls }.apply { isAccessible = true }
            val launcherField = gwt.declaredFields
                .firstOrNull { it.type == java.lang.Boolean.TYPE }
                ?.apply { isAccessible = true }
            val after = object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    runCatching {
                        val tmpl = param.thisObject ?: return
                        // Fail closed: if the isLauncher field ever can't be read, do not override
                        // (never paint a third-party car app's grid template).
                        val isLauncher = launcherField?.getBoolean(tmpl) ?: false
                        if (!isLauncher) return
                        readConfig(config)
                        val icon = when (mode) {
                            "color" -> colorIcon(cl, color)
                            "image" -> imageIcon(cl)
                            else -> null
                        } ?: return
                        bgField.set(tmpl, icon)
                        if (!gwtLogged) {
                            gwtLogged = true
                            log(tagName, "launcher background injected (mode=$mode, isLauncher=$isLauncher)")
                        }
                    }
                }
            }
            gwt.declaredConstructors.forEach { XposedBridge.hookMethod(it, after) }
            log(
                tagName,
                "GridWrapperTemplate ctor hook installed (${gwt.declaredConstructors.size} ctor(s), " +
                    "bgField=${bgField.name}, launcherField=${launcherField?.name ?: "none"})",
            )
        }.onFailure { e -> log(tagName, "GridWrapperTemplate ctor hook failed", e) }

        // SECONDARY: backdrop CarWindow (large displays).
        val cn = holderClassName
        if (cn != null) {
            runCatching {
                val holder = cl.loadClass(cn)
                val viewClass = holder.declaredFields
                    .map { it.type }
                    .firstOrNull { View::class.java.isAssignableFrom(it) && it != View::class.java }
                if (viewClass != null) {
                    runCatching {
                        findMethod(viewClass) {
                            name == "b" && parameterTypes.size == 1 && parameterTypes[0] == Bitmap::class.java
                        }.hookBefore { param ->
                            readConfig(config)
                            when (mode) {
                                "color" -> param.args[0] = solid(color)
                                "image" -> image()?.let { param.args[0] = it }
                                else -> {}
                            }
                        }
                    }
                }
                holder.declaredMethods
                    .filter { it.parameterTypes.size == 1 && it.parameterTypes[0] == Bitmap::class.java }
                    .forEach { m ->
                        runCatching {
                            findMethod(holder) {
                                name == m.name && parameterTypes.size == 1 && parameterTypes[0] == Bitmap::class.java
                            }.hookBefore { param ->
                                readConfig(config)
                                when (mode) {
                                    "color" -> param.args[0] = solid(color)
                                    "image" -> image()?.let { param.args[0] = it }
                                    else -> {}
                                }
                            }
                        }
                    }
                log(tagName, "backdrop hook installed on $cn (view=${viewClass?.simpleName ?: "none"})")
            }.onFailure { e -> log(tagName, "backdrop hook failed", e) }
        }
        log(tagName, "AaBackgroundHook ready (mode=$mode)")
    }

    private fun colorIcon(cl: ClassLoader, c: Int): Any? {
        if (colorIcon != null && colorIconColor == c) return colorIcon
        colorIcon = buildCarIcon(cl, solid(c))
        colorIconColor = c
        return colorIcon
    }

    private fun imageIcon(cl: ClassLoader): Any? {
        val b64 = imageB64 ?: return null
        if (imgIcon != null && imgIconB64 == b64) return imgIcon
        val bmp = image() ?: return null
        imgIcon = buildCarIcon(cl, bmp)
        imgIconB64 = b64
        return imgIcon
    }

    /**
     * Builds a gearhead CarIcon wrapping [bmp]. gearhead bundles an older Car App Library: CarIcon
     * has no Builder, only `createOriginalIcon(IconCompat)` (kept name, untinted). Its IconCompat is
     * obfuscated, so the createWithBitmap factory is resolved structurally as the single static
     * method taking one Bitmap and returning IconCompat.
     */
    private fun buildCarIcon(cl: ClassLoader, bmp: Bitmap): Any? = runCatching {
        val iconCompatCls = cl.loadClass("androidx.core.graphics.drawable.IconCompat")
        val factory = iconCompatCls.declaredMethods.first { m ->
            java.lang.reflect.Modifier.isStatic(m.modifiers) &&
                m.returnType == iconCompatCls &&
                m.parameterTypes.size == 1 &&
                m.parameterTypes[0] == Bitmap::class.java
        }.apply { isAccessible = true }
        val iconCompat = factory.invoke(null, bmp)
        val carIconCls = cl.loadClass(CAR_ICON_CLASS)
        carIconCls.getMethod("createOriginalIcon", iconCompatCls).invoke(null, iconCompat)
    }.getOrNull()

    private fun readConfig(config: SharedPreferences?) {
        if (config is XSharedPreferences) {
            val m = config.file.lastModified()
            if (m != lastModified) {
                runCatching { config.reload() }
                lastModified = m
            }
        }
        mode = AADisplayConfig.AaBgMode.get(config) ?: "device"
        color = AADisplayConfig.AaBgColor.get(config)
        imageB64 = AADisplayConfig.AaBgImage.get(config)
    }

    private fun solid(c: Int): Bitmap {
        val cached = solidBitmap
        if (cached != null && !cached.isRecycled && solidColorCached == c) return cached
        val b = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
        b.eraseColor(c)
        solidBitmap = b
        solidColorCached = c
        return b
    }

    private fun image(): Bitmap? {
        val b64 = imageB64 ?: return null
        val cached = imageBitmap
        if (cached != null && !cached.isRecycled && imageB64Cached == b64) return cached
        imageBitmap = runCatching {
            val bytes = Base64.decode(b64, Base64.NO_WRAP)
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        }.getOrNull()
        imageB64Cached = b64
        return imageBitmap
    }
}
