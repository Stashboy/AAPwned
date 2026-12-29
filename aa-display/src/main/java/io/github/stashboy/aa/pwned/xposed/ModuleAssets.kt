package io.github.stashboy.aa.pwned.xposed

import android.content.Context
import android.content.res.AssetManager
import android.content.res.Resources
import android.os.Environment
import com.github.kyuubiran.ezxhelper.init.InitFields
import java.io.File
import java.io.IOException

/**
 * Keeps the module's resources loadable inside system_server across module updates, so an
 * update does not need a reboot.
 *
 * system_server loads the module's code once at boot, but it inflates the phone-side floating
 * controller (kill switch, mirror window) per display session from the module APK. A module update
 * (`install -r`, Play-style) deletes the boot-time APK directory. A later
 * addAssetPath(bootPath) then silently fails, the window cannot inflate ("new window failed"), and
 * car-off teardown stalls.
 *
 * At systemReady the boot-time APK, the one whose code and resource ids system_server actually
 * loaded, is copied to a system-owned file that package updates never touch. system_server then
 * loads module resources from that copy. The copy is refreshed on every boot.
 */
object ModuleAssets {
    private const val TAG = "AADisplay_ModuleAssets"

    @Volatile
    private var systemServerApkPath: String? = null

    /** Called once from CoreManagerService.systemReady(), in system_server only. */
    fun pinForSystemServer(context: Context) {
        // Off the system_server main thread; the first display session is far later than boot.
        Thread({
            runCatching {
                val src = File(InitFields.modulePath)
                val dir = File(Environment.getDataDirectory(), "system/aapwned")
                if (!dir.isDirectory && !dir.mkdirs()) throw IOException("cannot create $dir")
                val dst = File(dir, "module-resources.apk")
                val tmp = File(dir, "module-resources.apk.tmp")
                src.inputStream().use { input -> tmp.outputStream().use { output -> input.copyTo(output) } }
                if (!tmp.renameTo(dst)) throw IOException("cannot move $tmp to $dst")
                val cookie = addAssetPath(context.resources, dst.absolutePath)
                systemServerApkPath = dst.absolutePath
                log(TAG, "module resources pinned for system_server: ${dst.absolutePath} (${dst.length()} bytes, from ${src.absolutePath}, cookie=$cookie)")
            }.onFailure { e -> log(TAG, "module resource pin failed; using the boot-time APK path", e) }
        }, "aapwned-pin-resources").start()
    }

    /**
     * Adds the module's resources to [resources] from the pinned copy. Returns false when no copy
     * is pinned (any process other than system_server, or a failed pin), so the caller falls back
     * to EzXHelper's boot-time path.
     */
    @JvmStatic
    fun addPinnedAssetPath(resources: Resources): Boolean {
        val path = systemServerApkPath ?: return false
        return runCatching { addAssetPath(resources, path) != 0 }.getOrDefault(false)
    }

    private fun addAssetPath(resources: Resources, path: String): Int {
        val method = AssetManager::class.java.getDeclaredMethod("addAssetPath", String::class.java)
        method.isAccessible = true
        return method.invoke(resources.assets, path) as Int
    }
}
