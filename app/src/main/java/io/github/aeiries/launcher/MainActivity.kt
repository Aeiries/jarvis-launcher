package io.github.aeiries.launcher

import android.app.Activity
import android.app.AlertDialog
import android.appwidget.AppWidgetHost
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView

class MainActivity : Activity() {

    companion object {
        private const val HOST_ID = 4211
        private const val REQ_PICK_WIDGET = 1001
        private const val REQ_CONFIG_WIDGET = 1002
        private const val PREFS = "jarvis-launcher"
        private const val KEY_HOME = "home_pkgs"
        private const val KEY_DOCK = "dock_pkgs"
        private const val KEY_WIDGET = "widget_id"
        private const val KEY_COLUMNS = "columns"
        private const val KEY_LABELS = "labels_on"
    }

    private lateinit var homeGrid: RecyclerView
    private lateinit var drawerGrid: RecyclerView
    private lateinit var drawerLayout: View
    private lateinit var homeLayout: View
    private lateinit var dockRow: LinearLayout
    private lateinit var widgetContainer: FrameLayout
    private lateinit var searchInput: EditText

    private lateinit var widgetManager: AppWidgetManager
    private lateinit var widgetHost: AppWidgetHost
    private var widgetId: Int = AppWidgetManager.INVALID_APPWIDGET_ID

    private var allApps: List<AppEntry> = emptyList()
    private lateinit var homeAdapter: AppAdapter
    private lateinit var drawerAdapter: AppAdapter

