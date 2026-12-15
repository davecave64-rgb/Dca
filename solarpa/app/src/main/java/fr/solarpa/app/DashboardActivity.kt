package fr.solarpa.app

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * Premier écran : couleurs Tempo, consommation de la maison (Ecojoko),
 * puis les appareils Meross, Smart Life et WiZ.
 * Deuxième écran (glisser) : courbe du jour, 10 derniers jours, 12 derniers mois.
 */
class DashboardActivity : Activity() {

    private lateinit var prefs: Prefs
    private lateinit var pager: SwipePager
    private lateinit var stats: StatsPage
    private lateinit var ecoLabel: TextView
    private lateinit var ecoValue: TextView
    private lateinit var ecoToday: TextView
    private lateinit var ecoSurplus: TextView
    private lateinit var updated: TextView

    private val handler = Handler(Looper.getMainLooper())
    private val pool = Executors.newCachedThreadPool()
    private var ticks = 0
    @Volatile private var loading = false
    @Volatile private var tempoBusy = false
    @Volatile private var dayBusy = false

    // Meross
    private var merossDevices: List<MerossDevice> = emptyList()
    private val merossButtons = HashMap<String, Button>()
    private val merossState = HashMap<String, Boolean?>()
    private val merossBusy = ConcurrentHashMap.newKeySet<String>()

    // Smart Life
    private var slDevices: List<SmartLifeDevice> = emptyList()
    private val slButtons = HashMap<String, Button>()
    private val slState = HashMap<String, Boolean>()
    private var slError: String? = null
    @Volatile private var slBusy = false

    // WiZ
    private var wizDevices: List<WizDevice> = emptyList()
    private val wizButtons = HashMap<String, Button>()
    private val wizState = HashMap<String, Boolean>()
    private var wizError: String? = null
    @Volatile private var wizBusy = false

