package fr.solarpa.app

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.TextView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Premier écran : couleurs Tempo (aujourd'hui / demain), consommation de la maison (Ecojoko)
 * et courbe de la journée. Le deuxième écran (glisser) montre l'historique.
 * Actualisation toutes les 10 s tant que l'écran est visible, ou en touchant le bloc Ecojoko.
 */
class DashboardActivity : Activity() {

    private lateinit var prefs: Prefs
    private lateinit var pager: SwipePager
    private lateinit var stats: StatsPage
    private lateinit var ecoLabel: TextView
    private lateinit var ecoValue: TextView
    private lateinit var ecoToday: TextView
    private lateinit var updated: TextView
    private lateinit var dayCurve: LineChartView

    private val handler = Handler(Looper.getMainLooper())
    private var ticks = 0
    @Volatile private var loading = false
    @Volatile private var tempoBusy = false
    @Volatile private var dayBusy = false

    private val tick = object : Runnable {
        override fun run() {
            refresh()
            val n = ticks++
            if (n % TEMPO_EVERY == 0) refreshTempo()
            if (n % DAY_EVERY == 0) refreshDay()
            handler.postDelayed(this, REFRESH_MS)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_dashboard)
        prefs = Prefs(this)
        pager = findViewById(R.id.pager)
        stats = StatsPage(this, prefs)
        pager.onPageChanged = { page -> if (page == 1) stats.refreshIfStale() }

        ecoLabel = findViewById(R.id.eco_label)
        ecoValue = findViewById(R.id.eco_value)
        ecoToday = findViewById(R.id.eco_today)
        updated = findViewById(R.id.updated)
        dayCurve = findViewById(R.id.day_curve)

        findViewById<View>(R.id.eco_card).setOnClickListener { refresh(); refreshDay() }
        findViewById<View>(R.id.btn_settings).setOnClickListener {
            startActivity(Intent(this, MainActivity::class.java).putExtra(MainActivity.EXTRA_EDIT, true))
        }
    }

    /** Retour : depuis l'historique, on revient au premier écran. */
    @Suppress("OVERRIDE_DEPRECATION", "DEPRECATION")
    override fun onBackPressed() {
        if (pager.currentPage > 0) { pager.goTo(0); return }
        super.onBackPressed()
    }

    override fun onResume() {
        super.onResume()
        setupEcojokoShortcut()
        ticks = 0
        handler.removeCallbacks(tick)
        handler.post(tick)
    }

    override fun onPause() {
        super.onPause()
        handler.removeCallbacks(tick)
    }

    override fun onDestroy() {
        super.onDestroy()
        handler.removeCallbacksAndMessages(null)
    }

    // ------------------------------------------------------------------ Ecojoko en direct

    private fun refresh() {
        if (loading) return
        loading = true
        updated.text = "Mise à jour…"
        Thread {
            val r = runCatching { EcojokoClient(prefs).realtimeWatts() }
            runOnUiThread {
                loading = false
                if (isFinishing || isDestroyed) return@runOnUiThread
                r.onSuccess { w ->
                    if (w < 0) {
                        ecoLabel.text = "Électricité renvoyée au réseau"
                        ecoValue.text = Fmt.watts(-w)
                        ecoValue.setTextColor(Color.parseColor("#5BE38A"))
                    } else {
                        ecoLabel.text = "Consommation de la maison"
                        ecoValue.text = Fmt.watts(w)
                        ecoValue.setTextColor(Color.parseColor(if (w >= 3000) "#FF6B5B" else "#FFFFFF"))
                    }
                    updated.text = "Mis à jour à " + SimpleDateFormat("HH:mm:ss", Locale.FRANCE).format(Date())
                }.onFailure {
                    ecoValue.text = "⚠"
                    ecoValue.setTextColor(Color.LTGRAY)
                    updated.text = it.message ?: "erreur"
                }
            }
        }.start()
    }

    // ------------------------------------------------------------------ Courbe et total du jour

    private fun refreshDay() {
        if (dayBusy) return
        dayBusy = true
        Thread {
            val eco = EcojokoClient(prefs)
            val curve = runCatching { eco.dayCurve() }
            val day = runCatching { eco.today() }.getOrNull()
            val kwh = curve.getOrNull()?.kwh ?: day?.kwh
            val surplus = day?.surplusKwh
            runOnUiThread {
                dayBusy = false
                if (isFinishing || isDestroyed) return@runOnUiThread
                curve.onSuccess { dayCurve.setData(it) }
                    .onFailure { dayCurve.setMessage("Courbe indisponible : ${it.message}") }
                val cost = curve.getOrNull()?.cost
                ecoToday.text = when {
                    kwh == null -> ""
                    cost != null && cost > 0 -> "Aujourd'hui : ${Fmt.kwh(kwh)} · ${Fmt.euros(cost)}"
                    else -> "Aujourd'hui : ${Fmt.kwh(kwh)}"
                }
                // Surplus solaire du jour (Ecojoko ne le donne que si la maison produit)
                findViewById<TextView>(R.id.eco_surplus).apply {
                    if (surplus != null) {
                        text = "☀ Renvoyé au réseau aujourd'hui : ${Fmt.kwh(surplus)}"
                        visibility = View.VISIBLE
                    } else visibility = View.GONE
                }
            }
        }.start()
    }

    // ------------------------------------------------------------------ Tempo

    private fun refreshTempo() {
        if (tempoBusy) return
        tempoBusy = true
        Thread {
            val today = runCatching { TempoClient.code("today") }
            val tomorrow = runCatching { TempoClient.code("tomorrow") }
            runOnUiThread {
                tempoBusy = false
                if (isFinishing || isDestroyed) return@runOnUiThread
                renderTempo(R.id.tempo_today_box, R.id.tempo_today_value, today)
                renderTempo(R.id.tempo_tomorrow_box, R.id.tempo_tomorrow_value, tomorrow)
            }
        }.start()
    }

    private fun renderTempo(boxId: Int, valueId: Int, r: Result<Int>) {
        val box = findViewById<ViewGroup>(boxId)
        val value = findViewById<TextView>(valueId)
        val (text, bg, fg) = when (r.getOrNull()) {
            1 -> Triple("BLEU", "#1565C0", "#FFFFFF")
            2 -> Triple("BLANC", "#ECEFF1", "#263238")
            3 -> Triple("ROUGE", "#C62828", "#FFFFFF")
            0 -> Triple("pas encore connu", "#37474F", "#CCFFFFFF")
            else -> Triple("⚠ indisponible", "#37474F", "#CCFFFFFF")
        }
        value.text = text
        value.textSize = if (text.length > 6) 15f else 24f
        value.setTextColor(Color.parseColor(fg))
        box.background = android.graphics.drawable.GradientDrawable().apply {
            setColor(Color.parseColor(bg))
            cornerRadius = dp(14).toFloat()
        }
        (box.getChildAt(0) as? TextView)?.setTextColor(
            Color.parseColor(if (fg == "#263238") "#99263238" else "#CCFFFFFF"))
    }

    // ------------------------------------------------------------------ icône de l'appli Ecojoko

    /** Affiche l'icône de l'appli Ecojoko si elle est installée ; un appui l'ouvre. */
    private fun setupEcojokoShortcut() {
        val btn = findViewById<ImageButton>(R.id.eco_app)
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        @Suppress("DEPRECATION")
        val pkg = packageManager.queryIntentActivities(launcher, 0)
            .map { it.activityInfo.packageName to it.loadLabel(packageManager).toString() }
            .firstOrNull { (p, label) -> p != packageName && (p.contains("ecojoko", true) || label.contains("ecojoko", true)) }
            ?.first
        if (pkg == null) { btn.visibility = View.GONE; return }
        runCatching { btn.setImageDrawable(packageManager.getApplicationIcon(pkg)) }
        btn.visibility = View.VISIBLE
        btn.setOnClickListener { packageManager.getLaunchIntentForPackage(pkg)?.let { startActivity(it) } }
    }

    private fun dp(v: Int) =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()

    companion object {
        private const val REFRESH_MS = 10_000L
        private const val TEMPO_EVERY = 90   // toutes les 15 min
        private const val DAY_EVERY = 30     // toutes les 5 min
    }
}
