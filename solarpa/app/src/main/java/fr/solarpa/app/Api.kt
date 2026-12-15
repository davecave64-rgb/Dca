package fr.solarpa.app

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.UUID

/** Réponse HTTP minimale. */
data class HttpResult(val code: Int, val body: String, val cookies: List<String>)

object Http {
    private const val UA = "Mozilla/5.0 (compatible; SolarPa/1.0)"

    fun request(
        url: String,
        method: String = "GET",
        body: String? = null,
        contentType: String? = null,
        cookie: String? = null,
        headers: Map<String, String> = emptyMap(),
        connectTimeoutMs: Int = 10_000,
        readTimeoutMs: Int = 15_000,
    ): HttpResult {
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.requestMethod = method
            conn.connectTimeout = connectTimeoutMs
            conn.readTimeout = readTimeoutMs
            conn.instanceFollowRedirects = true
            conn.setRequestProperty("User-Agent", UA)
            conn.setRequestProperty("Accept", "application/json")
            if (contentType != null) conn.setRequestProperty("Content-Type", contentType)
            if (!cookie.isNullOrEmpty()) conn.setRequestProperty("Cookie", cookie)
            headers.forEach { (k, v) -> conn.setRequestProperty(k, v) }
            if (body != null) {
                conn.doOutput = true
                conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            }
            val code = conn.responseCode
            val stream = if (code >= 400) conn.errorStream else conn.inputStream
            val text = stream?.bufferedReader()?.use { it.readText() } ?: ""
            val cookies = conn.headerFields.entries
                .filter { it.key?.equals("Set-Cookie", ignoreCase = true) == true }
                .flatMap { it.value }
                .map { it.substringBefore(';').trim() }
                .filter { it.isNotEmpty() }
            return HttpResult(code, text, cookies)
        } finally {
            conn.disconnect()
        }
    }
}

/**
 * Client Ecojoko (API non officielle utilisée par l'appli web,
 * la même que l'intégration Home Assistant "little_monkey").
 * Renvoie la puissance réseau instantanée en W : positive = soutirage,
 * négative = injection du surplus solaire.
 */
class EcojokoClient(private val prefs: Prefs) {
    private val base = "https://service.ecojoko.com"

    fun realtimeWatts(): Double {
        if (prefs.ecoCookie.isNullOrEmpty() || prefs.ecoGateway.isNullOrEmpty()) {
            login(); loadIds()
        }
        var res = fetchRealtime()
        if (res.code == 401 || res.code == 403) {
            login(); loadIds()
            res = fetchRealtime()
        }
        if (res.code != 200) throw IOException("Ecojoko HTTP ${res.code}")
        return JSONObject(res.body).getJSONObject("real_time").getDouble("value")
    }

    /**
     * Consommation du jour en kWh (statistique de la semaine, comme l'appli Ecojoko).
     * GET …/powerstat/w/{date} : stat.data = un élément par jour de la semaine.
     */
    /** Consommation du jour (kWh) et surplus solaire injecté (kWh, null si Ecojoko ne le donne pas). */
    data class Day(val kwh: Double, val surplusKwh: Double?)

    fun todayKwh(): Double = today().kwh

    /**
     * Statistique Ecojoko : powerstat/{scale}/{date}.
     * scale = d4 (courbe du jour), w (jours de la semaine), y (mois de l'année).
     * Corps vide = période sans mesures : objet vide.
     */
    private fun stat(scale: String, date: java.time.LocalDate): JSONObject {
        if (prefs.ecoCookie.isNullOrEmpty() || prefs.ecoGateway.isNullOrEmpty()) {
            login(); loadIds()
        }
        val url = "$base/gateway/${prefs.ecoGateway}/device/${prefs.ecoPowerMeter}/powerstat/$scale/$date"
        var res = Http.request(url, cookie = prefs.ecoCookie, readTimeoutMs = 30_000)
        if (res.code == 401 || res.code == 403) {
            login(); loadIds()
            res = Http.request(url, cookie = prefs.ecoCookie, readTimeoutMs = 30_000)
        }
        if (res.code != 200) throw IOException("Ecojoko stats HTTP ${res.code}")
        if (res.body.isBlank()) return JSONObject()
        return JSONObject(res.body).optJSONObject("stat") ?: JSONObject()
    }