    private val prefs by lazy { getSharedPreferences(PREFS, MODE_PRIVATE) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        homeGrid = findViewById(R.id.homeGrid)
        drawerGrid = findViewById(R.id.drawerGrid)
        drawerLayout = findViewById(R.id.drawerLayout)
        homeLayout = findViewById(R.id.homeLayout)
        dockRow = findViewById(R.id.dockRow)
        widgetContainer = findViewById(R.id.widgetContainer)
        searchInput = findViewById(R.id.searchInput)

        widgetManager = AppWidgetManager.getInstance(this)
        widgetHost = AppWidgetHost(this, HOST_ID)

        val columns = prefs.getInt(KEY_COLUMNS, 4)
        homeAdapter = AppAdapter(mutableListOf(), Mode.HOME)
        drawerAdapter = AppAdapter(mutableListOf(), Mode.DRAWER)
        homeGrid.layoutManager = GridLayoutManager(this, columns)
        homeGrid.adapter = homeAdapter
        drawerGrid.layoutManager = GridLayoutManager(this, columns)
        drawerGrid.adapter = drawerAdapter

        val drawerBtn = findViewById<ImageButton>(R.id.drawerButton)
        drawerBtn.setOnClickListener { showDrawer() }
        drawerBtn.setOnLongClickListener { showHomeMenu(); true }
        homeGrid.setOnLongClickListener { showHomeMenu(); true }
        findViewById<View>(R.id.homeLayout).setOnLongClickListener { showHomeMenu(); true }

        searchInput.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable?) {
                val q = s?.toString()?.trim()?.lowercase().orEmpty()
                drawerAdapter.replace(
                    if (q.isEmpty()) allApps
                    else allApps.filter { it.label.lowercase().contains(q) }
                )
            }
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        })

        loadApps()
        restoreWidget()
    }

    override fun onStart() {
        super.onStart()
        widgetHost.startListening()
    }

    override fun onStop() {
        super.onStop()
        widgetHost.stopListening()
    }

    override fun onResume() {
        super.onResume()
        // Settings may have changed columns/labels.
        val columns = prefs.getInt(KEY_COLUMNS, 4)
        (homeGrid.layoutManager as? GridLayoutManager)?.spanCount = columns
        (drawerGrid.layoutManager as? GridLayoutManager)?.spanCount = columns
        homeAdapter.labelsOn = prefs.getBoolean(KEY_LABELS, true)
        drawerAdapter.labelsOn = prefs.getBoolean(KEY_LABELS, true)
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

    // ---------- apps ----------

    private fun loadApps() {
        Thread {
            val apps = Apps.loadApps(this)
            runOnUiThread {
                allApps = apps
                drawerAdapter.replace(apps)
                bindHome()
                bindDock()
            }
        }.start()
    }

    private fun savedList(key: String): MutableList<String> {
        val raw = prefs.getString(key, "") ?: ""
        return if (raw.isEmpty()) mutableListOf() else raw.split(",").toMutableList()
    }

    private fun saveList(key: String, list: List<String>) {
        prefs.edit().putString(key, list.joinToString(",")).apply()
    }

    private fun bindHome() {
        var pkgs = savedList(KEY_HOME)
        if (pkgs.isEmpty()) {
            // First run: seed with the essentials + his apps, if installed.
            val seed = listOf(
                "com.google.android.dialer", "com.google.android.apps.messaging",
                "com.android.chrome", "com.sec.android.app.camera",
                "io.github.aeiries.automations", "com.nvsgames.snap",
                "com.scopely.monopolygo", "com.discord",
                "com.sec.android.gallery3d", "com.android.settings"
            )
            pkgs = seed.filter { Apps.findByPackage(allApps, it) != null }.toMutableList()
            saveList(KEY_HOME, pkgs)
        }
        homeAdapter.replace(pkgs.mapNotNull { Apps.findByPackage(allApps, it) })
    }

    private fun bindDock() {
        var pkgs = savedList(KEY_DOCK)
        if (pkgs.isEmpty()) {
            val seed = listOf(
                "com.google.android.dialer", "com.google.android.apps.messaging",
                "com.android.chrome", "com.sec.android.app.camera"
            )
            pkgs = seed.filter { Apps.findByPackage(allApps, it) != null }.toMutableList()
            saveList(KEY_DOCK, pkgs)
        }
        dockRow.removeAllViews()
        for (pkg in pkgs) {
            val entry = Apps.findByPackage(allApps, pkg) ?: continue
            val iv = ImageView(this).apply {
                setImageBitmap(entry.icon)
                val size = (54 * resources.displayMetrics.density).toInt()
                layoutParams = LinearLayout.LayoutParams(size, size).apply {
                    setMargins(10, 2, 10, 2)
                }
                contentDescription = entry.label
                setOnClickListener { launch(entry) }
                setOnLongClickListener { showEntryMenu(entry, Mode.DOCK); true }
            }
            dockRow.addView(iv)
        }
    }

    private fun launch(entry: AppEntry) {
        try {
            val intent = Intent(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_LAUNCHER)
                .setComponent(ComponentName(entry.packageName, entry.activityName))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
            startActivity(intent)
            hideDrawer()
        } catch (e: Exception) {
            Toast.makeText(this, "Couldn't open ${entry.label}", Toast.LENGTH_SHORT).show()
        }
    }

    // ---------- menus ----------

    enum class Mode { HOME, DOCK, DRAWER }

    private fun showEntryMenu(entry: AppEntry, mode: Mode) {
        val options = mutableListOf<String>()
        when (mode) {
            Mode.HOME -> options.add("Remove from home")
            Mode.DOCK -> options.add("Remove from dock")
            Mode.DRAWER -> {
                options.add("Add to home")
                options.add("Add to dock")
            }
        }
        options.add("App info")
        options.add("Uninstall")
        AlertDialog.Builder(this)
            .setTitle(entry.label)
            .setItems(options.toTypedArray()) { _, which ->
                when (options[which]) {
                    "Remove from home" -> {
                        val list = savedList(KEY_HOME); list.remove(entry.packageName)
                        saveList(KEY_HOME, list); bindHome()
                    }
                    "Remove from dock" -> {
                        val list = savedList(KEY_DOCK); list.remove(entry.packageName)
                        saveList(KEY_DOCK, list); bindDock()
                    }
                    "Add to home" -> {
                        val list = savedList(KEY_HOME)
                        if (!list.contains(entry.packageName)) {
                            list.add(entry.packageName); saveList(KEY_HOME, list); bindHome()
                        }
                        hideDrawer()
                    }
                    "Add to dock" -> {
                        val list = savedList(KEY_DOCK)
                        if (!list.contains(entry.packageName)) {
                            list.add(entry.packageName); saveList(KEY_DOCK, list); bindDock()
                        }
                        hideDrawer()
                    }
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
        val options = arrayOf("Add widget", "Remove widget", "Wallpaper", "Launcher settings")
        AlertDialog.Builder(this)
            .setTitle("Jarvis Launcher")
            .setItems(options) { _, which ->
                when (which) {
                    0 -> pickWidget()
                    1 -> removeWidget()
                    2 -> try {
                        startActivity(Intent(Intent.ACTION_SET_WALLPAPER))
                    } catch (e: Exception) {
                        Toast.makeText(this, "Open Gallery to change the wallpaper", Toast.LENGTH_SHORT).show()
                    }
                    3 -> startActivity(Intent(this, SettingsActivity::class.java))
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

    private fun pickWidget() {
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

    private fun removeWidget() {
        if (widgetId != AppWidgetManager.INVALID_APPWIDGET_ID) {
            widgetHost.deleteAppWidgetId(widgetId)
            widgetId = AppWidgetManager.INVALID_APPWIDGET_ID
            prefs.edit().remove(KEY_WIDGET).apply()
        }
        widgetContainer.removeAllViews()
        widgetContainer.visibility = View.GONE
    }

    private fun restoreWidget() {
        val saved = prefs.getInt(KEY_WIDGET, AppWidgetManager.INVALID_APPWIDGET_ID)
        if (saved != AppWidgetManager.INVALID_APPWIDGET_ID) {
            val info = widgetManager.getAppWidgetInfo(saved)
            if (info != null) {
                widgetId = saved
                attachWidget(info)
            } else {
                prefs.edit().remove(KEY_WIDGET).apply()
            }
        }
    }

    private fun attachWidget(info: AppWidgetProviderInfo) {
        val view = widgetHost.createView(this, widgetId, info)
        val heightDp = info.minHeight.coerceIn(90, 260)
        view.layoutParams = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            (heightDp * resources.displayMetrics.density).toInt()
        )
        widgetContainer.removeAllViews()
        widgetContainer.addView(view)
        widgetContainer.visibility = View.VISIBLE
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_PICK_WIDGET || requestCode == REQ_CONFIG_WIDGET) {
            val id = data?.getIntExtra(
                AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID
            ) ?: AppWidgetManager.INVALID_APPWIDGET_ID
            if (resultCode == RESULT_OK && id != AppWidgetManager.INVALID_APPWIDGET_ID) {
                val info = widgetManager.getAppWidgetInfo(id)
                if (info == null) {
                    Toast.makeText(this, "That widget couldn't be added", Toast.LENGTH_SHORT).show()
                    return
                }
                if (requestCode == REQ_PICK_WIDGET && info.configure != null) {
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
                removeWidgetSilently()
                widgetId = id
                prefs.edit().putInt(KEY_WIDGET, id).apply()
                attachWidget(info)
            } else if (id != AppWidgetManager.INVALID_APPWIDGET_ID) {
                widgetHost.deleteAppWidgetId(id)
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

    private fun removeWidgetSilently() {
        if (widgetId != AppWidgetManager.INVALID_APPWIDGET_ID) {
            widgetHost.deleteAppWidgetId(widgetId)
            widgetId = AppWidgetManager.INVALID_APPWIDGET_ID
        }
        widgetContainer.removeAllViews()
        widgetContainer.visibility = View.GONE
    }

    // ---------- adapter ----------

    inner class AppAdapter(
        private var items: MutableList<AppEntry>,
        private val mode: Mode
    ) : RecyclerView.Adapter<AppAdapter.Holder>() {

        var labelsOn: Boolean = prefs.getBoolean(KEY_LABELS, true)

        fun replace(newItems: List<AppEntry>) {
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
            val entry = items[position]
            holder.icon.setImageBitmap(entry.icon)
            holder.label.text = entry.label
            holder.label.visibility = if (labelsOn) View.VISIBLE else View.GONE
            holder.itemView.setOnClickListener { launch(entry) }
            holder.itemView.setOnLongClickListener { showEntryMenu(entry, mode); true }
        }
    }
}