    private val tick = object : Runnable {
        override fun run() {
            refresh()
            val n = ticks++
            if (n % TEMPO_EVERY == 0) refreshTempo()
            if (n % DAY_EVERY == 0) refreshDay()
            if (n % MEROSS_EVERY == 0) refreshMeross()
            if (n % SMARTLIFE_EVERY == 0) refreshSmartLife()
            if (n % WIZ_EVERY == 0) refreshWiz()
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
        ecoSurplus = findViewById(R.id.eco_surplus)
        updated = findViewById(R.id.updated)

        findViewById<View>(R.id.eco_card).setOnClickListener { refresh(); refreshDay() }
        findViewById<View>(R.id.btn_settings).setOnClickListener { openSettings() }
        listOf(R.id.meross_hint, R.id.smartlife_hint, R.id.wiz_hint).forEach {
            findViewById<View>(it).setOnClickListener { openSettings() }
        }
    }

    private fun openSettings() {
        startActivity(Intent(this, MainActivity::class.java).putExtra(MainActivity.EXTRA_EDIT, true))
    }

    /** Retour : depuis les graphiques, on revient au premier écran. */
    @Suppress("OVERRIDE_DEPRECATION", "DEPRECATION")
    override fun onBackPressed() {
        if (pager.currentPage > 0) { pager.goTo(0); return }
        super.onBackPressed()
    }

    override fun onResume() {
        super.onResume()
        setupAppShortcut(R.id.eco_app, "ecojoko")
        setupAppShortcut(R.id.meross_app, "meross")
        setupAppShortcut(R.id.smartlife_app, "smartlife", alt = "smart life")
        setupAppShortcut(R.id.wiz_app, "wiz")
        buildMeross()
        buildSmartLife()
        buildWiz()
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
        pool.shutdownNow()
    }

    private val alive get() = !isFinishing && !isDestroyed

    // ------------------------------------------------------------------ Ecojoko

    private fun refresh() {
        if (loading) return
        loading = true
        updated.text = "Mise à jour…"
        pool.execute {
            val r = runCatching { EcojokoClient(prefs).realtimeWatts() }
            runOnUiThread {
                loading = false
                if (!alive) return@runOnUiThread
                r.onSuccess { w ->
                    if (w < 0) {
                        ecoLabel.text = "Renvoyé au réseau"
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
        }
    }

    /** Total du jour, surplus et courbe (affichée sur le deuxième écran), toutes les 5 min. */
    private fun refreshDay() {
        if (dayBusy) return
        dayBusy = true
        pool.execute {
            val eco = EcojokoClient(prefs)
            val curve = runCatching { eco.dayCurve() }
            val day = runCatching { eco.today() }.getOrNull()
            val kwh = curve.getOrNull()?.kwh ?: day?.kwh
            val surplus = day?.surplusKwh
            runOnUiThread {
                dayBusy = false
                if (!alive) return@runOnUiThread
                stats.showCurve(curve)
                val cost = curve.getOrNull()?.cost
                ecoToday.text = when {
                    kwh == null -> ""
                    cost != null && cost > 0 -> "Aujourd'hui : ${Fmt.kwh(kwh)} · ${Fmt.euros(cost)}"
                    else -> "Aujourd'hui : ${Fmt.kwh(kwh)}"
                }
                if (surplus != null) {
                    ecoSurplus.text = "☀ Renvoyé au réseau aujourd'hui : ${Fmt.kwh(surplus)}"
                    ecoSurplus.visibility = View.VISIBLE
                } else ecoSurplus.visibility = View.GONE
            }
        }
    }

    // ------------------------------------------------------------------ Tempo

    private fun refreshTempo() {
        if (tempoBusy) return
        tempoBusy = true
        pool.execute {
            val today = runCatching { TempoClient.code("today") }
            val tomorrow = runCatching { TempoClient.code("tomorrow") }
            runOnUiThread {
                tempoBusy = false
                if (!alive) return@runOnUiThread
                renderTempo(R.id.tempo_today_box, R.id.tempo_today_value, today)
                renderTempo(R.id.tempo_tomorrow_box, R.id.tempo_tomorrow_value, tomorrow)
            }
        }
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
        value.textSize = if (text.length > 6) 12f else 18f
        value.setTextColor(Color.parseColor(fg))
        paint(box, bg, 14)
        (box.getChildAt(0) as? TextView)?.setTextColor(
            Color.parseColor(if (fg == "#263238") "#99263238" else "#CCFFFFFF"))
    }

    // ------------------------------------------------------------------ grille de boutons

    /** Remplit [list] avec un bouton par appareil, deux par ligne. */
    private fun <T> buildGrid(list: LinearLayout, items: List<T>, onClick: (T) -> Unit): List<Pair<T, Button>> {
        list.removeAllViews()
        val out = ArrayList<Pair<T, Button>>()
        for (pair in items.chunked(2)) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                isBaselineAligned = false
            }
            for (d in pair) {
                val b = compactButton().apply { setOnClickListener { onClick(d) } }
                row.addView(b, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f)
                    .apply { setMargins(dp(2), dp(2), dp(2), dp(2)) })
                out += d to b
            }
            if (pair.size == 1) row.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
            list.addView(row)
        }
        return out
    }

    private fun renderButton(b: Button, icon: String, name: String, label: String, color: String, dim: String) {
        b.text = "$icon $name\n$label"
        b.setTextColor(Color.parseColor(if (color == dim) "#D0FFFFFF" else "#FFFFFF"))
        paint(b, color)
    }

    // ------------------------------------------------------------------ Meross

    private fun buildMeross() {
        val list = if (prefs.hasMeross) MerossClient(prefs).devices else emptyList()
        findViewById<View>(R.id.meross_hint).visibility = if (list.isEmpty()) View.VISIBLE else View.GONE
        if (list == merossDevices) return
        merossDevices = list
        merossButtons.clear(); merossState.clear()
        buildGrid(findViewById(R.id.meross_list), list) { onMerossClick(it) }
            .forEach { (d, b) -> merossButtons[d.uuid] = b; renderMeross(d) }
    }

    private fun refreshMeross(only: MerossDevice? = null) {
        for (d in only?.let { listOf(it) } ?: merossDevices) {
            if (!merossBusy.add(d.uuid)) continue
            pool.execute {
                val r = runCatching { MerossClient(prefs).isOn(d) }
                runOnUiThread {
                    merossBusy.remove(d.uuid)
                    if (!alive) return@runOnUiThread
                    r.onSuccess { merossState[d.uuid] = it; renderMeross(d) }
                        .onFailure { merossState[d.uuid] = null; renderMeross(d, it.message) }
                }
            }
        }
    }

    private fun onMerossClick(d: MerossDevice) {
        if (d.uuid in merossBusy) return
        val state = merossState[d.uuid]
        if (!d.garage) { sendMeross(d, state != true); return }
        // Porte de garage : toujours une confirmation
        val dlg = AlertDialog.Builder(this).setTitle("🚪 ${d.name}")
        when (state) {
            true -> dlg.setMessage("La porte est ouverte. La fermer ?")
                .setPositiveButton("Fermer") { _, _ -> sendMeross(d, false) }
            false -> dlg.setMessage("La porte est fermée. L'ouvrir ?")
                .setPositiveButton("Ouvrir") { _, _ -> sendMeross(d, true) }
            null -> dlg.setMessage("État de la porte inconnu.")
                .setPositiveButton("Ouvrir") { _, _ -> sendMeross(d, true) }
                .setNeutralButton("Fermer") { _, _ -> sendMeross(d, false) }
        }
        dlg.setNegativeButton("Annuler", null).show()
    }

    private fun sendMeross(d: MerossDevice, on: Boolean) {
        if (!merossBusy.add(d.uuid)) return
        merossButtons[d.uuid]?.apply {
            isEnabled = false
            text = if (d.garage) (if (on) "Ouverture…" else "Fermeture…") else "…"
        }
        pool.execute {
            val r = runCatching { MerossClient(prefs).set(d, on) }
            runOnUiThread {
                merossBusy.remove(d.uuid)
                merossButtons[d.uuid]?.isEnabled = true
                if (!alive) return@runOnUiThread
                r.onSuccess {
                    if (d.garage) {
                        merossButtons[d.uuid]?.text = "🚪 ${d.name}\nen mouvement…"
                        handler.postDelayed({ refreshMeross(d) }, 20_000)
                    } else {
                        merossState[d.uuid] = on
                        renderMeross(d)
                    }
                }.onFailure { renderMeross(d, it.message) }
            }
        }
    }

    private fun renderMeross(d: MerossDevice, error: String? = null) {
        val b = merossButtons[d.uuid] ?: return
        val state = merossState[d.uuid]
        val (label, color) = when {
            error != null -> "⚠ $error" to "#3B3B3B"
            state == null -> "…" to "#3D2A12"
            d.garage && state == true -> "Ouverte" to "#E8590C"
            d.garage -> "Fermée" to "#3D2A12"
            state == true -> "Allumée" to "#D97706"
            else -> "Éteinte" to "#3D2A12"
        }
        renderButton(b, if (d.garage) "🚪" else "💡", d.name, label, color, "#3D2A12")
    }

    // ------------------------------------------------------------------ Smart Life

    private fun buildSmartLife() {
        val list = if (prefs.hasSmartLife) SmartLifeClient(prefs).devices else emptyList()
        findViewById<View>(R.id.smartlife_hint).visibility = if (list.isEmpty()) View.VISIBLE else View.GONE
        if (list == slDevices) return
        slDevices = list
        slButtons.clear(); slState.clear()
        buildGrid(findViewById(R.id.smartlife_list), list) { toggleSmartLife(it) }
            .forEach { (d, b) -> slButtons[d.id] = b; renderSmartLife(d) }
    }

    private fun refreshSmartLife() {
        if (slDevices.isEmpty() || slBusy) return
        slBusy = true
        pool.execute {
            val r = runCatching { SmartLifeClient(prefs).states() }
            runOnUiThread {
                slBusy = false
                if (!alive) return@runOnUiThread
                r.onSuccess { slError = null; slState.clear(); slState.putAll(it) }
                    .onFailure { slError = it.message }
                slDevices.forEach { renderSmartLife(it) }
            }
        }
    }

    private fun toggleSmartLife(d: SmartLifeDevice) {
        val b = slButtons[d.id] ?: return
        if (!b.isEnabled) return
        val target = slState[d.id] != true
        b.isEnabled = false
        b.text = "💡 ${d.name}\n…"
        pool.execute {
            val r = runCatching { SmartLifeClient(prefs).set(d, target) }
            runOnUiThread {
                b.isEnabled = true
                if (!alive) return@runOnUiThread
                r.onSuccess { slState[d.id] = target; slError = null; renderSmartLife(d) }
                    .onFailure { renderSmartLife(d, it.message) }
            }
        }
    }

    private fun renderSmartLife(d: SmartLifeDevice, error: String? = null) {
        val b = slButtons[d.id] ?: return
        val err = error ?: slError
        val (label, color) = when {
            err != null -> "⚠ $err" to "#3B3B3B"
            slState[d.id] == true -> "Allumée" to "#0E7FA3"
            slState.containsKey(d.id) -> "Éteinte" to "#12303F"
            else -> "…" to "#12303F"
        }
        renderButton(b, "💡", d.name, label, color, "#12303F")
    }

    // ------------------------------------------------------------------ WiZ

    private fun buildWiz() {
        val list = if (prefs.hasWiz) WizClient(prefs).devices else emptyList()
        findViewById<View>(R.id.wiz_hint).visibility = if (list.isEmpty()) View.VISIBLE else View.GONE
        if (list.map { it.mac to it.name } == wizDevices.map { it.mac to it.name }) return
        wizDevices = list
        wizButtons.clear(); wizState.clear()
        buildGrid(findViewById(R.id.wiz_list), list) { toggleWiz(it) }
            .forEach { (d, b) -> wizButtons[d.mac] = b; renderWiz(d) }
    }

    private fun refreshWiz() {
        if (wizDevices.isEmpty() || wizBusy) return
        wizBusy = true
        pool.execute {
            val r = runCatching { WizClient(prefs).states() }
            runOnUiThread {
                wizBusy = false
                if (!alive) return@runOnUiThread
                r.onSuccess { wizError = null; wizState.clear(); wizState.putAll(it) }
                    .onFailure { wizError = it.message }
                wizDevices.forEach { renderWiz(it) }
            }
        }
    }

    private fun toggleWiz(d: WizDevice) {
        val b = wizButtons[d.mac] ?: return
        if (!b.isEnabled) return
        val target = wizState[d.mac] != true
        b.isEnabled = false
        b.text = "💡 ${d.name}\n…"
        pool.execute {
            val r = runCatching { WizClient(prefs).set(d, target) }
            runOnUiThread {
                b.isEnabled = true
                if (!alive) return@runOnUiThread
                r.onSuccess { wizState[d.mac] = target; wizError = null; renderWiz(d) }
                    .onFailure { renderWiz(d, it.message) }
            }
        }
    }

    private fun renderWiz(d: WizDevice, error: String? = null) {
        val b = wizButtons[d.mac] ?: return
        val err = error ?: wizError
        val (label, color) = when {
            err != null -> "⚠ $err" to "#3B3B3B"
            wizState[d.mac] == true -> "Allumée" to "#6D4AE0"
            wizState.containsKey(d.mac) -> "Éteinte" to "#2A2148"
            else -> "…" to "#2A2148"
        }
        renderButton(b, "💡", d.name, label, color, "#2A2148")
    }

    // ------------------------------------------------------------------ raccourcis applis

    /** Affiche l'icône de l'appli installée dont le nom contient [keyword] ; un appui l'ouvre. */
    private fun setupAppShortcut(viewId: Int, keyword: String, alt: String? = null) {
        val btn = findViewById<ImageButton>(viewId)
        val pkg = findApp(keyword) ?: alt?.let { findApp(it) }
        if (pkg == null) { btn.visibility = View.GONE; return }
        runCatching { btn.setImageDrawable(packageManager.getApplicationIcon(pkg)) }
        btn.visibility = View.VISIBLE
        btn.setOnClickListener { packageManager.getLaunchIntentForPackage(pkg)?.let { startActivity(it) } }
    }

    private fun findApp(keyword: String): String? {
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        @Suppress("DEPRECATION")
        return packageManager.queryIntentActivities(launcher, 0)
            .map { it.activityInfo.packageName to it.loadLabel(packageManager).toString() }
            .firstOrNull { (p, label) ->
                p != packageName && (p.contains(keyword.replace(" ", ""), true) || label.contains(keyword, true))
            }?.first
    }

    // ------------------------------------------------------------------ outils

    private fun compactButton() = Button(this).apply {
        isAllCaps = false
        setTextColor(Color.WHITE)
        textSize = 14f
        maxLines = 2
        ellipsize = TextUtils.TruncateAt.END
        minHeight = 0; minimumHeight = 0; minWidth = 0; minimumWidth = 0
        setLineSpacing(0f, 0.95f)
        setPadding(dp(6), dp(8), dp(6), dp(8))
        stateListAnimator = null
    }

    private fun paint(v: View, color: String, radiusDp: Int = 12) {
        v.background = android.graphics.drawable.GradientDrawable().apply {
            setColor(Color.parseColor(color))
            cornerRadius = dp(radiusDp).toFloat()
        }
    }

    private fun dp(v: Int) =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()

    companion object {
        private const val REFRESH_MS = 10_000L
        private const val TEMPO_EVERY = 90      // toutes les 15 min
        private const val DAY_EVERY = 30        // toutes les 5 min
        private const val MEROSS_EVERY = 3      // toutes les 30 s
        private const val SMARTLIFE_EVERY = 6   // toutes les 60 s (quota Tuya)
        private const val WIZ_EVERY = 3         // toutes les 30 s
    }
}
