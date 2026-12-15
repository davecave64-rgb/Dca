package fr.solarpa.app

import android.app.Activity
import android.graphics.Color
import android.widget.TextView
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Deuxième écran : courbe du jour, consommation des 10 derniers jours et coût des 12 derniers mois (Ecojoko). */
class StatsPage(private val activity: Activity, private val prefs: Prefs) {

    private val chart: BarChartView = activity.findViewById<BarChartView>(R.id.chart).apply {
        title = "10 derniers jours (kWh)"
        nameA = "Consommation"
        nameB = null
        colorA = Color.parseColor("#FFC27A")
    }
    private val monthCost: BarChartView = activity.findViewById<BarChartView>(R.id.month_cost).apply {
        title = "12 derniers mois (€)"
        nameA = "Coût de l'électricité"
        nameB = null
        colorA = Color.parseColor("#5FD9BE")
    }
    private val note: TextView = activity.findViewById(R.id.stats_note)
    private val dayCurve: LineChartView = activity.findViewById(R.id.day_curve)

    /** Courbe du jour : chargée par le premier écran (qui en tire aussi le total du jour). */
    fun showCurve(r: Result<EcojokoClient.DayCurve>) {
        r.onSuccess { dayCurve.setData(it) }
            .onFailure { dayCurve.setMessage("Courbe indisponible : ${it.message}") }
    }
    @Volatile private var loading = false
    private var loadedAt = 0L

    /** Recharge si les données ont plus de 5 min (ou au premier affichage). */
    fun refreshIfStale() {
        if (System.currentTimeMillis() - loadedAt > 5 * 60_000) load()
    }

    fun load() {
        if (loading) return
        loading = true
        Thread {
            val eco = EcojokoClient(prefs)
            val cons = runCatching { eco.lastDays(10) }
            val months = runCatching { eco.lastMonthsCost(12) }
            activity.runOnUiThread {
                loading = false
                if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                if (cons.isSuccess && months.isSuccess) loadedAt = System.currentTimeMillis()

                cons.onSuccess { days ->
                    val today = LocalDate.now()
                    val fmt = DateTimeFormatter.ofPattern("EEE d", Locale.FRANCE)
                    chart.setData((9 downTo 0).map { back ->
                        val d = today.minusDays(back.toLong())
                        BarChartView.Point(
                            if (back == 0) "auj." else d.format(fmt).replace(".", ""),
                            days[d]?.kwh,
                            null,
                        )
                    })
                }.onFailure { chart.setMessage("Consommation indisponible : ${it.message}") }

                months.onSuccess { list ->
                    val mf = DateTimeFormatter.ofPattern("MMM", Locale.FRANCE)
                    monthCost.setData(list.map { (ym, cost) ->
                        BarChartView.Point(ym.format(mf).replace(".", "").take(4), cost, null)
                    })
                    val total = list.mapNotNull { it.second }.sum()
                    if (total > 0) note.text = "Total sur 12 mois : ${Fmt.euros(total)}\n‹ Glisse vers la droite pour revenir"
                }.onFailure { monthCost.setMessage("Coûts indisponibles : ${it.message}") }
            }
        }.start()
    }
}
