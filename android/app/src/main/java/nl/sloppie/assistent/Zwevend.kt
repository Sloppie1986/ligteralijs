package nl.sloppie.assistent

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Zwevend kaartje onderin beeld, boven je dashboard: laat zien dat Sloppie luistert,
 * wat hij hoorde en wat hij antwoordt. Tik erop om hem stil te zetten.
 * Werkt alleen als "Weergeven vóór andere apps" is toegestaan.
 */
class Zwevend(private val context: Context, private val bijTik: () -> Unit) {

    private val wm = context.getSystemService(WindowManager::class.java)
    private var kaart: LinearLayout? = null
    private lateinit var kop: TextView
    private lateinit var tekst: TextView

    fun mag() = Settings.canDrawOverlays(context)

    fun toon(titel: String, inhoud: String = "") {
        if (!mag()) return
        val k = kaart ?: maak() ?: return
        kop.text = titel
        tekst.text = inhoud
        tekst.visibility = if (inhoud.isBlank()) View.GONE else View.VISIBLE
        k.visibility = View.VISIBLE
    }

    fun verberg() {
        kaart?.visibility = View.GONE
    }

    fun weg() {
        kaart?.let { runCatching { wm.removeView(it) } }
        kaart = null
    }

    private fun maak(): LinearLayout? {
        val dp = context.resources.displayMetrics.density
        val k = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((22 * dp).toInt(), (14 * dp).toInt(), (22 * dp).toInt(), (16 * dp).toInt())
            background = GradientDrawable().apply {
                cornerRadius = 24 * dp
                setColor(Color.argb(235, 24, 28, 38))
            }
            elevation = 12 * dp
            setOnClickListener { bijTik() }
        }
        kop = TextView(context).apply { setTextColor(Color.rgb(140, 190, 255)); textSize = 15f }
        tekst = TextView(context).apply { setTextColor(Color.WHITE); textSize = 20f; maxLines = 6 }
        k.addView(kop); k.addView(tekst)

        val lp = WindowManager.LayoutParams(
            (minOf(context.resources.displayMetrics.widthPixels * 0.8f, 720 * dp)).toInt(),
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            y = (32 * dp).toInt()
        }
        return runCatching { wm.addView(k, lp); k }.getOrNull()?.also { kaart = it }
    }
}
