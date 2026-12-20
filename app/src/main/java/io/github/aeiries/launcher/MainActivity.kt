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
    private lateinit var homePager: FrameLayout
    private var pageView: FrameLayout? = null
    private var cellWPx: Int = 0
    private var cellHPx: Int = 0
    private lateinit var drawerGrid: RecyclerView
    private lateinit var drawerLayout: View
    private lateinit var homeLayout: View
    private lateinit var dockRow: LinearLayout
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
        homePager = findViewById(R.id.homePager)
        drawerGrid = findViewById(R.id.drawerGrid)
        drawerLayout = findViewById(R.id.drawerLayout)
        homeLayout = findViewById(R.id.homeLayout)
        dockRow = findViewById(R.id.dockRow)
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
        drawerGrid.layoutManager = GridLayoutManager(this, columns)
        drawerGrid.adapter = drawerAdapter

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
        migrateWidgetsToPages()
        loadApps()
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
        (drawerGrid.layoutManager as? GridLayoutManager)?.spanCount = columns
        drawerAdapter.labelsOn = prefs.getBoolean(KEY_LABELS, true)
        clockLayout.visibility =
            if (prefs.getBoolean(KEY_CLOCK, true)) View.VISIBLE else View.GONE
        updateClock()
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

    /**
     * One UI model: the current page is an absolutely-positioned cell layout.
     * Apps, folders and widgets all live in the same slot grid; a widget's
     * anchor slot holds "widget:<id>" and its other slots hold "span:<anchor>".
     */
    private fun bindHome() {
        exitResize()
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
        val pagerW = if (homePager.width > 0) homePager.width
            else resources.displayMetrics.widthPixels
        val pagerH = if (homePager.height > 0) homePager.height
            else pagerW / columnsNow() * ROWS
        cellWPx = pagerW / columnsNow()
        cellHPx = pagerH / ROWS
        val page = FrameLayout(this)
        page.layoutParams = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        )
        page.setOnDragListener(pageDragListener)
        attachPageGestures(page)
        var clearedStale = false
        for ((idx, token) in slots.withIndex()) {
            if (token == null || token.startsWith("span:")) continue
            when {
                token.startsWith("widget:") -> {
                    val id = token.removePrefix("widget:").toIntOrNull()
                    val info = id?.let { widgetManager.getAppWidgetInfo(it) }
                    if (id == null || info == null) {
                        clearWidgetSlots(currentPage, idx)
                        clearedStale = true
                    } else {
                        page.addView(buildWidgetCell(id, info, idx))
                    }
                }
                token.startsWith("folder:") -> {
                    val folder = folders.firstOrNull { it.id == token.removePrefix("folder:") }
                    val face = if (folder != null && folder.keys.isNotEmpty()) {
                        Apps.folderIcon(this, folder.keys.mapNotNull { entryByKey[it]?.icon })
                    } else null
                    if (folder != null && face != null) {
                        page.addView(buildAppCell(token, folder.name, maybeBadged(token, face), idx))
                    } else if (entryByKey.isNotEmpty()) {
                        slots[idx] = null
                        clearedStale = true
                    }
                }
                else -> {
                    val entry = entryByKey[token]
                    if (entry != null) {
                        page.addView(buildAppCell(token, entry.label, maybeBadged(token, entry.icon), idx))
                    } else if (entryByKey.isNotEmpty()) {
                        slots[idx] = null
                        clearedStale = true
                    }
                }
            }
        }
        if (clearedStale) savePages()
        homePager.removeAllViews()
        homePager.addView(page)
        pageView = page
        updatePageDots()
    }

    private fun buildAppCell(token: String, label: String, icon: Bitmap, idx: Int): View {
        val cols = columnsNow()
        val cell = LayoutInflater.from(this).inflate(R.layout.item_app, null)
        val lp = FrameLayout.LayoutParams(cellWPx, cellHPx)
        lp.leftMargin = (idx % cols) * cellWPx
        lp.topMargin = (idx / cols) * cellHPx
        cell.layoutParams = lp
        cell.tag = token
        cell.findViewById<ImageView>(R.id.appIcon).setImageBitmap(icon)
        cell.findViewById<TextView>(R.id.appLabel).text =
            if (prefs.getBoolean(KEY_LABELS, true)) label else ""
        cell.setOnTouchListener { _, e -> pageGesture.onTouchEvent(e); false }
        cell.setOnClickListener {
            if (selectMode) toggleSelect(token)
            else onHomeCellClick(Cell(label, icon, token))
        }
        cell.setOnLongClickListener {
            if (!selectMode) startCellDrag(cell, token, Place.HOME)
            true
        }
        return cell
    }

    private fun buildWidgetCell(id: Int, info: AppWidgetProviderInfo, anchorIdx: Int): View {
        val span = widgetSpans()[id] ?: defaultSpan(info).also { widgetSpans()[id] = it }
        val cols = columnsNow()
        val frame = FrameLayout(this)
        val lp = FrameLayout.LayoutParams(span.first * cellWPx, span.second * cellHPx)
        lp.leftMargin = (anchorIdx % cols) * cellWPx
        lp.topMargin = (anchorIdx / cols) * cellHPx
        frame.layoutParams = lp
        frame.tag = "widget:$id"
        // Size first, then create the view (late sizing leaves widgets stuck loading).
        applyWidgetOptions(id, span.first * cellWPx, span.second * cellHPx)
        val hostView = widgetHost.createView(this, id, info)
        hostView.layoutParams = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ).apply { setMargins(dp(4), dp(4), dp(4), dp(4)) }
        frame.addView(hostView)
        val gd = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onLongPress(e: MotionEvent) {
                enterResize(frame, id)
            }
        })
        frame.setOnTouchListener { _, e -> gd.onTouchEvent(e); false }
        return frame
    }

    /** Page-level gestures: long-press on EMPTY space opens the menu; flings switch pages / open the drawer. */
    private val pageGesture = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
        override fun onLongPress(e: MotionEvent) {
            val page = pageView ?: return
            for (i in 0 until page.childCount) {
                val child = page.getChildAt(i)
                if (e.x >= child.left && e.x < child.right &&
                    e.y >= child.top && e.y < child.bottom
                ) return // landed on an app or widget; its own long-press wins
            }
            showHomeMenu()
        }

        override fun onFling(e1: MotionEvent?, e2: MotionEvent, vx: Float, vy: Float): Boolean {
            if (dragToken != null) return false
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

    private fun attachPageGestures(page: FrameLayout) {
        page.setOnTouchListener { _, e -> pageGesture.onTouchEvent(e); false }
    }

    private fun slotAt(x: Float, y: Float): Int {
        if (cellWPx <= 0 || cellHPx <= 0) return -1
        val col = (x / cellWPx).toInt()
        val row = (y / cellHPx).toInt()
        if (col !in 0 until columnsNow() || row !in 0 until ROWS) return -1
        return row * columnsNow() + col
    }

    private fun rectFree(pageIdx: Int, anchor: Int, w: Int, h: Int, selfAnchor: Int): Boolean {
        val cols = columnsNow()
        val col = anchor % cols
        val row = anchor / cols
        if (col + w > cols || row + h > ROWS) return false
        val slots = pages[pageIdx]
        for (r in row until row + h) {
            for (c in col until col + w) {
                val i = r * cols + c
                if (i == selfAnchor) continue
                val t = slots[i] ?: continue
                if (t == "span:$selfAnchor") continue
                return false
            }
        }
        return true
    }

    private fun placeWidgetSlots(pageIdx: Int, anchor: Int, token: String, w: Int, h: Int) {
        val cols = columnsNow()
        val slots = pages[pageIdx]
        val col = anchor % cols
        val row = anchor / cols
        for (r in row until row + h) {
            for (c in col until col + w) {
                val i = r * cols + c
                slots[i] = if (i == anchor) token else "span:$anchor"
            }
        }
    }

    private fun clearWidgetSlots(pageIdx: Int, anchor: Int) {
        val slots = pages[pageIdx]
        for (i in slots.indices) {
            if (i == anchor && slots[i]?.startsWith("widget:") == true) slots[i] = null
            else if (slots[i] == "span:$anchor") slots[i] = null
        }
    }

    private fun findWidgetFit(pageIdx: Int, w: Int, h: Int): Int {
        for (anchor in pages[pageIdx].indices) {
            if (rectFree(pageIdx, anchor, w, h, -1)) return anchor
        }
        return -1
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
        homePager.animate()
            .translationX(dir * homePager.width * 0.25f)
            .alpha(0f)
            .setDuration(110)
            .withEndAction {
                currentPage = target
                bindHome()
                homePager.translationX = -dir * homePager.width * 0.25f
                homePager.animate().translationX(0f).alpha(1f).setDuration(140).start()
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

    private val pageDragListener = View.OnDragListener { v, event ->
        when (event.action) {
            DragEvent.ACTION_DRAG_STARTED -> dragToken != null
            DragEvent.ACTION_DRAG_LOCATION -> {
                val edge = 52 * resources.displayMetrics.density
                when {
                    event.x < edge -> scheduleFlip(-1)
                    event.x > v.width - edge -> scheduleFlip(1)
                    else -> cancelFlip()
                }
                val idx = slotAt(event.x, event.y)
                val occ = if (idx >= 0) curSlots().getOrNull(idx) else null
                val hoverKey = if (occ != null && !occ.startsWith("folder:") &&
                    !occ.startsWith("widget:") && !occ.startsWith("span:")
                ) occ else null
                if (hoverKey != dragHoverToken) {
                    dragHoverToken = hoverKey
                    dragHoverSince = if (hoverKey != null) System.currentTimeMillis() else 0L
                }
                true
            }
            DragEvent.ACTION_DRAG_EXITED -> {
                cancelFlip()
                true
            }
            DragEvent.ACTION_DROP -> {
                cancelFlip()
                val token = dragToken
                if (token != null) {
                    val idx = slotAt(event.x, event.y)
                    val occ = if (idx >= 0) curSlots().getOrNull(idx) else null
                    val hoverMs = if (dragHoverToken != null && dragHoverToken == occ) {
                        System.currentTimeMillis() - dragHoverSince
                    } else 0L
                    when {
                        token.startsWith("widget:") -> widgetDrop(token, idx)
                        idx < 0 -> {
                            detachDragged(token)
                            if (!pageAdd(currentPage, token)) {
                                Toast.makeText(
                                    this@MainActivity, "That screen is full",
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                            bindHome()
                            bindDock()
                        }
                        occ == null -> {
                            detachDragged(token)
                            curSlots()[idx] = token
                            savePages()
                            bindHome()
                            bindDock()
                        }
                        else -> handleDrop(token, occ, Place.HOME, hoverMs)
                    }
                    dropHandledAt = System.currentTimeMillis()
                }
                dragHoverToken = null
                true
            }
            DragEvent.ACTION_DRAG_ENDED -> {
                cancelFlip()
                dragBar.visibility = View.GONE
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
        homePager.postDelayed(r, 650)
    }

    private fun cancelFlip() {
        flipRunnable?.let { homePager.removeCallbacks(it) }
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
        if (occ != null && (occ.startsWith("span:") || occ.startsWith("widget:"))) {
            Toast.makeText(
                this, "That spot is a widget — drop on an empty spot", Toast.LENGTH_SHORT
            ).show()
            return
        }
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
            homePager.post { openFolder(folder) }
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

    private fun providerAppName(info: AppWidgetProviderInfo): String {
        return try {
            packageManager.getApplicationLabel(
                packageManager.getApplicationInfo(info.provider.packageName, 0)
            ).toString()
        } catch (e: Exception) {
            info.provider.packageName
        }
    }

    /** Widgets added before v2.0.0 lived in a stack above the grid; place them into page slots. */
    private fun migrateWidgetsToPages() {
        val ids = savedWidgetIds()
        if (ids.isEmpty()) return
        val anyPlaced = pages.any { page -> page.any { it?.startsWith("widget:") == true } }
        if (anyPlaced) return
        for (id in ids) {
            val info = widgetManager.getAppWidgetInfo(id) ?: continue
            val span = widgetSpans()[id] ?: defaultSpan(info).also { widgetSpans()[id] = it }
            var placed = false
            for (p in pages.indices) {
                val a = findWidgetFit(p, span.first, span.second)
                if (a >= 0) {
                    placeWidgetSlots(p, a, "widget:$id", span.first, span.second)
                    placed = true
                    break
                }
            }
            if (!placed) {
                pages.add(MutableList(pageSize()) { null })
                val a = findWidgetFit(pages.size - 1, span.first, span.second)
                if (a >= 0) {
                    placeWidgetSlots(pages.size - 1, a, "widget:$id", span.first, span.second)
                }
            }
        }
        saveWidgetSpans()
        savePages()
    }

    private fun widgetDrop(token: String, targetIdx: Int) {
        val id = token.removePrefix("widget:").toIntOrNull() ?: return
        val info = widgetManager.getAppWidgetInfo(id) ?: return
        val span = widgetSpans()[id] ?: defaultSpan(info)
        var srcPage = -1
        var srcAnchor = -1
        for ((p, page) in pages.withIndex()) {
            val i = page.indexOf(token)
            if (i >= 0) {
                srcPage = p
                srcAnchor = i
                break
            }
        }
        if (targetIdx < 0 || srcPage != currentPage ||
            !rectFree(currentPage, targetIdx, span.first, span.second, srcAnchor)
        ) {
            Toast.makeText(this, "No room there for that widget", Toast.LENGTH_SHORT).show()
            bindHome()
            return
        }
        clearWidgetSlots(srcPage, srcAnchor)
        placeWidgetSlots(currentPage, targetIdx, token, span.first, span.second)
        savePages()
        bindHome()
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
        // Some apps (Samsung Weather is the worst) register the same widget
        // many times over. One UI groups them; so do we: one row per app+label.
        val providers = widgetManager.installedProviders
            .distinctBy { it.provider.packageName + "|" + it.loadLabel(packageManager) }
            .sortedWith(
                compareBy(
                    { providerAppName(it).lowercase() },
                    { it.loadLabel(packageManager).lowercase() }
                )
            )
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
            val appName = providerAppName(info)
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
        val span = defaultSpan(info)
        widgetSpans()[id] = span
        saveWidgetSpans()
        var targetPage = currentPage
        var anchor = findWidgetFit(targetPage, span.first, span.second)
        if (anchor < 0) {
            for (p in pages.indices) {
                val a = findWidgetFit(p, span.first, span.second)
                if (a >= 0) {
                    anchor = a
                    targetPage = p
                    break
                }
            }
        }
        if (anchor < 0) {
            pages.add(MutableList(pageSize()) { null })
            targetPage = pages.size - 1
            anchor = findWidgetFit(targetPage, span.first, span.second)
        }
        if (anchor < 0) {
            widgetHost.deleteAppWidgetId(id)
            Toast.makeText(this, "That widget is too big for the grid", Toast.LENGTH_SHORT).show()
            return
        }
        placeWidgetSlots(targetPage, anchor, "widget:$id", span.first, span.second)
        savePages()
        val ids = savedWidgetIds()
        if (!ids.contains(id)) {
            ids.add(id)
            saveWidgetIds(ids)
        }
        if (targetPage != currentPage) switchPage(targetPage) else bindHome()
        Toast.makeText(
            this, "Widget added — long-press it to move or resize it",
            Toast.LENGTH_LONG
        ).show()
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
        val token = "widget:$id"
        for (p in pages.indices) {
            val anchor = pages[p].indexOf(token)
            if (anchor >= 0) clearWidgetSlots(p, anchor)
        }
        savePages()
        val ids = savedWidgetIds()
        ids.remove(id)
        saveWidgetIds(ids)
        widgetSpans().remove(id)
        saveWidgetSpans()
        bindHome()
    }

    private fun applyWidgetOptions(id: Int, wPx: Int, hPx: Int) {
        val density = resources.displayMetrics.density
        val wDp = (wPx / density).toInt().coerceAtLeast(40)
        val hDp = (hPx / density).toInt().coerceAtLeast(40)
        val opts = Bundle()
        opts.putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, wDp)
        opts.putInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH, wDp)
        opts.putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, hDp)
        opts.putInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, hDp)
        try {
            widgetManager.updateAppWidgetOptions(id, opts)
        } catch (e: Exception) {
            // provider gone or not bound yet; size applies on next render
        }
    }

    private fun resizeWidgetFlow() {
        val here = curSlots().filterNotNull().filter { it.startsWith("widget:") }
        if (here.isEmpty()) {
            Toast.makeText(this, "No widgets on this screen", Toast.LENGTH_SHORT).show()
            return
        }
        val labels = here.map { t ->
            val wid = t.removePrefix("widget:").toIntOrNull() ?: -1
            widgetManager.getAppWidgetInfo(wid)?.loadLabel(packageManager) ?: "Widget"
        }
        AlertDialog.Builder(this)
            .setTitle("Resize which widget?")
            .setItems(labels.toTypedArray()) { _, which ->
                val token = here[which]
                val wid = token.removePrefix("widget:").toIntOrNull() ?: return@setItems
                val page = pageView ?: return@setItems
                for (i in 0 until page.childCount) {
                    val child = page.getChildAt(i)
                    if (child.tag == token && child is FrameLayout) {
                        enterResize(child, wid)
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
        val moveChip = TextView(this).apply {
            text = "Move"
            setTextColor(0xFFFFD97A.toInt())
            textSize = 14f
            setPadding(dp(12), dp(8), dp(12), dp(8))
            setOnClickListener {
                val f = resizeFrame
                exitResize()
                if (f != null) startCellDrag(f, "widget:$id", Place.HOME)
            }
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
            setOnClickListener { commitResize() }
        }
        chips.addView(moveChip)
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
                    val step = if (cellWPx > 0) cellWPx else 200
                    val ns = (startW + ((e.rawX - startX) / step).roundToInt())
                        .coerceIn(1, columnsNow())
                    if (ns != resizeW) {
                        resizeW = ns; resizeLive()
                    }
                    true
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
                    val step = if (cellHPx > 0) cellHPx else 200
                    val ns = (startH + ((e.rawY - startY) / step).roundToInt())
                        .coerceIn(1, ROWS)
                    if (ns != resizeH) {
                        resizeH = ns; resizeLive()
                    }
                    true
                }
                else -> true
            }
        }
        Toast.makeText(
            this, "Drag the right or bottom edge to resize", Toast.LENGTH_SHORT
        ).show()
    }

    private fun commitResize() {
        val id = resizeId
        if (id == AppWidgetManager.INVALID_APPWIDGET_ID) {
            exitResize()
            return
        }
        val token = "widget:$id"
        val anchor = curSlots().indexOf(token)
        if (anchor >= 0) {
            if (rectFree(currentPage, anchor, resizeW, resizeH, anchor)) {
                clearWidgetSlots(currentPage, anchor)
                placeWidgetSlots(currentPage, anchor, token, resizeW, resizeH)
                widgetSpans()[id] = Pair(resizeW, resizeH)
                saveWidgetSpans()
                savePages()
            } else {
                Toast.makeText(this, "No room to grow that way", Toast.LENGTH_SHORT).show()
            }
        }
        exitResize()
        bindHome()
    }

    private fun resizeLive() {
        val frame = resizeFrame ?: return
        val lp = frame.layoutParams as FrameLayout.LayoutParams
        lp.width = resizeW * cellWPx
        lp.height = resizeH * cellHPx
        frame.layoutParams = lp
        applyWidgetOptions(resizeId, lp.width, lp.height)
    }

    private fun exitResize() {
        val frame = resizeFrame ?: return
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
