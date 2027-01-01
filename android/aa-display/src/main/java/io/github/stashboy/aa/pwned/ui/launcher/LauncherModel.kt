package io.github.stashboy.aa.pwned.ui.launcher

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * One app placed on the car Home grid at a specific cell.
 *
 * [component] is the flattened ComponentName ("pkg/class") when known (precise launch); [pkg] is the
 * package fallback. Cells are 0-based (cellX in 0 until cols, cellY in 0 until rows).
 */
data class HomeItem(
    val pkg: String,
    val component: String?,
    var cellX: Int,
    var cellY: Int,
)

/**
 * The persisted car-Home layout: the grid dimensions it was laid out for plus every placed app.
 *
 * This is AAPwned's OWN copy, stored in our app's files dir (see [LauncherStore]). It starts empty
 * and is edited only on the car screen (the user drags apps onto Home from the App Library), so the
 * car layout is fully independent of the phone's launcher.
 */
class HomeLayout(
    var cols: Int,
    var rows: Int,
    val items: MutableList<HomeItem> = mutableListOf(),
) {
    /** The item occupying cell (x,y), or null. [except] lets a moving item ignore its own old cell. */
    fun itemAt(x: Int, y: Int, except: HomeItem? = null): HomeItem? =
        items.firstOrNull { it !== except && it.cellX == x && it.cellY == y }

    fun inBounds(x: Int, y: Int): Boolean = x in 0 until cols && y in 0 until rows

    /** First free cell in reading order (left-right, top-down), or null if the grid is full. */
    fun firstEmptyCell(): Pair<Int, Int>? {
        for (y in 0 until rows) for (x in 0 until cols) {
            if (itemAt(x, y) == null) return x to y
        }
        return null
    }

    /** Nearest free cell to (x,y) by grid distance, or null if full. Used when a drop lands on an occupied cell. */
    fun nearestEmptyCell(x: Int, y: Int): Pair<Int, Int>? {
        if (itemAt(x, y) == null && inBounds(x, y)) return x to y
        var best: Pair<Int, Int>? = null
        var bestD = Int.MAX_VALUE
        for (cy in 0 until rows) for (cx in 0 until cols) {
            if (itemAt(cx, cy) != null) continue
            val d = Math.abs(cx - x) + Math.abs(cy - y)
            if (d < bestD) { bestD = d; best = cx to cy }
        }
        return best
    }

    fun removeItem(item: HomeItem) { items.removeAll { it === item } }

    fun hasPackage(pkg: String): Boolean = items.any { it.pkg == pkg }

    fun toJson(): JSONObject = JSONObject().apply {
        put("cols", cols)
        put("rows", rows)
        put("items", JSONArray().apply {
            items.forEach { it ->
                put(JSONObject().apply {
                    put("pkg", it.pkg)
                    it.component?.let { c -> put("component", c) }
                    put("cx", it.cellX)
                    put("cy", it.cellY)
                })
            }
        })
    }

    companion object {
        fun fromJson(o: JSONObject): HomeLayout {
            val cols = o.optInt("cols", 0)
            val rows = o.optInt("rows", 0)
            val arr = o.optJSONArray("items") ?: JSONArray()
            val items = mutableListOf<HomeItem>()
            for (i in 0 until arr.length()) {
                val it = arr.optJSONObject(i) ?: continue
                val pkg = it.optString("pkg", "")
                if (pkg.isEmpty()) continue
                items.add(
                    HomeItem(
                        pkg = pkg,
                        component = it.optString("component", "").ifEmpty { null },
                        cellX = it.optInt("cx", 0),
                        cellY = it.optInt("cy", 0),
                    )
                )
            }
            return HomeLayout(cols, rows, items)
        }
    }
}

/**
 * Persists the car-Home layout as JSON in AAPwned's own files dir (NOT root, NOT the device launcher).
 * The file's existence is also the "already seeded" flag: once it exists we never re-import from the
 * device, so the car layout diverges freely from the phone.
 */
object LauncherStore {
    private const val FILE = "launcher_home.json"

    fun file(ctx: Context): File = File(ctx.filesDir, FILE)

    fun exists(ctx: Context): Boolean = file(ctx).exists()

    fun load(ctx: Context): HomeLayout? = runCatching {
        val f = file(ctx)
        if (!f.exists()) return null
        HomeLayout.fromJson(JSONObject(f.readText()))
    }.getOrNull()

    /** Atomic-ish save: write to a temp file then rename, so a crash can't leave a half-written layout. */
    fun save(ctx: Context, layout: HomeLayout) {
        runCatching {
            val f = file(ctx)
            val tmp = File(f.parentFile, "$FILE.tmp")
            tmp.writeText(layout.toJson().toString())
            if (!tmp.renameTo(f)) { f.writeText(layout.toJson().toString()); tmp.delete() }
        }
    }
}
