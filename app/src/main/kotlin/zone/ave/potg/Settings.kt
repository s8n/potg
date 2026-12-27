// SPDX-License-Identifier: GPL-3.0-or-later
package zone.ave.potg

import android.content.Context
import androidx.core.content.edit
import java.util.Locale
import zone.ave.potg.core.Duplex
import zone.ave.potg.core.Halftone
import zone.ave.potg.core.Paper
import zone.ave.potg.core.PrintOptions

/** The options last used, which are the defaults for the next job. */
object Settings {
    private fun prefs(context: Context) = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    fun defaultPaper() = if (Locale.getDefault().country in setOf("US", "CA", "MX", "PH")) Paper.LETTER else Paper.A4

    fun paper(context: Context): Paper =
        prefs(context).getString("paper", null).let { name -> Paper.entries.firstOrNull { it.name == name } } ?: defaultPaper()

    fun tonerSave(context: Context) = prefs(context).getBoolean("tonerSave", false)
    fun halftone(context: Context) = if (prefs(context).getBoolean("dots", false)) Halftone.DOTS else Halftone.DIFFUSION

    /** Whether to take the app's colours from the wallpaper, on Android 12 and later. */
    fun wallpaperColors(context: Context) = prefs(context).getBoolean("wallpaperColors", false)
    fun setWallpaperColors(context: Context, on: Boolean) = prefs(context).edit { putBoolean("wallpaperColors", on) }

    fun load(context: Context) = prefs(context).run {
        PrintOptions(
            paper = paper(context),
            dpi = getInt("dpi", 600),
            duplex = getString("duplex", null).let { name -> Duplex.entries.firstOrNull { it.name == name } } ?: Duplex.NONE,
            color = getBoolean("color", true),
            tonerSave = tonerSave(context),
            halftone = halftone(context),
        )
    }

    fun save(context: Context, options: PrintOptions) = prefs(context).edit {
        putString("paper", options.paper.name)
        putInt("dpi", options.dpi)
        putString("duplex", options.duplex.name)
        putBoolean("color", options.color)
        putBoolean("tonerSave", options.tonerSave)
        putBoolean("dots", options.halftone == Halftone.DOTS)
    }
}
