package fr.solarpa.app

import android.content.Context

class Prefs(context: Context) {
    private val sp = context.getSharedPreferences("solarpa", Context.MODE_PRIVATE)

    private fun str(key: String) = sp.getString(key, "") ?: ""
    private fun put(key: String, value: String?) = sp.edit().putString(key, value).apply()

    var ecoUser: String get() = str("eco_user"); set(v) = put("eco_user", v)
    var ecoPassword: String get() = str("eco_pass"); set(v) = put("eco_pass", v)
    var ecoCookie: String? get() = sp.getString("eco_cookie", null); set(v) = put("eco_cookie", v)
    var ecoGateway: String? get() = sp.getString("eco_gw", null); set(v) = put("eco_gw", v)
    var ecoPowerMeter: String? get() = sp.getString("eco_pm", null); set(v) = put("eco_pm", v)

    val isConfigured: Boolean get() = ecoUser.isNotBlank() && ecoPassword.isNotBlank()

    /** Identifiants changés : on oublie la session et le boîtier Ecojoko mémorisés. */
    fun resetEcoSession() {
        ecoCookie = null; ecoGateway = null; ecoPowerMeter = null
    }
}
