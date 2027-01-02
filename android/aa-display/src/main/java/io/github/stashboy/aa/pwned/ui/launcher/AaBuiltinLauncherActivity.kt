package io.github.stashboy.aa.pwned.ui.launcher

import android.app.Activity
import android.content.ClipData
import android.content.Intent
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.util.Log
import android.util.TypedValue
import android.view.DragEvent
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.animation.AccelerateInterpolator
import android.view.animation.DecelerateInterpolator
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import io.github.stashboy.aa.pwned.R

/**
 * AAPwned's built-in car launcher: a real two-surface launcher that runs on the mirror display as
 * the default Home (component [io.github.stashboy.aa.pwned.ui.aa.AaVirtualDisplayAdapter.BUILTIN_LAUNCHER]).
 *
 *  - HOME page: a drag-and-drop grid ([LauncherCellLayout]) of the user's chosen apps. It starts
 *    empty; the user fills it by dragging apps from the App Library. Placements persist in our files
 *    dir ([LauncherStore]), independent of the phone. Long-press to drag/move, drag to the top bar
 *    to remove.
 *  - APP LIBRARY: every launchable app with a search box. Tap to launch, long-press to drag onto Home.
 *
 * Being our own activity it renders on any device with no launcher3 per-display gating, we size it
 * for the car screen ourselves, and it guarantees the mirror is never left black.
 */
class AaBuiltinLauncherActivity : Activity() {

    private data class AppInfo(val label: String, val pkg: String, val component: String, val icon: Drawable)

    private lateinit var root: FrameLayout
    private lateinit var cellLayout: LauncherCellLayout
    private lateinit var removeBar: TextView
    private lateinit var drawer: SwipeDownCloseLayout
    private lateinit var searchBox: EditText
    private lateinit var drawerList: RecyclerView

    private val allApps = mutableListOf<AppInfo>()
    private val appByPkg = HashMap<String, AppInfo>()
    private lateinit var home: HomeLayout
    private lateinit var drawerAdapter: DrawerAdapter

