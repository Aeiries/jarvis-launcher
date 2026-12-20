package io.github.aeiries.launcher

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable

/**
 * One launchable entry. Real apps carry package/activity; web apps carry a URL
 * and a key like "web:vita". [key] is how home/dock/folder lists refer to it.
 */
data class AppEntry(
    val label: String,
    val packageName: String,
    val activityName: String,
    val icon: Bitmap,
    val url: String? = null
) {
    /** Web entries store their "web:..." key in packageName, so key is uniform. */
    val key: String get() = packageName
    val isWeb: Boolean get() = url != null
}

object Apps {

    /** Package name -> drawn glyph. Package-level matching: no activity guessing. */
    private val glyphByPackage: Map<String, Int> = mapOf(
        "com.google.android.dialer" to R.drawable.ic_phone,
        "com.samsung.android.dialer" to R.drawable.ic_phone,
        "com.google.android.apps.messaging" to R.drawable.ic_messages,
        "com.facebook.orca" to R.drawable.ic_messages,
        "com.google.android.gm" to R.drawable.ic_email,
        "com.android.chrome" to R.drawable.ic_browser,
        "com.sec.android.app.sbrowser" to R.drawable.ic_browser,
        "org.mozilla.firefox" to R.drawable.ic_browser,
        "com.sec.android.app.camera" to R.drawable.ic_camera,
        "com.google.android.GoogleCamera" to R.drawable.ic_camera,
        "com.sec.android.gallery3d" to R.drawable.ic_gallery,
        "com.google.android.apps.photos" to R.drawable.ic_gallery,
        "com.sec.android.app.clockpackage" to R.drawable.ic_clock,
        "com.google.android.deskclock" to R.drawable.ic_clock,
        "com.samsung.android.calendar" to R.drawable.ic_calendar,
        "com.google.android.calendar" to R.drawable.ic_calendar,
        "com.android.settings" to R.drawable.ic_settings,
        "com.android.vending" to R.drawable.ic_playstore,
        "com.google.android.youtube" to R.drawable.ic_video,
        "com.spotify.music" to R.drawable.ic_music,
        "com.google.android.apps.youtube.music" to R.drawable.ic_music,
        "com.facebook.katana" to R.drawable.ic_facebook,
        "com.google.android.apps.maps" to R.drawable.ic_maps,
        "com.sec.android.app.myfiles" to R.drawable.ic_files,
        "com.google.android.apps.nbu.files" to R.drawable.ic_files,
        "com.sec.android.app.popupcalculator" to R.drawable.ic_calculator,
        "com.google.android.calculator" to R.drawable.ic_calculator,
        "com.sec.android.daemonapp" to R.drawable.ic_weather,
        "com.samsung.android.app.notes" to R.drawable.ic_notes,
        "com.google.android.keep" to R.drawable.ic_notes,
        "com.samsung.android.contacts" to R.drawable.ic_contacts,
        "com.google.android.contacts" to R.drawable.ic_contacts,
        "com.sec.android.app.samsungapps" to R.drawable.ic_store,
        "com.amazon.mShop.android.shopping" to R.drawable.ic_amazon,
        "com.discord" to R.drawable.ic_discord,
        "com.scee.psxandroid" to R.drawable.ic_playstation,
        "com.google.android.apps.chromecast.app" to R.drawable.ic_googlehome,
        "com.sec.android.app.shealth" to R.drawable.ic_watch,
        "com.samsung.android.app.watchmanager" to R.drawable.ic_watch,
        "io.github.aeiries.automations" to R.drawable.ic_automate,
        "io.github.aeiries.iconpack" to R.drawable.ic_jarvis,
        "io.github.aeiries.twa" to R.drawable.ic_sensoryshift,
        "com.scopely.monopolygo" to R.drawable.ic_monopolygo,
        "com.nvsgames.snap" to R.drawable.ic_marvelsnap
    )

    private const val ICON_PX = 192

    fun loadApps(context: Context): List<AppEntry> {
        val pm = context.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val resolved = pm.queryIntentActivities(intent, 0)
        val plate = loadBitmap(context, R.drawable.iconback, ICON_PX)
        val result = ArrayList<AppEntry>()
        for (info in resolved) {
            val pkg = info.activityInfo.packageName
            if (pkg == context.packageName) continue // hide the launcher from itself
            val label = info.loadLabel(pm)?.toString() ?: pkg
            val glyph = glyphByPackage[pkg]
            val icon = if (glyph != null) {
                loadBitmap(context, glyph, ICON_PX)
            } else {
                val original = try {
                    info.loadIcon(pm)
                } catch (e: Exception) {
                    null
                }
                if (original != null && plate != null) composite(plate, original) else plate
            }
            if (icon != null) {
                result.add(AppEntry(label, pkg, info.activityInfo.name, icon))
            }
        }
        return result.sortedBy { it.label.lowercase() }
    }

