package io.github.aeiries.launcher

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.widget.Button
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

/** One simple settings screen: columns, labels, wallpaper, default-home help. */
class SettingsActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val prefs = getSharedPreferences("jarvis-launcher", MODE_PRIVATE)

        val navy = Color.rgb(7, 44, 72)
        val gold = Color.rgb(255, 207, 77)
        val cyan = Color.rgb(94, 214, 255)
        val cream = Color.rgb(242, 249, 255)
        val muted = Color.rgb(168, 198, 222)
        val dp = resources.displayMetrics.density
        fun px(v: Int) = (v * dp).toInt()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(navy)
            setPadding(px(24), px(40), px(24), px(24))
        }

        root.addView(TextView(this).apply {
            text = "JARVIS LAUNCHER"
            textSize = 24f
            setTextColor(gold)
            gravity = Gravity.CENTER
        })
        root.addView(TextView(this).apply {
            text = "Settings"
            textSize = 15f
            setTextColor(muted)
            gravity = Gravity.CENTER
            setPadding(0, px(4), 0, px(20))
        })

        val columnsNow = prefs.getInt("columns", 4)
        root.addView(Button(this).apply {
            text = "Grid columns: $columnsNow (tap to switch)"
            setTextColor(navy)
            setBackgroundColor(cyan)
            setOnClickListener {
                val next = if (prefs.getInt("columns", 4) == 4) 5 else 4
                prefs.edit().putInt("columns", next).apply()
                text = "Grid columns: $next (tap to switch)"
                Toast.makeText(this@SettingsActivity, "Columns set to $next", Toast.LENGTH_SHORT).show()
            }
        })

        root.addView(CheckBox(this).apply {
            text = "Show app labels"
            textSize = 16f
            setTextColor(cream)
            isChecked = prefs.getBoolean("labels_on", true)
            setPadding(0, px(16), 0, px(8))
            setOnCheckedChangeListener { _, checked ->
                prefs.edit().putBoolean("labels_on", checked).apply()
            }
        })

        root.addView(CheckBox(this).apply {
            text = "Show clock on home screen"
            textSize = 16f
            setTextColor(cream)
            isChecked = prefs.getBoolean("clock_on", true)
            setPadding(0, px(4), 0, px(8))
            setOnCheckedChangeListener { _, checked ->
                prefs.edit().putBoolean("clock_on", checked).apply()
            }
        })

        fun actionButton(label: String, action: () -> Unit) {
            root.addView(Button(this).apply {
                text = label
                setTextColor(navy)
                setBackgroundColor(gold)
                setOnClickListener { action() }
            }, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = px(12) })
        }

        actionButton("Change wallpaper") {
            try {
                startActivity(Intent(Intent.ACTION_SET_WALLPAPER))
            } catch (e: Exception) {
                Toast.makeText(this, "Open Gallery to change the wallpaper", Toast.LENGTH_SHORT).show()
            }
        }
        actionButton("Make Jarvis my home app") {
            try {
                startActivity(Intent(Settings.ACTION_HOME_SETTINGS))
            } catch (e: Exception) {
                try {
                    startActivity(Intent(Settings.ACTION_SETTINGS))
                } catch (e2: Exception) {
                    Toast.makeText(this, "Settings > Apps > Default apps > Home app", Toast.LENGTH_LONG).show()
                }
            }
        }
        actionButton("Back to home screen") { finish() }

        root.addView(TextView(this).apply {
            text = "Long-press the home screen to add a widget or open these settings.\nLong-press any app for options.\n\n© 2026 @Aeiries — All rights reserved."
            textSize = 13f
            setTextColor(muted)
            gravity = Gravity.CENTER
            setPadding(0, px(26), 0, 0)
        })

        setContentView(root)
    }
}