    private var drawerOpen = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_builtin_launcher)
        root = findViewById(R.id.launcher_root)
        cellLayout = findViewById(R.id.home_cells)
        removeBar = findViewById(R.id.remove_bar)
        drawer = findViewById(R.id.app_drawer)
        searchBox = findViewById(R.id.drawer_search)
        drawerList = findViewById(R.id.drawer_list)

        loadAllApps()
        computeGrid()
        initHomeLayout()
        renderHome()
        setupDrawer()
        setupDragTargets()
        setupGestures()
    }

    override fun onResume() {
        super.onResume()
        // Reflect installs/removals while the session stayed open.
        val before = allApps.size
        loadAllApps()
        if (allApps.size != before) {
            pruneUninstalledFromHome()
            renderHome()
            drawerAdapter.submit(allApps)
            applyFilter(searchBox.text?.toString().orEmpty())
        }
    }

    // ---- Grid & apps -------------------------------------------------------------------------

    private fun dp(v: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics)

    private fun computeGrid() {
        val wCell = dp(96f)
        val hCell = dp(92f)
        val cols = (resources.displayMetrics.widthPixels / wCell).toInt().coerceIn(4, 9)
        val rows = (resources.displayMetrics.heightPixels / hCell).toInt().coerceIn(2, 6)
        cellLayout.cols = cols
        cellLayout.rows = rows
    }

    private fun loadAllApps() {
        val pm = packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val list = runCatching {
            pm.queryIntentActivities(intent, 0)
                .asSequence()
                .mapNotNull { ri ->
                    val ai = ri.activityInfo ?: return@mapNotNull null
                    if (ai.packageName == packageName) return@mapNotNull null
                    runCatching {
                        AppInfo(
                            label = ri.loadLabel(pm).toString(),
                            pkg = ai.packageName,
                            component = "${ai.packageName}/${ai.name}",
                            icon = ri.loadIcon(pm),
                        )
                    }.getOrNull()
                }
                .distinctBy { it.pkg }
                .sortedBy { it.label.lowercase() }
                .toList()
        }.getOrDefault(emptyList())
        allApps.clear()
        allApps.addAll(list)
        appByPkg.clear()
        list.forEach { appByPkg[it.pkg] = it }
    }

    private fun isLaunchable(pkg: String): Boolean = appByPkg.containsKey(pkg)

    // ---- Home layout: load / seed / persist --------------------------------------------------

    private fun initHomeLayout() {
        val cols = cellLayout.cols
        val rows = cellLayout.rows
        val loaded = LauncherStore.load(this)
        // First run seeds a few sensible default apps (so new users don't see a blank black Home and
        // think something is wrong); they can rearrange or clear them. The file's existence is the
        // "initialized" flag, so we seed only once and never rebuild it on later launches.
        home = loaded?.also { if (it.cols != cols || it.rows != rows) reflowToGrid(it, cols, rows) }
            ?: HomeLayout(cols, rows).also {
                it.items.addAll(defaultHomeItems(cols, rows))
                LauncherStore.save(this, it)
            }
        Log.i(TAG, "home ready: items=${home.items.size} grid=${cellLayout.cols}x${cellLayout.rows} loaded=${loaded != null}")
        pruneUninstalledFromHome()
    }

    /** Up to 3 sensible car apps (the first installed ones from a priority list), centered on the first row. */
    private fun defaultHomeItems(cols: Int, rows: Int): List<HomeItem> {
        val picks = DEFAULT_HOME_CANDIDATES.filter { appByPkg.containsKey(it) }.take(3)
        if (picks.isEmpty()) return emptyList()
        val startCol = ((cols - picks.size) / 2).coerceAtLeast(0)
        val row = (rows / 2 - 1).coerceIn(0, rows - 1)
        return picks.mapIndexed { i, pkg ->
            val app = appByPkg.getValue(pkg)
            HomeItem(pkg, app.component, (startCol + i).coerceAtMost(cols - 1), row)
        }
    }

    /** Head-unit size changed between sessions: re-pack items into the new grid in reading order. */
    private fun reflowToGrid(layout: HomeLayout, cols: Int, rows: Int) {
        val ordered = layout.items.sortedBy { it.cellY * 1000 + it.cellX }
        layout.items.clear()
        layout.cols = cols
        layout.rows = rows
        for (item in ordered) {
            val cell = layout.firstEmptyCell() ?: break
            item.cellX = cell.first; item.cellY = cell.second
            layout.items.add(item)
        }
        LauncherStore.save(this, layout)
    }

    private fun pruneUninstalledFromHome() {
        if (!::home.isInitialized) return
        val removed = home.items.removeAll { !isLaunchable(it.pkg) }
        if (removed) LauncherStore.save(this, home)
    }

    private fun saveHome() = LauncherStore.save(this, home)

    // ---- Home rendering ----------------------------------------------------------------------

    private fun renderHome() {
        cellLayout.removeAllViews()
        for (item in home.items) {
            val app = appByPkg[item.pkg] ?: continue
            cellLayout.addView(createHomeIcon(item, app))
        }
        cellLayout.requestLayout()
    }

    private fun createHomeIcon(item: HomeItem, app: AppInfo): View {
        val v = LayoutInflater.from(this).inflate(R.layout.item_builtin_app, cellLayout, false)
        v.findViewById<ImageView>(R.id.item_app_icon).setImageDrawable(app.icon)
        v.findViewById<TextView>(R.id.item_app_label).text = app.label
        v.tag = item
        v.setOnClickListener { launchApp(item.pkg) }
        v.setOnLongClickListener { startHomeDrag(v, item); true }
        return v
    }

    private fun launchApp(pkg: String) {
        val li = packageManager.getLaunchIntentForPackage(pkg) ?: return
        li.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { startActivity(li) }
    }

    // ---- Drag and drop -----------------------------------------------------------------------

    private fun startHomeDrag(view: View, item: HomeItem) {
        val clip = ClipData.newPlainText("pkg", item.pkg)
        val shadow = View.DragShadowBuilder(view)
        // The remove bar must be visible BEFORE the drag starts, or it won't receive drag events.
        removeBar.alpha = 0.7f
        removeBar.visibility = View.VISIBLE
        val ok = view.startDragAndDrop(clip, shadow, DragPayload.Move(item, view), 0)
        if (ok) view.visibility = View.INVISIBLE else removeBar.visibility = View.GONE
    }

    private fun startDrawerDrag(view: View, app: AppInfo) {
        val clip = ClipData.newPlainText("pkg", app.pkg)
        val shadow = View.DragShadowBuilder(view)
        if (view.startDragAndDrop(clip, shadow, DragPayload.Add(app.pkg, app.component), 0)) {
            setDrawerOpen(false) // reveal Home so it can receive the drop
        }
    }

    /** Payload carried on a drag so drop targets know whether an item is being moved or added. */
    private sealed class DragPayload {
        class Move(val item: HomeItem, val view: View) : DragPayload()
        class Add(val pkg: String, val component: String) : DragPayload()
    }

    private fun setupDragTargets() {
        cellLayout.setOnDragListener { _, event ->
            when (event.action) {
                DragEvent.ACTION_DRAG_STARTED -> true
                DragEvent.ACTION_DRAG_LOCATION -> {
                    cellLayout.setHighlight(cellLayout.cellForPoint(event.x, event.y))
                    true
                }
                DragEvent.ACTION_DRAG_EXITED -> {
                    cellLayout.setHighlight(null); true
                }
                DragEvent.ACTION_DROP -> {
                    cellLayout.setHighlight(null)
                    handleDropOnHome(event)
                }
                DragEvent.ACTION_DRAG_ENDED -> {
                    cellLayout.setHighlight(null)
                    removeBar.visibility = View.GONE
                    // If a Move drag ended without a successful drop, un-hide the original icon.
                    (event.localState as? DragPayload.Move)?.let {
                        if (!event.result) it.view.visibility = View.VISIBLE
                    }
                    true
                }
                else -> true
            }
        }

        removeBar.setOnDragListener { _, event ->
            when (event.action) {
                DragEvent.ACTION_DRAG_STARTED -> true
                DragEvent.ACTION_DRAG_ENTERED -> { removeBar.alpha = 1f; true }
                DragEvent.ACTION_DRAG_EXITED -> { removeBar.alpha = 0.7f; true }
                DragEvent.ACTION_DROP -> {
                    (event.localState as? DragPayload.Move)?.let { payload ->
                        home.removeItem(payload.item)
                        cellLayout.removeView(payload.view)
                        saveHome()
                    }
                    true
                }
                else -> true
            }
        }
    }

    private fun handleDropOnHome(event: DragEvent): Boolean {
        val (tx, ty) = cellLayout.cellForPoint(event.x, event.y)
        return when (val payload = event.localState) {
            is DragPayload.Move -> {
                moveItem(payload.item, payload.view, tx, ty)
                saveHome()
                true
            }
            is DragPayload.Add -> {
                addToHome(payload.pkg, payload.component, tx, ty)
                true
            }
            else -> false
        }
    }

    /** Move [item] to (tx,ty); if another item is there, swap it into the mover's old cell. */
    private fun moveItem(item: HomeItem, view: View, tx: Int, ty: Int) {
        val occupant = home.itemAt(tx, ty, except = item)
        if (occupant != null) {
            val ox = item.cellX; val oy = item.cellY
            occupant.cellX = ox; occupant.cellY = oy
        }
        item.cellX = tx; item.cellY = ty
        view.visibility = View.VISIBLE
        cellLayout.requestLayout()
    }

    private fun addToHome(pkg: String, component: String, tx: Int, ty: Int) {
        if (home.hasPackage(pkg)) return // already on Home; keep it where it is
        val app = appByPkg[pkg] ?: return
        val cell = if (home.itemAt(tx, ty) == null) tx to ty else (home.nearestEmptyCell(tx, ty) ?: return)
        val item = HomeItem(pkg, component, cell.first, cell.second)
        home.items.add(item)
        cellLayout.addView(createHomeIcon(item, app))
        cellLayout.requestLayout()
        saveHome()
    }

    // ---- App Library (drawer) + search -------------------------------------------------------

    private fun setupDrawer() {
        val wCell = dp(92f)
        val cols = (resources.displayMetrics.widthPixels / wCell).toInt().coerceIn(4, 9)
        drawerList.layoutManager = GridLayoutManager(this, cols)
        drawerAdapter = DrawerAdapter()
        drawerAdapter.submit(allApps)
        drawerList.adapter = drawerAdapter

        searchBox.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable?) { applyFilter(s?.toString().orEmpty()) }
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        })
        // On the mirror (no nav bar, local IME policy) the keyboard doesn't reliably auto-show when an
        // EditText is focused by touch, so show it explicitly when the user taps/focuses the search box.
        searchBox.setOnClickListener { showKeyboard() }
        searchBox.setOnFocusChangeListener { _, hasFocus -> if (hasFocus) showKeyboard() }
        // Drawer starts closed (GONE in the layout); no animation needed here.
        drawerOpen = false
    }

    private fun showKeyboard() {
        searchBox.requestFocus()
        runCatching {
            getSystemService(InputMethodManager::class.java)
                ?.showSoftInput(searchBox, InputMethodManager.SHOW_IMPLICIT)
        }
    }

    private fun applyFilter(query: String) {
        val q = query.trim().lowercase()
        val result = if (q.isEmpty()) {
            allApps
        } else {
            allApps.mapNotNull { app -> matchScore(app.label, q)?.let { score -> score to app } }
                .sortedWith(compareBy({ it.first }, { it.second.label.lowercase() }))
                .map { it.second }
        }
        drawerAdapter.submit(result)
        // After re-filtering, snap the results back to the top so the best match sits above the
        // keyboard instead of being scrolled off behind it.
        drawerList.scrollToPosition(0)
    }

    /**
     * App-search ranking, tuned to feel like a phone launcher's drawer search (the behavior Lawnchair
     * popularized; written natively here, no Lawnchair code). Lower score = better match; null = no
     * match. Tiers: whole-label prefix, word-start, acronym ("gm" -> Google Maps), substring, then a
     * loose in-order subsequence as a last resort.
     */
    private fun matchScore(label: String, q: String): Int? {
        if (q.isEmpty()) return 0
        val l = label.lowercase()
        if (l.startsWith(q)) return 0
        val words = l.split(Regex("[^a-z0-9]+")).filter { it.isNotEmpty() }
        if (words.any { it.startsWith(q) }) return 1
        val acronym = words.joinToString("") { it.first().toString() }
        if (acronym.startsWith(q)) return 2
        if (l.contains(q)) return 3
        if (isSubsequence(q, l)) return 4
        return null
    }

    private fun isSubsequence(q: String, l: String): Boolean {
        var i = 0
        for (c in l) { if (i < q.length && c == q[i]) i++ }
        return i == q.length
    }

    // ---- Drawer open/close (animated) + fluid drag -------------------------------------------

    private val touchSlop by lazy { ViewConfiguration.get(this).scaledTouchSlop }

    /** Pixels the drawer travels between fully open (translationY 0) and closed (off the bottom). */
    private fun drawerTravel(): Float =
        (drawer.height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels).toFloat()

    private fun setDrawerOpen(open: Boolean) { if (open) openDrawer() else closeDrawer() }

    private fun openDrawer() {
        drawerOpen = true
        if (drawer.visibility != View.VISIBLE) {
            drawer.translationY = drawerTravel() // start off-screen so it slides up
            drawer.visibility = View.VISIBLE
        }
        drawer.animate().translationY(0f).setDuration(240)
            .setInterpolator(DecelerateInterpolator()).start()
    }

    private fun closeDrawer() {
        drawerOpen = false
        drawer.animate().translationY(drawerTravel()).setDuration(220)
            .setInterpolator(AccelerateInterpolator()).withEndAction {
                drawer.visibility = View.GONE
                searchBox.setText("")
                applyFilter("")
                searchBox.clearFocus()
                hideKeyboard()
            }.start()
    }

    private fun hideKeyboard() {
        runCatching {
            getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(searchBox.windowToken, 0)
        }
    }

    private fun setupGestures() {
        // Fluid drag: the drawer tracks the finger. On Home an upward drag pulls it up; inside the
        // drawer a downward drag (when the list is at the top) pushes it down. Release settles open or
        // closed by how far it was pulled — no fling needed, so a gentle drag works.
        drawer.list = drawerList
        drawer.onSettle = { currentTranslationY ->
            if (currentTranslationY > drawerTravel() * 0.28f) closeDrawer() else openDrawer()
        }

        // Interactive OPEN drag on empty Home areas (events not consumed by an app icon).
        var openDragActive = false
        var openStartRawY = 0f
        cellLayout.setOnTouchListener { _, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> { openStartRawY = ev.rawY; openDragActive = false }
                MotionEvent.ACTION_MOVE -> {
                    val dy = ev.rawY - openStartRawY
                    if (!openDragActive && !drawerOpen && dy < -touchSlop) {
                        openDragActive = true
                        drawer.animate().cancel()
                        drawer.translationY = drawerTravel()
                        drawer.visibility = View.VISIBLE
                    }
                    if (openDragActive) {
                        val travel = drawerTravel()
                        drawer.translationY = (travel + dy).coerceIn(0f, travel)
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (openDragActive) {
                        val travel = drawerTravel()
                        if (drawer.translationY < travel * 0.72f) openDrawer() else closeDrawer()
                    }
                    openDragActive = false
                }
            }
            true
        }
    }

    override fun onBackPressed() {
        if (drawerOpen) setDrawerOpen(false) else { /* stay on Home; don't exit the launcher */ }
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        // The launcher is singleTask, so the Home button (which re-launches it) arrives here while it
        // is already foreground. Treat Home as "return to the Home page": close the App Library.
        if (drawerOpen) setDrawerOpen(false)
    }

    // ---- Drawer adapter ----------------------------------------------------------------------

    private inner class DrawerAdapter : RecyclerView.Adapter<DrawerAdapter.VH>() {
        private val items = mutableListOf<AppInfo>()

        fun submit(list: List<AppInfo>) {
            items.clear(); items.addAll(list); notifyDataSetChanged()
        }

        inner class VH(v: View) : RecyclerView.ViewHolder(v) {
            val icon: ImageView = v.findViewById(R.id.item_app_icon)
            val label: TextView = v.findViewById(R.id.item_app_label)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
            VH(LayoutInflater.from(parent.context).inflate(R.layout.item_builtin_app, parent, false))

        override fun getItemCount(): Int = items.size

        override fun onBindViewHolder(holder: VH, position: Int) {
            val app = items[position]
            holder.icon.setImageDrawable(app.icon)
            holder.label.text = app.label
            holder.itemView.setOnClickListener { launchApp(app.pkg); setDrawerOpen(false) }
            holder.itemView.setOnLongClickListener { startDrawerDrag(holder.itemView, app); true }
        }
    }

    companion object {
        private const val TAG = "AADisplay_BuiltinLauncher"
        /** Priority list for the first-run Home; the first few that are installed get placed. Car-first. */
        private val DEFAULT_HOME_CANDIDATES = listOf(
            "com.google.android.apps.maps",            // Maps
            "com.google.android.apps.youtube.music",   // YouTube Music
            "com.spotify.music",                       // Spotify
            "com.android.chrome",                      // Chrome
            "com.google.android.youtube",              // YouTube
            "com.google.android.dialer",               // Phone
            "com.google.android.apps.messaging",       // Messages
            "com.google.android.gm",                   // Gmail
        )
    }
}
