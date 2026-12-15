package fr.solarpa.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.util.AttributeSet
import android.util.TypedValue
import android.view.View
import java.util.Locale
import kotlin.math.ceil

/**
 * Courbe de consommation de la journée (0 h → 24 h).
 * La surface sous la courbe prend la couleur de la plage tarifaire (heures creuses / pleines).
 */
class LineChartView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null,
) : View(context, attrs) {

    private var curve: EcojokoClient.DayCurve? = null
    private var message: String? = "Chargement…"

    private fun dp(v: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics)
    private fun sp(v: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, v, resources.displayMetrics)

    private val defaultColor = Color.parseColor("#FF8A5B")
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#FFB08F"); style = Paint.Style.STROKE; strokeWidth = dp(1.6f)
        strokeJoin = Paint.Join.ROUND
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#26FFFFFF"); strokeWidth = dp(1f)
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#B0C4D4"); textSize = sp(10f)
    }
    private val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; textSize = sp(13f); isFakeBoldText = true
    }

    fun setData(c: EcojokoClient.DayCurve) {
        curve = c
        message = if (c.points.isEmpty()) "Pas encore de mesures aujourd'hui" else null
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
        val c = curve

        // Titre (+ total du jour) et légende des plages tarifaires
        val titleY = pad + sp(13f)
        val total = c?.kwh?.let { String.format(Locale.FRANCE, " · %.1f kWh", it) } ?: ""
        val cost = c?.cost?.let { String.format(Locale.FRANCE, " · %.2f €", it) } ?: ""
        canvas.drawText("Aujourd'hui$total$cost", pad, titleY, titlePaint)
        val legendY = titleY + sp(15f)
        var lx = pad
        val bands = c?.bands.orEmpty().ifEmpty { listOf(EcojokoClient.Band("Consommation", defaultColor)) }
        for (b in bands.take(4)) {
            fillPaint.color = b.color
            canvas.drawRoundRect(RectF(lx, legendY - dp(8f), lx + dp(8f), legendY), dp(2f), dp(2f), fillPaint)
            lx += dp(12f)
            canvas.drawText(b.label, lx, legendY, textPaint)
            lx += textPaint.measureText(b.label) + dp(14f)
        }

        val top = legendY + dp(10f)
        val bottom = h - pad - sp(10f) - dp(4f)
        val left = pad + dp(34f)
        val right = w - pad
        if (bottom <= top + dp(10f)) return

        message?.let {
            textPaint.textAlign = Paint.Align.CENTER
            canvas.drawText(it, w / 2, (top + bottom) / 2, textPaint)
            textPaint.textAlign = Paint.Align.LEFT
            return
        }
        val pts = c?.points ?: return

        // Échelle (W, affichée en kW au-delà de 1000)
        val maxW = pts.maxOf { it.watts }.coerceAtLeast(500.0)
        val step = listOf(250.0, 500.0, 1000.0, 2000.0, 2500.0, 5000.0, 10000.0)
            .firstOrNull { it >= maxW / 3 } ?: (ceil(maxW / 3 / 1000) * 1000)
        val axisMax = ceil(maxW / step) * step
        fun x(minute: Int) = left + (right - left) * minute / 1440f
        fun y(watts: Double) = (bottom - (watts / axisMax) * (bottom - top)).toFloat()

        textPaint.textAlign = Paint.Align.RIGHT
        var v = 0.0
        while (v <= axisMax + 1e-9) {
            val yy = y(v)
            canvas.drawLine(left, yy, right, yy, gridPaint)
            val label = if (axisMax >= 1000) String.format(Locale.FRANCE, "%.1f kW", v / 1000)
                .replace(",0 kW", " kW") else "${v.toInt()} W"
            canvas.drawText(label, left - dp(4f), yy + sp(3.5f), textPaint)
            v += step
        }
        textPaint.textAlign = Paint.Align.CENTER
        for (hh in 0..24 step 6) canvas.drawText("${hh}h", x(hh * 60), h - pad, textPaint)
        textPaint.textAlign = Paint.Align.LEFT

        // Surface colorée par plage tarifaire, segment par segment
        for (i in 0 until pts.size - 1) {
            val a = pts[i]; val b = pts[i + 1]
            if (b.minute - a.minute > 60) continue   // trou dans les mesures
            fillPaint.color = (a.color ?: defaultColor)
            fillPaint.alpha = 140
            val path = Path().apply {
                moveTo(x(a.minute), bottom)
                lineTo(x(a.minute), y(a.watts))
                lineTo(x(b.minute), y(b.watts))
                lineTo(x(b.minute), bottom)
                close()
            }
            canvas.drawPath(path, fillPaint)
        }
        // Ligne
        val line = Path()
        pts.forEachIndexed { i, p ->
            if (i == 0 || p.minute - pts[i - 1].minute > 60) line.moveTo(x(p.minute), y(p.watts))
            else line.lineTo(x(p.minute), y(p.watts))
        }
        canvas.drawPath(line, linePaint)
    }
}
