package fr.solarpa.app

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.security.MessageDigest
import java.util.Locale
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** Une lampe / prise Smart Life pilotable (marche/arrêt). */
data class SmartLifeDevice(val id: String, val name: String, val code: String) {
    fun toJson(): JSONObject = JSONObject().put("id", id).put("name", name).put("code", code)

    companion object {
        fun listFromJson(s: String): List<SmartLifeDevice> =
            if (s.isBlank()) emptyList()
            else JSONArray(s).let { a ->
                (0 until a.length()).map {
                    val o = a.getJSONObject(it)
                    SmartLifeDevice(o.getString("id"), o.optString("name", "Lampe"), o.getString("code"))
                }
            }

        fun listToJson(l: List<SmartLifeDevice>): String =
            JSONArray().also { a -> l.forEach { a.put(it.toJson()) } }.toString()
    }
}

/**
 * Smart Life via l'API cloud officielle Tuya (platform.tuya.com).
 * Il faut un projet cloud relié à l'appli Smart Life, son Access ID et son Access Secret.
 * Signature HMAC-SHA256 selon la doc Tuya (même algorithme que tinytuya).
 */
class SmartLifeClient(private val prefs: Prefs) {

    private val host: String
        get() = when (prefs.tuyaRegion.trim().lowercase(Locale.ROOT)) {
            "eu-west", "weu", "europe-ouest" -> "https://openapi-weaz.tuyaeu.com"
            "us" -> "https://openapi.tuyaus.com"
            "us-east", "eus" -> "https://openapi-ueaz.tuyaus.com"
            "cn" -> "https://openapi.tuyacn.com"
            "in" -> "https://openapi.tuyain.com"
            "sg" -> "https://openapi-sg.iotbing.com"
            else -> "https://openapi.tuyaeu.com"          // Central Europe (par défaut)
        }

    val devices: List<SmartLifeDevice> get() = SmartLifeDevice.listFromJson(prefs.tuyaDevicesJson)

    /** Récupère la liste des lampes/prises et l'enregistre. Renvoie un résumé lisible. */
    fun setup(): String {
        val found = ArrayList<SmartLifeDevice>()
        var lastRowKey: String? = null
        do {
            val query = sortedMapOf("size" to "50")
            lastRowKey?.let { query["last_row_key"] = it }
            val res = call("GET", "/v1.0/iot-01/associated-users/devices", query)
                .getJSONObject("result")
            val arr = res.optJSONArray("devices") ?: JSONArray()
            for (i in 0 until arr.length()) {
                val d = arr.getJSONObject(i)
                val code = switchCode(d.optJSONArray("status")) ?: continue
                found += SmartLifeDevice(d.getString("id"), d.optString("name", "Lampe"), code)
            }
            lastRowKey = res.optString("last_row_key").takeIf { res.optBoolean("has_more") && it.isNotBlank() }
        } while (lastRowKey != null)

        found.sortBy { it.name.lowercase(Locale.ROOT) }
        prefs.tuyaDevicesJson = SmartLifeDevice.listToJson(found)
        return if (found.isEmpty())
            "Aucune lampe trouvée. Vérifie que ton appli Smart Life est bien reliée au projet (Devices › Link App Account)."
        else "${found.size} appareil(s) trouvé(s) :\n" + found.joinToString("\n") { "• ${it.name}" }
    }

    /** État marche/arrêt de toutes les lampes, en un seul appel. id → allumée ? */
    fun states(): Map<String, Boolean> {
        val list = devices
        if (list.isEmpty()) return emptyMap()
        val out = HashMap<String, Boolean>()
        // l'API accepte jusqu'à 20 identifiants par appel
        for (chunk in list.chunked(20)) {
            val res = call("GET", "/v1.0/iot-03/devices/status",
                sortedMapOf("device_ids" to chunk.joinToString(",") { it.id }))
            val arr = res.optJSONArray("result") ?: JSONArray()
            for (i in 0 until arr.length()) {
                val d = arr.getJSONObject(i)
                val dev = chunk.firstOrNull { it.id == d.optString("id") } ?: continue
                val st = d.optJSONArray("status") ?: continue
                for (j in 0 until st.length()) {
                    val s = st.getJSONObject(j)
                    if (s.optString("code") == dev.code) out[dev.id] = s.optBoolean("value", false)
                }
            }
        }
        return out
    }

