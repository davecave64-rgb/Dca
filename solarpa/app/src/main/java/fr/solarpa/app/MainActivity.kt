package fr.solarpa.app

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.widget.Button
import android.widget.EditText
import android.widget.TextView

/** Réglages : Ecojoko (obligatoire), puis Meross, Smart Life et WiZ (facultatifs). */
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
        val merossEmail = findViewById<EditText>(R.id.meross_email)
        val merossPass = findViewById<EditText>(R.id.meross_pass)
        val merossResult = findViewById<TextView>(R.id.meross_result)
        val merossScan = findViewById<Button>(R.id.btn_meross_scan)
        val tuyaId = findViewById<EditText>(R.id.tuya_id)
        val tuyaSecret = findViewById<EditText>(R.id.tuya_secret)
        val tuyaRegion = findViewById<EditText>(R.id.tuya_region)
        val tuyaResult = findViewById<TextView>(R.id.tuya_result)
        val tuyaScan = findViewById<Button>(R.id.btn_tuya_scan)
        val wizNames = findViewById<EditText>(R.id.wiz_names)
        val wizResult = findViewById<TextView>(R.id.wiz_result)
        val wizScan = findViewById<Button>(R.id.btn_wiz_scan)
        val result = findViewById<TextView>(R.id.result)
        findViewById<TextView>(R.id.app_version).text = runCatching {
            @Suppress("DEPRECATION")
            val info = packageManager.getPackageInfo(packageName, 0)
            "SolarPa version ${info.versionName}"
        }.getOrDefault("SolarPa")

        ecoUser.setText(prefs.ecoUser)
        ecoPass.setText(prefs.ecoPassword)
        merossEmail.setText(prefs.merossEmail)
        merossPass.setText(prefs.merossPassword)
        if (prefs.hasMeross) MerossClient(prefs).devices.let { l ->
            merossResult.text = "${l.size} appareil(s) enregistré(s) : " + l.joinToString(", ") { it.name }
        }
        tuyaId.setText(prefs.tuyaAccessId)
        tuyaSecret.setText(prefs.tuyaAccessSecret)
        tuyaRegion.setText(prefs.tuyaRegion)
        if (prefs.hasSmartLife) SmartLifeClient(prefs).devices.let { l ->
            tuyaResult.text = "${l.size} appareil(s) enregistré(s) : " + l.joinToString(", ") { it.name }
        }
        wizNames.setText(prefs.wizNames)
        if (prefs.hasWiz) WizClient(prefs).devices.let { l ->
            wizResult.text = "${l.size} lampe(s) enregistrée(s) : " + l.joinToString(", ") { it.name }
        }

        fun save() {
            val u = ecoUser.text.toString().trim()
            val p = ecoPass.text.toString()
            if (u != prefs.ecoUser || p != prefs.ecoPassword) prefs.resetEcoSession()
            prefs.ecoUser = u
            prefs.ecoPassword = p
            prefs.merossEmail = merossEmail.text.toString().trim()
            prefs.merossPassword = merossPass.text.toString()
            prefs.tuyaAccessId = tuyaId.text.toString().trim()
            prefs.tuyaAccessSecret = tuyaSecret.text.toString().trim()
            prefs.tuyaRegion = tuyaRegion.text.toString().trim()
            val names = wizNames.text.toString().trim()
            if (names != prefs.wizNames) {
                prefs.wizNames = names
                if (prefs.hasWiz) WizClient(prefs).rename()
            }
        }

        fun scan(btn: Button, out: TextView, waiting: String, action: () -> String) {
            save()
            btn.isEnabled = false
            out.text = waiting
            Thread {
                val r = runCatching(action)
                runOnUiThread {
                    btn.isEnabled = true
                    out.text = r.getOrElse { "Erreur – ${it.message}" }
                }
            }.start()
        }

        merossScan.setOnClickListener {
            scan(merossScan, merossResult, "Connexion au compte puis recherche sur le Wi-Fi… (environ 15 s)") {
                MerossClient(prefs).setup()
            }
        }
        tuyaScan.setOnClickListener {
            scan(tuyaScan, tuyaResult, "Recherche des lampes Smart Life…") { SmartLifeClient(prefs).setup() }
        }
        wizScan.setOnClickListener {
            scan(wizScan, wizResult, "Recherche des lampes WiZ sur le Wi-Fi… (environ 3 s)") { WizClient(prefs).setup() }
        }

        findViewById<Button>(R.id.btn_test).setOnClickListener {
            save()
            result.text = "Test en cours…"
            Thread {
                val eco = runCatching { EcojokoClient(prefs).realtimeWatts() }
                val tempo = runCatching { TempoClient.code("today") }
                val text = buildString {
                    append("Ecojoko : ")
                    append(eco.fold({ "OK – ${Fmt.watts(it)}" }, { "erreur – ${it.message}" }))
                    append("\nTempo : ")
                    append(tempo.fold({ "OK – ${Fmt.tempoName(it)}" }, { "erreur – ${it.message}" }))
                    if (prefs.hasSmartLife) {
                        val s = runCatching { SmartLifeClient(prefs).states() }
                        append("\nSmart Life : ")
                        append(s.fold({ "OK – ${it.size} appareil(s)" }, { "erreur – ${it.message}" }))
                    }
                    if (prefs.hasWiz) {
                        val s = runCatching { WizClient(prefs).states() }
                        append("\nWiZ : ")
                        append(s.fold({ "OK – ${it.size} lampe(s) répondent" }, { "erreur – ${it.message}" }))
                    }
                }
                runOnUiThread { result.text = text }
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
