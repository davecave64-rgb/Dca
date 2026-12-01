package fr.dca.garagedoor

import android.app.Activity
import android.os.Bundle
import android.widget.Button
import android.widget.EditText
import android.widget.TextView

/** Compte Meross + recherche de la porte de garage sur le Wi-Fi. */
class SettingsActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)
        val prefs = Prefs(this)
        val email = findViewById<EditText>(R.id.email)
        val password = findViewById<EditText>(R.id.password)
        val scan = findViewById<Button>(R.id.btn_scan)
        val result = findViewById<TextView>(R.id.result)

        email.setText(prefs.merossEmail)
        password.setText(prefs.merossPassword)
        prefs.garage?.let { result.text = "Porte enregistrée : ${it.name} (${it.ip})" }

        scan.setOnClickListener {
            prefs.merossEmail = email.text.toString().trim()
            prefs.merossPassword = password.text.toString()
            scan.isEnabled = false
            result.text = "Connexion au compte puis recherche sur le Wi-Fi… (environ 15 s)"
            Thread {
                val r = runCatching { MerossClient(prefs).setup() }
                runOnUiThread {
                    scan.isEnabled = true
                    val g = prefs.garage
                    result.text = r.fold(
                        { if (g != null) "✅ Porte trouvée : ${g.name}\n\n$it" else "Aucune porte de garage trouvée.\n\n$it" },
                        { "Erreur – ${it.message}" })
                    if (r.isSuccess && g != null) {
                        scan.postDelayed({ finish() }, 1500)
                    }
                }
            }.start()
        }
    }
}