    fun set(d: SmartLifeDevice, on: Boolean) {
        val body = JSONObject().put("commands", JSONArray().put(
            JSONObject().put("code", d.code).put("value", on)))
        call("POST", "/v1.0/iot-03/devices/${d.id}/commands", null, body.toString())
    }

    // ------------------------------------------------------------------ bas niveau

    private fun switchCode(status: JSONArray?): String? {
        if (status == null) return null
        val codes = (0 until status.length()).map { status.getJSONObject(it).optString("code") }
        return listOf("switch_led", "switch_1", "switch", "switch_led_1").firstOrNull { it in codes }
    }

    private fun token(): String {
        val now = System.currentTimeMillis()
        cachedToken?.let { (tok, exp, key) ->
            if (now < exp && key == prefs.tuyaAccessId) return tok
        }
        val res = request("GET", "/v1.0/token", sortedMapOf("grant_type" to "1"), null, null)
        val r = res.getJSONObject("result")
        val tok = r.getString("access_token")
        val exp = now + (r.optLong("expire_time", 7200) - 60) * 1000
        cachedToken = Triple(tok, exp, prefs.tuyaAccessId)
        return tok
    }

    private fun call(method: String, path: String, query: Map<String, String>?, body: String? = null): JSONObject =
        try {
            request(method, path, query, body, token())
        } catch (e: TokenExpired) {
            cachedToken = null
            request(method, path, query, body, token())
        }

    private class TokenExpired : IOException("jeton expiré")

    private fun request(method: String, path: String, query: Map<String, String>?, body: String?, token: String?): JSONObject {
        val id = prefs.tuyaAccessId.trim()
        val secret = prefs.tuyaAccessSecret.trim()
        if (id.isBlank() || secret.isBlank()) throw IOException("Access ID / Secret Smart Life manquants")

        val qs = query?.entries?.sortedBy { it.key }?.joinToString("&") { "${it.key}=${it.value}" }
        val urlPath = if (qs.isNullOrEmpty()) path else "$path?$qs"
        val t = System.currentTimeMillis().toString()
        val stringToSign = method + "\n" + sha256(body ?: "") + "\n" + "\n" + urlPath
        val sign = hmac(id + (token ?: "") + t + stringToSign, secret)

        val headers = HashMap<String, String>().apply {
            put("client_id", id)
            put("sign", sign)
            put("t", t)
            put("sign_method", "HMAC-SHA256")
            if (token != null) put("access_token", token)
        }
        val res = Http.request(host + urlPath, method, body,
            if (body != null) "application/json" else null, headers = headers)
        if (res.code != 200) throw IOException("Smart Life HTTP ${res.code}")
        val json = JSONObject(res.body)
        if (!json.optBoolean("success", false)) {
            val code = json.optInt("code")
            val msg = json.optString("msg")
            throw when (code) {
                1010, 1011 -> TokenExpired()
                1004 -> IOException("Smart Life : Access ID ou Secret incorrect")
                1106 -> IOException("Smart Life : accès refusé à cet appareil")
                28841002 -> IOException("Smart Life : abonnement IoT Core expiré, prolonge-le sur platform.tuya.com")
                28841101, 28841105 -> IOException("Smart Life : service API non autorisé dans le projet (IoT Core)")
                else -> IOException("Smart Life : $msg ($code)")
            }
        }
        return json
    }

    companion object {
        @Volatile private var cachedToken: Triple<String, Long, String>? = null

        private fun sha256(s: String): String =
            MessageDigest.getInstance("SHA-256").digest(s.toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }

        private fun hmac(s: String, key: String): String {
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(SecretKeySpec(key.toByteArray(Charsets.UTF_8), "HmacSHA256"))
            return mac.doFinal(s.toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02X".format(it) }
        }
    }
}
