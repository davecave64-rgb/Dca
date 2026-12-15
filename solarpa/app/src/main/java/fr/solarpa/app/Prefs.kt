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

    // Meross (compte utilisé une fois pour la clé, puis pilotage local)
    var merossEmail: String get() = str("meross_email"); set(v) = put("meross_email", v)
    var merossPassword: String get() = str("meross_pass"); set(v) = put("meross_pass", v)
    var merossKey: String get() = str("meross_key"); set(v) = put("meross_key", v)
    var merossDevicesJson: String get() = str("meross_devices"); set(v) = put("meross_devices", v)

    // Smart Life (projet cloud Tuya)
    var tuyaAccessId: String get() = str("tuya_id"); set(v) = put("tuya_id", v)
    var tuyaAccessSecret: String get() = str("tuya_secret"); set(v) = put("tuya_secret", v)
    var tuyaRegion: String get() = str("tuya_region").ifBlank { "eu" }; set(v) = put("tuya_region", v)
    var tuyaDevicesJson: String get() = str("tuya_devices"); set(v) = put("tuya_devices", v)

    // WiZ (local, Wi-Fi maison)
    var wizNames: String get() = str("wiz_names"); set(v) = put("wiz_names", v)
    var wizDevicesJson: String get() = str("wiz_devices"); set(v) = put("wiz_devices", v)

    val isConfigured: Boolean get() = ecoUser.isNotBlank() && ecoPassword.isNotBlank()

    val hasMeross: Boolean get() = merossKey.isNotBlank() && merossDevicesJson.length > 2
    val hasSmartLife: Boolean
        get() = tuyaAccessId.isNotBlank() && tuyaAccessSecret.isNotBlank() && tuyaDevicesJson.length > 2
    val hasWiz: Boolean get() = wizDevicesJson.length > 2

    /** Identifiants changés : on oublie la session et le boîtier Ecojoko mémorisés. */
    fun resetEcoSession() {
        ecoCookie = null; ecoGateway = null; ecoPowerMeter = null
    }
}
