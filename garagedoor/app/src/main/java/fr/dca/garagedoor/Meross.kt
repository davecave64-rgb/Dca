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
    /** Serveur MQTT Meross de l'appareil (pilotage hors de la maison). */
    val domain: String = "",
) {
    fun toJson(): JSONObject = JSONObject()
        .put("uuid", uuid).put("name", name).put("ip", ip).put("garage", garage).put("domain", domain)

    companion object {
        fun fromJson(o: JSONObject) = MerossDevice(
            o.getString("uuid"), o.optString("name", "Meross"),
            o.optString("ip", ""), o.optBoolean("garage", false), o.optString("domain", ""),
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

    private data class CloudDevice(val uuid: String, val name: String, val type: String, val domain: String)

    /**
     * Connexion au compte + recherche des appareils sur le Wi-Fi.
     * Enregistre la clé et la liste dans les préférences. Renvoie un résumé lisible.
     */
    fun setup(): String {
        if (prefs.merossEmail.isBlank() || prefs.merossPassword.isBlank())
            throw IOException("E-mail et mot de passe Meross requis")

        val (key, cloud) = loginAndList()
        prefs.merossKey = key

        // Sur le Wi-Fi de la maison, on note aussi l'adresse IP (pilotage local plus rapide)
        val local = if (localPrefix() != null) runCatching { discover(key, cloud) }.getOrDefault(emptyList())
                    else emptyList()
        val all = cloud.map { c ->
            val l = local.firstOrNull { it.uuid.equals(c.uuid, ignoreCase = true) }
            MerossDevice(c.uuid, c.name, l?.ip ?: "",
                l?.garage ?: c.type.lowercase().startsWith("msg"), c.domain)
        }
        prefs.merossDevicesJson = MerossDevice.listToJson(all)

        val garages = all.filter { it.garage }
        return buildString {
            if (garages.isEmpty()) append("Aucune porte de garage sur ce compte Meross.")
            else garages.forEach {
                append("• ${it.name}")
                append(if (it.ip.isNotBlank()) " – Wi-Fi ${it.ip} + cloud" else " – cloud (pas vue sur ce Wi-Fi)")
                append("\n")
            }
        }.trim()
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
        prefs.merossUserId = data.optString("userid")
        data.optString("domain").takeIf { it.isNotBlank() }?.let {
            domain = if (it.startsWith("http")) it else "https://$it"
        }

        val list = try {
            val devRes = cloudPost(domain, "/v1/Device/devList", JSONObject(), token)
            val arr = devRes.optJSONArray("data") ?: JSONArray()
            (0 until arr.length()).map {
                val d = arr.getJSONObject(it)
                CloudDevice(d.getString("uuid"), d.optString("devName", "Meross"),
                    d.optString("deviceType", ""),
                    d.optString("domain").ifBlank { d.optString("reservedDomain") })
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
        val candidates = ifaces.filter { it.isUp && !it.isLoopback && it.name.startsWith("wlan") }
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

    /**
     * Envoie un message à l'appareil : en direct sur le Wi-Fi si possible,
     * sinon par le cloud Meross (MQTT), ce qui marche de partout.
     */
    private fun request(d: MerossDevice, method: String, namespace: String, payload: JSONObject): JSONObject {
        val key = key()
        val now = System.currentTimeMillis()
        if (d.ip.isNotBlank() && now > localBlockedUntil) {
            try {
                return call(d.ip, key, method, namespace, payload, 800, 3_000).also { lastRoute = "Wi-Fi maison" }
            } catch (e: IOException) {
                if (e.message == "clé refusée") throw e
                localBlockedUntil = now + 60_000   // hors Wi-Fi : on passe par le cloud pendant 1 min
            } catch (e: Exception) {
                localBlockedUntil = now + 60_000
            }
        }
        if (prefs.merossUserId.isBlank() || d.domain.isBlank())
            throw IOException("Relance la recherche dans ⚙ pour activer le pilotage à distance")
        return MerossCloud.request(prefs.merossUserId, key, d.domain, d.uuid, method, namespace, payload)
            .also { lastRoute = "cloud Meross" }
    }

    /** Porte de garage : ouverte ? */
    fun isOn(d: MerossDevice): Boolean {
        val all = request(d, "GET", "Appliance.System.All", JSONObject()).getJSONObject("all")
        val digest = all.getJSONObject("digest")
        if (d.garage) {
            val doors = digest.optJSONArray("garageDoor") ?: throw IOException("état inconnu")
            val door = doors.getJSONObject(0)
            val open = door.optInt("open", 0) == 1
            appContext?.let { GarageLog.record(it, open, door.optLong("lmTime", 0L).takeIf { s -> s > 0 }) }
            return open
        }
        val tx = digest.opt("togglex")
        return when (tx) {
            is JSONArray -> (0 until tx.length()).map { tx.getJSONObject(it) }
                .firstOrNull { it.optInt("channel", 0) == 0 }?.optInt("onoff", 0) == 1
            is JSONObject -> tx.optInt("onoff", 0) == 1
            else -> throw IOException("état inconnu")
        }
    }

    /** Porte de garage : ouvrir (true) / fermer (false). */
    fun set(d: MerossDevice, on: Boolean) {
        if (d.garage) {
            request(d, "SET", "Appliance.GarageDoor.State", JSONObject().put("state",
                JSONObject().put("channel", 0).put("open", if (on) 1 else 0).put("uuid", d.uuid)))
        } else {
            request(d, "SET", "Appliance.Control.ToggleX", JSONObject().put("togglex",
                JSONObject().put("channel", 0).put("onoff", if (on) 1 else 0)))
        }
    }

    companion object {
        @Volatile private var localBlockedUntil = 0L
        /** Pour le journal des événements (renseigné au démarrage de l'appli). */
        @Volatile var appContext: android.content.Context? = null
        /** Dernier chemin utilisé : "Wi-Fi maison" ou "cloud Meross". */
        @Volatile var lastRoute: String = ""
        private const val SECRET = "23x17ahWarFH6w29"
        private val rnd = SecureRandom()
        private const val ALNUM = "ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789"

        fun md5(s: String): String =
            MessageDigest.getInstance("MD5").digest(s.toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }

        private fun randomAlnum(n: Int) = buildString { repeat(n) { append(ALNUM[rnd.nextInt(ALNUM.length)]) } }
    }
}