    /** Statistique de la semaine contenant [date] : un élément par jour. */
    private fun week(date: java.time.LocalDate): org.json.JSONArray =
        stat("w", date).optJSONArray("data") ?: org.json.JSONArray()

    /** Un point de la courbe du jour : minute de la journée, puissance (W), couleur de la plage tarifaire. */
    data class CurvePoint(val minute: Int, val watts: Double, val color: Int?)
    data class Band(val label: String, val color: Int)
    data class DayCurve(val points: List<CurvePoint>, val bands: List<Band>, val kwh: Double?, val cost: Double?)

    /** Courbe de consommation de la journée (toutes les quelques minutes), avec les plages HC/HP. */
    fun dayCurve(date: java.time.LocalDate = java.time.LocalDate.now()): DayCurve {
        val s = stat("d4", date)
        val colors = HashMap<String, Int>()
        val bands = ArrayList<Band>()
        s.optJSONArray("pricing_details")?.let { a ->
            for (i in 0 until a.length()) {
                val b = a.optJSONObject(i) ?: continue
                val c = runCatching { android.graphics.Color.parseColor(b.optString("color")) }.getOrNull() ?: continue
                colors[b.optString("id")] = c
                bands += Band(b.optString("label", b.optString("id")), c)
            }
        }
        val zone = java.time.ZoneId.systemDefault()
        val pts = ArrayList<CurvePoint>()
        val data = s.optJSONArray("data") ?: org.json.JSONArray()
        for (i in 0 until data.length()) {
            val d = data.optJSONObject(i) ?: continue
            val ms = d.optLong("time", -1)
            if (ms <= 0 || !d.has("value") || d.isNull("value")) continue
            val dt = java.time.Instant.ofEpochMilli(ms).atZone(zone)
            if (dt.toLocalDate() != date) continue
            pts += CurvePoint(dt.hour * 60 + dt.minute, d.optDouble("value", 0.0),
                colors[d.optString("pricing")])
        }
        val period = s.optJSONObject("period")
        return DayCurve(pts.sortedBy { it.minute }, bands,
            period?.optDouble("kwh")?.takeIf { !it.isNaN() },
            period?.optDouble("price")?.takeIf { !it.isNaN() })
    }

    /** Coût (€) des 12 derniers mois, mois en cours compris ; null = pas de donnée. */
    fun lastMonthsCost(n: Int = 12): List<Pair<java.time.YearMonth, Double?>> {
        val zone = java.time.ZoneId.systemDefault()
        val now = java.time.YearMonth.now()
        val first = now.minusMonths((n - 1).toLong())
        val costs = HashMap<java.time.YearMonth, Double>()
        val years = (first.year..now.year).toList()
        for (y in years) {
            val data = stat("y", java.time.LocalDate.of(y, 1, 15)).optJSONArray("data") ?: continue
            for (i in 0 until data.length()) {
                val d = data.optJSONObject(i) ?: continue
                val ms = d.optLong("time", -1)
                if (ms <= 0) continue
                val ym = java.time.YearMonth.from(java.time.Instant.ofEpochMilli(ms).atZone(zone))
                if (ym.isAfter(now)) continue
                monthCost(d)?.let { costs[ym] = it }
            }
        }
        return (0 until n).map { i -> first.plusMonths(i.toLong()).let { it to costs[it] } }
    }

    /** Coût d'un mois : somme des plages tarifaires, sinon valeur + abonnement de base. */
    private fun monthCost(d: JSONObject): Double? {
        d.optJSONArray("subconsumption")?.let { a ->
            var sum = 0.0; var any = false
            for (i in 0 until a.length()) {
                val p = a.optJSONObject(i)?.optDouble("price") ?: continue
                if (!p.isNaN()) { sum += p; any = true }
            }
            if (any) return sum
        }
        val v = d.optDouble("value").takeIf { !it.isNaN() } ?: d.optDouble("price").takeIf { !it.isNaN() } ?: return null
        val base = d.optDouble("consobase").takeIf { !it.isNaN() } ?: 0.0
        return (v + base).takeIf { it > 0 }
    }

