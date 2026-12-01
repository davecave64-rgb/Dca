package fr.dca.garagedoor

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.Button
import android.widget.TextView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/** Un seul gros bouton : ouvrir / fermer la porte de garage Meross. */
class MainActivity : Activity() {

    private lateinit var prefs: Prefs
    private lateinit var doorBtn: Button
    private lateinit var status: TextView
    private val handler = Handler(Looper.getMainLooper())
    private val pool = Executors.newSingleThreadExecutor()

    private var isOpen: Boolean? = null
    @Volatile private var busy = false
    private var movingUntil = 0L

    private val tick = object : Runnable {
        override fun run() {
            refresh()
            handler.postDelayed(this, REFRESH_MS)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        setContentView(R.layout.activity_main)
        doorBtn = findViewById(R.id.door_btn)
        status = findViewById(R.id.status)
        doorBtn.setOnClickListener { onDoorClick() }
        findViewById<android.view.View>(R.id.btn_settings).setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }
        GarageWorker.schedule(this)
        // Premier lancement : on ouvre directement les réglages
        if (savedInstanceState == null && prefs.garage == null) {
            startActivity(Intent(this, SettingsActivity::class.java))
        }
    }

    override fun onResume() {
        super.onResume()
        if (prefs.garage == null) {
            doorBtn.text = "⚙\nÀ configurer"
            status.text = "Touche le bouton pour saisir ton compte Meross"
            return
        }
        findViewById<TextView>(R.id.title).text = prefs.garage?.name?.uppercase(Locale.FRANCE) ?: "PORTE DE GARAGE"
        renderEvents()
        handler.removeCallbacks(tick)
        handler.post(tick)
    }

    override fun onPause() {
        super.onPause()
        handler.removeCallbacks(tick)
        pool.execute { MerossCloud.disconnect() }
    }

    override fun onDestroy() {
        super.onDestroy()
        handler.removeCallbacksAndMessages(null)
        pool.shutdown()
    }

    private fun refresh() {
        val d = prefs.garage ?: return
        if (busy) return
        busy = true
        pool.execute {
            val r = runCatching { MerossClient(prefs).isOn(d) }
            runOnUiThread {
                busy = false
                if (isFinishing || isDestroyed) return@runOnUiThread
                r.onSuccess {
                    if (isOpen != null && it != isOpen) movingUntil = 0
                    isOpen = it
                    render(null)
                }.onFailure { isOpen = null; render(it.message) }
            }
        }
    }

    private fun onDoorClick() {
        val d = prefs.garage ?: run {
            startActivity(Intent(this, SettingsActivity::class.java)); return
        }
        val dlg = AlertDialog.Builder(this).setTitle("🚪 ${d.name}")
        when (isOpen) {
            true -> dlg.setMessage("La porte est ouverte. La fermer ?")
                .setPositiveButton("Fermer") { _, _ -> send(d, false) }
            false -> dlg.setMessage("La porte est fermée. L'ouvrir ?")
                .setPositiveButton("Ouvrir") { _, _ -> send(d, true) }
            null -> dlg.setMessage("État de la porte inconnu.")
                .setPositiveButton("Ouvrir") { _, _ -> send(d, true) }
                .setNeutralButton("Fermer") { _, _ -> send(d, false) }
        }
        dlg.setNegativeButton("Annuler", null).show()
    }

    private fun send(d: MerossDevice, open: Boolean) {
        doorBtn.isEnabled = false
        doorBtn.text = if (open) "🚪\nOuverture…" else "🚪\nFermeture…"
        pool.execute {
            val r = runCatching { MerossClient(prefs).set(d, open) }
            runOnUiThread {
                doorBtn.isEnabled = true
                if (isFinishing || isDestroyed) return@runOnUiThread
                r.onSuccess {
                    // la porte met ~20 s à bouger
                    movingUntil = System.currentTimeMillis() + 25_000
                    render(null)
                }.onFailure { render(it.message) }
            }
        }
    }

    private fun render(error: String?) {
        val moving = System.currentTimeMillis() < movingUntil
        val (label, color) = when {
            error != null -> "⚠\n$error" to "#455A64"
            moving -> "En\nmouvement…" to "#F9A825"
            isOpen == true -> "Ouverte" to "#E65100"
            isOpen == false -> "Fermée" to "#2E7D32"
            else -> "…" to "#37474F"
        }
        doorBtn.text = "🚪\n$label"
        (doorBtn.background.mutate() as? GradientDrawable)?.setColor(Color.parseColor(color))
        val time = SimpleDateFormat("HH:mm:ss", Locale.FRANCE).format(Date())
        renderEvents()
        val via = MerossClient.lastRoute.takeIf { it.isNotBlank() }?.let { " · via $it" } ?: ""
        status.text = if (error != null) "Vérifie ta connexion Internet.\nMàJ $time"
        else "Toucher le bouton pour ouvrir / fermer\nMàJ $time$via"
    }

    /** Les 5 derniers changements d'état, le plus récent en haut. */
    private fun renderEvents() {
        val list = GarageLog.all(this).take(5)
        findViewById<TextView>(R.id.events).text =
            if (list.isEmpty()) "Aucun événement pour l'instant"
            else list.joinToString("\n") { GarageLog.format(it) }
    }

    companion object {
        private const val REFRESH_MS = 5_000L
    }
}
