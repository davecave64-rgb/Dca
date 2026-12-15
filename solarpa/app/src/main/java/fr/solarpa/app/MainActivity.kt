package fr.solarpa.app

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.widget.Button
import android.widget.EditText
import android.widget.TextView

/** Réglages : uniquement le compte Ecojoko. Une fois remplis, l'appli ouvre directement le tableau de bord. */
class MainActivity : Activity() {

    private lateinit var prefs: Prefs

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        if (prefs.isConfigured && intent?.getBooleanExtra(EXTRA_EDIT, false) != true) {
            startActivity(Intent(this, DashboardActivity::class.java))
            finish()
            return
        }
        setContentView(R.layout.activity_main)

        val ecoUser = findViewById<EditText>(R.id.eco_user)
        val ecoPass = findViewById<EditText>(R.id.eco_pass)
        val result = findViewById<TextView>(R.id.result)
        findViewById<TextView>(R.id.app_version).text = runCatching {
            @Suppress("DEPRECATION")
            val info = packageManager.getPackageInfo(packageName, 0)
            "SolarPa version ${info.versionName}"
        }.getOrDefault("SolarPa")

        ecoUser.setText(prefs.ecoUser)
        ecoPass.setText(prefs.ecoPassword)

        fun save() {
            val u = ecoUser.text.toString().trim()
            val p = ecoPass.text.toString()
            if (u != prefs.ecoUser || p != prefs.ecoPassword) prefs.resetEcoSession()
            prefs.ecoUser = u
            prefs.ecoPassword = p
        }

        findViewById<Button>(R.id.btn_test).setOnClickListener {
            save()
            result.text = "Test en cours…"
            Thread {
                val eco = runCatching { EcojokoClient(prefs).realtimeWatts() }
                val tempo = runCatching { TempoClient.code("today") }
                runOnUiThread {
                    result.text = buildString {
                        append("Ecojoko : ")
                        append(eco.fold({ "OK – ${Fmt.watts(it)}" }, { "erreur – ${it.message}" }))
                        append("\nTempo : ")
                        append(tempo.fold({ "OK – ${Fmt.tempoName(it)}" }, { "erreur – ${it.message}" }))
                    }
                }
            }.start()
        }

        findViewById<Button>(R.id.btn_save).setOnClickListener {
            save()
            if (!prefs.isConfigured) {
                result.text = "Il faut l'e-mail et le mot de passe Ecojoko."
                return@setOnClickListener
            }
            startActivity(Intent(this, DashboardActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
            finish()
        }
    }

    companion object {
        const val EXTRA_EDIT = "edit"
    }
}

object Fmt {
    fun watts(w: Double): String =
        if (kotlin.math.abs(w) >= 1000) String.format(java.util.Locale.FRANCE, "%.2f kW", w / 1000)
        else String.format(java.util.Locale.FRANCE, "%.0f W", w)

    fun kwh(v: Double) = String.format(java.util.Locale.FRANCE, "%.1f kWh", v)

    fun euros(v: Double) = String.format(java.util.Locale.FRANCE, "%.2f €", v)

    fun tempoName(code: Int) = when (code) {
        1 -> "bleu"; 2 -> "blanc"; 3 -> "rouge"; else -> "pas encore connu"
    }
}