    /** Consommation des [n] derniers jours (aujourd'hui compris), par date. */
    fun lastDays(n: Int = 10): Map<java.time.LocalDate, Day> {
        val zone = java.time.ZoneId.systemDefault()
        val today = java.time.LocalDate.now()
        val from = today.minusDays((n - 1).toLong())
        val out = HashMap<java.time.LocalDate, Day>()
        var probe = today
        while (!probe.isBefore(from.minusDays(6))) {
            val data = week(probe)
            for (i in 0 until data.length()) {
                val d = data.getJSONObject(i)
                val ms = d.optLong("time", -1)
                if (ms <= 0) continue
                val date = java.time.Instant.ofEpochMilli(ms).atZone(zone).toLocalDate()
                if (!date.isBefore(from) && !date.isAfter(today)) out[date] = dayOf(d)
            }
            probe = probe.minusDays(7)
        }
        return out
    }

    fun today(): Day {
        val today = java.time.LocalDate.now()
        val data = week(today)
        val zone = java.time.ZoneId.systemDefault()
        // l'élément dont la date est aujourd'hui, sinon celui du jour de la semaine
        for (i in 0 until data.length()) {
            val d = data.getJSONObject(i)
            val ms = d.optLong("time", -1)
            if (ms > 0 && java.time.Instant.ofEpochMilli(ms).atZone(zone).toLocalDate() == today)
                return dayOf(d)
        }
        val idx = today.dayOfWeek.value - 1
        if (idx < data.length()) return dayOf(data.getJSONObject(idx))
        throw IOException("Ecojoko : pas de données pour aujourd'hui")
    }

    private fun dayOf(d: JSONObject) = Day(
        d.optDouble("kwh", 0.0),
        if (d.has("kwh_prod")) kotlin.math.abs(d.optDouble("kwh_prod", 0.0)) else null,
    )

    private fun fetchRealtime(): HttpResult = Http.request(
        "$base/gateway/${prefs.ecoGateway}/device/${prefs.ecoPowerMeter}/realtime_conso",
        cookie = prefs.ecoCookie,
    )

    private fun login() {
        if (prefs.ecoUser.isBlank() || prefs.ecoPassword.isBlank())
            throw IOException("Identifiants Ecojoko manquants")
        val payload = JSONObject().put("l", prefs.ecoUser).put("p", prefs.ecoPassword).toString()
        val res = Http.request("$base/login", "POST", payload, "application/json")
        if (res.code == 401 || res.code == 403) throw IOException("Ecojoko : identifiants refusés")
        if (res.code >= 400) throw IOException("Ecojoko login HTTP ${res.code}")
        if (res.cookies.isEmpty()) throw IOException("Ecojoko : pas de session reçue")
        prefs.ecoCookie = res.cookies.joinToString("; ")
    }

    private fun loadIds() {
        val res = Http.request("$base/gateways", cookie = prefs.ecoCookie)
        if (res.code != 200) throw IOException("Ecojoko gateways HTTP ${res.code}")
        val gw = JSONObject(res.body).getJSONArray("gateways").getJSONObject(0)
        prefs.ecoGateway = gw.get("gateway_id").toString()
        val devices = gw.getJSONArray("devices")
        for (i in 0 until devices.length()) {
            val d = devices.getJSONObject(i)
            if (d.optString("device_type") == "POWER_METER") {
                prefs.ecoPowerMeter = d.get("device_id").toString()
                return
            }
        }
        throw IOException("Ecojoko : capteur de puissance introuvable")
    }
}

/**
 * Couleur des jours Tempo EDF (API publique api-couleur-tempo.fr, sans clé).
 * 0 = pas encore connu, 1 = bleu, 2 = blanc, 3 = rouge.
 * La couleur du lendemain est publiée vers 11 h.
 */
object TempoClient {
    private const val BASE = "https://www.api-couleur-tempo.fr/api/jourTempo"

    /** [which] = "today" ou "tomorrow". */
    fun code(which: String): Int {
        val res = Http.request("$BASE/$which", headers = mapOf("Accept" to "application/json"))
        if (res.code != 200) throw IOException("Tempo HTTP ${res.code}")
        return JSONObject(res.body).optInt("codeJour", 0)
    }
}
