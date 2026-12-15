package fr.solarpa.app

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.SocketTimeoutException

/** Une lampe WiZ : adresse MAC (fixe), IP (peut changer), nom affiché. */
data class WizDevice(val mac: String, val ip: String, val name: String) {
    fun toJson(): JSONObject = JSONObject().put("mac", mac).put("ip", ip).put("name", name)

    companion object {
        fun listFromJson(s: String): List<WizDevice> = runCatching {
            val a = JSONArray(s)
            (0 until a.length()).map { i ->
                val o = a.getJSONObject(i)
                WizDevice(o.getString("mac"), o.getString("ip"), o.optString("name", "WiZ"))
            }
        }.getOrDefault(emptyList())

        fun listToJson(l: List<WizDevice>): String = JSONArray().apply { l.forEach { put(it.toJson()) } }.toString()
    }
}

/**
 * Lampes WiZ en direct sur le Wi-Fi de la maison (protocole local UDP, port 38899, sans compte).
 * Les noms donnés dans l'appli WiZ restent dans le cloud WiZ : on les saisit dans les réglages.
 */
class WizClient(private val prefs: Prefs) {

    val devices: List<WizDevice> get() = WizDevice.listFromJson(prefs.wizDevicesJson)

    /** Cherche les lampes sur le Wi-Fi et les enregistre. Renvoie un résumé lisible. */
    fun setup(): String {
        val found = discover()
        if (found.isEmpty()) throw IOException("aucune lampe WiZ trouvée sur ce Wi-Fi")
        val names = prefs.wizNames.split(',').map { it.trim() }
        val old = devices.associateBy { it.mac }
        val list = found.entries.sortedBy { it.key }.mapIndexed { i, (mac, ip) ->
            val name = names.getOrNull(i)?.ifBlank { null } ?: old[mac]?.name ?: "Lampe ${i + 1}"
            WizDevice(mac, ip, name)
        }
        prefs.wizDevicesJson = WizDevice.listToJson(list)
        return "${list.size} lampe(s) WiZ trouvée(s) : " + list.joinToString(", ") { it.name }
    }

    /** Renomme les lampes déjà trouvées (ordre de la liste). */
    fun rename() {
        val names = prefs.wizNames.split(',').map { it.trim() }
        val list = devices.mapIndexed { i, d -> d.copy(name = names.getOrNull(i)?.ifBlank { null } ?: d.name) }
        prefs.wizDevicesJson = WizDevice.listToJson(list)
    }

    /** État (allumée ou non) de chaque lampe, par adresse MAC. Retrouve les IP qui ont changé. */
    fun states(): Map<String, Boolean> {
        val out = HashMap<String, Boolean>()
        var missing = false
        for (d in devices) {
            val r = runCatching { send(d.ip, JSONObject().put("method", "getPilot").put("params", JSONObject())) }
            r.getOrNull()?.optJSONObject("result")?.let { out[d.mac] = it.optBoolean("state") }
                ?: run { missing = true }
        }
        if (missing) {
            // une lampe a peut-être changé d'adresse : on la recherche et on met à jour
            val found = runCatching { discover() }.getOrDefault(emptyMap())
            if (found.isNotEmpty()) {
                prefs.wizDevicesJson = WizDevice.listToJson(devices.map { d -> found[d.mac]?.let { d.copy(ip = it) } ?: d })
                for (d in devices) if (d.mac !in out) runCatching {
                    send(d.ip, JSONObject().put("method", "getPilot").put("params", JSONObject()))
                        .optJSONObject("result")?.let { out[d.mac] = it.optBoolean("state") }
                }
            }
            if (out.isEmpty() && devices.isNotEmpty()) throw IOException("lampes injoignables (Wi-Fi maison ?)")
        }
        return out
    }

    fun set(d: WizDevice, on: Boolean) {
        val ip = devices.firstOrNull { it.mac == d.mac }?.ip ?: d.ip
        val res = send(ip, JSONObject().put("method", "setPilot").put("params", JSONObject().put("state", on)))
        if (res.has("error")) throw IOException("WiZ : ${res.optJSONObject("error")?.optString("message")}")
    }

    // ---------------------------------------------------------------- UDP

    private fun send(ip: String, msg: JSONObject, timeoutMs: Int = 1500, tries: Int = 3): JSONObject {
        DatagramSocket().use { sock ->
            sock.soTimeout = timeoutMs
            val data = msg.toString().toByteArray()
            val addr = InetAddress.getByName(ip)
            repeat(tries) {
                sock.send(DatagramPacket(data, data.size, addr, PORT))
                val buf = ByteArray(2048)
                val p = DatagramPacket(buf, buf.size)
                try {
                    sock.receive(p)
                    return JSONObject(String(p.data, 0, p.length))
                } catch (_: SocketTimeoutException) { }
            }
        }
        throw IOException("pas de réponse")
    }

    /** Diffuse un getPilot sur le Wi-Fi et collecte les réponses pendant ~3 s : MAC → IP. */
    private fun discover(): Map<String, String> {
        val targets = broadcastAddresses()
        if (targets.isEmpty()) throw IOException("connecte-toi au Wi-Fi de la maison pour la recherche")
        val found = HashMap<String, String>()
        DatagramSocket().use { sock ->
            sock.broadcast = true
            sock.soTimeout = 400
            val data = JSONObject().put("method", "getPilot").put("params", JSONObject()).toString().toByteArray()
            val end = System.currentTimeMillis() + 3_000
            var lastSend = 0L
            while (System.currentTimeMillis() < end) {
                if (System.currentTimeMillis() - lastSend > 1_000) {
                    targets.forEach { runCatching { sock.send(DatagramPacket(data, data.size, it, PORT)) } }
                    lastSend = System.currentTimeMillis()
                }
                val buf = ByteArray(2048)
                val p = DatagramPacket(buf, buf.size)
                try {
                    sock.receive(p)
                    val r = runCatching { JSONObject(String(p.data, 0, p.length)) }.getOrNull() ?: continue
                    val mac = r.optJSONObject("result")?.optString("mac").orEmpty()
                    if (mac.isNotEmpty()) found[mac.lowercase()] = p.address.hostAddress ?: continue
                } catch (_: SocketTimeoutException) { }
            }
        }
        return found
    }

    private fun broadcastAddresses(): List<InetAddress> {
        val out = ArrayList<InetAddress>()
        val ifaces = NetworkInterface.getNetworkInterfaces()?.toList() ?: return out
        for (nif in ifaces) {
            if (!nif.isUp || nif.isLoopback) continue
            for (ia in nif.interfaceAddresses) {
                val a = ia.address
                if (a is Inet4Address && a.isSiteLocalAddress) ia.broadcast?.let { out += it }
            }
        }
        if (out.isNotEmpty()) out += InetAddress.getByName("255.255.255.255")
        return out.distinct()
    }

    companion object {
        private const val PORT = 38899
    }
}
