package fr.dca.garagedoor

import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.Inet4Address
import java.net.NetworkInterface
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Un appareil Meross trouvé sur le Wi-Fi de la maison. */
data class MerossDevice(
    val uuid: String,
    val name: String,
    val ip: String,
    val garage: Boolean,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("uuid", uuid).put("name", name).put("ip", ip).put("garage", garage)

    companion object {
        fun fromJson(o: JSONObject) = MerossDevice(
            o.getString("uuid"), o.optString("name", "Meross"),
            o.getString("ip"), o.optBoolean("garage", false),
        )

        fun listFromJson(s: String): List<MerossDevice> =
            if (s.isBlank()) emptyList()
            else JSONArray(s).let { a -> (0 until a.length()).map { fromJson(a.getJSONObject(it)) } }

        fun listToJson(l: List<MerossDevice>): String =
            JSONArray().also { a -> l.forEach { a.put(it.toJson()) } }.toString()
    }
}

/**
 * Pilotage Meross EN LOCAL (Wi-Fi de la maison uniquement).
 *
 * Le compte Meross sert une seule fois : récupérer la clé qui signe les messages
 * et la liste des appareils (noms). Ensuite tout passe en direct sur le réseau local
 * par http://IP/config, comme le fait l'appli Meross.
 * API non officielle (même protocole que meross_iot / meross_lan).
 */
class MerossClient(private val prefs: Prefs) {

    // ---------------------------------------------------------------- compte

    private data class CloudDevice(val uuid: String, val name: String, val type: String)

    /**
     * Connexion au compte + recherche des appareils sur le Wi-Fi.
     * Enregistre la clé et la liste dans les préférences. Renvoie un résumé lisible.
     */
    fun setup(): String {
        if (prefs.merossEmail.isBlank() || prefs.merossPassword.isBlank())
            throw IOException("E-mail et mot de passe Meross requis")

        val (key, cloud) = loginAndList()
        prefs.merossKey = key

        val found = discover(key, cloud)
        prefs.merossDevicesJson = MerossDevice.listToJson(found)

        return buildString {
            if (found.isEmpty()) append("Aucun appareil Meross trouvé sur ce Wi-Fi.")
            else {
                append("${found.size} appareil(s) trouvé(s) :")
                found.forEach { append("\n• ${it.name}" + if (it.garage) " (porte de garage)" else "") }
            }
            val missing = cloud.filter { c -> found.none { it.uuid == c.uuid } }
            if (missing.isNotEmpty()) {
                append("\nNon trouvé(s) sur le Wi-Fi :")
                missing.forEach { append("\n• ${it.name}") }
            }
        }
    }

    private fun loginAndList(): Pair<String, List<CloudDevice>> {
        val login = JSONObject()
            .put("email", prefs.merossEmail.trim())
            .put("password", md5(prefs.merossPassword))
            .put("accountCountryCode", "fr")
            .put("encryption", 1)
            .put("agree", 0)
            .put("mobileInfo", JSONObject()
                .put("deviceModel", android.os.Build.MODEL ?: "Android")
                .put("mobileOsVersion", android.os.Build.VERSION.RELEASE ?: "")
                .put("mobileOs", "Android")
                .put("uuid", UUID.randomUUID().toString())
                .put("carrier", ""))

        var domain = "https://iotx-eu.meross.com"
        var res = cloudPost(domain, "/v1/Auth/signIn", login, null)
        if (res.optInt("apiStatus") == 1030) {
            // Compte rattaché à une autre région : Meross indique le bon serveur
            domain = res.getJSONObject("data").getString("domain")
            if (!domain.startsWith("http")) domain = "https://$domain"
            res = cloudPost(domain, "/v1/Auth/signIn", login, null)
        }
        val data = cloudData(res)
        val token = data.getString("token")
        val key = data.getString("key")
        data.optString("domain").takeIf { it.isNotBlank() }?.let {
            domain = if (it.startsWith("http")) it else "https://$it"
        }

        val list = try {
            val devRes = cloudPost(domain, "/v1/Device/devList", JSONObject(), token)
            val arr = devRes.optJSONArray("data") ?: JSONArray()
            (0 until arr.length()).map {
                val d = arr.getJSONObject(it)
                CloudDevice(d.getString("uuid"), d.optString("devName", "Meross"),
                    d.optString("deviceType", ""))
            }
        } finally {
            // On rend le jeton tout de suite : Meross bloque les comptes qui en accumulent
            runCatching { cloudPost(domain, "/v1/Profile/logout", JSONObject(), token) }
        }
        return key to list
    }

