package io.github.aeiries.launcher

import android.app.Activity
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
import androidx.recyclerview.widget.RecyclerView
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : Activity() {

    companion object {
        private const val HOST_ID = 4211
        private const val REQ_PICK_WIDGET = 1001
        private const val REQ_CONFIG_WIDGET = 1002
        private const val MAX_WIDGETS = 3
        private const val PREFS = "jarvis-launcher"
        private const val KEY_HOME = "home_pkgs"
        private const val KEY_DOCK = "dock_pkgs"
        private const val KEY_WIDGETS = "widget_ids"
        private const val KEY_OLD_WIDGET = "widget_id"
        private const val KEY_FOLDERS = "folders_json"
        private const val KEY_PAGES = "home_pages_json"
        private const val KEY_COLUMNS = "columns"
        private const val KEY_LABELS = "labels_on"
        private const val KEY_CLOCK = "clock_on"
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
    private lateinit var clockLayout: View
    private lateinit var clockTime: TextView
    private lateinit var clockDate: TextView

    private lateinit var widgetManager: AppWidgetManager
    private lateinit var widgetHost: AppWidgetHost
    private var pendingWidgetId: Int = AppWidgetManager.INVALID_APPWIDGET_ID

    private var allApps: List<AppEntry> = emptyList()
    private val entryByKey = HashMap<String, AppEntry>()
    private var folders: MutableList<Folder> = mutableListOf()
    private var pages: MutableList<MutableList<String>> = mutableListOf()
    private var currentPage: Int = 0
    private lateinit var pageDots: TextView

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
        homeAdapter = CellAdapter(mutableListOf()) { cell, longPress ->
            if (longPress) onHomeCellLongPress(cell) else onHomeCellClick(cell)
        }
        drawerAdapter = CellAdapter(mutableListOf()) { cell, longPress ->
            val entry = entryByKey[cell.token]
            if (entry != null) {
                if (longPress) showEntryMenu(entry, Place.DRAWER) else launch(entry)
            }
        }
        homeGrid.layoutManager = GridLayoutManager(this, columns)
        homeGrid.adapter = homeAdapter
        drawerGrid.layoutManager = GridLayoutManager(this, columns)
        drawerGrid.adapter = drawerAdapter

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
            .map { Cell(it.label, it.icon, it.key) }
    }

    private fun savedList(key: String): MutableList<String> {
        val raw = prefs.getString(key, "") ?: ""
        return if (raw.isEmpty()) mutableListOf() else raw.split(",").toMutableList()
    }

    private fun saveList(key: String, list: List<String>) {
        prefs.edit().putString(key, list.joinToString(",")).apply()
    }

    private fun bindHome() {
        var tokens = homeTokens()
        if (tokens.isEmpty() && currentPage == 0) {
            val seed = listOf(
                "com.google.android.dialer", "com.google.android.apps.messaging",
                "com.android.chrome", "com.sec.android.app.camera",
                "io.github.aeiries.automations", "com.nvsgames.snap",
                "com.scopely.monopolygo", "com.discord",
                "com.sec.android.gallery3d", "com.android.settings"
            )
            tokens = seed.filter { entryByKey.containsKey(it) }.toMutableList()
            setHomeTokens(tokens)
        }
        val cells = ArrayList<Cell>()
        for (token in tokens) {
            if (token.startsWith("folder:")) {
                val folder = folders.firstOrNull { it.id == token.removePrefix("folder:") }
                if (folder != null && folder.keys.isNotEmpty()) {
                    val icons = folder.keys.mapNotNull { entryByKey[it]?.icon }
                    val face = Apps.folderIcon(this, icons)
                    if (face != null) cells.add(Cell(folder.name, face, token))
                }
            } else {
                val entry = entryByKey[token]
                if (entry != null) cells.add(Cell(entry.label, entry.icon, token))
            }
        }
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
                setImageBitmap(entry.icon)
                val size = (54 * resources.displayMetrics.density).toInt()
                layoutParams = LinearLayout.LayoutParams(size, size).apply {
                    setMargins(10, 2, 10, 2)
                }
                contentDescription = entry.label
                setOnClickListener { launch(entry) }
                setOnLongClickListener { showEntryMenu(entry, Place.DOCK); true }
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

    private fun onHomeCellLongPress(cell: Cell) {
        if (cell.token.startsWith("folder:")) {
            val folder = folders.firstOrNull { it.id == cell.token.removePrefix("folder:") }
            if (folder != null) showFolderMenu(folder)
        } else {
            entryByKey[cell.token]?.let { showEntryMenu(it, Place.HOME) }
        }
    }

    // ---------- home screens (pages) ----------

    private fun loadPages(): MutableList<MutableList<String>> {
        val raw = prefs.getString(KEY_PAGES, "") ?: ""
        if (raw.isNotEmpty()) {
            try {
                val arr = JSONArray(raw)
                val out = mutableListOf<MutableList<String>>()
                for (i in 0 until arr.length()) {
                    val page = arr.getJSONArray(i)
                    val tokens = mutableListOf<String>()
                    for (j in 0 until page.length()) tokens.add(page.getString(j))
                    out.add(tokens)
                }
                if (out.isNotEmpty()) return out
            } catch (e: Exception) {
                // fall through to migration
            }
        }
        // First v1.2 run: whatever the single home screen held becomes screen 1.
        val legacy = savedList(KEY_HOME)
        return mutableListOf(legacy)
    }

    private fun savePages() {
        val arr = JSONArray()
        for (page in pages) arr.put(JSONArray(page))
        prefs.edit().putString(KEY_PAGES, arr.toString()).apply()
    }

    private fun homeTokens(): MutableList<String> {
        if (pages.isEmpty()) pages.add(mutableListOf())
        if (currentPage !in pages.indices) currentPage = 0
        return pages[currentPage]
    }

    private fun setHomeTokens(tokens: List<String>) {
        if (pages.isEmpty()) pages.add(mutableListOf())
        if (currentPage !in pages.indices) currentPage = 0
        pages[currentPage] = tokens.toMutableList()
        savePages()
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
        val adapter = CellAdapter(members.map { Cell(it.label, it.icon, it.key) }.toMutableList()) { cell, longPress ->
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
        grid.adapter = adapter
        dialogRef[0] = AlertDialog.Builder(this)
            .setTitle(folder.name)
            .setView(grid)
            .setNegativeButton("Close", null)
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

    private fun addToFolderFlow(entry: AppEntry) {
        val options = folders.map { it.name }.toMutableList()
        options.add("＋ New folder")
        AlertDialog.Builder(this)
            .setTitle("Add ${entry.label} to…")
            .setItems(options.toTypedArray()) { _, which ->
                if (which == folders.size) {
                    promptFolderName("New folder", "") { name ->
                        val folder = Folder("f${System.currentTimeMillis()}", name, mutableListOf(entry.key))
                        folders.add(folder)
                        saveFolders()
                        val home = homeTokens()
                        val token = "folder:${folder.id}"
                        if (!home.contains(token)) {
                            home.add(token); setHomeTokens(home)
                        }
                        bindHome()
                        hideDrawer()
                    }
                } else {
                    val folder = folders[which]
                    if (!folder.keys.contains(entry.key)) {
                        folder.keys.add(entry.key)
                        saveFolders()
                    }
                    val home = homeTokens()
                    val token = "folder:${folder.id}"
                    if (!home.contains(token)) {
                        home.add(token); setHomeTokens(home)
                    }
                    bindHome()
                    hideDrawer()
                }
            }
            .show()
    }

    private fun showFolderMenu(folder: Folder) {
        AlertDialog.Builder(this)
            .setTitle(folder.name)
            .setItems(arrayOf("Open", "Rename", "Delete folder")) { _, which ->
                when (which) {
                    0 -> openFolder(folder)
                    1 -> promptFolderName("Rename folder", folder.name) { name ->
                        folder.name = name; saveFolders(); bindHome()
                    }
                    2 -> {
                        folders.remove(folder)
                        saveFolders()
                        for (page in pages) page.remove("folder:${folder.id}")
                        savePages()
                        bindHome()
                    }
                }
            }
            .show()
    }

    // ---------- menus ----------

    enum class Place { HOME, DOCK, DRAWER }

    private fun showEntryMenu(entry: AppEntry, place: Place) {
        val options = mutableListOf<String>()
        when (place) {
            Place.HOME -> {
                options.add("Remove from home")
                if (pages.size > 1) options.add("Move to screen…")
                options.add("Add to folder…")
            }
            Place.DOCK -> options.add("Remove from dock")
            Place.DRAWER -> {
                options.add("Add to home")
                options.add("Add to dock")
                options.add("Add to folder…")
            }
        }
        if (!entry.isWeb) {
            options.add("App info")
            options.add("Uninstall")
        }
        AlertDialog.Builder(this)
            .setTitle(entry.label)
            .setItems(options.toTypedArray()) { _, which ->
                when (options[which]) {
                    "Remove from home" -> {
                        val list = homeTokens(); list.remove(entry.key)
                        setHomeTokens(list); bindHome()
                    }
                    "Move to screen…" -> {
                        val targets = pages.indices.filter { it != currentPage }
                        val labels = targets.map { "Screen ${it + 1}" }
                        AlertDialog.Builder(this@MainActivity)
                            .setTitle("Move ${entry.label} to…")
                            .setItems(labels.toTypedArray()) { _, which ->
                                val from = homeTokens(); from.remove(entry.key)
                                setHomeTokens(from)
                                pages[targets[which]].add(entry.key)
                                savePages(); bindHome()
                            }
                            .show()
                    }
                    "Remove from dock" -> {
                        val list = savedList(KEY_DOCK); list.remove(entry.key)
                        saveList(KEY_DOCK, list); bindDock()
                    }
                    "Add to home" -> {
                        val list = homeTokens()
                        if (!list.contains(entry.key)) {
                            list.add(entry.key); setHomeTokens(list); bindHome()
                        }
                        hideDrawer()
                    }
                    "Add to dock" -> {
                        val list = savedList(KEY_DOCK)
                        if (!list.contains(entry.key)) {
                            list.add(entry.key); saveList(KEY_DOCK, list); bindDock()
                        }
                        hideDrawer()
                    }
                    "Add to folder…" -> addToFolderFlow(entry)
                    "App info" -> startActivity(
                        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                            .setData(Uri.parse("package:${entry.packageName}"))
                    )
                    "Uninstall" -> startActivity(
                        Intent(Intent.ACTION_DELETE)
                            .setData(Uri.parse("package:${entry.packageName}"))
                    )
                }
            }
            .show()
    }

    private fun showHomeMenu() {
        val options = mutableListOf("Add widget", "Remove a widget", "Add a screen")
        if (pages.size > 1) options.add("Remove this screen")
        options.add("Wallpaper")
        options.add("Launcher settings")
        AlertDialog.Builder(this)
            .setTitle("Jarvis Launcher")
            .setItems(options.toTypedArray()) { _, which ->
                when (options[which]) {
                    "Add widget" -> pickWidget()
                    "Remove a widget" -> removeWidgetFlow()
                    "Add a screen" -> {
                        pages.add(mutableListOf())
                        savePages()
                        switchPage(pages.size - 1)
                        Toast.makeText(
                            this,
                            "Screen ${pages.size} added — long-press apps in the drawer and choose \"Add to home\" to fill it, or move apps from another screen.",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                    "Remove this screen" -> {
                        val items = homeTokens().toList()
                        pages.removeAt(currentPage)
                        if (items.isNotEmpty()) {
                            // Nothing gets lost: its apps move to the first screen.
                            pages[0].addAll(items.filter { !pages[0].contains(it) })
                        }
                        savePages()
                        if (currentPage >= pages.size) currentPage = pages.size - 1
                        bindHome()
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

    private fun pickWidget() {
        if (widgetStack.childCount >= MAX_WIDGETS) {
            Toast.makeText(this, "Three widgets max for now", Toast.LENGTH_SHORT).show()
            return
        }
        val id = widgetHost.allocateAppWidgetId()
        val pick = Intent(AppWidgetManager.ACTION_APPWIDGET_PICK)
            .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
        try {
            startActivityForResult(pick, REQ_PICK_WIDGET)
        } catch (e: Exception) {
            widgetHost.deleteAppWidgetId(id)
            Toast.makeText(this, "Widget picker isn't available", Toast.LENGTH_SHORT).show()
        }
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
                val id = ids[which]
                widgetHost.deleteAppWidgetId(id)
                ids.remove(id)
                saveWidgetIds(ids)
                restoreWidgets()
            }
            .show()
    }

    private fun restoreWidgets() {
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
        val view = widgetHost.createView(this, id, info)
        val heightDp = info.minHeight.coerceIn(90, 260)
        view.layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            (heightDp * resources.displayMetrics.density).toInt()
        ).apply { topMargin = (4 * resources.displayMetrics.density).toInt() }
        view.tag = id
        widgetStack.addView(view)
        widgetStack.visibility = View.VISIBLE
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_PICK_WIDGET || requestCode == REQ_CONFIG_WIDGET) {
            val id = data?.getIntExtra(
                AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID
            ) ?: pendingWidgetId.takeIf { it != AppWidgetManager.INVALID_APPWIDGET_ID }
            ?: AppWidgetManager.INVALID_APPWIDGET_ID
            if (resultCode == RESULT_OK && id != AppWidgetManager.INVALID_APPWIDGET_ID) {
                val info = widgetManager.getAppWidgetInfo(id)
                if (info == null) {
                    Toast.makeText(this, "That widget couldn't be added", Toast.LENGTH_SHORT).show()
                    return
                }
                if (requestCode == REQ_PICK_WIDGET && info.configure != null) {
                    pendingWidgetId = id
                    val config = Intent(AppWidgetManager.ACTION_APPWIDGET_CONFIGURE)
                        .setComponent(info.configure)
                        .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
                    try {
                        startActivityForResult(config, REQ_CONFIG_WIDGET)
                        return
                    } catch (e: Exception) {
                        // fall through and attach without configuring
                    }
                }
                pendingWidgetId = AppWidgetManager.INVALID_APPWIDGET_ID
                val ids = savedWidgetIds()
                if (!ids.contains(id)) {
                    ids.add(id); saveWidgetIds(ids)
                }
                attachWidget(id, info)
            } else if (id != AppWidgetManager.INVALID_APPWIDGET_ID) {
                widgetHost.deleteAppWidgetId(id)
                pendingWidgetId = AppWidgetManager.INVALID_APPWIDGET_ID
                if (requestCode == REQ_PICK_WIDGET) {
                    Toast.makeText(
                        this,
                        "Widget not added — if that keeps happening, make Jarvis your home app first (Settings > Apps > Default apps > Home app).",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }
    }

    // ---------- adapter ----------

    inner class CellAdapter(
        private var items: MutableList<Cell>,
        private val onCell: (Cell, Boolean) -> Unit
    ) : RecyclerView.Adapter<CellAdapter.Holder>() {

        var labelsOn: Boolean = prefs.getBoolean(KEY_LABELS, true)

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
            holder.itemView.setOnClickListener { onCell(cell, false) }
            holder.itemView.setOnLongClickListener { onCell(cell, true); true }
        }
    }
}