    /** His own web apps, with their drawn glyphs, opening in the browser. */
    fun webApps(context: Context): List<AppEntry> {
        data class Web(val key: String, val label: String, val glyph: Int, val url: String)
        val defs = listOf(
            Web("web:vita", "Vita", R.drawable.ic_vita,
                "https://aeiries.github.io/shot-and-weight-tracker/"),
            Web("web:issuezero", "Issue Zero", R.drawable.ic_issuezero,
                "https://aeiries.github.io/issue-zero/"),
            Web("web:haven", "Haven", R.drawable.ic_haven,
                "https://aeiries.github.io/haven/"),
            Web("web:bills", "Bill Organizer", R.drawable.ic_billorganizer,
                "https://aeiries.github.io/bill-organizer/"),
            Web("web:passwords", "Password Manager", R.drawable.ic_passwordmanager,
                "https://aeiries.github.io/password-manager/"),
            Web("web:house", "House Details", R.drawable.ic_housedeetails,
                "https://aeiries.github.io/house-details/")
        )
        return defs.mapNotNull { w ->
            val icon = loadBitmap(context, w.glyph, ICON_PX) ?: return@mapNotNull null
            AppEntry(w.label, w.key, "", icon, w.url)
        }
    }

    fun plate(context: Context): Bitmap? = loadBitmap(context, R.drawable.iconback, ICON_PX)

    /** Folder face: the plate with up to 4 member icons in a 2x2 mini-grid. */
    fun folderIcon(context: Context, members: List<Bitmap>): Bitmap? {
        val plateBmp = plate(context) ?: return null
        if (members.isEmpty()) return plateBmp
        val out = plateBmp.copy(Bitmap.Config.ARGB_8888, true)
        val canvas = Canvas(out)
        val cell = (ICON_PX * 0.34f).toInt()
        val gap = (ICON_PX * 0.06f).toInt()
        val total = cell * 2 + gap
        val start = (ICON_PX - total) / 2f
        val shown = members.take(4)
        for ((i, bmp) in shown.withIndex()) {
            val x = start + (i % 2) * (cell + gap)
            val y = start + (i / 2) * (cell + gap)
            val scaled = Bitmap.createScaledBitmap(bmp, cell, cell, true)
            canvas.drawBitmap(scaled, x, y, null)
        }
        return out
    }


    /** Public wrapper so the widget picker can rasterize preview drawables. */
    fun drawableBitmap(d: Drawable, w: Int, h: Int): Bitmap = drawableToBitmap(d, w, h)

    /** The icon with a cyan check badge (multi-select mode). */
    fun badged(src: Bitmap): Bitmap {
        val out = src.copy(Bitmap.Config.ARGB_8888, true)
        val canvas = Canvas(out)
        val cx = ICON_PX - 38f
        val cy = 38f
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(46, 182, 240) }
        canvas.drawCircle(cx, cy, 34f, fill)
        val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE; style = Paint.Style.STROKE; strokeWidth = 5f
        }
        canvas.drawCircle(cx, cy, 34f, ring)
        val tick = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE; style = Paint.Style.STROKE; strokeWidth = 11f
            strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
        }
        canvas.drawLine(cx - 16f, cy + 1f, cx - 5f, cy + 12f, tick)
        canvas.drawLine(cx - 5f, cy + 12f, cx + 17f, cy - 13f, tick)
        return out
    }

    private fun loadBitmap(context: Context, resId: Int, size: Int): Bitmap? {
        val d = try {
            context.getDrawable(resId)
        } catch (e: Exception) {
            null
        } ?: return null
        return drawableToBitmap(d, size, size)
    }

    /** Stamp the app's real icon, shrunk, onto the navy-gold plate. */
    private fun composite(plate: Bitmap, icon: Drawable): Bitmap {
        val out = plate.copy(Bitmap.Config.ARGB_8888, true)
        val canvas = Canvas(out)
        val inner = (ICON_PX * 0.62f).toInt()
        val bmp = drawableToBitmap(icon, inner, inner)
        val off = (ICON_PX - inner) / 2f
        canvas.drawBitmap(bmp, off, off, null)
        return out
    }

    private fun drawableToBitmap(d: Drawable, w: Int, h: Int): Bitmap {
        if (d is BitmapDrawable && d.bitmap != null) {
            return Bitmap.createScaledBitmap(d.bitmap, w, h, true)
        }
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        d.setBounds(0, 0, w, h)
        d.draw(canvas)
        return bmp
    }
}
