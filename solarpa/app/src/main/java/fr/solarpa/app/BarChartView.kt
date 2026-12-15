package fr.solarpa.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.util.TypedValue
import android.view.View
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.max

/**
 * Graphique en barres groupées : par jour, consommation (orange) et production (jaune).
 * Une valeur null = pas de donnée (barre absente).
 */
class BarChartView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null,
) : View(context, attrs) {

    data class Point(val label: String, val consumption: Double?, val production: Double?)

    private val consPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#FF8A5B") }
    private val prodPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#FFD34D") }
    private var points: List<Point> = emptyList()

    /** Réglages : titre, noms des séries (une seule si [nameB] est null), unité des valeurs. */
    var title = "10 derniers jours (kWh)"
    var nameA = "Consommation"
    var nameB: String? = "Production"
    var colorA: Int
        get() = consPaint.color
        set(v) { consPaint.color = v }
    var colorB: Int
        get() = prodPaint.color
        set(v) { prodPaint.color = v }
    private var message: String? = "Chargement…"

    private fun dp(v: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics)
    private fun sp(v: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, v, resources.displayMetrics)

    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#26FFFFFF"); strokeWidth = dp(1f)
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#B0C4D4"); textSize = sp(10f)
    }
    private val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; textSize = sp(13f); isFakeBoldText = true
    }

    fun setData(p: List<Point>) {
        points = p
        message = if (p.all { it.consumption == null && it.production == null }) "Pas encore de données" else null
        invalidate()
    }

    fun setMessage(m: String) {
        message = m
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        val pad = dp(10f)

        // Titre + légende
        val titleY = pad + sp(13f)
        canvas.drawText(title, pad, titleY, titlePaint)
        val legendY = titleY + sp(15f)
        var lx = pad
        val series = listOfNotNull(nameA to consPaint, nameB?.let { it to prodPaint })
        for ((label, paint) in series) {
            canvas.drawRoundRect(RectF(lx, legendY - dp(8f), lx + dp(8f), legendY), dp(2f), dp(2f), paint)
            lx += dp(12f)
            canvas.drawText(label, lx, legendY, textPaint)
            lx += textPaint.measureText(label) + dp(16f)
        }

        val top = legendY + dp(10f)
        val bottom = h - pad - sp(10f) - dp(4f)
        val axisW = dp(26f)
        val left = pad + axisW
        val right = w - pad
        if (bottom <= top + dp(10f)) return

        message?.let {
            textPaint.textAlign = Paint.Align.CENTER
            canvas.drawText(it, w / 2, (top + bottom) / 2, textPaint)
            textPaint.textAlign = Paint.Align.LEFT
            return
        }

        // Échelle
        val maxVal = points.maxOf { max(it.consumption ?: 0.0, it.production ?: 0.0) }.coerceAtLeast(1.0)
        val step = niceStep(maxVal / 3)
        val axisMax = ceil(maxVal / step) * step
        var v = 0.0
        textPaint.textAlign = Paint.Align.RIGHT
        while (v <= axisMax + 1e-9) {
            val y = (bottom - (v / axisMax) * (bottom - top)).toFloat()
            canvas.drawLine(left, y, right, y, gridPaint)
            canvas.drawText(fmt(v), left - dp(4f), y + sp(3.5f), textPaint)
            v += step
        }

        // Barres
        val n = points.size.coerceAtLeast(1)
        val slot = (right - left) / n
        val single = nameB == null
        val barW = if (single) (slot * 0.6f).coerceAtMost(dp(22f)) else (slot * 0.34f).coerceAtMost(dp(14f))
        val gap = dp(2f)
        textPaint.textAlign = Paint.Align.CENTER
        points.forEachIndexed { i, p ->
            val cx = left + slot * i + slot / 2
            p.consumption?.let { c ->
                val y = (bottom - (c / axisMax) * (bottom - top)).toFloat()
                val l = if (single) cx - barW / 2 else cx - gap / 2 - barW
                canvas.drawRoundRect(RectF(l, y, l + barW, bottom), dp(3f), dp(3f), consPaint)
            }
            p.production?.let { pr ->
                val y = (bottom - (pr / axisMax) * (bottom - top)).toFloat()
                canvas.drawRoundRect(RectF(cx + gap / 2, y, cx + gap / 2 + barW, bottom), dp(3f), dp(3f), prodPaint)
            }
            canvas.drawText(p.label, cx, h - pad, textPaint)
        }
        textPaint.textAlign = Paint.Align.LEFT
    }

    private fun niceStep(raw: Double): Double {
        val candidates = listOf(1.0, 2.0, 5.0, 10.0, 15.0, 20.0, 25.0, 50.0, 100.0)
        return candidates.firstOrNull { it >= raw } ?: (ceil(raw / 100) * 100)
    }

    private fun fmt(v: Double) =
        if (v == Math.floor(v)) String.format(Locale.FRANCE, "%.0f", v) else String.format(Locale.FRANCE, "%.1f", v)
}
