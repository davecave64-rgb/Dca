package fr.dca.garagedoor

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Journal des ouvertures / fermetures, construit à partir de l'état lu sur la porte.
 * La porte indique l'heure de son dernier changement (lmTime) : on l'utilise quand elle est fournie.
 */
object GarageLog {
    private const val KEY = "events"
    private const val MAX = 20

    data class Event(val timeMs: Long, val open: Boolean)

    private fun sp(ctx: Context) = ctx.getSharedPreferences("garagedoor_log", Context.MODE_PRIVATE)

    fun all(ctx: Context): List<Event> {
        val s = sp(ctx).getString(KEY, "") ?: ""
        if (s.isBlank()) return emptyList()
        val a = JSONArray(s)
        return (0 until a.length()).map { a.getJSONObject(it) }
            .map { Event(it.getLong("t"), it.getBoolean("open")) }
    }

    /** Note l'état observé ; n'ajoute une ligne que si l'état a changé. */
    @Synchronized
    fun record(ctx: Context, open: Boolean, lmTimeSec: Long?) {
        val list = all(ctx).toMutableList()
        val last = list.firstOrNull()
        val t = lmTimeSec?.takeIf { it > 0 }?.times(1000) ?: System.currentTimeMillis()
        if (last != null && last.open == open) return           // pas de changement
        if (last != null && t <= last.timeMs) return            // déjà connu
        if (last == null && lmTimeSec == null) {
            // tout premier relevé sans heure fiable : on note l'état sans inventer d'heure
            list.add(0, Event(System.currentTimeMillis(), open))
        } else {
            list.add(0, Event(t, open))
        }
        val a = JSONArray()
        list.take(MAX).forEach { a.put(JSONObject().put("t", it.timeMs).put("open", it.open)) }
        sp(ctx).edit().putString(KEY, a.toString()).apply()
    }

    /** "🟠 Ouverture · aujourd'hui 18:32" */
    fun format(e: Event): String {
        val zone = ZoneId.systemDefault()
        val dt = Instant.ofEpochMilli(e.timeMs).atZone(zone)
        val today = LocalDate.now(zone)
        val time = dt.format(DateTimeFormatter.ofPattern("HH:mm", Locale.FRANCE))
        val day = when (dt.toLocalDate()) {
            today -> "aujourd'hui"
            today.minusDays(1) -> "hier"
            else -> dt.format(DateTimeFormatter.ofPattern("EEE d/MM", Locale.FRANCE))
        }
        return (if (e.open) "🟠 Ouverture" else "🟢 Fermeture") + " · $day $time"
    }
}
