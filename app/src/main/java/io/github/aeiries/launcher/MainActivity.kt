package io.github.aeiries.launcher

import android.app.Activity
import android.content.ClipData
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.view.DragEvent
import android.view.Gravity
import android.widget.FrameLayout
import kotlin.math.roundToInt
import android.app.AlertDialog
import android.appwidget.AppWidgetHost
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.ComponentName
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.view.GestureDetector
import android.view.MotionEvent
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : Activity() {

    companion object {
        private const val HOST_ID = 4211
        private const val REQ_BIND_WIDGET = 1003
        private const val REQ_CONFIG_WIDGET = 1002
        private const val MAX_WIDGETS = 8
        private const val PREFS = "jarvis-launcher"
        private const val KEY_HOME = "home_pkgs"
        private const val KEY_DOCK = "dock_pkgs"
        private const val KEY_WIDGETS = "widget_ids"
        private const val KEY_WIDGET_SPANS = "widget_spans"
        private const val KEY_OLD_WIDGET = "widget_id"
        private const val KEY_FOLDERS = "folders_json"
        private const val KEY_PAGES = "home_pages_json"
        private const val KEY_COLUMNS = "columns"
        private const val KEY_LABELS = "labels_on"
        private const val KEY_CLOCK = "clock_on"
        private const val ROWS = 5
    }

    data class Folder(val id: String, var name: String, val keys: MutableList<String>)

    /** One cell on the home grid: an app/web entry, or a folder. */
    data class Cell(val label: String, val icon: Bitmap, val token: String)

    private lateinit var rootLayout: View
    private lateinit var homeGrid: RecyclerView
    private lateinit var drawerGrid: RecyclerView
    private lateinit var drawerLayout: View
    private lateinit var homeLayout: View
    private lateinit var dockRow: LinearLayout
    private lateinit var widgetStack: LinearLayout
    private lateinit var searchInput: EditText
    private lateinit var dragBar: View
    private lateinit var selectBar: View
    private lateinit var selectCount: TextView
    private lateinit var clockLayout: View
    private lateinit var clockTime: TextView
    private lateinit var clockDate: TextView

    private lateinit var widgetManager: AppWidgetManager
    private lateinit var widgetHost: AppWidgetHost
    private var pendingWidgetId: Int = AppWidgetManager.INVALID_APPWIDGET_ID

    private var allApps: List<AppEntry> = emptyList()
    private val entryByKey = HashMap<String, AppEntry>()
    private var folders: MutableList<Folder> = mutableListOf()
    private var pages: MutableList<MutableList<String?>> = mutableListOf()
    private var currentPage: Int = 0
    private lateinit var pageDots: TextView

    // drag & drop state
    private var dragToken: String? = null
    private var dragSource: Place = Place.HOME
    private var dragSourcePage: Int = 0
    private var dragHoverToken: String? = null
    private var dragHoverSince: Long = 0
    private var dropHandledAt: Long = 0
    private var flipRunnable: Runnable? = null

    // multi-select state
    private var selectMode: Boolean = false
    private val selected = LinkedHashSet<String>()
    private val badgedCache = HashMap<String, Bitmap>()

    // widget resize state
    private var widgetSpansCache: MutableMap<Int, Pair<Int, Int>>? = null
    private var resizeFrame: FrameLayout? = null
    private var resizeId: Int = AppWidgetManager.INVALID_APPWIDGET_ID
    private var resizeW: Int = 1
    private var resizeH: Int = 1
    private var pendingBindId: Int = AppWidgetManager.INVALID_APPWIDGET_ID
    private var pendingBindInfo: AppWidgetProviderInfo? = null

    private val blankIcon: Bitmap by lazy {
        Bitmap.createBitmap(192, 192, Bitmap.Config.ARGB_8888)
    }

    private lateinit var homeAdapter: CellAdapter
    private lateinit var drawerAdapter: CellAdapter

    private val prefs by lazy { getSharedPreferences(PREFS, MODE_PRIVATE) }
    private val clockHandler = Handler(Looper.getMainLooper())
    private val clockTick = object : Runnable {
        override fun run() {
            updateClock()
            clockHandler.postDelayed(this, 20_000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        rootLayout = findViewById(R.id.rootLayout)
        homeGrid = findViewById(R.id.homeGrid)
        drawerGrid = findViewById(R.id.drawerGrid)
        drawerLayout = findViewById(R.id.drawerLayout)
        homeLayout = findViewById(R.id.homeLayout)
        dockRow = findViewById(R.id.dockRow)
        widgetStack = findViewById(R.id.widgetStack)
        searchInput = findViewById(R.id.searchInput)
        pageDots = findViewById(R.id.pageDots)
        dragBar = findViewById(R.id.dragBar)
        selectBar = findViewById(R.id.selectBar)
        selectCount = findViewById(R.id.selectCount)
        clockLayout = findViewById(R.id.clockLayout)
        clockTime = findViewById(R.id.clockTime)
        clockDate = findViewById(R.id.clockDate)

        // Keep everything clear of the status bar and the system nav buttons:
        // pad the root by the system insets so the dock sits ABOVE back/home/recents.
        rootLayout.setOnApplyWindowInsetsListener { v, insets ->
            v.setPadding(
                insets.systemWindowInsetLeft,
                insets.systemWindowInsetTop,
                insets.systemWindowInsetRight,
                insets.systemWindowInsetBottom
            )
            insets
        }
        rootLayout.requestApplyInsets()

        widgetManager = AppWidgetManager.getInstance(this)
        widgetHost = AppWidgetHost(this, HOST_ID)

        val columns = prefs.getInt(KEY_COLUMNS, 4)
        homeAdapter = CellAdapter(mutableListOf()) { cell, view, longPress ->
            if (cell.token.startsWith("slot:")) {
                if (longPress) showHomeMenu()
            } else if (selectMode) {
                if (!longPress) toggleSelect(cell.token)
            } else if (longPress) {
                startCellDrag(view, cell.token, Place.HOME)
            } else {
                onHomeCellClick(cell)
            }
        }
        homeAdapter.place = Place.HOME
        drawerAdapter = CellAdapter(mutableListOf()) { cell, view, longPress ->
            val entry = entryByKey[cell.token] ?: return@CellAdapter
            if (selectMode) {
                if (!longPress) toggleSelect(cell.token)
            } else if (longPress) {
                startCellDrag(view, cell.token, Place.DRAWER)
            } else {
                launch(entry)
            }
        }
        drawerAdapter.place = Place.DRAWER
        homeGrid.layoutManager = GridLayoutManager(this, columns)
        homeGrid.adapter = homeAdapter
        drawerGrid.layoutManager = GridLayoutManager(this, columns)
        drawerGrid.adapter = drawerAdapter

        homeGrid.setOnDragListener(gridDragListener)
        findViewById<View>(R.id.dockBar).setOnDragListener(dockDragListener)
        rootLayout.setOnDragListener(rootDragListener)
        setupDragBar()
        findViewById<View>(R.id.selectFolderBtn).setOnClickListener { selectMakeFolder() }
        findViewById<View>(R.id.selectDockBtn).setOnClickListener { selectToDock() }
        findViewById<View>(R.id.selectScreensBtn).setOnClickListener { selectMoveToScreen() }
        findViewById<View>(R.id.selectDoneBtn).setOnClickListener { exitSelectMode() }

        val drawerBtn = findViewById<ImageButton>(R.id.drawerButton)
        drawerBtn.setOnClickListener { showDrawer() }
        drawerBtn.setOnLongClickListener { showHomeMenu(); true }
        homeGrid.setOnLongClickListener { showHomeMenu(); true }

        searchInput.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable?) {
                val q = s?.toString()?.trim()?.lowercase().orEmpty()
                drawerAdapter.replace(
                    drawerCells().filter { q.isEmpty() || it.label.lowercase().contains(q) }
                )
            }
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        })

        folders = loadFolders()
        pages = loadPages()
        val flingDetector = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onFling(e1: MotionEvent?, e2: MotionEvent, vx: Float, vy: Float): Boolean {
                if (kotlin.math.abs(vx) > kotlin.math.abs(vy) && kotlin.math.abs(vx) > 350) {
                    if (vx < 0) switchPage(currentPage + 1) else switchPage(currentPage - 1)
                    return true
                }
                if (vy < -350 && kotlin.math.abs(vy) > kotlin.math.abs(vx)) {
                    showDrawer()
                    return true
                }
                return false
            }
        })
        homeGrid.addOnItemTouchListener(object : RecyclerView.SimpleOnItemTouchListener() {
            private var downX = 0f
            private var downY = 0f
            private var pending: Runnable? = null

            override fun onInterceptTouchEvent(rv: RecyclerView, e: MotionEvent): Boolean {
                flingDetector.onTouchEvent(e)
                when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        downX = e.x; downY = e.y
                        val r = Runnable {
                            // Long-press on EMPTY grid space opens the home menu.
                            // (On an app, the app's own long-press menu wins.)
                            if (rv.findChildViewUnder(downX, downY) == null) showHomeMenu()
                        }
                        pending = r
                        rv.postDelayed(r, 480)
                    }
                    MotionEvent.ACTION_MOVE -> {
                        if (kotlin.math.abs(e.x - downX) > 24 || kotlin.math.abs(e.y - downY) > 24) {
                            pending?.let { rv.removeCallbacks(it) }
                        }
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        pending?.let { rv.removeCallbacks(it) }
                    }
                }
                return false
            }
        })
        // Long-press on the clock header, page dots, or dock gaps opens the menu too.
        val pressDetector = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onLongPress(e: MotionEvent) {
                showHomeMenu()
            }
            override fun onFling(e1: MotionEvent?, e2: MotionEvent, vx: Float, vy: Float): Boolean {
                if (vy < -350) {
                    showDrawer(); return true
                }
                return false
            }
        })
        val pressListener = View.OnTouchListener { _, e -> pressDetector.onTouchEvent(e); false }
        clockLayout.setOnTouchListener(pressListener)
        pageDots.setOnTouchListener(pressListener)
        findViewById<View>(R.id.dockBar).setOnTouchListener(pressListener)
        // Swipe down in the drawer closes it.
        val drawerSwipe = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onFling(e1: MotionEvent?, e2: MotionEvent, vx: Float, vy: Float): Boolean {
                if (vy > 350 && kotlin.math.abs(vy) > kotlin.math.abs(vx)) {
                    hideDrawer(); return true
                }
                return false
            }
        })
        drawerGrid.addOnItemTouchListener(object : RecyclerView.SimpleOnItemTouchListener() {
            override fun onInterceptTouchEvent(rv: RecyclerView, e: MotionEvent): Boolean {
                drawerSwipe.onTouchEvent(e)
                return false
            }
        })
        migrateOldWidgetPref()
        loadApps()
        restoreWidgets()
    }

    override fun onStart() {
        super.onStart()
        widgetHost.startListening()
        clockHandler.post(clockTick)
    }

    override fun onStop() {
        super.onStop()
        widgetHost.stopListening()
        clockHandler.removeCallbacks(clockTick)
    }

    override fun onResume() {
        super.onResume()
        val columns = prefs.getInt(KEY_COLUMNS, 4)
        (homeGrid.layoutManager as? GridLayoutManager)?.spanCount = columns
        (drawerGrid.layoutManager as? GridLayoutManager)?.spanCount = columns
        homeAdapter.labelsOn = prefs.getBoolean(KEY_LABELS, true)
        drawerAdapter.labelsOn = prefs.getBoolean(KEY_LABELS, true)
        clockLayout.visibility =
            if (prefs.getBoolean(KEY_CLOCK, true)) View.VISIBLE else View.GONE
        updateClock()
        homeAdapter.notifyDataSetChanged()
        drawerAdapter.notifyDataSetChanged()
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        hideDrawer()
    }

    @Deprecated("Launcher: back on home does nothing")
    override fun onBackPressed() {
        if (drawerLayout.visibility == View.VISIBLE) hideDrawer()
    }

    // ---------- clock ----------

    private fun updateClock() {
        val now = Date()
        clockTime.text = SimpleDateFormat("h:mm a", Locale.US).format(now)
        clockDate.text = SimpleDateFormat("EEEE, MMMM d", Locale.US).format(now).uppercase()
    }

    // ---------- apps & cells ----------

    private fun loadApps() {
        Thread {
            val apps = Apps.loadApps(this)
            val webs = Apps.webApps(this)
            runOnUiThread {
                allApps = apps
                entryByKey.clear()
                for (e in apps + webs) entryByKey[e.key] = e
                drawerAdapter.replace(drawerCells())
                bindHome()
                bindDock()
            }
        }.start()
    }

    private fun drawerCells(): List<Cell> {
        return entryByKey.values
            .sortedBy { it.label.lowercase() }
            .map { Cell(it.label, maybeBadged(it.key, it.icon), it.key) }
    }

    private fun maybeBadged(token: String, icon: Bitmap): Bitmap {
        if (!selectMode || !selected.contains(token)) return icon
        return badgedCache.getOrPut(token) { Apps.badged(icon) }
    }

    private fun savedList(key: String): MutableList<String> {
        val raw = prefs.getString(key, "") ?: ""
        return if (raw.isEmpty()) mutableListOf() else raw.split(",").toMutableList()
    }

    private fun saveList(key: String, list: List<String>) {
        prefs.edit().putString(key, list.joinToString(",")).apply()
    }

    private fun bindHome() {
        normalizePages()
        val slots = curSlots()
        if (currentPage == 0 && slots.all { it == null }) {
            val seed = listOf(
                "com.google.android.dialer", "com.google.android.apps.messaging",
                "com.android.chrome", "com.sec.android.app.camera",
                "io.github.aeiries.automations", "com.nvsgames.snap",
                "com.scopely.monopolygo", "com.discord",
                "com.sec.android.gallery3d", "com.android.settings"
            )
            val chosen = seed.filter { entryByKey.containsKey(it) }
            for ((i, token) in chosen.withIndex()) {
                if (i < slots.size) slots[i] = token
            }
            if (chosen.isNotEmpty()) savePages()
        }
        val cells = ArrayList<Cell>()
        var clearedStale = false
        for ((idx, token) in slots.withIndex()) {
            when {
                token == null -> cells.add(Cell("", blankIcon, "slot:$idx"))
                token.startsWith("folder:") -> {
                    val folder = folders.firstOrNull { it.id == token.removePrefix("folder:") }
                    val face = if (folder != null && folder.keys.isNotEmpty()) {
                        Apps.folderIcon(this, folder.keys.mapNotNull { entryByKey[it]?.icon })
                    } else null
                    if (folder != null && face != null) {
                        cells.add(Cell(folder.name, maybeBadged(token, face), token))
                    } else {
                        slots[idx] = null
                        clearedStale = true
                        cells.add(Cell("", blankIcon, "slot:$idx"))
                    }
                }
                else -> {
                    val entry = entryByKey[token]
                    if (entry != null) {
                        cells.add(Cell(entry.label, maybeBadged(token, entry.icon), token))
                    } else {
                        slots[idx] = null
                        clearedStale = true
                        cells.add(Cell("", blankIcon, "slot:$idx"))
                    }
                }
            }
        }
        if (clearedStale) savePages()
        homeAdapter.replace(cells)
        updatePageDots()
    }

    private fun bindDock() {
        var tokens = savedList(KEY_DOCK)
        if (tokens.isEmpty()) {
            val seed = listOf(
                "com.google.android.dialer", "com.google.android.apps.messaging",
                "com.android.chrome", "com.sec.android.app.camera"
            )
            tokens = seed.filter { entryByKey.containsKey(it) }.toMutableList()
            saveList(KEY_DOCK, tokens)
        }
        dockRow.removeAllViews()
        for (token in tokens) {
            val entry = entryByKey[token] ?: continue
            val iv = ImageView(this).apply {
                setImageBitmap(maybeBadged(token, entry.icon))
                val size = (54 * resources.displayMetrics.density).toInt()
                layoutParams = LinearLayout.LayoutParams(size, size).apply {
                    setMargins(10, 2, 10, 2)
                }
                contentDescription = entry.label
                setOnClickListener {
                    if (selectMode) toggleSelect(token) else launch(entry)
                }
                setOnLongClickListener { v ->
                    if (selectMode) toggleSelect(token) else startCellDrag(v, token, Place.DOCK)
                    true
                }
                setOnDragListener(cellDragListener(token, Place.DOCK))
            }
            dockRow.addView(iv)
        }
    }

    private fun launch(entry: AppEntry) {
        try {
            if (entry.isWeb) {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(entry.url)))
            } else {
                val intent = Intent(Intent.ACTION_MAIN)
                    .addCategory(Intent.CATEGORY_LAUNCHER)
                    .setComponent(ComponentName(entry.packageName, entry.activityName))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
                startActivity(intent)
            }
            hideDrawer()
        } catch (e: Exception) {
            Toast.makeText(this, "Couldn't open ${entry.label}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun onHomeCellClick(cell: Cell) {
        if (cell.token.startsWith("folder:")) {
            val folder = folders.firstOrNull { it.id == cell.token.removePrefix("folder:") }
            if (folder != null) openFolder(folder)
        } else {
            entryByKey[cell.token]?.let { launch(it) }
        }
    }

    // ---------- home screens (pages) ----------

    private fun pageSize(): Int = prefs.getInt(KEY_COLUMNS, 4) * ROWS

    private fun loadPages(): MutableList<MutableList<String?>> {
        val size = pageSize()
        val raw = prefs.getString(KEY_PAGES, "") ?: ""
        if (raw.isNotEmpty()) {
            try {
                val arr = JSONArray(raw)
                val out = mutableListOf<MutableList<String?>>()
                for (i in 0 until arr.length()) {
                    val page = arr.getJSONArray(i)
                    val slots = MutableList<String?>(size) { null }
                    for (j in 0 until page.length()) {
                        if (j >= size) break
                        slots[j] = if (page.isNull(j)) null else page.getString(j)
                    }
                    out.add(slots)
                }
                if (out.isNotEmpty()) return out
            } catch (e: Exception) {
                // fall through to migration
            }
        }
        // First run on the slot model: the old ordered list fills the first slots.
        val legacy = savedList(KEY_HOME)
        val slots = MutableList<String?>(size) { null }
        for ((i, token) in legacy.withIndex()) {
            if (i >= size) break
            slots[i] = token
        }
        return mutableListOf(slots)
    }

    private fun savePages() {
        val arr = JSONArray()
        for (page in pages) {
            val pa = JSONArray()
            for (token in page) pa.put(token ?: JSONObject.NULL)
            arr.put(pa)
        }
        prefs.edit().putString(KEY_PAGES, arr.toString()).apply()
    }

    /** Keep every page at columns x ROWS slots (column count can change in Settings). */
    private fun normalizePages() {
        val size = pageSize()
        val overflow = mutableListOf<String>()
        for (page in pages) {
            if (page.size == size) continue
            val tokens = page.filterNotNull()
            page.clear()
            for (i in 0 until size) page.add(tokens.getOrNull(i))
            if (tokens.size > size) overflow.addAll(tokens.drop(size))
        }
        if (overflow.isNotEmpty()) {
            val extra = MutableList<String?>(size) { null }
            for ((i, token) in overflow.withIndex()) {
                if (i >= size) break
                extra[i] = token
            }
            pages.add(extra)
        }
    }

    private fun curSlots(): MutableList<String?> {
        if (pages.isEmpty()) pages.add(MutableList(pageSize()) { null })
        if (currentPage !in pages.indices) currentPage = 0
        return pages[currentPage]
    }

    /** Place a token in the first empty slot of a page. False when the page is full. */
    private fun pageAdd(pageIdx: Int, token: String): Boolean {
        if (pageIdx !in pages.indices) return false
        val slots = pages[pageIdx]
        val idx = slots.indexOf(null)
        if (idx < 0) return false
        slots[idx] = token
        savePages()
        return true
    }

    /** Empty a token's slot on a page (slot positions never shift). */
    private fun pageClearToken(pageIdx: Int, token: String) {
        if (pageIdx !in pages.indices) return
        val slots = pages[pageIdx]
        val idx = slots.indexOf(token)
        if (idx >= 0) {
            slots[idx] = null
            savePages()
        }
    }

    private fun switchPage(target: Int) {
        if (target !in pages.indices || target == currentPage) return
        val dir = if (target > currentPage) -1 else 1
        homeGrid.animate()
            .translationX(dir * homeGrid.width * 0.25f)
            .alpha(0f)
            .setDuration(110)
            .withEndAction {
                currentPage = target
                bindHome()
                homeGrid.translationX = -dir * homeGrid.width * 0.25f
                homeGrid.animate().translationX(0f).alpha(1f).setDuration(140).start()
            }
            .start()
    }

    private fun updatePageDots() {
        if (pages.size <= 1) {
            pageDots.visibility = View.GONE
            return
        }
        pageDots.visibility = View.VISIBLE
        pageDots.text = pages.indices.joinToString("  ") { if (it == currentPage) "●" else "○" }
    }

    // ---------- folders ----------

    private fun loadFolders(): MutableList<Folder> {
        val raw = prefs.getString(KEY_FOLDERS, "") ?: ""
        if (raw.isEmpty()) return mutableListOf()
        val out = mutableListOf<Folder>()
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val keys = mutableListOf<String>()
                val ka = o.optJSONArray("pkgs") ?: JSONArray()
                for (j in 0 until ka.length()) keys.add(ka.getString(j))
                out.add(Folder(o.getString("id"), o.optString("name", "Folder"), keys))
            }
        } catch (e: Exception) {
            // corrupted prefs: start clean rather than crash the home screen
        }
        return out
    }

    private fun saveFolders() {
        val arr = JSONArray()
        for (f in folders) {
            val o = JSONObject()
            o.put("id", f.id)
            o.put("name", f.name)
            o.put("pkgs", JSONArray(f.keys))
            arr.put(o)
        }
        prefs.edit().putString(KEY_FOLDERS, arr.toString()).apply()
    }

    private fun deleteFolder(folder: Folder) {
        folders.remove(folder)
        saveFolders()
        for (p in pages.indices) pageClearToken(p, "folder:${folder.id}")
        bindHome()
    }

    private fun openFolder(folder: Folder) {
        val members = folder.keys.mapNotNull { entryByKey[it] }
        if (members.isEmpty()) {
            Toast.makeText(this, "That folder is empty", Toast.LENGTH_SHORT).show()
            return
        }
        val dialogRef = arrayOfNulls<AlertDialog>(1)
        val grid = RecyclerView(this).apply {
            layoutManager = GridLayoutManager(this@MainActivity, prefs.getInt(KEY_COLUMNS, 4))
            setPadding(16, 16, 16, 16)
        }
        val adapter = CellAdapter(members.map { Cell(it.label, it.icon, it.key) }.toMutableList()) { cell, _, longPress ->
            val entry = entryByKey[cell.token]
            if (entry == null) return@CellAdapter
            if (longPress) {
                AlertDialog.Builder(this@MainActivity)
                    .setTitle(entry.label)
                    .setItems(arrayOf("Remove from folder")) { _, _ ->
                        folder.keys.remove(entry.key)
                        saveFolders(); bindHome()
                        dialogRef[0]?.dismiss()
                        if (folder.keys.isNotEmpty()) openFolder(folder)
                    }
                    .show()
            } else {
                dialogRef[0]?.dismiss()
                launch(entry)
            }
        }
        adapter.labelsOn = prefs.getBoolean(KEY_LABELS, true)
        adapter.dragEnabled = false
        grid.adapter = adapter
        dialogRef[0] = AlertDialog.Builder(this)
            .setTitle(folder.name)
            .setView(grid)
            .setNegativeButton("Close", null)
            .setNeutralButton("Rename") { _, _ ->
                promptFolderName("Rename folder", folder.name) { name ->
                    folder.name = name; saveFolders(); bindHome()
                }
            }
            .setPositiveButton("Delete folder") { _, _ -> deleteFolder(folder) }
            .show()
    }

    private fun promptFolderName(title: String, initial: String, onName: (String) -> Unit) {
        val input = EditText(this).apply {
            setText(initial)
            setSelection(initial.length)
            hint = "Folder name"
        }
        AlertDialog.Builder(this)
            .setTitle(title)
            .setView(input)
            .setPositiveButton("Save") { _, _ ->
                val name = input.text.toString().trim()
                if (name.isNotEmpty()) onName(name)
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    // ---------- menus ----------

    enum class Place { HOME, DOCK, DRAWER }

    private fun showHomeMenu() {
        val options = mutableListOf("Add widget")
        if (savedWidgetIds().isNotEmpty()) {
            options.add("Resize a widget")
            options.add("Remove a widget")
        }
        options.add("Add a screen")
        if (pages.size > 1) options.add("Remove this screen")
        options.add("Wallpaper")
        options.add("Launcher settings")
        AlertDialog.Builder(this)
            .setTitle("Jarvis Launcher")
            .setItems(options.toTypedArray()) { _, which ->
                when (options[which]) {
                    "Add widget" -> showWidgetPicker()
                    "Resize a widget" -> resizeWidgetFlow()
                    "Remove a widget" -> removeWidgetFlow()
                    "Add a screen" -> {
                        pages.add(mutableListOf())
                        savePages()
                        switchPage(pages.size - 1)
                        Toast.makeText(
                            this,
                            "Screen ${pages.size} added — drag apps onto it, or use Select more to move several at once.",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                    "Remove this screen" -> {
                        val items = curSlots().filterNotNull()
                        pages.removeAt(currentPage)
                        var leftBehind = 0
                        for (item in items) {
                            if (!pageAdd(0, item)) leftBehind++
                        }
                        savePages()
                        if (currentPage >= pages.size) currentPage = pages.size - 1
                        bindHome()
                        if (leftBehind > 0) {
                            Toast.makeText(
                                this,
                                "$leftBehind app(s) didn't fit on screen 1 — they're still in the drawer",
                                Toast.LENGTH_LONG
                            ).show()
                        }
                    }
                    "Wallpaper" -> try {
                        startActivity(Intent(Intent.ACTION_SET_WALLPAPER))
                    } catch (e: Exception) {
                        Toast.makeText(this, "Open Gallery to change the wallpaper", Toast.LENGTH_SHORT).show()
                    }
                    "Launcher settings" -> startActivity(Intent(this, SettingsActivity::class.java))
                }
            }
            .show()
    }

    // ---------- drag & drop ----------

    private fun startCellDrag(view: View, token: String, source: Place) {
        if (selectMode) return
        if (token.startsWith("slot:")) return
        dragToken = token
        dragSource = source
        dragSourcePage = currentPage
        dragHoverToken = null
        val clip = ClipData.newPlainText("token", token)
        val shadow = View.DragShadowBuilder(view)
        view.alpha = 0.35f
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            view.startDragAndDrop(clip, shadow, token, 0)
        } else {
            @Suppress("DEPRECATION")
            view.startDrag(clip, shadow, token, 0)
        }
        if (source == Place.DRAWER) {
            // Slide the drawer away (INVISIBLE keeps its views attached, so the
            // drag survives) and reveal the home screens to receive the drop.
            drawerLayout.visibility = View.INVISIBLE
            homeLayout.visibility = View.VISIBLE
        }
    }

    private val rootDragListener = View.OnDragListener { _, event ->
        when (event.action) {
            DragEvent.ACTION_DRAG_STARTED -> {
                if (dragToken != null) dragBar.visibility = View.VISIBLE
                true
            }
            DragEvent.ACTION_DRAG_ENDED -> {
                dragBar.visibility = View.GONE
                cancelFlip()
                val wasDrawer = dragSource == Place.DRAWER
                dragToken = null
                dragHoverToken = null
                if (selectMode) {
                    hideDrawer()
                } else if (wasDrawer) {
                    if (event.result) {
                        hideDrawer()
                    } else {
                        drawerLayout.visibility = View.VISIBLE
                        homeLayout.visibility = View.GONE
                    }
                }
                bindHome()
                bindDock()
                true
            }
            else -> true
        }
    }

    private fun cellDragListener(targetToken: String, place: Place): View.OnDragListener {
        return View.OnDragListener { v, event ->
            when (event.action) {
                DragEvent.ACTION_DRAG_STARTED -> dragToken != null
                DragEvent.ACTION_DRAG_ENTERED -> {
                    dragHoverToken = targetToken
                    dragHoverSince = System.currentTimeMillis()
                    v.alpha = 0.55f
                    true
                }
                DragEvent.ACTION_DRAG_EXITED -> {
                    if (dragHoverToken == targetToken) dragHoverToken = null
                    v.alpha = 1f
                    true
                }
                DragEvent.ACTION_DROP -> {
                    v.alpha = 1f
                    val hoverMs = if (dragHoverToken == targetToken)
                        System.currentTimeMillis() - dragHoverSince else 0L
                    val token = event.localState as? String
                    if (token != null) {
                        dropHandledAt = System.currentTimeMillis()
                        handleDrop(token, targetToken, place, hoverMs)
                    }
                    true
                }
                DragEvent.ACTION_DRAG_ENDED -> {
                    v.alpha = 1f
                    true
                }
                else -> true
            }
        }
    }

    private val gridDragListener = View.OnDragListener { v, event ->
        when (event.action) {
            DragEvent.ACTION_DRAG_STARTED -> dragToken != null
            DragEvent.ACTION_DRAG_LOCATION -> {
                val edge = 52 * resources.displayMetrics.density
                when {
                    event.x < edge -> scheduleFlip(-1)
                    event.x > v.width - edge -> scheduleFlip(1)
                    else -> cancelFlip()
                }
                true
            }
            DragEvent.ACTION_DRAG_EXITED -> {
                cancelFlip()
                true
            }
            DragEvent.ACTION_DROP -> {
                cancelFlip()
                if (System.currentTimeMillis() - dropHandledAt > 60) {
                    val token = event.localState as? String
                    val child = homeGrid.findChildViewUnder(event.x, event.y)
                    if (token != null && child == null) {
                        detachDragged(token)
                        if (!pageAdd(currentPage, token)) {
                            Toast.makeText(
                                this@MainActivity, "That screen is full", Toast.LENGTH_SHORT
                            ).show()
                        }
                        bindHome()
                        bindDock()
                    }
                }
                true
            }
            DragEvent.ACTION_DRAG_ENDED -> {
                cancelFlip()
                true
            }
            else -> true
        }
    }

    private val dockDragListener = View.OnDragListener { _, event ->
        when (event.action) {
            DragEvent.ACTION_DRAG_STARTED -> dragToken != null
            DragEvent.ACTION_DROP -> {
                val token = event.localState as? String
                if (token != null && System.currentTimeMillis() - dropHandledAt > 60) {
                    dropHandledAt = System.currentTimeMillis()
                    handleDrop(token, "", Place.DOCK, 0)
                }
                true
            }
            else -> true
        }
    }

    private fun scheduleFlip(dir: Int) {
        if (flipRunnable != null) return
        val target = currentPage + dir
        if (target !in pages.indices) return
        val r = Runnable {
            flipRunnable = null
            switchPage(target)
        }
        flipRunnable = r
        homeGrid.postDelayed(r, 650)
    }

    private fun cancelFlip() {
        flipRunnable?.let { homeGrid.removeCallbacks(it) }
        flipRunnable = null
    }

    /** Remove the dragged token from wherever it was picked up. */
    private fun detachDragged(token: String) {
        when (dragSource) {
            Place.HOME -> pageClearToken(dragSourcePage, token)
            Place.DOCK -> {
                val dock = savedList(KEY_DOCK)
                if (dock.remove(token)) saveList(KEY_DOCK, dock)
            }
            Place.DRAWER -> {
                // Drawer entries aren't stored anywhere; nothing to detach.
            }
        }
    }

    private fun handleDrop(token: String, targetToken: String, place: Place, hoverMs: Long) {
        if (place == Place.DOCK) {
            if (token.startsWith("folder:")) {
                Toast.makeText(this, "Folders can't go in the dock", Toast.LENGTH_SHORT).show()
                return
            }
            detachDragged(token)
            val dock = savedList(KEY_DOCK)
            val idx = dock.indexOf(targetToken)
            if (idx >= 0) dock.add(idx, token) else if (!dock.contains(token)) dock.add(token)
            saveList(KEY_DOCK, dock)
            bindDock()
            bindHome()
            return
        }
        // Home target: resolve the slot and whatever sits in it.
        val slots = curSlots()
        var targetIdx = -1
        var occupant: String? = null
        if (targetToken.startsWith("slot:")) {
            targetIdx = targetToken.removePrefix("slot:").toIntOrNull() ?: -1
            if (targetIdx in slots.indices) occupant = slots[targetIdx]
        } else {
            targetIdx = slots.indexOf(targetToken)
            occupant = targetToken
        }
        if (targetIdx < 0) {
            detachDragged(token)
            if (!pageAdd(currentPage, token)) {
                Toast.makeText(this, "That screen is full", Toast.LENGTH_SHORT).show()
            }
            bindHome()
            bindDock()
            return
        }
        val occ = occupant
        if (occ != null && occ == token) {
            bindHome()
            return
        }
        // Drop into a folder.
        if (occ != null && occ.startsWith("folder:") && !token.startsWith("folder:")) {
            val folder = folders.firstOrNull { it.id == occ.removePrefix("folder:") }
            detachDragged(token)
            if (folder != null && !folder.keys.contains(token)) {
                folder.keys.add(token)
                saveFolders()
                Toast.makeText(this, "Added to ${folder.name}", Toast.LENGTH_SHORT).show()
            }
            bindHome()
            bindDock()
            return
        }
        // One app held over another app for a beat becomes a folder of the two.
        if (occ != null && !occ.startsWith("folder:") && !token.startsWith("folder:") &&
            hoverMs >= 650
        ) {
            detachDragged(token)
            val folder = Folder(
                "f${System.currentTimeMillis()}", "Folder",
                mutableListOf(occ, token)
            )
            folders.add(folder)
            slots[targetIdx] = "folder:${folder.id}"
            savePages()
            saveFolders()
            bindHome()
            bindDock()
            homeGrid.post { openFolder(folder) }
            return
        }
        // Place / swap. Slot positions never shift.
        if (occ == null) {
            detachDragged(token)
            slots[targetIdx] = token
            savePages()
        } else {
            val srcIdx = if (dragSource == Place.HOME && dragSourcePage == currentPage) {
                slots.indexOf(token)
            } else -1
            if (srcIdx >= 0) {
                slots[srcIdx] = occ
                slots[targetIdx] = token
                savePages()
            } else {
                val emptyIdx = slots.indexOf(null)
                if (emptyIdx < 0) {
                    Toast.makeText(
                        this, "That spot is taken and this screen is full", Toast.LENGTH_SHORT
                    ).show()
                    return
                }
                detachDragged(token)
                slots[emptyIdx] = occ
                slots[targetIdx] = token
                savePages()
            }
        }
        bindHome()
        bindDock()
    }

    private fun setupDragBar() {
        fun zone(id: Int, action: (String) -> Unit) {
            findViewById<View>(id).setOnDragListener { v, event ->
                when (event.action) {
                    DragEvent.ACTION_DRAG_STARTED -> dragToken != null
                    DragEvent.ACTION_DRAG_ENTERED -> {
                        v.alpha = 0.55f
                        true
                    }
                    DragEvent.ACTION_DRAG_EXITED -> {
                        v.alpha = 1f
                        true
                    }
                    DragEvent.ACTION_DROP -> {
                        v.alpha = 1f
                        val token = event.localState as? String
                        if (token != null) {
                            dropHandledAt = System.currentTimeMillis()
                            action(token)
                        }
                        true
                    }
                    DragEvent.ACTION_DRAG_ENDED -> {
                        v.alpha = 1f
                        true
                    }
                    else -> true
                }
            }
        }
        zone(R.id.dragRemove) { token -> dragRemove(token) }
        zone(R.id.dragSelect) { token -> enterSelectMode(listOf(token)) }
        zone(R.id.dragInfo) { token -> dragAppInfo(token) }
    }

    private fun dragRemove(token: String) {
        when (dragSource) {
            Place.DRAWER -> Toast.makeText(
                this, "That app lives in the drawer — nothing to remove", Toast.LENGTH_SHORT
            ).show()
            Place.DOCK -> {
                val dock = savedList(KEY_DOCK)
                if (dock.remove(token)) saveList(KEY_DOCK, dock)
                bindDock()
            }
            Place.HOME -> {
                if (token.startsWith("folder:")) {
                    folders.firstOrNull { it.id == token.removePrefix("folder:") }
                        ?.let { deleteFolder(it) }
                } else {
                    pageClearToken(dragSourcePage, token)
                    bindHome()
                }
            }
        }
    }

    private fun dragAppInfo(token: String) {
        val entry = entryByKey[token]
        if (entry == null || entry.isWeb || token.startsWith("folder:")) {
            Toast.makeText(this, "No app info for that one", Toast.LENGTH_SHORT).show()
            return
        }
        startActivity(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                .setData(Uri.parse("package:${entry.packageName}"))
        )
    }

    // ---------- multi-select ----------

    private fun enterSelectMode(initial: List<String>) {
        selectMode = true
        selected.addAll(initial)
        selectBar.visibility = View.VISIBLE
        updateSelectCount()
        bindHome()
        bindDock()
        drawerAdapter.replace(drawerCells())
    }

    private fun exitSelectMode() {
        selectMode = false
        selected.clear()
        badgedCache.clear()
        selectBar.visibility = View.GONE
        bindHome()
        bindDock()
        drawerAdapter.replace(drawerCells())
    }

    private fun toggleSelect(token: String) {
        if (selected.contains(token)) selected.remove(token) else selected.add(token)
        badgedCache.remove(token)
        updateSelectCount()
        bindHome()
        bindDock()
        drawerAdapter.replace(drawerCells())
    }

    private fun updateSelectCount() {
        selectCount.text = "${selected.size} selected"
    }

    private fun selectedAppKeys(): List<String> =
        selected.filter { !it.startsWith("folder:") && entryByKey.containsKey(it) }

    private fun selectMakeFolder() {
        val keys = selectedAppKeys()
        if (keys.isEmpty()) {
            Toast.makeText(this, "Pick at least one app first", Toast.LENGTH_SHORT).show()
            return
        }
        promptFolderName("New folder", "Folder") { name ->
            val folder = Folder(
                "f${System.currentTimeMillis()}", name, keys.toMutableList()
            )
            if (curSlots().indexOf(null) < 0) {
                Toast.makeText(
                    this@MainActivity, "This screen is full — free a spot first",
                    Toast.LENGTH_SHORT
                ).show()
                return@promptFolderName
            }
            folders.add(folder)
            for (p in pages.indices) {
                for (k in keys) pageClearToken(p, k)
            }
            pageAdd(currentPage, "folder:${folder.id}")
            saveFolders()
            exitSelectMode()
            bindHome()
            Toast.makeText(this, "Folder \"$name\" created", Toast.LENGTH_SHORT).show()
        }
    }

    private fun selectToDock() {
        val keys = selectedAppKeys()
        if (keys.isEmpty()) {
            Toast.makeText(this, "Pick at least one app first", Toast.LENGTH_SHORT).show()
            return
        }
        val dock = savedList(KEY_DOCK)
        for (k in keys) if (!dock.contains(k)) dock.add(k)
        saveList(KEY_DOCK, dock)
        exitSelectMode()
        bindDock()
    }

    private fun selectMoveToScreen() {
        if (selected.isEmpty()) {
            Toast.makeText(this, "Pick something first", Toast.LENGTH_SHORT).show()
            return
        }
        if (pages.size <= 1) {
            Toast.makeText(
                this, "Only one screen — add one from the home menu first", Toast.LENGTH_LONG
            ).show()
            return
        }
        val labels = pages.indices.map { "Screen ${it + 1}" }
        AlertDialog.Builder(this)
            .setTitle("Move ${selected.size} item(s) to…")
            .setItems(labels.toTypedArray()) { _, which ->
                val moving = selected.toList()
                for (p in pages.indices) {
                    for (t in moving) pageClearToken(p, t)
                }
                var leftBehind = 0
                for (t in moving) {
                    if (!pageAdd(which, t)) leftBehind++
                }
                savePages()
                exitSelectMode()
                if (which != currentPage) switchPage(which) else bindHome()
                if (leftBehind > 0) {
                    Toast.makeText(
                        this@MainActivity,
                        "$leftBehind item(s) didn't fit on that screen",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
            .show()
    }

    // ---------- drawer ----------

    private fun showDrawer() {
        drawerLayout.visibility = View.VISIBLE
        homeLayout.visibility = View.GONE
    }

    private fun hideDrawer() {
        drawerLayout.visibility = View.GONE
        homeLayout.visibility = View.VISIBLE
        searchInput.text.clear()
    }

    // ---------- widgets ----------

    private fun migrateOldWidgetPref() {
        val old = prefs.getInt(KEY_OLD_WIDGET, AppWidgetManager.INVALID_APPWIDGET_ID)
        if (old != AppWidgetManager.INVALID_APPWIDGET_ID && prefs.getString(KEY_WIDGETS, "").isNullOrEmpty()) {
            prefs.edit()
                .putString(KEY_WIDGETS, old.toString())
                .remove(KEY_OLD_WIDGET)
                .apply()
        }
    }

    private fun savedWidgetIds(): MutableList<Int> {
        val raw = prefs.getString(KEY_WIDGETS, "") ?: ""
        if (raw.isEmpty()) return mutableListOf()
        return raw.split(",").mapNotNull { it.trim().toIntOrNull() }.toMutableList()
    }

    private fun saveWidgetIds(ids: List<Int>) {
        prefs.edit().putString(KEY_WIDGETS, ids.joinToString(",")).apply()
    }

    private fun widgetSpans(): MutableMap<Int, Pair<Int, Int>> {
        widgetSpansCache?.let { return it }
        val map = mutableMapOf<Int, Pair<Int, Int>>()
        val raw = prefs.getString(KEY_WIDGET_SPANS, "") ?: ""
        if (raw.isNotEmpty()) {
            for (part in raw.split(",")) {
                val kv = part.split("=")
                val wh = kv.getOrNull(1)?.split("x")
                val id = kv.getOrNull(0)?.toIntOrNull()
                val w = wh?.getOrNull(0)?.toIntOrNull()
                val h = wh?.getOrNull(1)?.toIntOrNull()
                if (id != null && w != null && h != null) map[id] = Pair(w, h)
            }
        }
        widgetSpansCache = map
        return map
    }

    private fun saveWidgetSpans() {
        val raw = widgetSpans().entries.joinToString(",") {
            "${it.key}=${it.value.first}x${it.value.second}"
        }
        prefs.edit().putString(KEY_WIDGET_SPANS, raw).apply()
    }

    private fun columnsNow(): Int = prefs.getInt(KEY_COLUMNS, 4)

    private fun cellDp(): Int {
        val widthDp = resources.displayMetrics.widthPixels / resources.displayMetrics.density
        return (widthDp / columnsNow()).toInt().coerceAtLeast(40)
    }

    private fun cellPx(): Int = (cellDp() * resources.displayMetrics.density).toInt()

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun defaultSpan(info: AppWidgetProviderInfo): Pair<Int, Int> {
        val cell = cellDp()
        val w = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && info.targetCellWidth > 0) {
            info.targetCellWidth
        } else {
            ((info.minWidth + cell - 1) / cell).coerceAtLeast(1)
        }
        val h = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && info.targetCellHeight > 0) {
            info.targetCellHeight
        } else {
            ((info.minHeight + cell - 1) / cell).coerceAtLeast(1)
        }
        return Pair(w.coerceIn(1, columnsNow()), h.coerceIn(1, 4))
    }

    /** One UI-style picker: every installed widget with a preview and its size. */
    private fun showWidgetPicker() {
        if (savedWidgetIds().size >= MAX_WIDGETS) {
            Toast.makeText(this, "Widget area is full ($MAX_WIDGETS max)", Toast.LENGTH_SHORT).show()
            return
        }
        val providers = widgetManager.installedProviders
            .sortedWith(compareBy { it.loadLabel(packageManager).lowercase() })
        if (providers.isEmpty()) {
            Toast.makeText(this, "No widgets installed", Toast.LENGTH_SHORT).show()
            return
        }
        val dialogRef = arrayOfNulls<AlertDialog>(1)
        val list = RecyclerView(this).apply {
            layoutManager = LinearLayoutManager(this@MainActivity)
            setPadding(dp(8), dp(8), dp(8), dp(8))
        }
        list.adapter = WidgetPickAdapter(providers) { info ->
            dialogRef[0]?.dismiss()
            beginWidgetBind(info)
        }
        dialogRef[0] = AlertDialog.Builder(this)
            .setTitle("Add a widget")
            .setView(list)
            .setNegativeButton("Cancel", null)
            .show()
    }

    inner class WidgetPickAdapter(
        private val items: List<AppWidgetProviderInfo>,
        private val onPick: (AppWidgetProviderInfo) -> Unit
    ) : RecyclerView.Adapter<WidgetPickAdapter.Row>() {

        inner class Row(view: View) : RecyclerView.ViewHolder(view) {
            val icon: ImageView = view.findViewById(R.id.widgetPickIcon)
            val label: TextView = view.findViewById(R.id.widgetPickLabel)
            val sub: TextView = view.findViewById(R.id.widgetPickSub)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Row {
            val view = LayoutInflater.from(parent.context)
                .inflate(R.layout.item_widget_pick, parent, false)
            return Row(view)
        }

        override fun getItemCount(): Int = items.size

        override fun onBindViewHolder(holder: Row, position: Int) {
            val info = items[position]
            val pm = packageManager
            holder.label.text = info.loadLabel(pm)
            val appName = try {
                pm.getApplicationLabel(pm.getApplicationInfo(info.provider.packageName, 0)).toString()
            } catch (e: Exception) {
                info.provider.packageName
            }
            val (w, h) = defaultSpan(info)
            holder.sub.text = "$appName  •  $w × $h"
            val preview = try {
                info.loadPreviewImage(this@MainActivity, resources.displayMetrics.densityDpi)
                    ?: info.loadIcon(this@MainActivity, resources.displayMetrics.densityDpi)
            } catch (e: Exception) {
                null
            }
            if (preview != null) {
                holder.icon.setImageBitmap(Apps.drawableBitmap(preview, 160, 160))
            }
            holder.itemView.setOnClickListener { onPick(info) }
        }
    }

    private fun beginWidgetBind(info: AppWidgetProviderInfo) {
        val id = widgetHost.allocateAppWidgetId()
        val bound = try {
            widgetManager.bindAppWidgetIdIfAllowed(id, info.provider)
        } catch (e: Exception) {
            false
        }
        if (bound) {
            afterWidgetBound(id, info)
        } else {
            pendingBindId = id
            pendingBindInfo = info
            val intent = Intent(AppWidgetManager.ACTION_APPWIDGET_BIND)
                .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
                .putExtra(AppWidgetManager.EXTRA_APPWIDGET_PROVIDER, info.provider)
            try {
                startActivityForResult(intent, REQ_BIND_WIDGET)
            } catch (e: Exception) {
                widgetHost.deleteAppWidgetId(id)
                pendingBindId = AppWidgetManager.INVALID_APPWIDGET_ID
                pendingBindInfo = null
                Toast.makeText(this, "Couldn't add that widget", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun afterWidgetBound(id: Int, info: AppWidgetProviderInfo) {
        if (info.configure != null) {
            pendingWidgetId = id
            val config = Intent(AppWidgetManager.ACTION_APPWIDGET_CONFIGURE)
                .setComponent(info.configure)
                .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
            try {
                startActivityForResult(config, REQ_CONFIG_WIDGET)
                return
            } catch (e: Exception) {
                // attach without configuring
            }
        }
        attachNewWidget(id, info)
    }

    private fun attachNewWidget(id: Int, info: AppWidgetProviderInfo) {
        if (!widgetSpans().containsKey(id)) {
            widgetSpans()[id] = defaultSpan(info)
            saveWidgetSpans()
        }
        val ids = savedWidgetIds()
        if (!ids.contains(id)) {
            ids.add(id)
            saveWidgetIds(ids)
        }
        attachWidget(id, info)
    }

    private fun removeWidgetFlow() {
        val ids = savedWidgetIds()
        if (ids.isEmpty()) {
            Toast.makeText(this, "No widgets to remove", Toast.LENGTH_SHORT).show()
            return
        }
        val labels = ids.map { id ->
            widgetManager.getAppWidgetInfo(id)?.loadLabel(packageManager) ?: "Widget"
        }
        AlertDialog.Builder(this)
            .setTitle("Remove which widget?")
            .setItems(labels.toTypedArray()) { _, which ->
                removeWidgetById(ids[which])
            }
            .show()
    }

    private fun removeWidgetById(id: Int) {
        exitResize()
        widgetHost.deleteAppWidgetId(id)
        val ids = savedWidgetIds()
        ids.remove(id)
        saveWidgetIds(ids)
        widgetSpans().remove(id)
        saveWidgetSpans()
        restoreWidgets()
    }

    private fun restoreWidgets() {
        exitResize()
        widgetStack.removeAllViews()
        val kept = mutableListOf<Int>()
        for (id in savedWidgetIds()) {
            val info = widgetManager.getAppWidgetInfo(id)
            if (info != null) {
                attachWidget(id, info)
                kept.add(id)
            }
        }
        if (kept.size != savedWidgetIds().size) saveWidgetIds(kept)
        widgetStack.visibility = if (kept.isEmpty()) View.GONE else View.VISIBLE
    }

    private fun attachWidget(id: Int, info: AppWidgetProviderInfo) {
        val span = widgetSpans()[id] ?: defaultSpan(info).also { widgetSpans()[id] = it }
        val frame = FrameLayout(this)
        frame.background = GradientDrawable().apply {
            setColor(0xCC0D2138.toInt())
            cornerRadius = dp(16).toFloat()
            setStroke(dp(2), 0x885ED6FF.toInt())
        }
        // Size first: providers that are told their real size up front render
        // correctly; ones told afterwards can sit on a loading screen.
        applyWidgetOptions(id, span.first, span.second)
        val hostView = widgetHost.createView(this, id, info)
        hostView.layoutParams = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ).apply { setMargins(dp(6), dp(6), dp(6), dp(6)) }
        frame.addView(hostView)
        val lp = LinearLayout.LayoutParams(span.first * cellPx(), span.second * cellPx())
        lp.gravity = Gravity.CENTER_HORIZONTAL
        lp.topMargin = dp(6)
        frame.layoutParams = lp
        frame.tag = id
        val gd = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onLongPress(e: MotionEvent) {
                enterResize(frame, id)
            }
        })
        frame.setOnTouchListener { _, e -> gd.onTouchEvent(e); false }
        widgetStack.addView(frame)
        widgetStack.visibility = View.VISIBLE
    }

    private fun applyWidgetOptions(id: Int, spanW: Int, spanH: Int) {
        val cell = cellDp()
        val opts = Bundle()
        opts.putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, (spanW * cell - 12).coerceAtLeast(40))
        opts.putInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH, (spanW * cell - 12).coerceAtLeast(40))
        opts.putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, (spanH * cell - 12).coerceAtLeast(40))
        opts.putInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, (spanH * cell - 12).coerceAtLeast(40))
        try {
            widgetManager.updateAppWidgetOptions(id, opts)
        } catch (e: Exception) {
            // provider gone or not bound yet; size applies on next restore
        }
    }

    private fun resizeWidgetFlow() {
        val ids = savedWidgetIds()
        if (ids.isEmpty()) return
        val labels = ids.map { id ->
            widgetManager.getAppWidgetInfo(id)?.loadLabel(packageManager) ?: "Widget"
        }
        AlertDialog.Builder(this)
            .setTitle("Resize which widget?")
            .setItems(labels.toTypedArray()) { _, which ->
                val id = ids[which]
                for (i in 0 until widgetStack.childCount) {
                    val child = widgetStack.getChildAt(i)
                    if (child.tag == id && child is FrameLayout) {
                        enterResize(child, id)
                        break
                    }
                }
            }
            .show()
    }

    private fun enterResize(frame: FrameLayout, id: Int) {
        exitResize()
        resizeFrame = frame
        resizeId = id
        val span = widgetSpans()[id] ?: Pair(2, 1)
        resizeW = span.first
        resizeH = span.second
        val right = View(this).apply {
            setBackgroundColor(0x665ED6FF.toInt())
            layoutParams = FrameLayout.LayoutParams(dp(26), ViewGroup.LayoutParams.MATCH_PARENT, Gravity.END)
            tag = "resize-handle"
        }
        val bottom = View(this).apply {
            setBackgroundColor(0x665ED6FF.toInt())
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(26), Gravity.BOTTOM)
            tag = "resize-handle"
        }
        val chips = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            setBackgroundColor(0xCC06121F.toInt())
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP
            )
            tag = "resize-handle"
        }
        val removeChip = TextView(this).apply {
            text = "Remove"
            setTextColor(0xFFFF9A9A.toInt())
            textSize = 14f
            setPadding(dp(12), dp(8), dp(12), dp(8))
            setOnClickListener { removeWidgetById(id) }
        }
        val doneChip = TextView(this).apply {
            text = "Done"
            setTextColor(0xFF5ED6FF.toInt())
            textSize = 14f
            setPadding(dp(12), dp(8), dp(16), dp(8))
            setOnClickListener { exitResize() }
        }
        chips.addView(removeChip)
        chips.addView(doneChip)
        frame.addView(right)
        frame.addView(bottom)
        frame.addView(chips)
        var startX = 0f
        var startW = resizeW
        right.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startX = e.rawX; startW = resizeW; true
                }
                MotionEvent.ACTION_MOVE -> {
                    val ns = (startW + ((e.rawX - startX) / cellPx()).roundToInt())
                        .coerceIn(1, columnsNow())
                    if (ns != resizeW) {
                        resizeW = ns; resizeLive()
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    saveResizeSpan(); true
                }
                else -> true
            }
        }
        var startY = 0f
        var startH = resizeH
        bottom.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startY = e.rawY; startH = resizeH; true
                }
                MotionEvent.ACTION_MOVE -> {
                    val ns = (startH + ((e.rawY - startY) / cellPx()).roundToInt())
                        .coerceIn(1, 4)
                    if (ns != resizeH) {
                        resizeH = ns; resizeLive()
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    saveResizeSpan(); true
                }
                else -> true
            }
        }
        Toast.makeText(
            this, "Drag the right or bottom edge to resize", Toast.LENGTH_SHORT
        ).show()
    }

    private fun resizeLive() {
        val frame = resizeFrame ?: return
        val lp = frame.layoutParams as LinearLayout.LayoutParams
        lp.width = resizeW * cellPx()
        lp.height = resizeH * cellPx()
        frame.layoutParams = lp
        applyWidgetOptions(resizeId, resizeW, resizeH)
    }

    private fun saveResizeSpan() {
        if (resizeId != AppWidgetManager.INVALID_APPWIDGET_ID) {
            widgetSpans()[resizeId] = Pair(resizeW, resizeH)
            saveWidgetSpans()
        }
    }

    private fun exitResize() {
        val frame = resizeFrame ?: return
        saveResizeSpan()
        val toRemove = mutableListOf<View>()
        for (i in 0 until frame.childCount) {
            val c = frame.getChildAt(i)
            if (c.tag == "resize-handle") toRemove.add(c)
        }
        toRemove.forEach { frame.removeView(it) }
        resizeFrame = null
        resizeId = AppWidgetManager.INVALID_APPWIDGET_ID
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_BIND_WIDGET) {
            val id = pendingBindId
            val info = pendingBindInfo
            pendingBindId = AppWidgetManager.INVALID_APPWIDGET_ID
            pendingBindInfo = null
            if (id != AppWidgetManager.INVALID_APPWIDGET_ID && info != null) {
                if (resultCode == RESULT_OK) {
                    afterWidgetBound(id, info)
                } else {
                    widgetHost.deleteAppWidgetId(id)
                    Toast.makeText(this, "Widget not added", Toast.LENGTH_SHORT).show()
                }
            }
            return
        }
        if (requestCode == REQ_CONFIG_WIDGET) {
            val id = data?.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, pendingWidgetId)
                ?: pendingWidgetId
            pendingWidgetId = AppWidgetManager.INVALID_APPWIDGET_ID
            if (id == AppWidgetManager.INVALID_APPWIDGET_ID) return
            val info = widgetManager.getAppWidgetInfo(id)
            if (resultCode == RESULT_OK && info != null) {
                attachNewWidget(id, info)
            } else {
                widgetHost.deleteAppWidgetId(id)
                Toast.makeText(this, "Widget not added", Toast.LENGTH_SHORT).show()
            }
        }
    }

    // ---------- adapter ----------

    inner class CellAdapter(
        private var items: MutableList<Cell>,
        private val onCell: (Cell, View, Boolean) -> Unit
    ) : RecyclerView.Adapter<CellAdapter.Holder>() {

        var labelsOn: Boolean = prefs.getBoolean(KEY_LABELS, true)
        var place: Place = Place.HOME
        var dragEnabled: Boolean = true

        fun replace(newItems: List<Cell>) {
            items = newItems.toMutableList()
            notifyDataSetChanged()
        }

        inner class Holder(view: View) : RecyclerView.ViewHolder(view) {
            val icon: ImageView = view.findViewById(R.id.appIcon)
            val label: TextView = view.findViewById(R.id.appLabel)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val view = LayoutInflater.from(parent.context)
                .inflate(R.layout.item_app, parent, false)
            return Holder(view)
        }

        override fun getItemCount(): Int = items.size

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val cell = items[position]
            holder.icon.setImageBitmap(cell.icon)
            holder.label.text = cell.label
            holder.label.visibility = if (labelsOn) View.VISIBLE else View.GONE
            holder.itemView.setOnDragListener(
                if (dragEnabled) cellDragListener(cell.token, place) else null
            )
            holder.itemView.setOnClickListener { onCell(cell, holder.itemView, false) }
            holder.itemView.setOnLongClickListener { onCell(cell, holder.itemView, true); true }
        }
    }
}
