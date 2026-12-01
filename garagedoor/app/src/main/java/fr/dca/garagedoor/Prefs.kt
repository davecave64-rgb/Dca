package fr.dca.garagedoor

import android.content.Context

class Prefs(context: Context) {
    init { MerossClient.appContext = context.applicationContext }

    private val sp = context.getSharedPreferences("garagedoor", Context.MODE_PRIVATE)

    private fun str(key: String) = sp.getString(key, "") ?: ""
    private fun put(key: String, value: String?) = sp.edit().putString(key, value).apply()

    var merossEmail: String get() = str("meross_email"); set(v) = put("meross_email", v)
    var merossPassword: String get() = str("meross_pass"); set(v) = put("meross_pass", v)
    var merossUserId: String get() = str("meross_userid"); set(v) = put("meross_userid", v)
    var merossKey: String get() = str("meross_key"); set(v) = put("meross_key", v)
    var merossDevicesJson: String get() = str("meross_devices"); set(v) = put("meross_devices", v)

    /** La porte de garage trouvée (la première), ou null si pas encore configuré. */
    val garage: MerossDevice?
        get() = if (merossKey.isBlank()) null
                else MerossClient(this).devices.firstOrNull { it.garage }
}