    private fun cloudData(res: JSONObject): JSONObject {
        return when (val s = res.optInt("apiStatus", -1)) {
            0 -> res.getJSONObject("data")
            1000, 1001, 1002, 1004, 1008 -> throw IOException("Meross : e-mail ou mot de passe incorrect")
            1033 -> throw IOException("Meross : ton compte demande un code de double authentification (MFA), désactive-la dans l'appli Meross le temps de la recherche")
            1035 -> throw IOException("Meross : compte temporairement bloqué, réessaie plus tard")
            1301 -> throw IOException("Meross : trop de connexions, réessaie plus tard")
            else -> throw IOException("Meross : erreur $s ${res.optString("info")}")
        }
    }

    private fun cloudPost(domain: String, path: String, params: JSONObject, token: String?): JSONObject {
        val encoded = Base64.encodeToString(params.toString().toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        val nonce = randomAlnum(16)
        val ts = System.currentTimeMillis()
        val body = JSONObject()
            .put("params", encoded)
            .put("sign", md5(SECRET + ts + nonce + encoded))
            .put("timestamp", ts)
            .put("nonce", nonce)
        val headers = mapOf(
            "Authorization" to (if (token == null) "Basic" else "Basic $token"),
            "vender" to "meross",
            "AppVersion" to "0.4.10.4",
            "AppType" to "MerossIOT",
            "AppLanguage" to "EN",
        )
        val res = Http.request(domain + path, "POST", body.toString(), "application/json", headers = headers)
        if (res.code != 200) throw IOException("Meross HTTP ${res.code}")
        return JSONObject(res.body)
    }

    // ---------------------------------------------------------------- réseau local

    /** Parcourt le sous-réseau du Wi-Fi (x.y.z.1 à 254) pour retrouver les appareils. */
    private fun discover(key: String, cloud: List<CloudDevice>): List<MerossDevice> {
        val prefix = localPrefix() ?: throw IOException("Connecte-toi au Wi-Fi de la maison pour la recherche")
        val pool = Executors.newFixedThreadPool(48)
        try {
            val jobs = (1..254).map { i ->
                pool.submit(Callable {
                    val ip = "$prefix.$i"
                    runCatching {
                        val all = call(ip, key, "GET", "Appliance.System.All", JSONObject(), 700, 1500)
                            .getJSONObject("all")
                        val uuid = all.getJSONObject("system").getJSONObject("hardware").getString("uuid")
                        val c = cloud.firstOrNull { it.uuid.equals(uuid, ignoreCase = true) }
                        val garage = all.optJSONObject("digest")?.has("garageDoor") == true ||
                            c?.type?.lowercase()?.startsWith("msg") == true
                        MerossDevice(uuid, c?.name ?: "Meross ${uuid.takeLast(4)}", ip, garage)
                    }.getOrNull()
                })
            }
            return jobs.mapNotNull { runCatching { it.get(10, TimeUnit.SECONDS) }.getOrNull() }
                .sortedWith(compareByDescending<MerossDevice> { it.garage }.thenBy { it.name })
        } finally {
            pool.shutdownNow()
        }
    }

    private fun localPrefix(): String? {
        val ifaces = NetworkInterface.getNetworkInterfaces()?.toList() ?: return null
        val candidates = ifaces.filter { it.isUp && !it.isLoopback }
            .sortedByDescending { it.name.startsWith("wlan") }
        for (nif in candidates) for (addr in nif.inetAddresses.toList()) {
            if (addr is Inet4Address && addr.isSiteLocalAddress)
                return addr.hostAddress?.substringBeforeLast('.')
        }
        return null
    }

    /** Envoie un message signé à l'appareil et renvoie son "payload". */
    private fun call(
        ip: String, key: String, method: String, namespace: String, payload: JSONObject,
        connectMs: Int = 2_000, readMs: Int = 4_000,
    ): JSONObject {
        val messageId = md5(randomAlnum(16))
        val ts = System.currentTimeMillis() / 1000
        val msg = JSONObject()
            .put("header", JSONObject()
                .put("from", "http://$ip/config")
                .put("messageId", messageId)
                .put("method", method)
                .put("namespace", namespace)
                .put("payloadVersion", 1)
                .put("sign", md5(messageId + key + ts))
                .put("timestamp", ts)
                .put("triggerSrc", "Android"))
            .put("payload", payload)
        val res = Http.request("http://$ip/config", "POST", msg.toString(), "application/json",
            connectTimeoutMs = connectMs, readTimeoutMs = readMs)
        if (res.code != 200) throw IOException("HTTP ${res.code}")
        val json = JSONObject(res.body)
        val header = json.optJSONObject("header")
        if (header?.optString("method") == "ERROR") {
            val err = json.optJSONObject("payload")?.optJSONObject("error")
            throw IOException(if (err?.optInt("code") == 5001) "clé refusée" else "erreur ${err ?: ""}")
        }
        return json.getJSONObject("payload")
    }

    // ---------------------------------------------------------------- commandes

    val devices: List<MerossDevice> get() = MerossDevice.listFromJson(prefs.merossDevicesJson)

    private fun key(): String = prefs.merossKey.ifBlank { throw IOException("Lance la recherche Meross dans ⚙") }

    /** Lampe/prise : allumée ? Porte de garage : ouverte ? */
    fun isOn(d: MerossDevice): Boolean {
        val digest = try {
            call(d.ip, key(), "GET", "Appliance.System.All", JSONObject())
                .getJSONObject("all").getJSONObject("digest")
        } catch (e: IOException) {
            throw IOException(e.message?.takeIf { it == "clé refusée" } ?: "injoignable")
        } catch (e: Exception) {
            throw IOException("injoignable")
        }
        if (d.garage) {
            val doors = digest.optJSONArray("garageDoor") ?: throw IOException("état inconnu")
            return doors.getJSONObject(0).optInt("open", 0) == 1
        }
        val tx = digest.opt("togglex")
        return when (tx) {
            is JSONArray -> {
                val ch0 = (0 until tx.length()).map { tx.getJSONObject(it) }
                    .firstOrNull { it.optInt("channel", 0) == 0 } ?: tx.getJSONObject(0)
                ch0.optInt("onoff", 0) == 1
            }
            is JSONObject -> tx.optInt("onoff", 0) == 1
            else -> throw IOException("état inconnu")
        }
    }

    /** Lampe/prise : allumer/éteindre. Porte de garage : ouvrir (true) / fermer (false). */
    fun set(d: MerossDevice, on: Boolean) {
        try {
            if (d.garage) {
                call(d.ip, key(), "SET", "Appliance.GarageDoor.State", JSONObject().put("state",
                    JSONObject().put("channel", 0).put("open", if (on) 1 else 0).put("uuid", d.uuid)))
            } else {
                call(d.ip, key(), "SET", "Appliance.Control.ToggleX", JSONObject().put("togglex",
                    JSONObject().put("channel", 0).put("onoff", if (on) 1 else 0)))
            }
        } catch (e: IOException) {
            throw IOException(e.message?.takeIf { it == "clé refusée" } ?: "injoignable")
        } catch (e: Exception) {
            throw IOException("injoignable")
        }
    }

    companion object {
        private const val SECRET = "23x17ahWarFH6w29"
        private val rnd = SecureRandom()
        private const val ALNUM = "ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789"

        fun md5(s: String): String =
            MessageDigest.getInstance("MD5").digest(s.toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }

        private fun randomAlnum(n: Int) = buildString { repeat(n) { append(ALNUM[rnd.nextInt(ALNUM.length)]) } }
    }
}
